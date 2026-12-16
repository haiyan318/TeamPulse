<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, request } from './auth'
import './board.css'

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
const statuses = Object.keys(labels) as Status[]
const priorities = ['默认', '低', '中', '高']
const props = defineProps<{ projectId: number, projectName: string, team: Team, accountId: number,
  closed: boolean, teacher: boolean }>()
const emit = defineEmits<{ close: [], expired: [] }>()
const members = computed(() => props.team.members.filter(m => m.active))
const canWrite = computed(() => !props.closed && (props.teacher ||
  members.value.some(m => m.accountId === props.accountId && m.groupRole === 'LEADER')))
const url = '/projects/' + props.projectId + '/teams/' + props.team.id + '/tasks'
const board = ref<HTMLDialogElement>()
const tasks = ref<Task[]>([])
const selected = ref<Task>()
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
    rowVersion: task.rowVersion, participants: task.assignments.filter(a => !a.main).map(a => a.memberId) } : emptyForm()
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
      <p v-if="error" class="error" role="alert">{{ error }}</p>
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
        <button v-if="canWrite && selected.status === 'NOT_STARTED'" class="primary" @click="start(selected)">编辑任务</button>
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
            <button v-for="t in col.items" :key="t.id" class="task-card" @click="selected = t; notice = ''">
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
