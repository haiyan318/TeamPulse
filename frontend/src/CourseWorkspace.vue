<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ApiError, request } from './auth'
import './workspace.css'
import TeamPanel from './TeamPanel.vue'
import SchedulePanel from './SchedulePanel.vue'
import RiskPanel from './RiskPanel.vue'
import DashboardPanel from './DashboardPanel.vue'
import PeerReviewPanel from './PeerReviewPanel.vue'
import ContributionPanel from './ContributionPanel.vue'
import AppealPanel from './AppealPanel.vue'
import ReportPanel from './ReportPanel.vue'
import AuditArchivePanel from './AuditArchivePanel.vue'

defineProps<{ teacher: boolean, accountId: number }>()
const emit = defineEmits<{ expired: [] }>()
type Course = { id: number, name: string, term: string, version: number }
type Project = { id: number, name: string, goal: string, startDate: string, endDate: string,
  version: number, status: string, milestones: { name: string, dueDate: string }[] }
type Page<T> = { items: T[], hasMore: boolean }

const courses = ref<Course[]>([])
const projects = ref<Project[]>([])
const courseId = ref(0)
const current = computed(() => courses.value.find(c => c.id === courseId.value))
const editing = ref<'course' | 'project' | ''>('')
const course = ref({ name: '', term: '', version: 0, id: 0 })
const blank = (): Project => ({ id: 0, version: 0, status: '', name: '', goal: '', startDate: '', endDate: '', milestones: [] })
const project = ref(blank())
const busy = ref(false)
const error = ref('')
const notice = ref('')
const scheduleProject = ref<Project | null>(null)
const riskProject = ref<Project | null>(null)
const dashboardProject = ref<Project | null>(null)
const peerProject = ref<Project | null>(null)
const contributionProject = ref<Project | null>(null)
const appealProject = ref<Project | null>(null)
const reportProject = ref<Project | null>(null)
const auditProject = ref<Project | null>(null)

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  notice.value = error.value = ''
  try {
    await action()
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) emit('expired')
    else error.value = e instanceof ApiError ? e.message : '连接失败，请重试'
  } finally {
    busy.value = false
  }
}

async function list<T>(url: string) {
  const rows: T[] = []
  for (let n = 1; ; n++) {
    const page = await request<Page<T>>(url + '?pageNum=' + n + '&pageSize=50')
    rows.push(...page.items)
    if (!page.hasMore) return rows
  }
}

async function loadProjects() {
  projects.value = []
  if (courseId.value) projects.value = await list<Project>('/courses/' + courseId.value + '/projects')
}

async function refresh() {
  courses.value = await list<Course>('/courses')
  if (!current.value) courseId.value = courses.value[0]?.id || 0
  await loadProjects()
}
onMounted(() => run(refresh))

function editCourse(c?: Course) {
  error.value = notice.value = ''
  course.value = c ? { ...c } : { name: '', term: '', id: 0, version: 0 }
  editing.value = 'course'
}

function editProject(p?: Project) {
  error.value = notice.value = ''
  project.value = p ? { ...p, milestones: p.milestones.map(m => ({ ...m })) } : blank()
  editing.value = 'project'
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

function saveCourse() {
  run(async () => {
    const c = course.value
    const saved = await request<Course>(c.id ? '/courses/' + c.id : '/courses', c.id ? 'PUT' : 'POST', c)
    courseId.value = saved.id
    editing.value = ''
    notice.value = '课程已保存'
    await refresh()
  })
}

function saveProject() {
  run(async () => {
    const p = project.value
    await request(p.id ? '/projects/' + p.id : '/courses/' + courseId.value + '/projects', p.id ? 'PUT' : 'POST', p)
    editing.value = ''
    notice.value = '项目已保存'
    await loadProjects()
  })
}

function openAppealFromContribution() {
  const p = contributionProject.value
  contributionProject.value = null
  appealProject.value = p
}

function closeProject(p: Project) {
  if (!window.confirm('关闭「' + p.name + '」后，项目和小组将只读，历史记录仍可查询。确认关闭？')) return
  run(async () => {
    await request('/projects/' + p.id + '/close', 'POST', { version: p.version })
    notice.value = '项目已关闭，历史记录已保留'
    await loadProjects()
  })
}
</script>

<template>
  <section class="workspace">
    <div class="row">
      <h2>课程与项目</h2>
      <button v-if="!editing" class="link" :disabled="busy" @click="run(refresh)">刷新</button>
    </div>
    <fieldset :disabled="busy">
      <div class="row controls">
        <label v-if="courses.length">当前课程
          <select v-model="courseId" :disabled="!!editing" @change="run(loadProjects)">
            <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }} · {{ c.term }}</option>
          </select>
        </label>
        <template v-if="teacher && !editing">
          <button v-if="current" class="link" @click="editCourse(current)">编辑课程</button>
          <button class="secondary" @click="editCourse()">新建课程</button>
          <button v-if="current" class="primary" @click="editProject()">新建项目</button>
        </template>
      </div>
      <form v-if="editing === 'course'" class="sheet" @submit.prevent="saveCourse">
        <h3>{{ course.id ? '编辑' : '新建' }}课程</h3>
        <div class="row">
          <label>课程名称<input v-model.trim="course.name" required maxlength="64"></label>
          <label>学期<input v-model.trim="course.term" required maxlength="16" placeholder="例如 2026 秋"></label>
        </div>
        <div class="row">
          <button class="primary">保存课程</button>
          <button class="link" type="button" @click="editing = ''; error = ''">取消</button>
        </div>
      </form>
      <form v-if="editing === 'project'" class="sheet" @submit.prevent="saveProject">
        <h3>{{ project.id ? '编辑' : '新建' }}项目</h3>
        <label>项目名称<input v-model.trim="project.name" required maxlength="64"></label>
        <label>项目目标<textarea v-model.trim="project.goal" required maxlength="16000" rows="3"></textarea></label>
        <div class="row">
          <label>开始日期<input v-model="project.startDate" type="date" required></label>
          <label>结束日期<input v-model="project.endDate" type="date" :min="project.startDate" required></label>
        </div>
        <div class="row"><strong>里程碑</strong>
          <button class="link" type="button" @click="project.milestones.push({name:'', dueDate:''})">＋ 添加里程碑</button>
        </div>
        <div v-for="(m, i) in project.milestones" :key="i" class="row">
          <label>里程碑名称<input v-model.trim="m.name" maxlength="64" required></label>
          <label>计划日期<input v-model="m.dueDate" type="date" required :min="project.startDate" :max="project.endDate"></label>
          <button class="link danger" type="button" @click="project.milestones.splice(i, 1)">移除</button>
        </div>
        <div class="row">
          <button class="primary">保存项目</button>
          <button class="link" type="button" @click="editing = ''; error = ''">取消</button>
        </div>
      </form>
    </fieldset>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <p v-if="busy || notice" role="status" class="notice">{{ busy ? '处理中…' : notice }}</p>
    <template v-if="!editing">
      <p v-if="!busy && !error && !projects.length" class="sheet">{{ !current
        ? (teacher ? '还没有课程，请先新建课程。' : '尚未加入项目，请联系任课教师。')
        : '这门课程还没有项目。' }}</p>
      <article v-for="p in projects" :key="p.id" class="sheet">
        <div class="row">
          <h3>{{ p.name }}</h3>
          <span :class="['badge', { muted: p.status !== 'ACTIVE' }]">{{ p.status === 'ACTIVE' ? '进行中' : '已关闭 · 只读' }}</span>
        </div>
        <p>{{ p.startDate }} 至 {{ p.endDate }}</p>
        <div class="goal">{{ p.goal }}</div>
        <div v-if="p.milestones.length" class="row">
          <strong>里程碑</strong>
          <span v-for="(m,i) in p.milestones" :key="i" class="milestone">{{ m.name }} · {{ m.dueDate }}</span>
        </div>
        <div class="row">
          <button class="secondary" :disabled="busy" @click="dashboardProject = p">进度看板</button>
          <button class="secondary" :disabled="busy" @click="peerProject = p">组内互评</button>
          <button class="secondary" :disabled="busy" @click="contributionProject = p">贡献分析</button>
          <button class="secondary" :disabled="busy" @click="appealProject = p">申诉与补证</button>
          <button class="secondary" :disabled="busy" @click="reportProject = p">报告</button>
          <button class="secondary" :disabled="busy" @click="auditProject = p">审计与归档</button>
          <button class="secondary" :disabled="busy" @click="scheduleProject = p">计划与关键路径</button>
          <button class="secondary" :disabled="busy" @click="riskProject = p">风险总览</button>
          <template v-if="teacher && p.status === 'ACTIVE'">
            <button class="link" :disabled="busy" @click="editProject(p)">编辑项目</button>
            <button class="link danger" :disabled="busy" @click="closeProject(p)">关闭项目</button>
          </template>
        </div>
        <TeamPanel :project-id="p.id" :project-name="p.name" :account-id="accountId"
          :closed="p.status !== 'ACTIVE'" :editable="teacher && p.status === 'ACTIVE'" @expired="emit('expired')" />
      </article>
      <DashboardPanel v-if="dashboardProject" :project-id="dashboardProject.id" :project-name="dashboardProject.name"
        :teacher="teacher" @close="dashboardProject = null" @expired="emit('expired')" />
      <PeerReviewPanel v-if="peerProject" :project-id="peerProject.id" :project-name="peerProject.name"
        :teacher="teacher" :account-id="accountId" @close="peerProject = null" @expired="emit('expired')" />
      <ContributionPanel v-if="contributionProject" :project-id="contributionProject.id" :project-name="contributionProject.name"
        :teacher="teacher" :account-id="accountId" @close="contributionProject = null"
        @appeal="openAppealFromContribution" @expired="emit('expired')" />
      <AppealPanel v-if="appealProject" :project-id="appealProject.id" :project-name="appealProject.name"
        :teacher="teacher" :account-id="accountId" @close="appealProject = null" @expired="emit('expired')" />
      <ReportPanel v-if="reportProject" :project-id="reportProject.id" :project-name="reportProject.name"
        :teacher="teacher" @close="reportProject = null" @expired="emit('expired')" />
      <AuditArchivePanel v-if="auditProject" :project-id="auditProject.id" :project-name="auditProject.name"
        :teacher="teacher" @close="auditProject = null" @expired="emit('expired')" />
      <SchedulePanel v-if="scheduleProject" :project-id="scheduleProject.id" :project-name="scheduleProject.name"
        :teacher="teacher" :closed="scheduleProject.status !== 'ACTIVE'"
        @close="scheduleProject = null" @expired="emit('expired')" />
      <RiskPanel v-if="riskProject" :project-id="riskProject.id" :project-name="riskProject.name"
        :teacher="teacher" :closed="riskProject.status !== 'ACTIVE'"
        @close="riskProject = null" @expired="emit('expired')" />
    </template>
  </section>
</template>
