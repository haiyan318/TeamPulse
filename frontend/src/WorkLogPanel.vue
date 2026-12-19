<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ApiError, request } from './auth'

type VerifyStatus = 'PENDING' | 'VERIFIED' | 'INVALID'
type WorkLog = {
  id: number, taskId: number, authorId: number, authorName: string,
  content: string, hoursSpent: number, problems: string, nextPlan: string,
  currentVersion: number, verifyStatus: VerifyStatus, verifierName: string | null,
  verifiedAt: string | null, verifyNote: string, createdAt: string, updatedAt: string
}
type Revision = {
  id: number, versionNo: number, content: string, hoursSpent: number,
  problems: string, nextPlan: string, editorName: string, editedAt: string
}
type Verification = {
  id: number, workLogVersion: number, status: VerifyStatus,
  verifierName: string, note: string, verifiedAt: string
}
type LogHistory = { log: WorkLog, revisions: Revision[], verifications: Verification[] }

const props = defineProps<{
  projectId: number, teamId: number, taskId: number, accountId: number,
  canRecord: boolean, canVerify: boolean, closed: boolean, cancelled: boolean
}>()
const emit = defineEmits<{ expired: [] }>()

const base = computed(() => `/projects/${props.projectId}/teams/${props.teamId}/tasks/${props.taskId}/worklogs`)
const verifyLabels: Record<VerifyStatus, string> = { PENDING: '待核对', VERIFIED: '已核对有效', INVALID: '核对无效' }
const logs = ref<WorkLog[]>([])
const busy = ref(false)
const error = ref('')
const notice = ref('')
const editingId = ref(0)
function emptyForm() {
  return {
    content: '',
    hoursSpent: 1 as number | null,
    problems: '',
    nextPlan: '',
    expectedVersion: 0,
    requestKey: crypto.randomUUID()
  }
}

const form = ref(emptyForm())
const historyMap = ref<Record<number, LogHistory>>({})
const verifying = ref<{ id: number, version: number, status: VerifyStatus, note: string } | null>(null)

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

function load() {
  void run(async () => {
    logs.value = await request<WorkLog[]>(base.value)
    historyMap.value = {}
  })
}

function startEdit(log?: WorkLog) {
  error.value = notice.value = ''
  if (log) {
    editingId.value = log.id
    form.value = {
      ...emptyForm(),
      content: log.content, hoursSpent: log.hoursSpent, problems: log.problems,
      nextPlan: log.nextPlan, expectedVersion: log.currentVersion
    }
  } else {
    editingId.value = 0
    form.value = emptyForm()
  }
}

function submitLog() {
  void run(async () => {
    if (editingId.value) {
      await request<WorkLog>(`${base.value}/${editingId.value}`, 'PUT', {
        content: form.value.content,
        hoursSpent: form.value.hoursSpent,
        problems: form.value.problems,
        nextPlan: form.value.nextPlan,
        expectedVersion: form.value.expectedVersion
      })
      notice.value = '工作记录已修订，历史版本已保留'
    } else {
      const saved = await request<WorkLog>(base.value, 'POST', {
        content: form.value.content,
        hoursSpent: form.value.hoursSpent,
        problems: form.value.problems,
        nextPlan: form.value.nextPlan,
        requestKey: form.value.requestKey
      })
      const existed = logs.value.some(l => l.id === saved.id)
      notice.value = existed ? '已存在相同请求的工作记录，未重复生成' : '工作记录已保存'
    }
    startEdit()
    logs.value = await request<WorkLog[]>(base.value)
  })
}

function toggleHistory(logId: number) {
  if (historyMap.value[logId]) {
    delete historyMap.value[logId]
    return
  }
  void run(async () => {
    historyMap.value[logId] = await request<LogHistory>(`${base.value}/${logId}/history`)
  })
}

function openVerify(log: WorkLog) {
  verifying.value = { id: log.id, version: log.currentVersion, status: 'VERIFIED', note: '' }
}

function submitVerify() {
  const v = verifying.value
  if (!v) return
  void run(async () => {
    await request<WorkLog>(`${base.value}/${v.id}/verify`, 'POST', {
      status: v.status, note: v.note, expectedVersion: v.version
    })
    verifying.value = null
    notice.value = '核对结论已记录'
    logs.value = await request<WorkLog[]>(base.value)
  })
}

onMounted(load)
watch(() => props.taskId, () => {
  startEdit()
  load()
})
</script>

<template>
  <section class="subpanel">
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>

    <form v-if="canRecord && !closed && !cancelled" class="card-form" @submit.prevent="submitLog">
      <h4>{{ editingId ? '修订工作记录' : '新增工作记录' }}</h4>
      <label>完成内容<textarea v-model.trim="form.content" rows="2" required maxlength="8000" placeholder="简述本次完成的工作内容"></textarea></label>
      <div class="inline-grid">
        <label>投入时间（小时）<input v-model.number="form.hoursSpent" type="number" min="0" max="999.9" step="0.1" required></label>
        <label>遇到的问题（选填）<input v-model.trim="form.problems" maxlength="4000"></label>
      </div>
      <label>下一步计划（选填）<input v-model.trim="form.nextPlan" maxlength="4000"></label>
      <div class="btn-row">
        <button class="primary" :disabled="busy">{{ editingId ? '保存修订' : '提交记录' }}</button>
        <button v-if="editingId" type="button" class="link" @click="startEdit()">取消修订</button>
      </div>
    </form>

    <div v-if="!logs.length && !busy" class="empty-tip">暂无工作记录（记录条数仅作为过程数据，不直接换算贡献）。</div>
    <article v-for="log in logs" :key="log.id" class="item-box">
      <div class="item-head">
        <strong>{{ log.authorName }} · v{{ log.currentVersion }} · {{ log.hoursSpent }} h</strong>
        <span :class="['pill', log.verifyStatus.toLowerCase()]">{{ verifyLabels[log.verifyStatus] }}</span>
      </div>
      <p class="pre">{{ log.content }}</p>
      <p v-if="log.problems" class="meta">问题：{{ log.problems }}</p>
      <p v-if="log.nextPlan" class="meta">下一步：{{ log.nextPlan }}</p>
      <p v-if="log.verifierName" class="meta">核对：{{ log.verifierName }} · {{ log.verifiedAt }}{{ log.verifyNote ? ' · ' + log.verifyNote : '' }}</p>
      <p class="meta">更新于 {{ log.updatedAt }}</p>
      <div class="btn-row">
        <button class="link" type="button" @click="toggleHistory(log.id)">{{ historyMap[log.id] ? '收起历史' : '修订与核对历史' }}</button>
        <button v-if="!closed && !cancelled && log.authorId === accountId" class="link" type="button" @click="startEdit(log)">修订</button>
        <button v-if="!closed && canVerify" class="link" type="button" @click="openVerify(log)">核对</button>
      </div>
      <form v-if="verifying && verifying.id === log.id" class="inline-box" @submit.prevent="submitVerify">
        <label>核对结论
          <select v-model="verifying.status">
            <option value="VERIFIED">有效</option>
            <option value="INVALID">无效</option>
          </select>
        </label>
        <label>说明<input v-model.trim="verifying.note" :required="verifying.status === 'INVALID'" maxlength="255" placeholder="无效时必填说明"></label>
        <div class="btn-row">
          <button class="primary" :disabled="busy">确认核对</button>
          <button type="button" class="link" @click="verifying = null">取消</button>
        </div>
      </form>
      <div v-if="historyMap[log.id]" class="history-box">
        <h5>修订版本（{{ historyMap[log.id].revisions.length }}）</h5>
        <ul class="mini-list">
          <li v-for="r in historyMap[log.id].revisions" :key="r.id">
            <b>v{{ r.versionNo }}</b> · {{ r.editorName }} · {{ r.hoursSpent }} h · {{ r.editedAt }} — {{ r.content }}
          </li>
        </ul>
        <h5>核对历史（{{ historyMap[log.id].verifications.length }}）</h5>
        <p v-if="!historyMap[log.id].verifications.length" class="meta">尚无核对记录</p>
        <ul v-else class="mini-list">
          <li v-for="v in historyMap[log.id].verifications" :key="v.id">
            <b>{{ verifyLabels[v.status] }}</b>（针对 v{{ v.workLogVersion }}）· {{ v.verifierName }} · {{ v.verifiedAt }} {{ v.note }}
          </li>
        </ul>
      </div>
    </article>
  </section>
</template>
