<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { ApiError, request } from './auth'
import './board.css'

type AuditEntry = {
  id: number, projectId: number, teamId: number | null, objectType: string, objectId: number,
  action: string, operatorId: number, operatorName: string, beforeJson: string | null,
  afterJson: string | null, reason: string, createdAt: string
}
type AuditPage = { items: AuditEntry[], hasMore: boolean }
type ArchiveRecord = {
  id: number, previousStatus: string, reason: string, archivedByName: string, archivedAt: string,
  releasedByName: string | null, releasedAt: string | null, releaseReason: string | null
}
type Unresolved = { appealId: number, memberId: number, applicantName: string, disputeKey: string, status: string, statusVersion: number }
type ArchiveStatus = { archived: boolean, latest: ArchiveRecord | null, unresolvedAppeals: Unresolved[], canArchive: boolean, canRestore: boolean }
type Integrity = { projectId: number, missing: string[], evidenceFiles: number, appealFiles: number, reportFiles: number, checkedAt: string }

const props = defineProps<{ projectId: number, projectName: string, teacher: boolean }>()
const emit = defineEmits<{ close: [], expired: [] }>()
const dialog = ref<HTMLDialogElement>()
const busy = ref(false)
const error = ref('')
const notice = ref('')
const status = ref<ArchiveStatus>()
const integrity = ref<Integrity>()
const page = ref<AuditPage>()
const pageNum = ref(1)
const filters = ref({ objectType: '', action: '', from: '', to: '' })
const archiveReason = ref('')
const confirmUnresolved = ref(false)
const restoreReason = ref('')

function close() {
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

function dateParam(value: string) {
  return value ? value.replace('T', ' ') + ':00' : ''
}

async function loadAudit(n = 1) {
  pageNum.value = n
  const q = new URLSearchParams({ pageNum: String(n), pageSize: '20' })
  for (const [k, v] of Object.entries(filters.value)) {
    const value = k === 'from' || k === 'to' ? dateParam(v) : v
    if (value) q.set(k, value)
  }
  page.value = await request<AuditPage>('/projects/' + props.projectId + '/audit?' + q.toString())
}

async function loadStatus() {
  if (!props.teacher) return
  status.value = await request<ArchiveStatus>('/projects/' + props.projectId + '/archive')
}

async function load() {
  await loadStatus()
  await loadAudit(1)
}

function checkIntegrity() {
  void run(async () => {
    integrity.value = await request<Integrity>('/projects/' + props.projectId + '/archive/integrity')
    notice.value = integrity.value.missing.length ? '完整性检查发现缺项' : '完整性检查通过'
  })
}

function archive() {
  if (!window.confirm('归档后项目将立即只读，历史仍可查询。确认归档？')) return
  void run(async () => {
    status.value = await request<ArchiveStatus>('/projects/' + props.projectId + '/archive', 'POST', {
      reason: archiveReason.value, confirmUnresolved: confirmUnresolved.value
    })
    archiveReason.value = ''
    notice.value = '项目已归档，普通写入已停止'
    await loadAudit(1)
  })
}

function restore() {
  if (!window.confirm('解除归档将恢复项目的原状态（若原为已关闭则仍保持关闭）。确认恢复？')) return
  void run(async () => {
    status.value = await request<ArchiveStatus>('/projects/' + props.projectId + '/archive/restore', 'POST', {
      reason: restoreReason.value
    })
    restoreReason.value = ''
    notice.value = '已解除归档并写入审计'
    await loadAudit(1)
  })
}

function pretty(value: string | null) {
  if (!value) return '—'
  try { return JSON.stringify(JSON.parse(value), null, 2) } catch { return value }
}

onMounted(() => {
  dialog.value?.showModal()
  void run(load)
})
onUnmounted(() => dialog.value?.close())
</script>

<template>
  <dialog ref="dialog" class="board wide-dialog" @cancel.prevent="close">
    <div class="row">
      <h2>审计、归档与恢复 · {{ projectName }}</h2>
      <button class="link" @click="close">关闭</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>

    <template v-if="props.teacher && status">
      <div class="sheet">
        <div class="row stats-head">
          <strong>项目状态：{{ status.archived ? '已归档 · 只读' : '未归档' }}</strong>
          <span v-if="status.latest">最近归档：{{ status.latest.archivedAt }} · {{ status.latest.archivedByName }}</span>
        </div>
        <p v-if="status.latest?.releasedAt" class="notice">
          已解除归档：{{ status.latest.releasedAt }} · {{ status.latest.releasedByName }} · {{ status.latest.releaseReason }}
        </p>
        <div v-if="status.unresolvedAppeals.length" class="detail">
          <h3>未结申诉 · {{ status.unresolvedAppeals.length }} 项</h3>
          <ul>
            <li v-for="a in status.unresolvedAppeals" :key="a.appealId">
              申诉 #{{ a.appealId }} · {{ a.applicantName }} · {{ a.disputeKey }} · {{ a.status }} · v{{ a.statusVersion }}
            </li>
          </ul>
        </div>
        <div class="row controls">
          <button class="secondary" :disabled="busy" @click="checkIntegrity">完整性检查</button>
        </div>
        <div v-if="integrity" class="notice">
          成果文件 {{ integrity.evidenceFiles }} · 申诉文件 {{ integrity.appealFiles }} · 报告文件 {{ integrity.reportFiles }}
          <span v-if="integrity.missing.length"> · 缺失：{{ integrity.missing.join('；') }}</span>
        </div>
        <div v-if="status.canArchive" class="sheet">
          <h3>归档项目</h3>
          <label>归档原因<input v-model.trim="archiveReason" maxlength="1000" required></label>
          <label class="row"><input v-model="confirmUnresolved" type="checkbox"> 已确认未结申诉的处置</label>
          <button class="danger" :disabled="busy || !archiveReason" @click="archive">确认归档</button>
        </div>
        <div v-if="status.canRestore" class="sheet">
          <h3>解除归档</h3>
          <label>恢复原因<input v-model.trim="restoreReason" maxlength="1000" required></label>
          <button class="primary" :disabled="busy || !restoreReason" @click="restore">确认恢复</button>
        </div>
      </div>
    </template>

    <div class="sheet">
      <h3>审计记录</h3>
      <div class="row controls">
        <label>对象类型<input v-model.trim="filters.objectType" placeholder="如 APPEAL / TASK / REPORT"></label>
        <label>动作<input v-model.trim="filters.action" placeholder="如 APPEAL_CREATED"></label>
        <label>开始时间<input v-model="filters.from" type="datetime-local"></label>
        <label>结束时间<input v-model="filters.to" type="datetime-local"></label>
        <button class="secondary" :disabled="busy" @click="void run(() => loadAudit(1))">查询</button>
      </div>
      <p v-if="page && !page.items.length" class="notice">暂无匹配的审计记录。</p>
      <div v-for="e in page?.items || []" :key="e.id" class="detail">
        <div class="row">
          <strong>{{ e.action }}</strong>
          <span>{{ e.createdAt }} · {{ e.operatorName }} · {{ e.objectType }} #{{ e.objectId }}</span>
          <span v-if="e.reason"> · {{ e.reason }}</span>
        </div>
        <details>
          <summary>变更前后值</summary>
          <pre>{{ pretty(e.beforeJson) }}</pre>
          <pre>{{ pretty(e.afterJson) }}</pre>
        </details>
      </div>
      <div class="row">
        <button v-if="pageNum > 1" class="link" :disabled="busy" @click="void run(() => loadAudit(pageNum - 1))">上一页</button>
        <button v-if="page?.hasMore" class="link" :disabled="busy" @click="void run(() => loadAudit(pageNum + 1))">下一页</button>
      </div>
    </div>
  </dialog>
</template>
