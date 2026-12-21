<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ApiError, downloadFile, request, upload } from './auth'
import './board.css'

type Cycle = { id: number, name: string, status: string }
type IndicatorScore = {
  indicatorCode: string, score: number | null, weight: number, scoreState: string, reason: string
}
type MyResult = {
  resultId: number, versionNo: number, displayScore: number | null, publishedAt: string,
  scores: IndicatorScore[]
}
type ResultSummary = {
  resultId: number, versionNo: number, status: string, displayScore: number | null,
  publishedAt: string | null, createdAt: string | null
}
type Evidence = {
  id: number, handleId: number | null, kind: string, title: string, content: string | null,
  linkUrl: string | null, fileName: string | null, contentType: string | null,
  fileSize: number | null, submittedByName: string, submittedAt: string
}
type Handle = {
  id: number, action: string, fromStatus: string, toStatus: string, comment: string,
  requiredMaterials: string, statusVersion: number, operatorName: string, createdAt: string
}
type Policy = {
  projectId: number, appealWindowDays: number, policyRef: string, contactName: string,
  contactEntry: string, updatedAt: string | null
}
type PriorAdjustment = {
  indicatorCode: string, oldScore: number | null, newScore: number | null, reason: string
}
type PriorResolution = {
  appealId: number, handleId: number | null, resultId: number | null, status: string,
  reason: string, createdAt: string | null, adjustments: PriorAdjustment[]
}
type View = {
  id: number, projectId: number, cycleId: number, originalResultId: number, memberId: number,
  applicantName: string, disputeKey: string, disputeType: string, indicatorCode: string | null,
  reason: string, policyRef: string, status: string, statusVersion: number, requiredMaterials: string,
  supplementDueAt: string | null, createdAt: string, updatedAt: string,
  acceptedBaseResultId: number | null, latestAppealRevisionId: number | null,
  publishedAppealResultId: number | null, originalResult: ResultSummary | null,
  latestAppealRevision: ResultSummary | null, publishedAppealResult: ResultSummary | null,
  policy: Policy, appealWindowOpen: boolean, appealWindowEndsAt: string | null,
  evidence: Evidence[], handles: Handle[], priorResolutions: PriorResolution[],
  canSupplement: boolean, canManage: boolean, canDecide: boolean,
  currentWork: { resultId: number, versionNo: number, status: string, publishable: boolean } | null
}

const props = defineProps<{ projectId: number, projectName: string, teacher: boolean, accountId: number }>()
const emit = defineEmits<{ close: [], expired: [] }>()
const dialog = ref<HTMLDialogElement>()
const busy = ref(false)
const error = ref('')
const notice = ref('')
const cycles = ref<Cycle[]>([])
const cycleId = ref(0)
const appeals = ref<View[]>([])
const selected = ref<View>()
const myResult = ref<MyResult | null>(null)
const policy = ref<Policy>()

const createForm = ref({
  disputeType: 'OVERALL', indicatorCode: 'TASK_COMPLETION', reason: '',
  materialTitle: '原始材料', materialContent: ''
})
const blankAddForm = () => ({ comment: '', title: '补充材料', content: '', file: null as File | null })
const blankInfoForm = () => ({ comment: '', requiredMaterials: '', dueAt: '' })
const blankDecisionForm = (indicatorCode = 'TASK_COMPLETION') => ({
  decision: 'ACCEPT', reason: '', indicatorCode, newScore: null as number | null,
  adjustmentReason: '', overrideAppealIds: '', rebase: false, dataCutoff: '',
  rebaseActions: {} as Record<string, string>
})
const addForm = ref(blankAddForm())
const infoForm = ref(blankInfoForm())
const decisionForm = ref(blankDecisionForm())
const policyForm = ref({ appealWindowDays: 7, policyRef: '', contactName: '', contactEntry: '' })
type WindowClosed = {
  appealPolicy: { appealWindowDays: number, policyRef: string, contactName: string, contactEntry: string }
  contactEntry: { name: string, entry: string }
}
const windowClosed = ref<WindowClosed | null>(null)
const activePriorResolutions = computed(() =>
  (selected.value?.priorResolutions || []).filter(r => r.status === 'ACTIVE'))

/** D02：切换工单时按工单隔离处理表单，避免上一单分值/理由带入下一单。 */
function resetAppealForms(indicatorCode?: string) {
  addForm.value = blankAddForm()
  infoForm.value = blankInfoForm()
  decisionForm.value = blankDecisionForm(indicatorCode || 'TASK_COMPLETION')
}

const indicatorLabels: Record<string, string> = {
  TASK_COMPLETION: '任务完成', ONTIME_COMPLETION: '按时完成', VALID_RECORD: '有效记录',
  EVIDENCE_QUALITY: '成果质量', PEER_REVIEW: '协作评价', TASK_DIFFICULTY: '任务难度'
}
const statusLabels: Record<string, string> = {
  PENDING: '待处理', PROCESSING: '处理中', NEEDS_INFO: '待补充', ACCEPTED: '已接受', REJECTED: '已驳回'
}

function close() {
  dialog.value?.close()
  emit('close')
}

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = notice.value = ''
  windowClosed.value = null
  try { await action() }
  catch (e) {
    if (e instanceof ApiError && e.status === 401) emit('expired')
    else if (e instanceof ApiError && e.code === 'APPEAL_WINDOW_CLOSED') {
      error.value = e.message
      windowClosed.value = (e.data as WindowClosed | undefined) || null
    } else {
      error.value = e instanceof ApiError ? e.message : '操作失败，请重试'
    }
  } finally { busy.value = false }
}

async function loadCycles() {
  cycles.value = await request<Cycle[]>('/projects/' + props.projectId + '/peer-reviews/cycles')
  if (!cycleId.value) cycleId.value = props.teacher ? 0 : (cycles.value[0]?.id || 0)
  if (props.teacher) {
    policy.value = await request<Policy>('/projects/' + props.projectId + '/appeals/policy')
    policyForm.value = {
      appealWindowDays: policy.value.appealWindowDays, policyRef: policy.value.policyRef,
      contactName: policy.value.contactName, contactEntry: policy.value.contactEntry
    }
  }
}

async function refresh() {
  const q = new URLSearchParams()
  if (cycleId.value) q.set('cycleId', String(cycleId.value))
  appeals.value = await request<View[]>('/projects/' + props.projectId + '/appeals?' + q.toString())
  if (!props.teacher && cycleId.value) await loadMine()
}

async function loadMine() {
  myResult.value = await request<MyResult | null>('/projects/' + props.projectId + '/contributions/me?cycleId=' + cycleId.value)
}

async function loadAll() {
  await loadCycles()
  await refresh()
}

async function openAppeal(id: number) {
  const switching = selected.value?.id !== id
  if (switching) {
    selected.value = undefined
    resetAppealForms()
  }
  const view = await request<View>('/projects/' + props.projectId + '/appeals/' + id)
  selected.value = view
  if (switching) resetAppealForms(view.indicatorCode || undefined)
}

function createAppeal() {
  void run(async () => {
    if (!myResult.value) { error.value = '当前周期没有已发布结果，不能发起申诉'; return }
    if (!createForm.value.reason.trim()) { error.value = '请填写申诉理由'; return }
    const materials = [{ kind: 'TEXT', title: createForm.value.materialTitle.trim() || '原始材料',
      content: createForm.value.materialContent.trim() }]
    if (!materials[0].content) { error.value = '请填写申诉材料内容'; return }
    const created = await request<View>('/projects/' + props.projectId + '/appeals', 'POST', {
      originalResultId: myResult.value.resultId,
      disputeType: createForm.value.disputeType,
      indicatorCode: createForm.value.disputeType === 'INDICATOR' ? createForm.value.indicatorCode : null,
      reason: createForm.value.reason.trim(), materials, requestKey: crypto.randomUUID()
    })
    selected.value = created
    resetAppealForms(created.indicatorCode || undefined)
    notice.value = created.id ? '申诉已提交' : '已打开同一争议的原工单'
    createForm.value.reason = ''
    createForm.value.materialContent = ''
    await refresh()
  })
}

function accept() {
  if (!selected.value) return
  void run(async () => {
    selected.value = await request<View>('/projects/' + props.projectId + '/appeals/' + selected.value!.id + '/accept',
      'POST', { comment: '教师受理', expectedStatusVersion: selected.value!.statusVersion,
        requestKey: crypto.randomUUID() })
    notice.value = '已受理，可继续要求补证或裁决'
    await refresh()
  })
}

function requestInfo() {
  if (!selected.value) return
  void run(async () => {
    selected.value = await request<View>('/projects/' + props.projectId + '/appeals/' + selected.value!.id + '/request-info',
      'POST', { comment: infoForm.value.comment, requiredMaterials: infoForm.value.requiredMaterials,
        dueAt: infoForm.value.dueAt.replace('T', ' ') + ':00',
        expectedStatusVersion: selected.value!.statusVersion, requestKey: crypto.randomUUID() })
    notice.value = '已要求申请人补证'
    infoForm.value = { comment: '', requiredMaterials: '', dueAt: '' }
    await refresh()
  })
}

function supplement() {
  if (!selected.value) return
  void run(async () => {
    if (addForm.value.file) {
      const form = new FormData()
      form.append('requestKey', crypto.randomUUID())
      form.append('expectedStatusVersion', String(selected.value!.statusVersion))
      form.append('title', addForm.value.title.trim() || addForm.value.file.name)
      form.append('comment', addForm.value.comment.trim())
      form.append('file', addForm.value.file)
      selected.value = await upload<View>('/projects/' + props.projectId + '/appeals/' + selected.value!.id + '/supplement-file', form)
    } else {
      if (!addForm.value.content.trim()) { error.value = '请填写补证内容或选择文件'; return }
      selected.value = await request<View>('/projects/' + props.projectId + '/appeals/' + selected.value!.id + '/supplement',
        'POST', { comment: addForm.value.comment.trim(), expectedStatusVersion: selected.value!.statusVersion,
          materials: [{ kind: 'TEXT', title: addForm.value.title.trim() || '补充材料',
            content: addForm.value.content.trim() }], requestKey: crypto.randomUUID() })
    }
    notice.value = '补证材料已提交'
    addForm.value = { comment: '', title: '补充材料', content: '', file: null }
    await refresh()
  })
}

function decide() {
  if (!selected.value) return
  const current = selected.value
  void run(async () => {
    const accept = decisionForm.value.decision === 'ACCEPT'
    const hasAdjustment = accept && decisionForm.value.indicatorCode && decisionForm.value.newScore !== null
      && (decisionForm.value.newScore as number | string) !== ''
    const adjustments = hasAdjustment
      ? [{ indicatorCode: decisionForm.value.indicatorCode, newScore: Number(decisionForm.value.newScore),
          reason: decisionForm.value.adjustmentReason.trim() }] : []
    const overrides = decisionForm.value.overrideAppealIds.split(',').map(x => Number(x.trim()))
      .filter(x => Number.isFinite(x) && x > 0)
    const body: Record<string, unknown> = {
      decision: decisionForm.value.decision, reason: decisionForm.value.reason.trim(),
      expectedStatusVersion: current.statusVersion, requestKey: crypto.randomUUID(),
      adjustments
    }
    if (accept) {
      if (!current.currentWork?.resultId) { error.value = '当前没有可修正的工作基线，请刷新复核'; return }
      body.expectedBaseResultId = current.currentWork.resultId
      body.overrideAppealIds = overrides
      body.rebase = decisionForm.value.rebase
      if (decisionForm.value.rebase) {
        const prior = current.priorResolutions.filter(r => r.status === 'ACTIVE')
        const decisions = prior.map(r => ({
          appealId: r.appealId,
          decision: decisionForm.value.rebaseActions[String(r.appealId)] || ''
        }))
        if (decisions.some(d => !d.decision)) {
          error.value = 'REBASE 必须逐条确认继承、撤销或取代'
          return
        }
        body.rebaseDecisions = decisions
      }
      if (decisionForm.value.rebase && decisionForm.value.dataCutoff) {
        body.dataCutoff = decisionForm.value.dataCutoff.replace('T', ' ') + ':00'
      }
    }
    const updated = await request<View>('/projects/' + props.projectId + '/appeals/' + current.id + '/decision',
      'POST', body)
    selected.value = updated
    resetAppealForms(updated.indicatorCode || undefined)
    notice.value = accept ? '申诉已接受，已生成新的贡献草稿，请另行发布' : '申诉已驳回，原发布结果保持不变'
    await refresh()
  })
}

function savePolicy() {
  void run(async () => {
    policy.value = await request<Policy>('/projects/' + props.projectId + '/appeals/policy', 'PUT', {
      appealWindowDays: policyForm.value.appealWindowDays, policyRef: policyForm.value.policyRef,
      contactName: policyForm.value.contactName, contactEntry: policyForm.value.contactEntry
    })
    notice.value = '申诉窗口与联系指引已保存'
  })
}

function download(e: Evidence) {
  if (!selected.value) return
  void run(async () => {
    await downloadFile('/projects/' + props.projectId + '/appeals/' + selected.value!.id + '/evidence/' + e.id + '/download',
      e.fileName || 'appeal-evidence')
  })
}

function label(s: string) { return statusLabels[s] || s }
function actionLabel(a: string) {
  return ({ SUBMIT: '提交申诉', ACCEPT: '教师受理', REQUEST_INFO: '要求补证', SUPPLEMENT: '提交补证',
    ACCEPT_APPEAL: '接受申诉并修正', REJECT_APPEAL: '驳回申诉' } as Record<string, string>)[a] || a
}

onMounted(() => {
  dialog.value?.showModal()
  void run(loadAll)
})
onUnmounted(() => dialog.value?.close())
</script>

<template>
  <dialog ref="dialog" class="board wide-dialog" @cancel.prevent="close">
    <div class="row">
      <h2>申诉与补证 · {{ projectName }}</h2>
      <button class="link" @click="close">关闭</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    <div v-if="windowClosed" class="sheet">
      <h3>本次申诉已超过课程窗口</h3>
      <p>课程规则：{{ windowClosed.appealPolicy.policyRef }} · 窗口 {{ windowClosed.appealPolicy.appealWindowDays }} 天</p>
      <p>课程联系人：{{ windowClosed.appealPolicy.contactName }} · {{ windowClosed.appealPolicy.contactEntry }}</p>
      <p>公开联系入口：{{ windowClosed.contactEntry.name }} · {{ windowClosed.contactEntry.entry }}</p>
      <p class="notice">本次没有新增工单；如已有同一争议，可在上方工单列表打开原工单。</p>
    </div>

    <div class="row controls">
      <label>评价周期
        <select v-model.number="cycleId" @change="void run(refresh)">
          <option v-if="props.teacher" :value="0">全部周期</option>
          <option v-for="c in cycles" :key="c.id" :value="c.id">{{ c.name }}</option>
        </select>
      </label>
      <button class="secondary" :disabled="busy" @click="void run(refresh)">刷新</button>
    </div>

    <template v-if="props.teacher && policy">
      <details class="sheet">
        <summary>申诉窗口与公开联系入口（当前 {{ policy.appealWindowDays }} 天）</summary>
        <form class="row controls" @submit.prevent="savePolicy">
          <label>窗口天数<input v-model.number="policyForm.appealWindowDays" type="number" min="1" max="90" required></label>
          <label>规则说明<input v-model.trim="policyForm.policyRef" maxlength="255"></label>
          <label>联系人<input v-model.trim="policyForm.contactName" maxlength="64"></label>
          <label>公开联系入口<input v-model.trim="policyForm.contactEntry" maxlength="255" required></label>
          <button class="secondary" :disabled="busy">保存</button>
        </form>
      </details>
    </template>

    <template v-if="!props.teacher">
      <div class="sheet">
        <h3>本人已发布结果</h3>
        <p v-if="!myResult" class="notice">当前周期暂无已发布结果，暂时不能发起申诉。</p>
        <p v-else>
          v{{ myResult.versionNo }} · 展示分 {{ myResult.displayScore ?? '—' }} · 发布时间 {{ myResult.publishedAt }}
        </p>
      </div>
      <form v-if="myResult" class="sheet" @submit.prevent="createAppeal">
        <h3>发起申诉</h3>
        <div class="row controls">
          <label>争议类型
            <select v-model="createForm.disputeType">
              <option value="OVERALL">整体结果</option>
              <option value="INDICATOR">单项指标</option>
            </select>
          </label>
          <label v-if="createForm.disputeType === 'INDICATOR'">争议指标
            <select v-model="createForm.indicatorCode">
              <option v-for="(v, k) in indicatorLabels" :key="k" :value="k">{{ v }}</option>
            </select>
          </label>
        </div>
        <label>申诉理由<textarea v-model.trim="createForm.reason" rows="2" maxlength="2000" required></textarea></label>
        <div class="row controls">
          <label>材料标题<input v-model.trim="createForm.materialTitle" maxlength="128" required></label>
          <label>原始材料<textarea v-model.trim="createForm.materialContent" rows="2" maxlength="4000" required></textarea></label>
        </div>
        <button class="primary" :disabled="busy">提交申诉</button>
      </form>
    </template>

    <div class="sheet">
      <h3>申诉工单</h3>
      <p v-if="!appeals.length" class="notice">暂无申诉工单。</p>
      <div v-for="a in appeals" :key="a.id" class="row">
        <span>#{{ a.id }} · {{ a.applicantName }} · {{ a.disputeKey }} · {{ label(a.status) }} · v{{ a.statusVersion }}</span>
        <button class="link" :disabled="busy" @click="void run(() => openAppeal(a.id))">查看</button>
      </div>
    </div>

    <template v-if="selected">
      <div class="sheet">
        <div class="row stats-head">
          <strong>工单 #{{ selected.id }} · {{ label(selected.status) }} · 状态版本 {{ selected.statusVersion }}</strong>
          <span>申请人 {{ selected.applicantName }} · {{ selected.disputeType }}
            <template v-if="selected.indicatorCode"> · {{ indicatorLabels[selected.indicatorCode] || selected.indicatorCode }}</template>
          </span>
          <span v-if="selected.appealWindowEndsAt">原结果申诉窗口至 {{ selected.appealWindowEndsAt }}</span>
        </div>
        <p>理由：{{ selected.reason }}</p>
        <p class="notice">原发布版 {{ selected.originalResult ? 'v' + selected.originalResult.versionNo + ' · ' + (selected.originalResult.displayScore ?? '—') : '—' }}
          <template v-if="selected.latestAppealRevision"> · 关联修正版 v{{ selected.latestAppealRevision.versionNo }} · {{ label(selected.latestAppealRevision.status) }}
            · {{ selected.latestAppealRevision.displayScore ?? '—' }}</template>
          <template v-if="selected.publishedAppealResultId"> · 已发布申诉修正版 #{{ selected.publishedAppealResultId }}</template>
        </p>
        <p v-if="selected.currentWork" class="notice">
          教师当前工作基线：v{{ selected.currentWork.versionNo }} · {{ selected.currentWork.status }}
          <span v-if="selected.currentWork.publishable"> · 可发布</span>
        </p>
        <p v-if="selected.supplementDueAt" class="notice">补证期限 {{ selected.supplementDueAt }} · 要求：{{ selected.requiredMaterials }}</p>
        <p v-if="selected.policy" class="notice">窗口 {{ selected.policy.appealWindowDays }} 天 · {{ selected.policy.policyRef }}
          · 联系 {{ selected.policy.contactName }} · {{ selected.policy.contactEntry }}</p>
      </div>

      <div class="detail">
        <h3>材料与时间线</h3>
        <ul>
          <li v-for="e in selected.evidence" :key="e.id">
            [{{ e.kind }}] {{ e.title }} · {{ e.submittedByName }} · {{ e.submittedAt }}
            <span class="badge muted">{{ e.handleId ? '补证记录 #' + e.handleId : '初始材料' }}</span>
            <span v-if="e.content"> · {{ e.content }}</span>
            <a v-if="e.linkUrl" :href="e.linkUrl" target="_blank" rel="noreferrer">打开链接</a>
            <button v-if="e.kind === 'FILE'" class="link" :disabled="busy" @click="download(e)">下载 {{ e.fileName }}</button>
          </li>
        </ul>
        <ul>
          <li v-for="h in selected.handles" :key="h.id">
            {{ actionLabel(h.action) }} · {{ h.operatorName }} · {{ h.createdAt }} · {{ h.fromStatus }} → {{ h.toStatus }}
            <span v-if="h.comment"> · {{ h.comment }}</span>
            <span v-if="h.requiredMaterials"> · 需补：{{ h.requiredMaterials }}</span>
          </li>
        </ul>
      </div>

      <div v-if="selected.canSupplement" class="sheet">
        <h3>补交材料</h3>
        <label>说明<textarea v-model.trim="addForm.comment" rows="2" maxlength="2000"></textarea></label>
        <div class="row controls">
          <label>材料标题<input v-model.trim="addForm.title" maxlength="128"></label>
          <label>文本材料<textarea v-model.trim="addForm.content" rows="2" maxlength="4000"></textarea></label>
          <label>或上传文件<input type="file" @change="addForm.file = ($event.target as HTMLInputElement).files?.[0] || null"></label>
        </div>
        <button class="primary" :disabled="busy" @click="supplement">提交补证</button>
      </div>

      <div v-if="selected.canManage" class="sheet">
        <h3>教师处理</h3>
        <div class="row">
          <button v-if="selected.status === 'PENDING'" class="secondary" :disabled="busy" @click="accept">受理</button>
        </div>
        <form class="row controls" @submit.prevent="requestInfo">
          <label>要求补证理由<input v-model.trim="infoForm.comment" maxlength="2000" required></label>
          <label>所需材料<input v-model.trim="infoForm.requiredMaterials" maxlength="1000" required></label>
          <label>补证期限<input v-model="infoForm.dueAt" type="datetime-local" required></label>
          <button class="secondary" :disabled="busy">要求补证</button>
        </form>
      </div>

      <form v-if="selected.canDecide" class="sheet" @submit.prevent="decide">
        <h3>裁决</h3>
        <div class="row controls">
          <label>决定
            <select v-model="decisionForm.decision">
              <option value="ACCEPT">接受申诉</option>
              <option value="REJECT">驳回申诉</option>
            </select>
          </label>
          <label>理由<textarea v-model.trim="decisionForm.reason" rows="2" maxlength="2000" required></textarea></label>
        </div>
        <template v-if="decisionForm.decision === 'ACCEPT'">
          <div class="row controls">
            <label>修正指标
              <select v-model="decisionForm.indicatorCode">
                <option v-for="(v, k) in indicatorLabels" :key="k" :value="k">{{ v }}</option>
              </select>
            </label>
            <label>新分值（留空不调整，0～100）<input v-model.number="decisionForm.newScore" type="number" min="0" max="100" step="0.01" placeholder="留空则不调整分项"></label>
            <label>修正理由<input v-model.trim="decisionForm.adjustmentReason" maxlength="255"></label>
          </div>
          <div class="row controls">
            <label v-if="!decisionForm.rebase">取代的旧工单 ID（逗号分隔）<input v-model.trim="decisionForm.overrideAppealIds" placeholder="如 12,15"></label>
            <label class="row"><input v-model="decisionForm.rebase" type="checkbox"> 用新截止时点重新冻结事实（REBASE）</label>
            <label>新截止时间<input v-model="decisionForm.dataCutoff" type="datetime-local"></label>
          </div>
          <div v-if="decisionForm.rebase && activePriorResolutions.length" class="sheet">
            <h3>REBASE 既往结论逐条确认</h3>
            <p class="notice">每条生效结论都必须选择继承、撤销或调整/取代；选择调整/取代时，请在上方同时填写该指标的新分值。</p>
            <div v-for="r in activePriorResolutions" :key="r.appealId" class="row">
              <span>
                工单 #{{ r.appealId }} · 处理记录 #{{ r.handleId ?? '—' }} ·
                <template v-for="(a, i) in r.adjustments" :key="a.indicatorCode">
                  {{ i ? '；' : '' }}{{ indicatorLabels[a.indicatorCode] || a.indicatorCode }}：
                  {{ a.oldScore ?? '—' }} → {{ a.newScore ?? '—' }}（{{ a.reason || '—' }}）
                </template>
                · {{ r.reason }}
              </span>
              <select v-model="decisionForm.rebaseActions[String(r.appealId)]">
                <option value="">请选择处置</option>
                <option value="INHERIT">继承</option>
                <option value="REVOKE">撤销</option>
                <option value="OVERRIDE">调整/取代</option>
              </select>
            </div>
          </div>
        </template>
        <button class="primary" :disabled="busy">提交裁决</button>
      </form>
    </template>
  </dialog>
</template>
