<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, request } from './auth'
import './board.css'

type Status = 'DRAFT' | 'OPEN' | 'CLOSED'
type Cycle = {
  id: number, name: string, startAt: string, endAt: string, status: Status,
  teamIds: number[], indicators: string[], scaleMin: number, scaleMax: number,
  minValidReviews: number, visibility: string, policyFingerprint: string, scoreStep: number
}
type Member = { id: number, accountId: number, username: string, groupRole: string, active: boolean }
type Team = { id: number, name: string, members: Member[] }

const props = defineProps<{ projectId: number, projectName: string, teacher: boolean, accountId: number }>()
const emit = defineEmits<{ close: [], expired: [] }>()

const dialog = ref<HTMLDialogElement>()

function close() {
  dialog.value?.close()
  emit('close')
}

const statusLabels: Record<Status, string> = { DRAFT: '草稿', OPEN: '进行中', CLOSED: '已结束' }
const busy = ref(false)
const error = ref('')
const notice = ref('')
const cycles = ref<Cycle[]>([])
const teams = ref<Team[]>([])
const selectedCycle = ref<number | null>(null)

// 教师新建周期
const form = ref({
  name: '', startAt: '', endAt: '', teamIds: [] as number[], indicators: '协作配合,沟通响应,成果质量,责任承担',
  scaleMin: 1, scaleMax: 5, minValidReviews: 1, visibility: 'TEACHER', scoreStep: 1
})
// 学生提交
const submitForm = ref({ teamId: 0, revieweeId: 0, comment: '', scores: {} as Record<string, number> })

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = notice.value = ''
  try {
    await action()
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) emit('expired')
    else error.value = e instanceof ApiError ? e.message : '操作失败，请重试'
  } finally {
    busy.value = false
  }
}

function toLocalInput(dt: string): string {
  return dt ? dt.replace('T', ' ').slice(0, 16) : ''
}

async function fetchAll() {
  cycles.value = await request<Cycle[]>('/projects/' + props.projectId + '/peer-reviews/cycles')
  // 覆盖分页取回全部小组，避免新增小组后原组不可选。
  const items: Team[] = []
  for (let pageNum = 1; pageNum <= 40; pageNum++) {
    const rows = await request<{ items: Team[], hasMore: boolean }>(
      '/projects/' + props.projectId + '/teams?pageNum=' + pageNum + '&pageSize=50')
    items.push(...rows.items)
    if (!rows.hasMore || rows.items.length === 0) break
  }
  teams.value = items
  if (!selectedCycle.value && cycles.value.length) selectCycle(cycles.value[0])
}

function load() {
  void run(fetchAll)
}

function selectCycle(c: Cycle) {
  selectedCycle.value = c.id
  submitForm.value.scores = {}
  submitForm.value.comment = ''
  const mine = teams.value.find(t => t.members.some(m => m.accountId === props.accountId && m.active))
  submitForm.value.teamId = mine?.id || 0
  submitForm.value.revieweeId = 0
  pendingKey.value = ''
  pendingSignature.value = ''
}

function createCycle() {
  void run(async () => {
    const f = form.value
    await request('/projects/' + props.projectId + '/peer-reviews/cycles', 'POST', {
      name: f.name, startAt: f.startAt, endAt: f.endAt, teamIds: f.teamIds,
      indicators: f.indicators.split(',').map(s => s.trim()).filter(Boolean),
      scaleMin: Number(f.scaleMin), scaleMax: Number(f.scaleMax),
      minValidReviews: Number(f.minValidReviews), visibility: f.visibility,
      scoreStep: Number(f.scoreStep)
    })
    notice.value = '互评周期已创建，请开放后成员方可提交'
    f.name = ''
    await fetchAll()
  })
}

function openCycle(c: Cycle) {
  void run(async () => {
    await request('/projects/' + props.projectId + '/peer-reviews/cycles/' + c.id + '/open', 'POST')
    notice.value = '周期已开放，策略已冻结'
    await fetchAll()
  })
}

// D12：未确认成功且内容不变时保留请求键，重试后显示原成功结果。
const pendingKey = ref('')
const pendingSignature = ref('')
const lastReceipt = ref<{ submissionId: number, cycleId: number, status: string, submittedAt: string } | null>(null)

function submit() {
  const c = cycles.value.find(x => x.id === selectedCycle.value)
  if (!c) return
  const scores = c.indicators.map(code => ({ indicatorCode: code, score: Number(submitForm.value.scores[code]) }))
  const signature = JSON.stringify({
    cycleId: c.id, teamId: submitForm.value.teamId, revieweeId: submitForm.value.revieweeId,
    comment: submitForm.value.comment, scores
  })
  if (pendingSignature.value !== signature || !pendingKey.value) {
    pendingSignature.value = signature
    pendingKey.value = crypto.randomUUID()
  }
  const requestKey = pendingKey.value
  void run(async () => {
    const receipt = await request<{ submissionId: number, cycleId: number, status: string, submittedAt: string }>(
      '/projects/' + props.projectId + '/peer-reviews/submit', 'POST', {
        cycleId: c.id, teamId: submitForm.value.teamId, revieweeId: submitForm.value.revieweeId,
        comment: submitForm.value.comment,
        requestKey,
        scores
      })
    lastReceipt.value = receipt
    notice.value = '互评已提交 · 提交号 ' + receipt.submissionId + ' · ' + receipt.submittedAt
    // 成功后清空待重试键；失败时保留，便于原样重试拿到原回执。
    pendingKey.value = ''
    pendingSignature.value = ''
    submitForm.value.comment = ''
    submitForm.value.revieweeId = 0
    submitForm.value.scores = {}
  })
}

function reviewees(c: Cycle): Member[] {
  const team = teams.value.find(t => c.teamIds.includes(t.id) && t.members.some(m => m.accountId === props.accountId && m.active))
  return team ? team.members.filter(m => m.active && m.accountId !== props.accountId) : []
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
      <h2>组内互评 · {{ projectName }}</h2>
      <button class="link" @click="close">关闭</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" role="status" class="notice">{{ notice }}</p>

    <form v-if="teacher" class="sheet" @submit.prevent="createCycle">
      <h3>新建互评周期</h3>
      <div class="row">
        <label>周期名称<input v-model.trim="form.name" required maxlength="64"></label>
        <label>可见范围
          <select v-model="form.visibility">
            <option value="TEACHER">仅教师</option>
            <option value="MEMBER">成员可见</option>
          </select>
        </label>
      </div>
      <div class="row">
        <label>开始时间<input v-model="form.startAt" type="datetime-local" required></label>
        <label>结束时间<input v-model="form.endAt" type="datetime-local" required></label>
      </div>
      <div class="row">
        <label>适用小组（多选）
          <select v-model="form.teamIds" multiple required>
            <option v-for="t in teams" :key="t.id" :value="t.id">{{ t.name }}</option>
          </select>
        </label>
      </div>
      <div class="row">
        <label>互评维度（逗号分隔）<input v-model.trim="form.indicators" required></label>
        <label>最低有效份数<input v-model.number="form.minValidReviews" type="number" min="1" max="50" required></label>
      </div>
      <div class="row">
        <label>量表下限<input v-model.number="form.scaleMin" type="number" required></label>
        <label>量表上限<input v-model.number="form.scaleMax" type="number" required></label>
        <label>评分步长<input v-model.number="form.scoreStep" type="number" step="0.5" min="0.5" required></label>
        <button class="primary" :disabled="busy">创建周期</button>
      </div>
    </form>

    <div class="row" v-if="cycles.length">
      <label>选择周期
        <select v-model="selectedCycle" @change="selectCycle(cycles.find(c => c.id === selectedCycle)!)">
          <option v-for="c in cycles" :key="c.id" :value="c.id">{{ c.name }} · {{ statusLabels[c.status] }}</option>
        </select>
      </label>
    </div>
    <p v-else class="sheet">暂无互评周期。</p>

    <template v-if="selectedCycle">
      <div class="row stats-head">
        <strong>{{ cycles.find(c => c.id === selectedCycle)!.name }}</strong>
        <span>{{ cycles.find(c => c.id === selectedCycle)!.startAt }} ～ {{ cycles.find(c => c.id === selectedCycle)!.endAt }}</span>
        <span>量表 {{ cycles.find(c => c.id === selectedCycle)!.scaleMin }}～{{ cycles.find(c => c.id === selectedCycle)!.scaleMax }}</span>
        <span>步长 {{ cycles.find(c => c.id === selectedCycle)!.scoreStep ?? 1 }}</span>
        <span>最低 {{ cycles.find(c => c.id === selectedCycle)!.minValidReviews }} 份</span>
      </div>
      <button v-if="teacher && cycles.find(c => c.id === selectedCycle)!.status === 'DRAFT'"
        class="secondary" :disabled="busy" @click="openCycle(cycles.find(c => c.id === selectedCycle)!)">开放周期（冻结策略）</button>
      <p class="notice">策略指纹 {{ cycles.find(c => c.id === selectedCycle)!.policyFingerprint }}</p>

      <form v-if="cycles.find(c => c.id === selectedCycle)!.status === 'OPEN'" class="sheet" @submit.prevent="submit">
        <h3>提交互评</h3>
        <label>被评成员
          <select v-model.number="submitForm.revieweeId" required>
            <option :value="0">请选择</option>
            <option v-for="m in reviewees(cycles.find(c => c.id === selectedCycle)!)" :key="m.id" :value="m.id">{{ m.username }}</option>
          </select>
        </label>
        <label v-for="code in cycles.find(c => c.id === selectedCycle)!.indicators" :key="code">
          {{ code }}
          <input v-model.number="submitForm.scores[code]" type="number"
            :min="cycles.find(c => c.id === selectedCycle)!.scaleMin"
            :max="cycles.find(c => c.id === selectedCycle)!.scaleMax" required>
        </label>
        <label>评语<textarea v-model.trim="submitForm.comment" maxlength="2000" rows="3"></textarea></label>
        <button class="primary" :disabled="busy">提交互评</button>
        <p v-if="lastReceipt" class="notice">
          最近一次成功回执：提交号 {{ lastReceipt.submissionId }} · {{ lastReceipt.status }} · {{ lastReceipt.submittedAt }}
        </p>
        <p v-if="pendingKey" class="notice">上次提交未确认成功，重试将沿用原请求键以取回原回执。</p>
      </form>
      <p v-else class="notice">该周期未开放或已结束，提交入口不可用。</p>
    </template>
  </dialog>
</template>
