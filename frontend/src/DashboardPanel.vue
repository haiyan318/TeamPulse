<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, request } from './auth'
import './board.css'

type Status = 'NOT_STARTED' | 'IN_PROGRESS' | 'REVIEWING' | 'DONE' | 'PAUSED' | 'CANCELLED'
type Overview = {
  projectId: number, teamId: number | null, scopeKey: string,
  counts: Record<string, number>, activeTotal: number, doneCount: number, cancelledCount: number,
  completionRate: string | null, evaluatedAt: string, refreshed: boolean, dataHints: string[],
  overdue: AttentionItem[], blocked: AttentionItem[], paused: AttentionItem[]
}
type AttentionItem = {
  taskId: number, name: string, status: Status, ownerName: string, teamName: string,
  dueDate: string | null, kind: string, reason: string
}
type DetailItem = {
  taskId: number, name: string, status: Status, ownerName: string, teamName: string,
  dueDate: string | null, plannedDays: number | null
}
type DetailPage = {
  items: DetailItem[], hasMore: boolean, total: number, pageNum: number, pageSize: number,
  stale: boolean, counts: Record<string, number>, evaluatedAt: string | null
}

const props = defineProps<{ projectId: number, projectName: string, teacher: boolean }>()
const emit = defineEmits<{ close: [], expired: [] }>()

const dialog = ref<HTMLDialogElement>()

function close() {
  dialog.value?.close()
  emit('close')
}

const statusLabels: Record<Status, string> = {
  NOT_STARTED: '未开始', IN_PROGRESS: '进行中', REVIEWING: '待评审',
  DONE: '已完成', PAUSED: '已暂停', CANCELLED: '已取消'
}
const statusOrder: Status[] = ['NOT_STARTED', 'IN_PROGRESS', 'REVIEWING', 'DONE', 'PAUSED', 'CANCELLED']

const busy = ref(false)
const error = ref('')
const overview = ref<Overview>()
const teams = ref<{ id: number, name: string }[]>([])
const teamId = ref<number | null>(null)
const drill = ref<Status | ''>('')
const detail = ref<DetailPage>()
const pageNum = ref(1)

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await action()
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) emit('expired')
    else error.value = e instanceof ApiError ? e.message : '加载失败，请重试'
  } finally {
    busy.value = false
  }
}

function loadOverview(refresh = false) {
  void run(async () => {
    const q = new URLSearchParams()
    if (teamId.value) q.set('teamId', String(teamId.value))
    if (refresh) q.set('refresh', 'true')
    overview.value = await request<Overview>('/projects/' + props.projectId + '/dashboard?' + q.toString())
    detail.value = undefined
    drill.value = ''
  })
}

function loadDetail(status: Status, n = 1) {
  pageNum.value = n
  drill.value = status
  void run(async () => {
    const q = new URLSearchParams({ status, pageNum: String(n), pageSize: '20' })
    if (teamId.value) q.set('teamId', String(teamId.value))
    const page = await request<DetailPage>('/projects/' + props.projectId + '/dashboard/detail?' + q.toString())
    detail.value = page
    // D08：下钻发现原总览已失效时，必须整体刷新同一时点的汇总、比率与关注明细，
    // 只替换 counts 会留下过期的有效任务数、完成率与逾期列表。
    if (page.stale) {
      const q2 = new URLSearchParams()
      if (teamId.value) q2.set('teamId', String(teamId.value))
      q2.set('refresh', 'true')
      overview.value = await request<Overview>('/projects/' + props.projectId + '/dashboard?' + q2.toString())
    }
  })
}

onMounted(() => {
  dialog.value?.showModal()
  void run(async () => {
    const rows: { id: number, name: string }[] = []
    for (let n = 1; ; n++) {
      const page = await request<{ items: { id: number, name: string }[], hasMore: boolean }>(
        '/projects/' + props.projectId + '/teams?pageNum=' + n + '&pageSize=50')
      rows.push(...page.items)
      if (!page.hasMore) break
    }
    teams.value = rows
    overview.value = await request<Overview>('/projects/' + props.projectId + '/dashboard')
  })
})
onUnmounted(() => dialog.value?.close())
</script>

<template>
  <dialog ref="dialog" class="board wide-dialog" @cancel.prevent="close">
    <div class="row">
      <h2>进度看板 · {{ projectName }}</h2>
      <button class="link" @click="close">关闭</button>
    </div>
    <div class="row controls">
      <label v-if="teams.length">统计范围
        <select v-model="teamId" @change="loadOverview(true)">
          <option :value="null">全部（教师）</option>
          <option v-for="t in teams" :key="t.id" :value="t.id">{{ t.name }}</option>
        </select>
      </label>
      <button class="secondary" :disabled="busy" @click="loadOverview(true)">刷新统计</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <template v-if="overview">
      <div class="row stats-head">
        <strong>有效任务 {{ overview.activeTotal }}</strong>
        <span>完成率 {{ overview.completionRate === null ? '不适用' : overview.completionRate + '%' }}</span>
        <span>统计时间 {{ overview.evaluatedAt }}</span>
        <span v-if="overview.refreshed" class="badge">已重算</span>
      </div>
      <div class="stat-grid">
        <button v-for="s in statusOrder" :key="s" class="stat-card" @click="loadDetail(s)">
          <span class="stat-num">{{ overview.counts[s] || 0 }}</span>
          <span class="stat-label">{{ statusLabels[s] }}</span>
        </button>
      </div>
      <p v-for="h in overview.dataHints" :key="h" class="notice">{{ h }}</p>

      <!-- D09：同范围同时点的逾期与阻塞明细，暂停单列。 -->
      <div class="detail">
        <h3>逾期任务 · {{ overview.overdue.length }} 项</h3>
        <p v-if="!overview.overdue.length" class="sheet">暂无逾期任务。</p>
        <ul v-else>
          <li v-for="it in overview.overdue" :key="'o' + it.taskId">
            {{ it.name }} · {{ it.ownerName }} · {{ it.teamName }} · 截止 {{ it.dueDate }} · {{ it.reason }}
          </li>
        </ul>
        <h3>依赖阻塞 · {{ overview.blocked.length }} 项</h3>
        <p v-if="!overview.blocked.length" class="sheet">暂无被前置任务阻塞的任务。</p>
        <ul v-else>
          <li v-for="it in overview.blocked" :key="'b' + it.taskId">
            {{ it.name }} · {{ it.ownerName }} · {{ it.teamName }} · {{ it.reason }}
          </li>
        </ul>
        <h3>已暂停 · {{ overview.paused.length }} 项</h3>
        <p v-if="!overview.paused.length" class="sheet">暂无暂停任务。</p>
        <ul v-else>
          <li v-for="it in overview.paused" :key="'p' + it.taskId">
            {{ it.name }} · {{ it.ownerName }} · {{ it.teamName }}
          </li>
        </ul>
      </div>

      <div v-if="detail" class="detail">
        <div class="row">
          <h3>{{ statusLabels[drill as Status] }} · 共 {{ detail.total }} 项</h3>
          <button class="link" @click="detail = undefined; drill = ''">收起明细</button>
        </div>
        <p v-if="!detail.items.length" class="sheet">该状态下暂无任务。</p>
        <ul v-else>
          <li v-for="it in detail.items" :key="it.taskId">
            {{ it.name }} · {{ it.ownerName }} · {{ it.teamName }}
            <span v-if="it.dueDate"> · 截止 {{ it.dueDate }}</span>
          </li>
        </ul>
        <div class="row">
          <button v-if="pageNum > 1" class="link" @click="loadDetail(drill as Status, pageNum - 1)">上一页</button>
          <button v-if="detail.hasMore" class="link" @click="loadDetail(drill as Status, pageNum + 1)">下一页</button>
        </div>
      </div>
    </template>
  </dialog>
</template>
