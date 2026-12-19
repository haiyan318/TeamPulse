<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ApiError, request } from './auth'

type NodeMetric = {
  taskId: number, durationDays: number, es: number, ef: number,
  ls: number, lf: number, tf: number, ff: number, critical: boolean, paused: boolean
}
type BlockingInfo = {
  taskId: number, blocked: boolean, reasonType: 'NONE' | 'PRE_TASK_INCOMPLETE' | 'PRE_TASK_CANCELLED',
  blockingPreTaskIds: number[], preTaskOwners: Record<string, string>,
  affectedDownstreamTaskIds: number[], reasonText: string
}
type CriticalPathResult = {
  snapshotId: number | null, projectId: number, depVersion: number, planVersionId: number,
  scheduleStateVersion: number, snapshotStatus: string,
  analysisStatus: 'COMPUTED' | 'MISSING_PLAN' | 'NO_ACTIVE_TASKS' | 'PENDING_REFRESH',
  totalDays: number | null, topoOrder: number[], criticalPaths: number[][],
  nodeMetrics: Record<string, NodeMetric>, pausedTaskIds: number[], pausedOnCritical: number[],
  missingPlanTaskIds: number[], blockingItems: BlockingInfo[], computedAt: string
}
type PlanItem = {
  taskId: number, taskName: string, plannedStartDate: string, plannedDueDate: string,
  plannedDays: number | null, estHoursSnapshot: number
}
type PlanVersion = {
  id: number, versionNo: number, calendarMode: string, changeReason: string,
  createdByName: string, effectiveAt: string, items: PlanItem[]
}
type TaskNode = { id: number, teamId: number, name: string, status: string, startDate: string, dueDate: string, plannedDays: number | null }
type DepOverview = { projectId: number, depVersion: number, allowCrossTeamRef: boolean, tasks: TaskNode[], edges: { id: number, preTaskId: number, taskId: number }[] }

const props = defineProps<{ projectId: number, projectName: string, teacher: boolean, closed: boolean }>()
const emit = defineEmits<{ close: [], expired: [] }>()

const dialog = ref<HTMLDialogElement>()
const busy = ref(false)
const error = ref('')
const notice = ref('')
const cp = ref<CriticalPathResult>()
const plans = ref<PlanVersion[]>([])
const depOverview = ref<DepOverview>()

const appendOpen = ref(false)
const changeReason = ref('')
const patchTaskId = ref(0)
const patchStart = ref('')
const patchDue = ref('')
const patchDays = ref<number | null>(null)

const taskNames = computed(() => {
  const map: Record<number, string> = {}
  for (const t of depOverview.value?.tasks || []) map[t.id] = t.name
  return map
})

const editableTasks = computed(() => (depOverview.value?.tasks || []).filter(t => t.status !== 'CANCELLED'))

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

function load(forceRefresh = false) {
  void run(async () => {
    depOverview.value = await request<DepOverview>(`/projects/${props.projectId}/dependencies`)
    cp.value = await request<CriticalPathResult>(`/projects/${props.projectId}/schedule/critical-path?forceRefresh=${forceRefresh}`)
    plans.value = await request<PlanVersion[]>(`/projects/${props.projectId}/schedule/plans`)
    if (forceRefresh) notice.value = '关键路径分析已刷新'
  })
}

function toggleCrossTeam() {
  if (!depOverview.value) return
  const next = !depOverview.value.allowCrossTeamRef
  void run(async () => {
    await request<boolean>(`/projects/${props.projectId}/dependencies/policy`, 'PUT', { allowCrossTeamRef: next })
    depOverview.value = await request<DepOverview>(`/projects/${props.projectId}/dependencies`)
    notice.value = next ? '已开启同项目跨组前置只读引用' : '已关闭跨组前置引用（仅限本组）'
  })
}

function selectPatchTask() {
  const t = editableTasks.value.find(item => item.id === patchTaskId.value)
  if (t) {
    patchStart.value = t.startDate
    patchDue.value = t.dueDate
    patchDays.value = t.plannedDays
  }
}

function submitPlanVersion() {
  void run(async () => {
    const out = await request<{ version: PlanVersion, analysis: CriticalPathResult }>(`/projects/${props.projectId}/schedule/plans`, 'POST', {
      changeReason: changeReason.value,
      items: [{ taskId: patchTaskId.value, plannedStartDate: patchStart.value, plannedDueDate: patchDue.value, plannedDays: patchDays.value || null }]
    })
    cp.value = out.analysis
    plans.value = await request<PlanVersion[]>(`/projects/${props.projectId}/schedule/plans`)
    depOverview.value = await request<DepOverview>(`/projects/${props.projectId}/dependencies`)
    appendOpen.value = false
    changeReason.value = ''
    notice.value = `已追加计划版本 V${out.version.versionNo}，并刷新关键路径快照`
  })
}

function close() {
  dialog.value?.close()
  emit('close')
}

onMounted(() => {
  dialog.value?.showModal()
  load(false)
})
onUnmounted(() => dialog.value?.close())
</script>

<template>
  <Teleport to="body">
    <dialog ref="dialog" class="board wide-dialog" @cancel.prevent="close">
      <div class="board-top">
        <div>
          <p>{{ projectName }}</p>
          <h2>计划版本与关键路径分析</h2>
        </div>
        <button class="secondary" :disabled="busy" @click="load(true)">刷新分析</button>
        <button class="link" :disabled="busy" @click="close">关闭</button>
      </div>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <p v-if="busy || notice" class="notice" role="status">{{ busy ? '处理中…' : notice }}</p>

      <div v-if="teacher && !closed && depOverview" class="btn-row" style="margin-bottom:1rem">
        <span>同项目跨组前置引用：<b>{{ depOverview.allowCrossTeamRef ? '已开启' : '仅限本组' }}</b></span>
        <button class="link" :disabled="busy" @click="toggleCrossTeam">切换授权</button>
        <button v-if="editableTasks.length" class="secondary" :disabled="busy" @click="appendOpen = !appendOpen">
          {{ appendOpen ? '收起计划调整' : '＋ 追加新计划版本' }}
        </button>
      </div>

      <form v-if="appendOpen && !closed" class="card-form" @submit.prevent="submitPlanVersion">
        <h4>追加计划版本（只追加，不覆盖历史基线）</h4>
        <div class="inline-grid">
          <label>调整任务
            <select v-model="patchTaskId" required @change="selectPatchTask">
              <option :value="0" disabled>选择任务</option>
              <option v-for="t in editableTasks" :key="t.id" :value="t.id">T{{ t.id }} · {{ t.name }}</option>
            </select>
          </label>
          <label>变更原因<input v-model.trim="changeReason" maxlength="255" placeholder="说明计划调整原因"></label>
          <label>计划开始日期<input v-model="patchStart" type="date" required></label>
          <label>计划截止日期<input v-model="patchDue" type="date" :min="patchStart" required></label>
          <label>计划工期（工作日，可选）<input v-model.number="patchDays" type="number" min="1" step="1"></label>
        </div>
        <button class="primary" :disabled="busy || !patchTaskId">提交新计划版本</button>
      </form>

      <section v-if="cp" class="item-box">
        <div class="item-head">
          <strong>当前分析快照 #{{ cp.snapshotId || '-' }}</strong>
          <span :class="['pill', cp.analysisStatus.toLowerCase()]">{{ cp.analysisStatus }}</span>
        </div>
        <p class="meta">
          版本三元组：depVersion={{ cp.depVersion }} · planVersionId={{ cp.planVersionId }} · scheduleStateVersion={{ cp.scheduleStateVersion }} · 计算于 {{ cp.computedAt }}
        </p>
        <p v-if="cp.analysisStatus === 'NO_ACTIVE_TASKS'" class="blocked">当前项目无可计算的有效任务（不视为无风险）。</p>
        <p v-else-if="cp.analysisStatus === 'MISSING_PLAN'" class="blocked">
          以下任务缺失有效工作日工期，无法计算关键路径（严禁以预计工时替代）：
          {{ cp.missingPlanTaskIds.map(id => 'T' + id + (taskNames[id] ? ' ' + taskNames[id] : '')).join('、') }}
        </p>
        <template v-else-if="cp.analysisStatus === 'COMPUTED'">
          <p><strong>关键路径总工期：{{ cp.totalDays }} 个工作日</strong>（共 {{ cp.criticalPaths.length }} 条并列关键路径）</p>
          <ul class="mini-list">
            <li v-for="(path, idx) in cp.criticalPaths" :key="idx">
              路径 {{ idx + 1 }}：{{ path.map(id => 'T' + id + (taskNames[id] ? '(' + taskNames[id] + ')' : '')).join(' → ') }}
            </li>
          </ul>
          <p class="meta">拓扑排序：{{ cp.topoOrder.map(id => 'T' + id).join(' → ') }}</p>
          <p v-if="cp.pausedTaskIds.length" class="blocked">
            已暂停任务（独立于依赖阻塞）：{{ cp.pausedTaskIds.map(id => 'T' + id).join('、') }}
            <span v-if="cp.pausedOnCritical.length">；其中位于关键路径上：{{ cp.pausedOnCritical.map(id => 'T' + id).join('、') }}</span>
          </p>
          <div class="table-wrap">
            <table class="data-table">
              <thead><tr><th>任务</th><th>工期(工作日)</th><th>ES</th><th>EF</th><th>LS</th><th>LF</th><th>总时差 TF</th><th>自由时差 FF</th><th>标记</th></tr></thead>
              <tbody>
                <tr v-for="id in cp.topoOrder" :key="id">
                  <td>T{{ id }} {{ taskNames[id] || '' }}</td>
                  <td>{{ cp.nodeMetrics[String(id)]?.durationDays }}</td>
                  <td>{{ cp.nodeMetrics[String(id)]?.es }}</td>
                  <td>{{ cp.nodeMetrics[String(id)]?.ef }}</td>
                  <td>{{ cp.nodeMetrics[String(id)]?.ls }}</td>
                  <td>{{ cp.nodeMetrics[String(id)]?.lf }}</td>
                  <td>{{ cp.nodeMetrics[String(id)]?.tf }}</td>
                  <td>{{ cp.nodeMetrics[String(id)]?.ff }}</td>
                  <td>
                    <span v-if="cp.nodeMetrics[String(id)]?.critical" class="pill approved">关键</span>
                    <span v-if="cp.nodeMetrics[String(id)]?.paused" class="pill rejected">已暂停</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>

        <div v-if="cp.blockingItems.length" style="margin-top:1rem">
          <h4>当前依赖阻塞清单（{{ cp.blockingItems.length }}）</h4>
          <ul class="mini-list">
            <li v-for="b in cp.blockingItems" :key="b.taskId">
              <b>T{{ b.taskId }}</b> [{{ b.reasonType === 'PRE_TASK_CANCELLED' ? '前置已取消' : '前置未完成' }}]：{{ b.reasonText }}
              （受影响链：{{ b.affectedDownstreamTaskIds.map(id => 'T' + id).join(' → ') }}）
            </li>
          </ul>
        </div>
      </section>

      <section class="item-box">
        <h4>历史计划版本（{{ plans.length }}）</h4>
        <div v-if="!plans.length" class="empty-tip">尚无计划版本（创建首个任务后自动生成 V1）。</div>
        <div v-for="v in plans" :key="v.id" class="history-box">
          <strong>V{{ v.versionNo }}</strong> · {{ v.createdByName }} · {{ v.effectiveAt }} · {{ v.calendarMode }}
          <span v-if="v.changeReason"> · 原因：{{ v.changeReason }}</span>
          <ul class="mini-list">
            <li v-for="item in v.items" :key="item.taskId">
              T{{ item.taskId }} {{ item.taskName }}：{{ item.plannedStartDate }} 至 {{ item.plannedDueDate }}
              （工期 {{ item.plannedDays ? item.plannedDays + ' 工作日' : '按工作日历换算' }}，预计工时 {{ item.estHoursSnapshot }} h）
            </li>
          </ul>
        </div>
      </section>
    </dialog>
  </Teleport>
</template>
