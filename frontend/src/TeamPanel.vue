<script setup lang="ts">
import { ref } from 'vue'
import { request, ApiError } from './auth'
import TaskBoard from './TaskBoard.vue'

const props = defineProps<{ projectId: number, projectName: string, editable: boolean, closed: boolean, accountId: number }>()
const emit = defineEmits<{ expired: [] }>()
type Member = { id: number, accountId: number, username: string, groupRole: string, joinedAt: string, active: boolean }
type Team = { id: number, name: string, version: number, members: Member[] }
const base = '/projects/' + props.projectId + '/teams'
const teams = ref<Team[]>([])
const open = ref(false)
const selectedTeam = ref(0)
const creating = ref(false)
const name = ref('')
const roster = ref('')
const additions = ref<Record<number,string>>({})
const busy = ref(false)
const error = ref('')
const notice = ref('')
type Responsibility = { taskId: number, name: string, taskVersion: number }
type Preview = { tasks: Responsibility[], version: number }
const leaving = ref<{ team: Team, member: Member, preview: Preview, targets: Record<number,number> }>()

function previewLeave(team: Team, member: Member) {
  run(async () => {
    const preview = await request<Preview>(base + '/' + team.id + '/members/' + member.id + '/handover')
    leaving.value = { team, member, preview, targets: {} }
  })
}

function leave() {
  const job = leaving.value
  if (!job || !window.confirm('确认完成责任交接并移除「' + job.member.username + '」？')) return
  run(async () => {
    const assignments = job.preview.tasks.map(t => ({
      taskId: t.taskId, taskVersion: t.taskVersion, successorMemberId: job.targets[t.taskId],
    }))
    const updated = await request<Team>(base + '/' + job.team.id + '/members/' + job.member.id + '/leave',
      'POST', { version: job.preview.version, assignments })
    teams.value = teams.value.map(t => t.id === updated.id ? updated : t)
    notice.value = job.member.username + ' 已离组，原分工已保留'
    leaving.value = undefined
  })
}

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

async function refresh() {
  const rows: Team[] = []
  for (let n = 1; ; n++) {
    const result = await request<{ items: Team[], hasMore: boolean }>(base + '?pageNum=' + n + '&pageSize=50')
    rows.push(...result.items)
    if (!result.hasMore) break
  }
  teams.value = rows
  leaving.value = undefined
}

function toggle() {
  open.value = !open.value
  if (open.value) void run(refresh)
}

function create() {
  run(async () => {
    const usernames = roster.value.split(/\r?\n/).map(s => s.trim()).filter(Boolean)
    const team = await request<Team>(base, 'POST', { name: name.value, usernames })
    teams.value.unshift(team)
    creating.value = false
    name.value = roster.value = ''
    notice.value = '小组已创建'
  })
}

function change(team: Team, leader?: Member) {
  if (leader && !window.confirm('确认将「' + leader.username + '」指定为「' + team.name + '」组长？')) return
  run(async () => {
    const path = base + '/' + team.id + (leader ? '/leader' : '/members')
    const data = leader ? { memberId: leader.id } : { username: additions.value[team.id] }
    const updated = await request<Team>(path, leader ? 'PUT' : 'POST', { ...data, version: team.version })
    teams.value = teams.value.map(t => t.id === updated.id ? updated : t)
    if (!leader) additions.value[team.id] = ''
    notice.value = leader ? '组长已更新' : '成员已添加'
  })
}
</script>

<template>
  <section class="teams">
    <div class="row">
      <button class="link" :aria-expanded="open" @click="toggle">{{ open ? '收起小组' : '小组与成员' }}</button>
      <button v-if="open" :disabled="busy" class="link" @click="run(refresh)">刷新名单</button>
      <button v-if="open && editable && !creating" :disabled="busy" class="secondary" @click="creating = true">新建小组</button>
    </div>
    <template v-if="open">
      <p v-if="error" role="alert" class="error">{{ error }}</p>
      <p v-if="busy || notice" role="status" class="notice">{{ busy ? '处理中…' : notice }}</p>
      <fieldset :disabled="busy">
        <form v-if="editable && creating" class="roster" @submit.prevent="create">
          <label>小组名称<input v-model.trim="name" required maxlength="32"></label>
          <label>初始成员名单<textarea v-model="roster" rows="3" placeholder="每行填写一个学生用户名，也可以稍后添加"></textarea></label>
          <div class="row">
            <button class="primary">保存小组</button>
            <button type="button" class="link" @click="creating = false; error = ''">取消</button>
          </div>
        </form>
        <p v-if="!creating && !teams.length && !busy && !error">暂无小组</p>
        <section v-for="team in teams" :key="team.id" class="roster">
          <div class="row"><h3>{{ team.name }}</h3><span>{{ team.members.length }} 人</span>
            <button class="primary" @click="selectedTeam = team.id">任务看板</button>
          </div>
          <TaskBoard v-if="selectedTeam === team.id" :project-id="projectId" :project-name="projectName"
            :team="team" :account-id="accountId" :closed="closed" :teacher="editable"
            @close="selectedTeam = 0" @expired="emit('expired')" />
          <div v-for="member in team.members" :key="member.id" class="row member">
            <strong>{{ member.username }}</strong>
            <span v-if="!member.active" class="badge muted">账号不可用</span>
            <span v-else-if="member.groupRole === 'LEADER'" class="badge">组长</span>
            <span v-else>成员</span>
            <small>{{ member.joinedAt.slice(0, 10) }} 加入</small>
            <button v-if="editable && member.active && member.groupRole !== 'LEADER'"
              class="link" @click="change(team, member)">设为组长</button>
            <button v-if="editable" type="button" class="link danger" :aria-label="'办理离组 ' + member.username"
              @click="previewLeave(team, member)">办理离组</button>
          </div>
          <form v-if="editable && leaving && leaving.team.id === team.id" class="leave-form" @submit.prevent="leave">
            <strong>{{ leaving.member.username }} · 离组交接</strong>
            <p v-if="leaving.member.groupRole === 'LEADER'">离组后将解除组长身份，请及时指定新组长。</p>
            <p v-if="!leaving.preview.tasks.length">没有在办主责任务，可以直接离组。</p>
            <label v-for="item in leaving.preview.tasks" :key="item.taskId">
              T{{ item.taskId }} · {{ item.name }} 的承接人
              <select v-model="leaving.targets[item.taskId]" required>
                <option disabled :value="undefined">选择本组其他有效成员</option>
                <option v-for="m in team.members.filter(m => m.active && m.id !== leaving?.member.id)"
                  :key="m.id" :value="m.id">{{ m.username }}</option>
              </select>
            </label>
            <div class="row">
              <button class="primary" :disabled="leaving.preview.tasks.some(t => !leaving?.targets[t.taskId])">确认交接并离组</button>
              <button type="button" class="link" @click="previewLeave(team, leaving.member)">重读任务</button>
              <button type="button" class="link" @click="leaving = undefined">取消</button>
            </div>
          </form>
          <form v-if="editable" class="row" @submit.prevent="change(team)">
            <label>学生用户名<input v-model.trim="additions[team.id]" required maxlength="64" autocomplete="off"></label>
            <button class="secondary">添加成员</button>
          </form>
        </section>
      </fieldset>
    </template>
  </section>
</template>

<style scoped>
.teams { border-top: 1px solid #dce6e0; padding-top: .6rem; }
.roster { display: grid; gap: .9rem; background: #f5f8f5; padding: 1rem; border-radius: .9rem; min-width: 0; }
.member { padding-top: .6rem; border-top: 1px solid #dce6e0; }
.member small { color: #526963; margin-right: auto; }
.leave-form { display: grid; gap: .8rem; padding: 1.15rem; border: 1px solid #d8e4db;
  background: white; border-radius: .8rem; grid-template-columns: minmax(0,1fr); }
</style>
