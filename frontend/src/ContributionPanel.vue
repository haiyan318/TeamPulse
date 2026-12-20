<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, request } from './auth'
import './board.css'

type Rule = {
  id: number, versionNo: number, name: string, status: string, algorithmVersion: string,
  cycleId: number, effectiveAt: string, expiresAt: string | null,
  dataCutoff: string, weights: Record<string, number>, peerPolicyFingerprint: string
}
type IndicatorScore = {
  indicatorCode: string, score: number | null, weight: number, scoreState: string,
  reason: string, numerator: string, denominator: string
}
type Generation = {
  result: { id: number, cycleId: number, memberId: number, versionNo: number, status: string, refScore: number | null,
            displayScore: number | null, reasonCode: string } | null,
  scores: IndicatorScore[], publishable: boolean, hint: string,
  currentWork: { resultId: number, versionNo: number, status: string, publishable: boolean } | null
}
type MyResult = {
  resultId: number, versionNo: number, displayScore: number | null, publishedAt: string,
  scores: IndicatorScore[]
}
type Publication = { resultId: number, publishedAt: string }
type PubSet = {
  publicationSetId: string, denominator: number, coverageRate: number | null,
  statistics: Record<string, number>,
  entries: { memberId: number, resultId: number, versionNo: number, displayScore: number | null, publishedAt: string }[]
}
type Member = { id: number, accountId: number, username: string, active: boolean }
type Team = { id: number, name: string, members: Member[] }

const props = defineProps<{ projectId: number, projectName: string, teacher: boolean, accountId: number }>()
const emit = defineEmits<{ close: [], expired: [], appeal: [] }>()

const dialog = ref<HTMLDialogElement>()

function close() {
  dialog.value?.close()
  emit('close')
}

/** 从贡献结果直接进入同一项目的申诉页；父组件保留项目信息后切换弹窗。 */
function toAppeal() {
  emit('appeal')
  dialog.value?.close()
}

const label: Record<string, string> = {
  TASK_COMPLETION: '任务完成', ONTIME_COMPLETION: '按时完成', VALID_RECORD: '有效记录',
  EVIDENCE_QUALITY: '成果质量', PEER_REVIEW: '协作评价', TASK_DIFFICULTY: '任务难度'
}
const busy = ref(false)
const error = ref('')
const notice = ref('')
const cycles = ref<{ id: number, name: string, status: string }[]>([])
const cycleId = ref(0)
const rules = ref<Rule[]>([])
const teams = ref<Team[]>([])
const teamId = ref(0)
const memberId = ref(0)
const generation = ref<Generation>()
const myResult = ref<MyResult | null>()
const pubSet = ref<PubSet>()

const ruleForm = ref({
  name: '', dataCutoff: '', weights: {
    TASK_COMPLETION: 0.25, ONTIME_COMPLETION: 0.20, VALID_RECORD: 0.15,
    EVIDENCE_QUALITY: 0.20, PEER_REVIEW: 0.10, TASK_DIFFICULTY: 0.10
  } as Record<string, number>
})

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = notice.value = ''
  try { await action() }
  catch (e) {
    if (e instanceof ApiError && e.status === 401) emit('expired')
    else error.value = e instanceof ApiError ? e.message : '操作失败，请重试'
  } finally { busy.value = false }
}

function load() {
  void run(async () => {
    const cs = await request<{ id: number, name: string, status: string }[]>(
      '/projects/' + props.projectId + '/peer-reviews/cycles')
    cycles.value = cs
    if (!cycleId.value && cs.length) cycleId.value = cs[0].id
    await refresh()
  })
}

async function refresh() {
  rules.value = await request<Rule[]>('/projects/' + props.projectId + '/contributions/rules')
  // D21：必须覆盖分页取回全部小组，否则新增小组后原组成员无法选择。
  const items: Team[] = []
  for (let pageNum = 1; pageNum <= 40; pageNum++) {
    const page = await request<{ items: Team[], hasMore: boolean }>(
      '/projects/' + props.projectId + '/teams?pageNum=' + pageNum + '&pageSize=50')
    items.push(...page.items)
    if (!page.hasMore || page.items.length === 0) break
  }
  teams.value = items
  if (!items.some(t => t.id === teamId.value)) teamId.value = items.length ? items[0].id : 0
  const members = membersOfTeam()
  if (!members.some(m => m.id === memberId.value)) memberId.value = members.length ? members[0].id : 0
  if (!props.teacher) await fetchMine()
}

async function fetchMine() {
  if (!cycleId.value) return
  const key = selectionKey()
  const data = await request<MyResult | null>(
    '/projects/' + props.projectId + '/contributions/me?cycleId=' + cycleId.value)
  if (selectionKey() !== key) return
  myResult.value = data
}

function membersOfTeam(): Member[] {
  return teams.value.find(t => t.id === teamId.value)?.members || []
}

/** D23：请求返回时若周期/小组/成员选择已变化，必须丢弃该响应，避免旧内容回填。 */
function selectionKey(): string {
  return `${cycleId.value}|${teamId.value}|${memberId.value}`
}

function saveRule() {
  void run(async () => {
    await request('/projects/' + props.projectId + '/contributions/rules', 'POST', {
      name: ruleForm.value.name, cycleId: cycleId.value, algorithmVersion: 'P4_V1',
      dataCutoff: ruleForm.value.dataCutoff.replace('T', ' ') + ':00',
      weights: ruleForm.value.weights,
      // D17：P4_V1 必需参数，缺一不可。
      paramsJson: JSON.stringify({
        planAsOf: 'CYCLE_START', dueBoundary: 'END_OF_DAY',
        qualityAggregation: 'PER_TASK_EQUAL', peerAggregation: 'PER_REVIEWER_EQUAL'
      })
    })
    notice.value = '规则版本已保存'
    ruleForm.value.name = ''
    await refresh()
  })
}

function activate(r: Rule) {
  void run(async () => {
    await request('/projects/' + props.projectId + '/contributions/rules/' + r.id + '/activate', 'POST')
    notice.value = '规则已激活'
    await refresh()
  })
}

/** D22：按周期与有效时点选择适用规则；无唯一匹配时明确提示，禁止误提交。 */
function activeRuleForCycle(): Rule | null {
  const now = Date.now()
  const candidates = rules.value.filter(r => r.status === 'ACTIVE' && r.cycleId === cycleId.value
    && (!r.effectiveAt || new Date(r.effectiveAt.replace(' ', 'T')).getTime() <= now)
    && (!r.expiresAt || new Date(r.expiresAt.replace(' ', 'T')).getTime() > now))
  return candidates.length === 1 ? candidates[0] : null
}

function generate() {
  void run(async () => {
    const active = activeRuleForCycle()
    if (!active) {
      error.value = '当前周期没有唯一适用的已激活规则版本，请先激活或检查规则有效期'
      return
    }
    if (!memberId.value) { error.value = '请先选择成员'; return }
    const key = selectionKey()
    const data = await request<Generation>('/projects/' + props.projectId + '/contributions/generate', 'POST', {
      ruleVersionId: active.id, cycleId: cycleId.value, memberId: memberId.value,
      dataCutoff: active.dataCutoff.replace('T', ' '), requestKey: crypto.randomUUID()
    })
    if (selectionKey() !== key) return
    generation.value = data
    notice.value = data.result?.status === 'DRAFT' ? '已生成草稿，可复核发布' : '数据不足，已保存明细'
  })
}

async function fetchReview() {
  const key = selectionKey()
  const data = await request<Generation>('/projects/' + props.projectId + '/contributions/review?cycleId='
    + cycleId.value + '&memberId=' + memberId.value)
  // D23：迟到的复核响应不得把旧周期/旧成员的草稿与发布按钮带回界面。
  if (selectionKey() !== key) return
  generation.value = data
}

function review() {
  void run(fetchReview)
}

function publish(resultId: number) {
  void run(async () => {
    const key = selectionKey()
    await request('/projects/' + props.projectId + '/contributions/publish?cycleId=' + cycleId.value
      + '&resultId=' + resultId + '&memberId=' + memberId.value
      + '&requestKey=' + crypto.randomUUID(), 'POST')
    notice.value = '结果已发布'
    await fetchReview()
    if (selectionKey() !== key) return
    notice.value = '结果已发布'
  })
}

function loadPubSet() {
  void run(async () => {
    const key = selectionKey()
    const data = await request<PubSet>('/projects/' + props.projectId + '/contributions/publication-set?cycleId=' + cycleId.value)
    if (selectionKey() !== key) return
    pubSet.value = data
  })
}

function onCycleChange() {
  generation.value = undefined
  myResult.value = undefined
  pubSet.value = undefined
  void run(refresh)
}

/** 切换小组：成员选择随之变化，必须清空上一名成员的复核结果与发布集合。 */
function onTeamChange() {
  const members = membersOfTeam()
  memberId.value = members.length ? members[0].id : 0
  onMemberChange()
}

/** 切换成员：清空复核结果与发布集合，避免误发上一名成员的成绩。 */
function onMemberChange() {
  generation.value = undefined
  pubSet.value = undefined
  notice.value = ''
  error.value = ''
}

/** 仅当复核结果确属当前所选周期与成员、且为当前工作版时才允许发布。 */
function canPublish(): boolean {
  const r = generation.value?.result
  return !!r && r.memberId === memberId.value && r.cycleId === cycleId.value
}

function stateLabel(s: string) {
  return s === 'VALID' ? '有效' : s === 'NOT_APPLICABLE' ? '不适用' : s === 'MISSING' ? '缺失' : s
}

onMounted(() => {
  dialog.value?.showModal()
  load()
})
onUnmounted(() => dialog.value?.close())
</script>

<template>
  <dialog ref="dialog" class="board wide-dialog" @cancel.prevent="close">
    <div class="row">
      <h2>贡献分析 · {{ projectName }}</h2>
      <button class="secondary" :disabled="busy" @click="toAppeal">申诉与补证</button>
      <button class="link" @click="close">关闭</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" role="status" class="notice">{{ notice }}</p>

    <div class="row controls">
      <label>互评周期
        <select v-model="cycleId" @change="onCycleChange()">
          <option :value="0">请选择</option>
          <option v-for="c in cycles" :key="c.id" :value="c.id">{{ c.name }} · {{ c.status }}</option>
        </select>
      </label>
    </div>

    <template v-if="teacher">
      <form class="sheet" @submit.prevent="saveRule">
        <h3>新建评分规则版本</h3>
        <div class="row">
          <label>规则名称<input v-model.trim="ruleForm.name" required maxlength="64"></label>
          <label>数据截止<input v-model="ruleForm.dataCutoff" type="datetime-local" required></label>
        </div>
        <div class="row">
          <label v-for="(_, code) in ruleForm.weights" :key="code">
            {{ label[code] }}
            <input v-model.number="ruleForm.weights[code]" type="number" step="0.01" min="0" max="1" required>
          </label>
        </div>
        <p class="notice">六项权重合计须为 1.0000</p>
        <button class="primary" :disabled="busy">保存规则</button>
      </form>

      <div class="sheet" v-if="rules.length">
        <h3>规则版本</h3>
        <div v-for="r in rules" :key="r.id" class="row">
          <span>v{{ r.versionNo }} · {{ r.name }} · {{ r.status }} · {{ r.algorithmVersion }}</span>
          <button v-if="r.status === 'DRAFT'" class="link" :disabled="busy" @click="activate(r)">激活</button>
        </div>
      </div>

      <div class="row controls">
        <label>小组
          <select v-model="teamId" @change="onTeamChange()">
            <option :value="0">请选择</option>
            <option v-for="t in teams" :key="t.id" :value="t.id">{{ t.name }}</option>
          </select>
        </label>
        <label>成员
          <select v-model="memberId" @change="onMemberChange()">
            <option :value="0">请选择</option>
            <option v-for="m in membersOfTeam()" :key="m.id" :value="m.id">{{ m.username }}</option>
          </select>
        </label>
        <button class="secondary" :disabled="busy" @click="generate">生成/试算</button>
        <button class="secondary" :disabled="busy" @click="review">复核当前工作版</button>
        <button class="secondary" :disabled="busy" @click="loadPubSet">已发布集合</button>
      </div>
    </template>

    <template v-if="generation && generation.result">
      <div class="row stats-head">
        <strong>复核对象 v{{ generation.result.versionNo }} · {{ generation.result.status }}</strong>
        <span>入库分 {{ generation.result.refScore ?? '—' }}</span>
        <span>展示分 {{ generation.result.displayScore ?? '—' }}</span>
        <span v-if="generation.result.reasonCode">{{ generation.result.reasonCode }}</span>
      </div>
      <p v-if="generation.currentWork" class="notice">
        当前工作版：v{{ generation.currentWork.versionNo }} · {{ generation.currentWork.status }}
        <span v-if="generation.currentWork.resultId !== generation.result.id">
          · 本次复核的不是当前工作版，不可发布
        </span>
      </p>
      <ul class="detail">
        <li v-for="s in generation.scores" :key="s.indicatorCode">
          {{ label[s.indicatorCode] }}：{{ s.score ?? '—' }} · 权重 {{ s.weight }}
          <span class="badge" :class="{ muted: s.scoreState !== 'VALID' }">{{ stateLabel(s.scoreState) }}</span>
          <span v-if="s.reason"> · {{ s.reason }}</span>
        </li>
      </ul>
      <button v-if="generation.publishable && generation.result.status === 'DRAFT' && canPublish()"
        class="primary" :disabled="busy" @click="publish(generation.result!.id)">发布该版本</button>
      <p v-else-if="generation.result.status === 'DRAFT'" class="sheet">
        该结果不是当前所选成员的当前工作版，请重新点击「复核当前工作版」后再发布。
      </p>
    </template>

    <template v-if="!teacher && myResult">
      <div class="row stats-head">
        <strong>本人已发布结果 v{{ myResult.versionNo }}</strong>
        <span>展示分 {{ myResult.displayScore ?? '—' }}</span>
        <span>发布时间 {{ myResult.publishedAt }}</span>
      </div>
      <ul class="detail">
        <li v-for="s in myResult.scores" :key="s.indicatorCode">
          {{ label[s.indicatorCode] }}：{{ s.score ?? '—' }} · {{ stateLabel(s.scoreState) }}
        </li>
      </ul>
    </template>
    <p v-else-if="!teacher" class="sheet">暂无已发布的本人结果。</p>

    <div v-if="pubSet" class="detail">
      <h3>已发布集合 · {{ pubSet.publicationSetId }}</h3>
      <p>分母 {{ pubSet.denominator }} · 已发布 {{ pubSet.entries.length }} 人
        · 覆盖率 {{ pubSet.coverageRate == null ? '不适用' : (pubSet.coverageRate * 100).toFixed(2) + '%' }}</p>
      <p v-if="pubSet.statistics">当前工作状态：
        <span v-for="(v, k) in pubSet.statistics" :key="k">{{ k }}={{ v }} </span>
      </p>
      <ul>
        <li v-for="e in pubSet.entries" :key="e.memberId">
          成员 {{ e.memberId }} · v{{ e.versionNo }} · {{ e.displayScore ?? '—' }} · {{ e.publishedAt }}
        </li>
      </ul>
    </div>
  </dialog>
</template>
