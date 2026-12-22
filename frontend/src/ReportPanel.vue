<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, downloadFile, request } from './auth'
import './board.css'

type Cycle = { id: number, name: string, status: string }
type Team = { id: number, name: string }
type Summary = {
  id: number, reportId: string, cycleId: number, teamId: number | null, reportType: string,
  periodStart: string, periodEnd: string, dataRange: string, title: string, status: string,
  errorMessage: string, createdAt: string, completedAt: string | null, generatedAt: string | null,
  fileName: string | null, fileSize: number | null, downloadable: boolean
}
type View = Summary & {
  fixedReport: { reference: { reportId: string, projectId: number, denominator: number,
    results: { memberId: number, resultId: number, versionNo: number, displayScore: number | null }[] },
    entries: { memberId: number, resultId: number, versionNo: number, displayScore: number | null }[] }
  content: unknown, risks: unknown
}

const props = defineProps<{ projectId: number, projectName: string, teacher: boolean }>()
const emit = defineEmits<{ close: [], expired: [] }>()
const dialog = ref<HTMLDialogElement>()
const busy = ref(false)
const error = ref('')
const notice = ref('')
const cycles = ref<Cycle[]>([])
const teams = ref<Team[]>([])
const reports = ref<Summary[]>([])
const selected = ref<View>()
let poll: number | undefined

const form = ref({
  cycleId: 0, teamId: 0, reportType: 'FINAL',
  periodStart: '', periodEnd: '', title: '', dataRange: ''
})

function close() {
  if (poll) window.clearInterval(poll)
  dialog.value?.close()
  emit('close')
}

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

async function loadLists() {
  cycles.value = await request<Cycle[]>('/projects/' + props.projectId + '/peer-reviews/cycles')
  if (!form.value.cycleId && cycles.value.length) form.value.cycleId = cycles.value[0].id
  const page = await request<{ items: Team[] }>('/projects/' + props.projectId + '/teams?pageNum=1&pageSize=50')
  teams.value = page.items
  if (!form.value.teamId && teams.value.length) form.value.teamId = teams.value[0].id
  await loadReports()
}

async function loadReports() {
  reports.value = await request<Summary[]>('/projects/' + props.projectId + '/reports')
  if (reports.value.some(r => r.status === 'PENDING' || r.status === 'GENERATING')) startPoll()
}

function startPoll() {
  if (poll) return
  poll = window.setInterval(() => { void refreshPoll() }, 1000)
}

async function refreshPoll() {
  if (!dialog.value?.open) return
  try {
    reports.value = await request<Summary[]>('/projects/' + props.projectId + '/reports')
    if (selected.value) selected.value = await request<View>('/projects/' + props.projectId + '/reports/' + selected.value.reportId)
    if (!reports.value.some(r => r.status === 'PENDING' || r.status === 'GENERATING')) {
      if (poll) window.clearInterval(poll)
      poll = undefined
    }
  } catch { /* 轮询失败不打断页面，下次继续 */ }
}

function create() {
  void run(async () => {
    if (!form.value.cycleId) { error.value = '请选择评价周期'; return }
    const created = await request<View>('/projects/' + props.projectId + '/reports', 'POST', {
      cycleId: form.value.cycleId, teamId: form.value.teamId || null,
      reportType: form.value.reportType, periodStart: form.value.periodStart, periodEnd: form.value.periodEnd,
      title: form.value.title || null, dataRange: form.value.dataRange || null,
      requestKey: crypto.randomUUID()
    })
    selected.value = created
    notice.value = '报告任务已创建，正在后台生成'
    await loadReports()
  })
}

function openReport(r: Summary) {
  void run(async () => {
    selected.value = await request<View>('/projects/' + props.projectId + '/reports/' + r.reportId)
  })
}

function retry() {
  if (!selected.value) return
  void run(async () => {
    selected.value = await request<View>('/projects/' + props.projectId + '/reports/' + selected.value!.reportId + '/retry', 'POST')
    notice.value = '已重新提交生成'
    await loadReports()
  })
}

function download() {
  if (!selected.value) return
  void run(async () => {
    await downloadFile('/projects/' + props.projectId + '/reports/' + selected.value!.reportId + '/download',
      selected.value!.fileName || 'teampulse-report.html')
  })
}

function label(s: string) {
  return s === 'SUCCEEDED' ? '已生成' : s === 'FAILED' ? '生成失败'
    : s === 'GENERATING' ? '生成中' : '排队中'
}

onMounted(() => {
  dialog.value?.showModal()
  void run(loadLists)
})
onUnmounted(() => { if (poll) window.clearInterval(poll); dialog.value?.close() })
</script>

<template>
  <dialog ref="dialog" class="board wide-dialog" @cancel.prevent="close">
    <div class="row">
      <h2>报告生成与下载 · {{ projectName }}</h2>
      <button class="link" @click="close">关闭</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>

    <form class="sheet" @submit.prevent="create">
      <h3>生成新报告</h3>
      <div class="row controls">
        <label>评价周期
          <select v-model.number="form.cycleId" required>
            <option v-for="c in cycles" :key="c.id" :value="c.id">{{ c.name }}</option>
          </select>
        </label>
        <label>范围小组
          <select v-model.number="form.teamId">
            <option :value="0">全项目（教师）</option>
            <option v-for="t in teams" :key="t.id" :value="t.id">{{ t.name }}</option>
          </select>
        </label>
        <label>报告类型
          <select v-model="form.reportType">
            <option value="FINAL">最终报告</option>
            <option value="WEEKLY">周报</option>
          </select>
        </label>
      </div>
      <div class="row controls">
        <label>开始日期<input v-model="form.periodStart" type="date" required></label>
        <label>结束日期<input v-model="form.periodEnd" type="date" required></label>
        <label>标题<input v-model.trim="form.title" maxlength="128" placeholder="可留空自动生成"></label>
        <label>范围说明<input v-model.trim="form.dataRange" maxlength="255" placeholder="可留空"></label>
      </div>
      <button class="primary" :disabled="busy">生成报告</button>
    </form>

    <div class="sheet">
      <h3>报告列表</h3>
      <p v-if="!reports.length" class="notice">暂无报告。</p>
      <div v-for="r in reports" :key="r.reportId" class="row">
        <span>{{ r.title }} · {{ r.reportType }} · {{ r.periodStart }} 至 {{ r.periodEnd }} · {{ label(r.status) }}</span>
        <button class="link" :disabled="busy" @click="openReport(r)">查看</button>
      </div>
    </div>

    <div v-if="selected" class="detail">
      <div class="row stats-head">
        <strong>{{ selected.title }} · {{ label(selected.status) }}</strong>
        <span>报告编号 {{ selected.reportId }}</span>
        <span v-if="selected.generatedAt">生成时间 {{ selected.generatedAt }}</span>
      </div>
      <p v-if="selected.errorMessage" class="error">{{ selected.errorMessage }}</p>
      <div class="row controls">
        <button v-if="selected.downloadable" class="primary" :disabled="busy" @click="download">下载 HTML 报告</button>
        <button v-if="selected.status === 'FAILED'" class="secondary" :disabled="busy" @click="retry">重试生成</button>
      </div>
      <p class="notice">
        原范围 {{ selected.dataRange }} · 分母 {{ selected.fixedReport.reference.denominator }} 人 ·
        已发布 {{ selected.fixedReport.entries.length }} 人 · 固定引用
        {{ selected.fixedReport.reference.reportId }}
      </p>
      <ul>
        <li v-for="e in selected.fixedReport.entries" :key="e.memberId">
          成员 {{ e.memberId }} · v{{ e.versionNo }} · {{ e.displayScore ?? '—' }}
        </li>
      </ul>
    </div>
  </dialog>
</template>
