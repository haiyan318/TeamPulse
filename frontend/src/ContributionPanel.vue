<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, request } from './auth'
import './board.css'

type Rule = {
  id: number, versionNo: number, name: string, status: string, algorithmVersion: string,
  dataCutoff: string, weights: Record<string, number>, peerPolicyFingerprint: string
}
type IndicatorScore = {
  indicatorCode: string, score: number | null, weight: number, scoreState: string,
  reason: string, numerator: string, denominator: string
}
type Generation = {
  result: { id: number, memberId: number, versionNo: number, status: string, refScore: number | null,
            displayScore: number | null, reasonCode: string } | null,
  scores: IndicatorScore[], publishable: boolean, hint: string
}
type MyResult = {
  resultId: number, versionNo: number, displayScore: number | null, publishedAt: string,
  scores: IndicatorScore[]
}
type Publication = { resultId: number, publishedAt: string }
type PubSet = {
  publicationSetId: string, denominator: number,
  entries: { memberId: number, resultId: number, versionNo: number, displayScore: number | null, publishedAt: string }[]
}
type Member = { id: number, accountId: number, username: string, active: boolean }
type Team = { id: number, name: string, members: Member[] }

const props = defineProps<{ projectId: number, projectName: string, teacher: boolean, accountId: number }>()
const emit = defineEmits<{ close: [], expired: [] }>()

const dialog = ref<HTMLDialogElement>()

function close() {
  dialog.value?.close()
  emit('close')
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
  const page = await request<{ items: Team[], hasMore: boolean }>(
    '/projects/' + props.projectId + '/teams?pageNum=1&pageSize=50')
  teams.value = page.items
  if (!teamId.value && page.items.length) teamId.value = page.items[0].id
  if (!memberId.value && page.items.length && page.items[0].members.length) memberId.value = page.items[0].members[0].id
  if (!props.teacher) await fetchMine()
}

async function fetchMine() {
  if (!cycleId.value) return
  myResult.value = await request<MyResult | null>(
    '/projects/' + props.projectId + '/contributions/me?cycleId=' + cycleId.value)
}

function membersOfTeam(): Member[] {
  return teams.value.find(t => t.id === teamId.value)?.members || []
}

function saveRule() {
  void run(async () => {
    await request('/projects/' + props.projectId + '/contributions/rules', 'POST', {
      name: ruleForm.value.name, cycleId: cycleId.value, algorithmVersion: 'P4_V1',
      dataCutoff: ruleForm.value.dataCutoff.replace('T', ' ') + ':00',
      weights: ruleForm.value.weights, paramsJson: '{}'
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

function generate() {
  void run(async () => {
    const active = rules.value.find(r => r.status === 'ACTIVE')
    if (!active) { error.value = '请先激活一个规则版本'; return }
    generation.value = await request<Generation>('/projects/' + props.projectId + '/contributions/generate', 'POST', {
      ruleVersionId: active.id, cycleId: cycleId.value, memberId: memberId.value,
      dataCutoff: active.dataCutoff.replace('T', ' '), requestKey: crypto.randomUUID()
    })
    notice.value = generation.value.result?.status === 'DRAFT' ? '已生成草稿，可复核发布' : '数据不足，已保存明细'
  })
}

async function fetchReview() {
  generation.value = await request<Generation>('/projects/' + props.projectId + '/contributions/review?cycleId='
    + cycleId.value + '&memberId=' + memberId.value)
}

function review() {
  void run(fetchReview)
}

function publish(resultId: number) {
  void run(async () => {
    await request('/projects/' + props.projectId + '/contributions/publish?cycleId=' + cycleId.value
      + '&resultId=' + resultId + '&memberId=' + memberId.value
      + '&requestKey=' + crypto.randomUUID(), 'POST')
    notice.value = '结果已发布'
    await fetchReview()
  })
}

function loadPubSet() {
  void run(async () => {
    pubSet.value = await request<PubSet>('/projects/' + props.projectId + '/contributions/publication-set?cycleId=' + cycleId.value)
  })
}

function onCycleChange() {
  generation.value = undefined
  myResult.value = undefined
  pubSet.value = undefined
  void run(refresh)
}

/** 切换成员：清空复核结果与发布集合，避免误发上一名成员的成绩。 */
function onMemberChange() {
  generation.value = undefined
  pubSet.value = undefined
  notice.value = ''
  error.value = ''
}

/** 仅当复核结果确属当前所选成员时才允许发布。 */
function canPublish(): boolean {
  return !!generation.value?.result && generation.value.result.memberId === memberId.value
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
        <strong>v{{ generation.result.versionNo }} · {{ generation.result.status }}</strong>
        <span>入库分 {{ generation.result.refScore ?? '—' }}</span>
        <span>展示分 {{ generation.result.displayScore ?? '—' }}</span>
        <span v-if="generation.result.reasonCode">{{ generation.result.reasonCode }}</span>
      </div>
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
        该结果不属于当前所选成员，请重新点击「复核当前工作版」后再发布。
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
      <p>分母 {{ pubSet.denominator }} · 已发布 {{ pubSet.entries.length }} 人</p>
      <ul>
        <li v-for="e in pubSet.entries" :key="e.memberId">
          成员 {{ e.memberId }} · v{{ e.versionNo }} · {{ e.displayScore ?? '—' }} · {{ e.publishedAt }}
        </li>
      </ul>
    </div>
  </dialog>
</template>
