<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ApiError, downloadFile, request, upload } from './auth'

type Evidence = {
  id: number, taskId: number, versionNo: number, submitterId: number, submitterName: string,
  title: string, summary: string, kind: 'FILE' | 'LINK', linkUrl: string | null,
  fileName: string | null, fileSize: number | null, status: 'DRAFT' | 'SUBMITTED' | 'APPROVED' | 'REJECTED',
  createdAt: string, submittedAt: string | null
}
type ReviewRecord = {
  id: number, evidenceId: number, evidenceVersion: number, action: 'SUBMIT' | 'APPROVE' | 'REJECT' | 'REOPEN',
  reviewerId: number, reviewerName: string, comment: string, qualityScore: number | null, taskRowVersion: number, createdAt: string
}

const props = defineProps<{
  projectId: number, teamId: number, taskId: number, taskStatus: string, taskRowVersion: number,
  accountId: number, canSubmit: boolean, canReview: boolean, teacher: boolean, closed: boolean
}>()
const emit = defineEmits<{ expired: [], updated: [] }>()

const evUrl = computed(() => `/projects/${props.projectId}/teams/${props.teamId}/tasks/${props.taskId}/evidences`)
const revUrl = computed(() => `/projects/${props.projectId}/teams/${props.teamId}/tasks/${props.taskId}/reviews`)

const statusLabels: Record<Evidence['status'], string> = {
  DRAFT: '待提交', SUBMITTED: '待审核', APPROVED: '已通过', REJECTED: '已退回'
}
const actionLabels: Record<ReviewRecord['action'], string> = {
  SUBMIT: '提交审核', APPROVE: '审核通过', REJECT: '退回修改', REOPEN: '发起复核'
}

const evidences = ref<Evidence[]>([])
const reviews = ref<ReviewRecord[]>([])
const busy = ref(false)
const error = ref('')
const notice = ref('')

const mode = ref<'LINK' | 'FILE'>('LINK')
const title = ref('')
const summary = ref('')
const linkUrl = ref('')
const fileInput = ref<HTMLInputElement>()
const selectedFile = ref<File | null>(null)
const submitNote = ref('')

const decisionComment = ref('')
const qualityScore = ref<number>(5)
const reopenReason = ref('')

const activeSubmitted = computed(() => evidences.value.find(e => e.status === 'SUBMITTED'))
const draftList = computed(() => evidences.value.filter(e => e.status === 'DRAFT'))
const activeSubmitterId = computed(() => {
  const target = activeSubmitted.value
  if (!target) return null
  return reviews.value.find(r => r.evidenceId === target.id && r.action === 'SUBMIT')?.reviewerId ?? null
})
const isSelfReviewBlocked = computed(() => {
  const target = activeSubmitted.value
  if (!target) return false
  return target.submitterId === props.accountId || activeSubmitterId.value === props.accountId
})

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
    evidences.value = await request<Evidence[]>(evUrl.value)
    reviews.value = await request<ReviewRecord[]>(revUrl.value)
  })
}

function onFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  selectedFile.value = input.files?.[0] || null
}

function createDraft() {
  void run(async () => {
    const reqKey = crypto.randomUUID()
    if (mode.value === 'LINK') {
      await request<Evidence>(evUrl.value + '/link', 'POST', {
        title: title.value, summary: summary.value, linkUrl: linkUrl.value, requestKey: reqKey
      })
    } else {
      if (!selectedFile.value) {
        error.value = '请选择要上传的成果文件'
        return
      }
      const fd = new FormData()
      fd.append('title', title.value)
      fd.append('summary', summary.value)
      fd.append('requestKey', reqKey)
      fd.append('file', selectedFile.value)
      await upload<Evidence>(evUrl.value + '/file', fd)
    }
    title.value = summary.value = linkUrl.value = ''
    selectedFile.value = null
    if (fileInput.value) fileInput.value.value = ''
    notice.value = '成果草稿版本已保存，可点击“提交审核”进入审核流程'
    evidences.value = await request<Evidence[]>(evUrl.value)
  })
}

function submitForReview(ev: Evidence) {
  void run(async () => {
    await request(revUrl.value + '/submit', 'POST', {
      evidenceId: ev.id, taskRowVersion: props.taskRowVersion, note: submitNote.value
    })
    submitNote.value = ''
    notice.value = `成果 v${ev.versionNo} 已提交审核`
    evidences.value = await request<Evidence[]>(evUrl.value)
    reviews.value = await request<ReviewRecord[]>(revUrl.value)
    emit('updated')
  })
}

function decide(approved: boolean) {
  const target = activeSubmitted.value
  if (!target) return
  void run(async () => {
    await request(revUrl.value + '/decision', 'POST', {
      evidenceId: target.id,
      taskRowVersion: props.taskRowVersion,
      approved,
      comment: decisionComment.value,
      qualityScore: approved ? qualityScore.value : null
    })
    decisionComment.value = ''
    notice.value = approved ? `成果 v${target.versionNo} 审核通过，任务已完成` : `成果 v${target.versionNo} 已退回修改`
    evidences.value = await request<Evidence[]>(evUrl.value)
    reviews.value = await request<ReviewRecord[]>(revUrl.value)
    emit('updated')
  })
}

function reopenReview() {
  void run(async () => {
    await request(revUrl.value + '/reopen', 'POST', {
      taskRowVersion: props.taskRowVersion, reason: reopenReason.value
    })
    reopenReason.value = ''
    notice.value = '已发起复核，任务回到待审核状态'
    evidences.value = await request<Evidence[]>(evUrl.value)
    reviews.value = await request<ReviewRecord[]>(revUrl.value)
    emit('updated')
  })
}

function download(ev: Evidence) {
  void run(async () => {
    await downloadFile(`${evUrl.value}/${ev.id}/download`, ev.fileName || `evidence-v${ev.versionNo}`)
  })
}

onMounted(load)
watch(() => [props.taskId, props.taskRowVersion], load)
</script>

<template>
  <section class="subpanel">
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>

    <form v-if="canSubmit && !closed && taskStatus !== 'CANCELLED'" class="card-form" @submit.prevent="createDraft">
      <h4>上传新成果版本（待提交草稿）</h4>
      <div class="btn-row">
        <label class="radio"><input v-model="mode" type="radio" value="LINK">外部链接</label>
        <label class="radio"><input v-model="mode" type="radio" value="FILE">本地文件</label>
      </div>
      <label>成果标题<input v-model.trim="title" required maxlength="128" placeholder="如：后端接口与测试报告"></label>
      <label>版本说明<textarea v-model.trim="summary" rows="2" required maxlength="4000"></textarea></label>
      <label v-if="mode === 'LINK'">成果链接（http/https）<input v-model.trim="linkUrl" type="url" required maxlength="512" placeholder="https://..."></label>
      <label v-else>成果文件（最大 20 MB）<input ref="fileInput" type="file" required @change="onFileChange"></label>
      <button class="primary" :disabled="busy">保存待提交版本</button>
    </form>

    <div v-if="canReview && !closed && taskStatus === 'REVIEWING' && activeSubmitted" class="card-form review-box">
      <h4>审核待审成果 · v{{ activeSubmitted.versionNo }}（{{ activeSubmitted.title }}）</h4>
      <p v-if="isSelfReviewBlocked" class="blocked">成果上传人或提交人本人不可自审，请由负责教师或其他授权审核人审核。</p>
      <template v-else>
        <label>成果质量评分（通过时填写，1～5 分）
          <select v-model.number="qualityScore">
            <option v-for="n in 5" :key="n" :value="n">{{ n }} 分</option>
          </select>
        </label>
        <label>审核意见 / 退回理由<textarea v-model.trim="decisionComment" rows="2" maxlength="500" placeholder="退回时必填具体理由"></textarea></label>
        <div class="btn-row">
          <button class="primary" type="button" :disabled="busy" @click="decide(true)">审核通过并完成</button>
          <button class="secondary danger-btn" type="button" :disabled="busy || !decisionComment.trim()" @click="decide(false)">退回修改</button>
        </div>
      </template>
    </div>

    <form v-if="teacher && !closed && taskStatus === 'DONE'" class="card-form" @submit.prevent="reopenReview">
      <h4>教师复核（已完成 → 待审核）</h4>
      <label>复核原因<input v-model.trim="reopenReason" required maxlength="255" placeholder="请说明发起复核的原因"></label>
      <button class="secondary" :disabled="busy">发起复核</button>
    </form>

    <div v-if="draftList.length && taskStatus === 'IN_PROGRESS' && canSubmit && !closed" class="meta">
      <label>提交说明（选填）<input v-model.trim="submitNote" maxlength="500" placeholder="随待提交版本一并提交给审核人"></label>
    </div>

    <h4>成果版本（{{ evidences.length }}）</h4>
    <div v-if="!evidences.length && !busy" class="empty-tip">暂无成果版本。</div>
    <article v-for="ev in evidences" :key="ev.id" class="item-box">
      <div class="item-head">
        <strong>v{{ ev.versionNo }} · {{ ev.title }}</strong>
        <span :class="['pill', ev.status.toLowerCase()]">{{ statusLabels[ev.status] }}</span>
      </div>
      <p class="pre">{{ ev.summary }}</p>
      <p class="meta">提交人：{{ ev.submitterName }} · 创建于 {{ ev.createdAt }}<span v-if="ev.submittedAt"> · 提交于 {{ ev.submittedAt }}</span></p>
      <div class="btn-row">
        <a v-if="ev.kind === 'LINK' && ev.linkUrl" :href="ev.linkUrl" target="_blank" rel="noopener noreferrer" class="link">打开外部链接</a>
        <button v-if="ev.kind === 'FILE'" class="link" type="button" :disabled="busy" @click="download(ev)">下载文件（{{ ev.fileName }}）</button>
        <button v-if="ev.status === 'DRAFT' && taskStatus === 'IN_PROGRESS' && canSubmit && !closed"
          class="primary" type="button" :disabled="busy" @click="submitForReview(ev)">提交此版本审核</button>
      </div>
    </article>

    <h4>审核历史（{{ reviews.length }}）</h4>
    <div v-if="!reviews.length" class="empty-tip">暂无审核记录。</div>
    <ol v-else class="timeline">
      <li v-for="r in reviews" :key="r.id">
        <strong>{{ actionLabels[r.action] }} · v{{ r.evidenceVersion }}<span v-if="r.qualityScore"> · 质量 {{ r.qualityScore }}/5</span></strong>
        <p>{{ r.reviewerName }} · {{ r.createdAt }}</p>
        <span v-if="r.comment">{{ r.comment }}</span>
      </li>
    </ol>
  </section>
</template>
