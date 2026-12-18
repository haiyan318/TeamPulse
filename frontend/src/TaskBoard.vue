<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, request } from './auth'
import './board.css'
import WorkLogPanel from './WorkLogPanel.vue'
import EvidenceReviewPanel from './EvidenceReviewPanel.vue'

type Member = { id: number, accountId: number, username: string, groupRole: string, active: boolean }
type Team = { id: number, name: string, members: Member[] }
type Details = {
  name: string, description: string, priority: number, difficulty: number,
  startDate: string, dueDate: string, estHours: number | null, plannedDays: number | null
}
type Assignment = { memberId: number, username: string, main: boolean }
const labels = {
  NOT_STARTED: '未开始', IN_PROGRESS: '进行中', REVIEWING: '待审核',
  DONE: '已完成', PAUSED: '已暂停', CANCELLED: '已取消',
}
type Status = keyof typeof labels
type Task = { id: number, details: Details, status: Status, assignments: Assignment[], rowVersion: number }
type BlockingInfo = {
  taskId: number, blocked: boolean, reasonType: 'NONE' | 'PRE_TASK_INCOMPLETE' | 'PRE_TASK_CANCELLED',
  blockingPreTaskIds: number[], preTaskOwners: Record<string, string>,
  affectedDownstreamTaskIds: number[], reasonText: string
}
type DepEdge = { id: number, preTaskId: number, taskId: number }
type DepTaskNode = { id: number, teamId: number, name: string, status: Status }
type DepOverview = { depVersion: number, allowCrossTeamRef: boolean, edges: DepEdge[], tasks: DepTaskNode[] }

const statuses = Object.keys(labels) as Status[]
const priorities = ['默认', '低', '中', '高']
const props = defineProps<{ projectId: number, projectName: string, team: Team, accountId: number,
  closed: boolean, teacher: boolean }>()
const emit = defineEmits<{ close: [], expired: [] }>()
const members = computed(() => props.team.members.filter(m => m.active))
const isLeader = computed(() => members.value.some(m => m.accountId === props.accountId && m.groupRole === 'LEADER'))
const canWrite = computed(() => !props.closed && (props.teacher || isLeader.value))
const canManageTask = computed(() => props.teacher || isLeader.value)
const url = '/projects/' + props.projectId + '/teams/' + props.team.id + '/tasks'
const board = ref<HTMLDialogElement>()
const tasks = ref<Task[]>([])
const selected = ref<Task>()
const activeTab = ref<'status' | 'worklog' | 'evidence'>('status')

type Change = { id: number, fromStatus: Status | null, toStatus: Status, operator: string, changedAt: string, reason: string }
type Detail = { task: Task, allowed: Status[], blocked: boolean, blockingInfo?: BlockingInfo, history: Change[] }
const detail = ref<Detail>()
const depData = ref<DepOverview>()
const newPreTaskId = ref(0)

const reason = ref('')
const target = ref<Status | ''>('')
const successor = ref<number>()
const needsOwner = computed(() => target.value === 'NOT_STARTED' && selected.value &&
  !members.value.some(m => m.id === owner(selected.value!).memberId))
const actions: Partial<Record<Status, string>> = { NOT_STARTED: '恢复至未开始', IN_PROGRESS: '开始任务',
  PAUSED: '暂停任务', CANCELLED: '取消任务' }

const canRecordSelected = computed(() => {
  const t = selected.value
  if (!t) return false
  if (canManageTask.value) return true
  const me = members.value.find(m => m.accountId === props.accountId)
  return !!me && t.assignments.some(a => a.memberId === me.id)
})

const currentPreEdges = computed(() => {
  const t = selected.value
  if (!t || !depData.value) return []
  return depData.value.edges.filter(e => e.taskId === t.id)
})

const depTaskMap = computed(() => {
  const map: Record<number, DepTaskNode> = {}
  for (const t of depData.value?.tasks || []) map[t.id] = t
  return map
})

const candidatePreTasks = computed(() => {
  const t = selected.value
  if (!t || !depData.value) return []
  const existing = new Set(currentPreEdges.value.map(e => e.preTaskId))
  return depData.value.tasks.filter(n =>
    n.id !== t.id && n.status !== 'CANCELLED' && !existing.has(n.id) &&
    (depData.value!.allowCrossTeamRef || n.teamId === props.team.id))
})

async function loadDependencies() {
  depData.value = await request<DepOverview>(`/projects/${props.projectId}/dependencies`)
}

function display(value: Detail) {
  selected.value = value.task
  detail.value = value
  tasks.value = tasks.value.map(t => t.id === value.task.id ? value.task : t)
  reason.value = ''
  target.value = ''
  successor.value = undefined
}

function inspect(task: Task, keepTab = false) {
  if (!keepTab) activeTab.value = 'status'
  void perform(async () => {
    display(await request<Detail>(url + '/' + task.id))
    await loadDependencies()
  })
}

function addDependency() {
  const task = selected.value
  if (!task || !newPreTaskId.value || !depData.value) return
  void perform(async () => {
    const res = await request<{ notice: string, warnings: string[], analysisStatus: string }>(
      `/projects/${props.projectId}/dependencies`, 'POST', {
        preTaskId: newPreTaskId.value, taskId: task.id, expectedDepVersion: depData.value!.depVersion
      })
    newPreTaskId.value = 0
    display(await request<Detail>(url + '/' + task.id))
    await loadDependencies()
    const extra = res.warnings?.length ? '（' + res.warnings.join('；') + '）' : ''
    notice.value = res.notice + extra
  })
}

function removeDependency(preTaskId: number) {
  const task = selected.value
  if (!task || !depData.value) return
  void perform(async () => {
    const res = await request<{ notice: string }>(`/projects/${props.projectId}/dependencies`, 'DELETE', {
      preTaskId, taskId: task.id, expectedDepVersion: depData.value!.depVersion
    })
    display(await request<Detail>(url + '/' + task.id))
    await loadDependencies()
    notice.value = res.notice
  })
}

function changeStatus() {
  const task = selected.value
  if (!task || !target.value) return
  void perform(async () => {
    display(await request<Detail>(url + '/' + task.id + '/status', 'POST',
      { target: target.value, reason: reason.value, rowVersion: task.rowVersion,
        successorMemberId: needsOwner.value ? successor.value : undefined }))
    await loadDependencies()
    notice.value = '任务状态已更新'
  })
}

const busy = ref(false)
const error = ref('')
const notice = ref('')
const ownerFilter = ref(0)
const statusFilter = ref<Status | ''>('')
const owner = (task: Task) => task.assignments.find(a => a.main)!
const matches = computed(() => tasks.value.filter(t => (!ownerFilter.value || owner(t).memberId === ownerFilter.value)
  && (!statusFilter.value || statusFilter.value === t.status)))
const columns = computed(() => statuses.filter(s => !statusFilter.value || statusFilter.value === s)
  .map(s => ({ key: s, name: labels[s], items: matches.value.filter(t => t.status === s) })))
function clearFilters() {
  statusFilter.value = ''
  ownerFilter.value = 0
}

function emptyForm() {
  return { name: '', description: '', priority: 2, difficulty: 3, startDate: '', dueDate: '',
    estHours: null as number | null, plannedDays: null as number | null, ownerId: 0, participants: [] as number[],
    rowVersion: 0, requestKey: crypto.randomUUID() }
}

const editing = ref(false)
watch([editing, selected, error], () => board.value?.scrollTo(0, 0), { flush: 'post' })
const form = ref(emptyForm())
const editId = ref(0)
function start(task?: Task) {
  error.value = notice.value = ''
  editId.value = task?.id || 0
  form.value = task ? { ...emptyForm(), ...task.details, ownerId: owner(task).memberId,
    rowVersion: task.rowVersion, participants: task.assignments
      .filter(a => !a.main && members.value.some(m => m.id === a.memberId)).map(a => a.memberId) } : emptyForm()
  selected.value = undefined
  editing.value = true
}

function back() {
  if (busy.value) return
  if (editing.value || selected.value) {
    editing.value = false
    selected.value = undefined
    error.value = ''
  } else {
    board.value?.close()
    emit('close')
  }
}

async function perform(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = notice.value = ''
  try {
    await action()
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) emit('expired')
    else error.value = e instanceof ApiError ? e.message : '网络异常，请重试。已保留本次提交内容。'
  } finally {
    busy.value = false
  }
}

function refresh() {
  void perform(async () => {
    const all: Task[] = []
    for (let n = 1; ; n++) {
      const page = await request<{ items: Task[], hasMore: boolean }>(url + '?pageNum=' + n + '&pageSize=100')
      all.push(...page.items)
      if (!page.hasMore) break
    }
    tasks.value = all
  })
}

function save() {
  void perform(async () => {
    const data = { ...form.value, plannedDays: form.value.plannedDays || null }
    const result = await request<Task>(editId.value ? url + '/' + editId.value : url,
      editId.value ? 'PUT' : 'POST', data)
    tasks.value = [result, ...tasks.value.filter(t => t.id !== result.id)]
      .sort((a,b) => a.details.dueDate.localeCompare(b.details.dueDate) || a.id - b.id)
    editing.value = false
    clearFilters()
    notice.value = 'T' + result.id + (editId.value ? ' 分工已更新' : ' 已创建')
  })
}

onMounted(() => {
  board.value?.showModal()
  refresh()
})
onUnmounted(() => board.value?.close())
</script>

<template>
  <Teleport to="body">
    <dialog ref="board" class="board" aria-labelledby="board-title" @cancel.prevent="back">
      <div class="board-top">
        <div>
          <p>{{ projectName }}　/　{{ team.name }}</p>
          <h2 id="board-title">{{ editing ? (editId ? '编辑任务与分工' : '新建任务') : selected ? '任务详情' : '任务看板' }}</h2>
        </div>
        <span v-if="closed" class="tag">已关闭 · 只读</span>
        <button class="link" :disabled="busy" @click="back">{{ editing || selected ? '返回看板' : '关闭看板' }}</button>
      </div>
      <p v-if="busy || notice" role="status" class="notice">{{ busy ? '处理中…' : notice }}</p>
      <p v-if="error" class="error" role="alert">{{ error }}
        <button v-if="selected" class="link" @click="inspect(selected, true)">重新读取</button>
      </p>
      <form v-if="editing" @submit.prevent="save">
        <fieldset class="task-fields" :disabled="busy">
          <label class="wide">任务名称<input v-model.trim="form.name" maxlength="128" required></label>
          <label class="wide">任务描述<textarea v-model.trim="form.description" rows="3" required maxlength="16000"></textarea></label>
          <label>开始日期<input v-model="form.startDate" required type="date"></label>
          <label>截止日期<input v-model="form.dueDate" required type="date" :min="form.startDate"></label>
          <label>优先级<select v-model="form.priority">
            <option v-for="n in 3" :key="n" :value="n">{{ priorities[n] }}</option>
          </select></label>
          <label>难度<select v-model="form.difficulty">
            <option v-for="n in 5" :key="n" :value="n">{{ n }} / 5</option>
          </select></label>
          <label>预计工时（小时）<input v-model.number="form.estHours" type="number" required min="0.1" max="9999.9" step="0.1"></label>
          <label>计划工期（工作日，可选）<input v-model.number="form.plannedDays" type="number" min="1" step="1"></label>
          <label class="wide">主要负责人<select v-model="form.ownerId" required
            @change="form.participants = form.participants.filter(id => id !== form.ownerId)">
            <option disabled :value="0">选择本组成员</option>
            <option v-for="m in members" :key="m.id" :value="m.id">{{ m.username }}</option>
          </select></label>
          <div class="wide"><strong>参与人（可选）</strong>
            <div class="people">
              <label v-for="m in members.filter(m => m.id !== form.ownerId)" :key="m.id">
                <input v-model="form.participants" type="checkbox" :value="m.id">{{ m.username }}
              </label>
            </div>
          </div>
          <button class="primary wide" :disabled="!form.ownerId">{{ editId ? '保存分工' : '创建任务' }}</button>
        </fieldset>
      </form>
      <section v-else-if="selected" class="task-detail">
        <p>T{{ selected.id }} · {{ labels[selected.status] }}</p>
        <h3>{{ selected.details.name }}</h3>
        <div class="summary">{{ selected.details.description }}</div>
        <dl>
          <dt>负责人</dt><dd>{{ owner(selected).username }}</dd>
          <dt>参与人</dt><dd>{{ selected.assignments.filter(a => !a.main).map(a => a.username).join('、') || '无' }}</dd>
          <dt>计划日期</dt><dd>{{ selected.details.startDate }} 至 {{ selected.details.dueDate }}</dd>
          <dt>优先级 / 难度</dt><dd>{{ priorities[selected.details.priority] }} / {{ selected.details.difficulty }} 级</dd>
          <dt>预计工时</dt><dd>{{ selected.details.estHours }} 小时</dd>
          <dt>计划工期</dt><dd>{{ selected.details.plannedDays ? selected.details.plannedDays + ' 个工作日' : '未指定' }}</dd>
        </dl>
        <div class="btn-row" style="margin-bottom:1rem">
          <button v-if="canWrite && selected.status === 'NOT_STARTED'" class="secondary" :disabled="busy" @click="start(selected)">编辑任务</button>
        </div>

        <nav class="detail-tabs" aria-label="任务详情分区">
          <button type="button" :class="['tab', { active: activeTab === 'status' }]" @click="activeTab = 'status'">状态与前置依赖</button>
          <button type="button" :class="['tab', { active: activeTab === 'worklog' }]" @click="activeTab = 'worklog'">工作记录</button>
          <button type="button" :class="['tab', { active: activeTab === 'evidence' }]" @click="activeTab = 'evidence'">成果与审核</button>
        </nav>

        <template v-if="activeTab === 'status' && detail">
          <p v-if="detail.blocked" class="blocked">
            依赖受阻 · {{ detail.blockingInfo?.reasonText || '前置任务尚未完成' }}
          </p>
          <form v-if="detail.allowed.length" class="status-change" @submit.prevent="changeStatus">
            <label>更新状态
              <select v-model="target" :disabled="busy" required>
                <option value="" disabled>选择操作</option>
                <option v-for="s in detail.allowed" :key="s" :value="s">
                  {{ selected.status === 'PAUSED' && s === 'IN_PROGRESS' ? '恢复进行' : actions[s] }}
                </option>
              </select>
            </label>
            <label v-if="needsOwner">原负责人已失效，请选择承接人
              <select v-model="successor" :disabled="busy" required>
                <option disabled :value="undefined">选择有效成员</option>
                <option v-for="m in members" :key="m.id" :value="m.id">{{ m.username }}</option>
              </select>
            </label>
            <label>变更原因<input v-model.trim="reason" :disabled="busy" maxlength="255"
              :required="target !== 'IN_PROGRESS'" :placeholder="target === 'IN_PROGRESS' ? '选填' : '请说明原因'"></label>
            <button class="primary" :disabled="busy || !target || (needsOwner && !successor)">确认更新</button>
          </form>

          <section v-if="depData" class="item-box">
            <div class="item-head">
              <strong>前置依赖（depVersion={{ depData.depVersion }}）</strong>
              <span class="meta">{{ depData.allowCrossTeamRef ? '允许同项目跨组引用' : '仅限本组前置' }}</span>
            </div>
            <p v-if="!currentPreEdges.length" class="meta">当前任务暂无前置任务。</p>
            <ul v-else class="mini-list">
              <li v-for="edge in currentPreEdges" :key="edge.id" class="dep-row">
                <span>
                  T{{ edge.preTaskId }} · {{ depTaskMap[edge.preTaskId]?.name || '前置任务' }}
                  （{{ depTaskMap[edge.preTaskId] ? labels[depTaskMap[edge.preTaskId].status] : '-' }}）
                </span>
                <button v-if="canWrite" type="button" class="link danger" :disabled="busy"
                  @click="removeDependency(edge.preTaskId)">移除依赖</button>
              </li>
            </ul>
            <form v-if="canWrite && selected.status !== 'CANCELLED'" class="status-change" @submit.prevent="addDependency">
              <label>添加前置任务
                <select v-model="newPreTaskId" :disabled="busy" required>
                  <option :value="0" disabled>选择前置任务</option>
                  <option v-for="cand in candidatePreTasks" :key="cand.id" :value="cand.id">
                    T{{ cand.id }} · {{ cand.name }}（{{ labels[cand.status] }}）
                  </option>
                </select>
              </label>
              <button class="secondary" :disabled="busy || !newPreTaskId">添加前置</button>
            </form>
          </section>

          <h3>状态历史</h3>
          <ol class="timeline">
            <li v-for="event in detail.history" :key="event.id">
              <strong>{{ event.fromStatus ? labels[event.fromStatus] + ' → ' : '' }}{{ labels[event.toStatus] }}</strong>
              <p>{{ event.operator }} · {{ event.changedAt }}</p>
              <span v-if="event.reason">{{ event.reason }}</span>
            </li>
          </ol>
        </template>

        <WorkLogPanel v-else-if="activeTab === 'worklog'"
          :project-id="projectId" :team-id="team.id" :task-id="selected.id" :account-id="accountId"
          :can-record="canRecordSelected" :can-verify="canManageTask" :closed="closed"
          :cancelled="selected.status === 'CANCELLED'" @expired="emit('expired')" />

        <EvidenceReviewPanel v-else-if="activeTab === 'evidence'"
          :project-id="projectId" :team-id="team.id" :task-id="selected.id"
          :task-status="selected.status" :task-row-version="selected.rowVersion"
          :account-id="accountId" :can-submit="canRecordSelected" :can-review="canManageTask"
          :teacher="teacher" :closed="closed" @expired="emit('expired')" @updated="inspect(selected, true)" />
      </section>
      <template v-else>
        <div class="filters">
          <label>负责人<select v-model="ownerFilter"><option :value="0">全部成员</option>
            <option v-for="m in team.members" :key="m.id" :value="m.id">{{ m.username }}</option>
          </select></label>
          <label>任务状态<select v-model="statusFilter"><option value="">全部状态</option>
            <option v-for="s in statuses" :key="s" :value="s">{{ labels[s] }}</option>
          </select></label>
          <button class="link" @click="clearFilters">清除筛选</button>
          <button class="link" :disabled="busy" @click="refresh">刷新任务</button>
          <span>{{ matches.length }} 项任务</span>
          <button v-if="canWrite" class="primary" :disabled="busy || !members.length" @click="start()">＋ 新建任务</button>
        </div>
        <p v-if="canWrite && !members.length">请先添加有效的学生成员。</p>
        <div class="lanes">
          <section v-for="col in columns" :key="col.key" class="lane" :data-state="col.key">
            <h3>{{ col.name }} <b>{{ col.items.length }}</b></h3>
            <p v-if="!col.items.length">{{ busy ? '加载中…' : '暂无任务' }}</p>
            <button v-for="t in col.items" :key="t.id" class="task-card" :disabled="busy" @click="inspect(t)">
              <span>T{{ t.id }} <small :class="{ urgent: t.details.priority === 3 }">{{ priorities[t.details.priority] }}优先级</small></span>
              <strong>{{ t.details.name }}</strong>
              <span>{{ owner(t).username }} · {{ t.details.estHours }} h</span>
              <span>{{ t.details.dueDate }} 截止</span>
            </button>
          </section>
        </div>
      </template>
    </dialog>
  </Teleport>
</template>
