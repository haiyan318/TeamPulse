<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, request } from './auth'

type RiskType = 'OVERDUE' | 'UPCOMING' | 'DEP_BLOCKED' | 'STALE_UPDATE' | 'IMBALANCE'
type RiskLevel = 'LOW' | 'MEDIUM' | 'HIGH'
type RiskStatus = 'OPEN' | 'HANDLING' | 'RESOLVED'

type RuleConfig = {
  id: number | null, versionNo: number, upcomingDays: number, staleDays: number,
  imbalanceRatio: number, minTasksForImbalance: number
}
type RiskEvent = {
  id: number, projectId: number, teamId: number, riskType: RiskType, level: RiskLevel,
  status: RiskStatus, primaryTaskId: number | null, affectedTaskIds: number[],
  triggerRule: string, evidence: Record<string, unknown>, suggestion: string,
  detectedAt: string, updatedAt: string, resolvedAt: string | null
}
type Overview = {
  projectId: number, activeRule: RuleConfig, countsByLevel: Record<string, number>,
  countsByType: Record<string, number>, events: RiskEvent[], dataHints: string[], evaluatedAt: string
}
type RiskDetail = {
  event: RiskEvent,
  evidenceHistory: { id: number, level: RiskLevel, evidence: Record<string, unknown>, recordedAt: string }[],
  handlingHistory: { id: number, statusBefore: RiskStatus, statusAfter: RiskStatus, actionNote: string, operatorName: string, handledAt: string }[]
}

const props = defineProps<{ projectId: number, projectName: string, teacher: boolean, closed: boolean }>()
const emit = defineEmits<{ close: [], expired: [] }>()

const typeLabels: Record<RiskType, string> = {
  OVERDUE: '任务逾期', UPCOMING: '临近截止', DEP_BLOCKED: '依赖阻塞',
  STALE_UPDATE: '长期无有效更新', IMBALANCE: '参与失衡'
}
const levelLabels: Record<RiskLevel, string> = { HIGH: '高风险', MEDIUM: '中风险', LOW: '低风险' }
const statusLabels: Record<RiskStatus, string> = { OPEN: '待处理', HANDLING: '处理中', RESOLVED: '已解决' }

const dialog = ref<HTMLDialogElement>()
const busy = ref(false)
const error = ref('')
const notice = ref('')
const overview = ref<Overview>()
const typeFilter = ref<RiskType | ''>('')
const statusFilter = ref<RiskStatus | ''>('')
const selectedDetail = ref<RiskDetail | null>(null)
const handleStatus = ref<RiskStatus>('HANDLING')
const handleNote = ref('')

const ruleOpen = ref(false)
const ruleForm = ref({ upcomingDays: 3, staleDays: 5, imbalanceRatio: 0.6, minTasksForImbalance: 3 })

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = notice.value = ''
  try {
    await action()
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) emit('expired')
    else error.value = e instanceof ApiError ? e.message : '加载失败，请重试'
  } finally {
    busy.value = false
  }
}

function load(refresh = true) {
  void run(async () => {
    const q = new URLSearchParams({ refresh: String(refresh) })
    if (typeFilter.value) q.set('type', typeFilter.value)
    if (statusFilter.value) q.set('status', statusFilter.value)
    overview.value = await request<Overview>(`/projects/${props.projectId}/risks?${q.toString()}`)
    const r = overview.value.activeRule
    ruleForm.value = {
      upcomingDays: r.upcomingDays, staleDays: r.staleDays,
      imbalanceRatio: Number(r.imbalanceRatio), minTasksForImbalance: r.minTasksForImbalance
    }
  })
}

function inspect(ev: RiskEvent) {
  void run(async () => {
    selectedDetail.value = await request<RiskDetail>(`/projects/${props.projectId}/risks/${ev.id}`)
    handleStatus.value = ev.status === 'OPEN' ? 'HANDLING' : 'RESOLVED'
    handleNote.value = ''
  })
}

function submitHandle() {
  if (!selectedDetail.value) return
  const riskId = selectedDetail.value.event.id
  void run(async () => {
    selectedDetail.value = await request<RiskDetail>(`/projects/${props.projectId}/risks/${riskId}/handle`, 'POST', {
      targetStatus: handleStatus.value, actionNote: handleNote.value
    })
    handleNote.value = ''
    notice.value = '风险处置记录已保存'
    const q = new URLSearchParams({ refresh: 'false' })
    if (typeFilter.value) q.set('type', typeFilter.value)
    if (statusFilter.value) q.set('status', statusFilter.value)
    overview.value = await request<Overview>(`/projects/${props.projectId}/risks?${q.toString()}`)
  })
}

function saveRule() {
  void run(async () => {
    await request(`/projects/${props.projectId}/risks/rules`, 'PUT', ruleForm.value)
    ruleOpen.value = false
    notice.value = '风险规则新版本已保存，正在重新扫描'
    overview.value = await request<Overview>(`/projects/${props.projectId}/risks?refresh=true`)
  })
}

function close() {
  dialog.value?.close()
  emit('close')
}

onMounted(() => {
  dialog.value?.showModal()
  load(true)
})
onUnmounted(() => dialog.value?.close())
</script>

<template>
  <Teleport to="body">
    <dialog ref="dialog" class="board wide-dialog" @cancel.prevent="close">
      <div class="board-top">
        <div>
          <p>{{ projectName }}</p>
          <h2>风险总览与处置</h2>
        </div>
        <button v-if="teacher && !closed" class="secondary" :disabled="busy" @click="ruleOpen = !ruleOpen">
          {{ ruleOpen ? '收起规则配置' : '规则阈值配置' }}
        </button>
        <button class="secondary" :disabled="busy" @click="load(true)">重新扫描</button>
        <button class="link" :disabled="busy" @click="close">关闭</button>
      </div>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <p v-if="busy || notice" class="notice" role="status">{{ busy ? '处理中…' : notice }}</p>

      <form v-if="ruleOpen && teacher && !closed" class="card-form" @submit.prevent="saveRule">
        <h4>新增风险规则版本（保留历史规则）</h4>
        <div class="inline-grid">
          <label>临期窗口（天）<input v-model.number="ruleForm.upcomingDays" type="number" min="1" max="60" required></label>
          <label>长期无有效更新阈值（天）<input v-model.number="ruleForm.staleDays" type="number" min="1" max="60" required></label>
          <label>参与失衡占比阈值（0.31～1.00）<input v-model.number="ruleForm.imbalanceRatio" type="number" min="0.31" max="1" step="0.01" required></label>
          <label>参与失衡最小任务数<input v-model.number="ruleForm.minTasksForImbalance" type="number" min="2" max="50" required></label>
        </div>
        <button class="primary" :disabled="busy">发布新规则版本</button>
      </form>

      <template v-if="overview">
        <div class="stat-strip">
          <span class="pill high">高风险 {{ overview.countsByLevel.HIGH || 0 }}</span>
          <span class="pill medium">中风险 {{ overview.countsByLevel.MEDIUM || 0 }}</span>
          <span class="pill low">低风险 {{ overview.countsByLevel.LOW || 0 }}</span>
          <span class="meta">规则版本 V{{ overview.activeRule.versionNo }} · 评估于 {{ overview.evaluatedAt }}</span>
        </div>

        <div v-if="overview.dataHints.length" class="hint-box">
          <strong>数据补全提示</strong>
          <ul class="mini-list">
            <li v-for="(h, idx) in overview.dataHints" :key="idx">{{ h }}</li>
          </ul>
        </div>

        <div class="filters">
          <label>风险类型
            <select v-model="typeFilter" @change="load(false)">
              <option value="">全部类型</option>
              <option v-for="(label, key) in typeLabels" :key="key" :value="key">{{ label }}</option>
            </select>
          </label>
          <label>处置状态
            <select v-model="statusFilter" @change="load(false)">
              <option value="">全部状态</option>
              <option v-for="(label, key) in statusLabels" :key="key" :value="key">{{ label }}</option>
            </select>
          </label>
        </div>

        <div v-if="!overview.events.length" class="empty-tip">当前筛选条件下无风险事件。</div>
        <article v-for="ev in overview.events" :key="ev.id" class="item-box">
          <div class="item-head">
            <strong>{{ typeLabels[ev.riskType] }} · #{{ ev.id }}</strong>
            <div class="btn-row">
              <span :class="['pill', ev.level.toLowerCase()]">{{ levelLabels[ev.level] }}</span>
              <span :class="['pill', ev.status.toLowerCase()]">{{ statusLabels[ev.status] }}</span>
            </div>
          </div>
          <p><strong>触发规则：</strong>{{ ev.triggerRule }}</p>
          <p class="meta">影响任务：{{ ev.affectedTaskIds.length ? ev.affectedTaskIds.map(id => 'T' + id).join('、') : '—' }}</p>
          <p class="meta">建议措施：{{ ev.suggestion }}</p>
          <p class="meta">证据摘要：{{ JSON.stringify(ev.evidence) }}</p>
          <div class="btn-row">
            <button class="link" type="button" @click="inspect(ev)">查看证据历史与处置</button>
          </div>
        </article>

        <section v-if="selectedDetail" class="card-form">
          <div class="item-head">
            <h4>风险 #{{ selectedDetail.event.id }} 详情与处置</h4>
            <button class="link" type="button" @click="selectedDetail = null">收起</button>
          </div>
          <form v-if="!closed" @submit.prevent="submitHandle">
            <div class="inline-grid">
              <label>更新处置状态
                <select v-model="handleStatus">
                  <option value="HANDLING">处理中</option>
                  <option value="RESOLVED">已解决</option>
                </select>
              </label>
              <label>处理意见<input v-model.trim="handleNote" required maxlength="500" placeholder="填写干预措施或说明"></label>
            </div>
            <button class="primary" :disabled="busy">提交处置记录</button>
          </form>
          <h5>触发证据变更历史（{{ selectedDetail.evidenceHistory.length }}）</h5>
          <ul class="mini-list">
            <li v-for="h in selectedDetail.evidenceHistory" :key="h.id">
              [{{ levelLabels[h.level] }}] {{ h.recordedAt }} — {{ JSON.stringify(h.evidence) }}
            </li>
          </ul>
          <h5>人工处置记录（{{ selectedDetail.handlingHistory.length }}）</h5>
          <p v-if="!selectedDetail.handlingHistory.length" class="meta">暂无人工处置记录</p>
          <ul v-else class="mini-list">
            <li v-for="r in selectedDetail.handlingHistory" :key="r.id">
              {{ statusLabels[r.statusBefore] }} → {{ statusLabels[r.statusAfter] }} · {{ r.operatorName }} · {{ r.handledAt }} — {{ r.actionNote }}
            </li>
          </ul>
        </section>
      </template>
    </dialog>
  </Teleport>
</template>
