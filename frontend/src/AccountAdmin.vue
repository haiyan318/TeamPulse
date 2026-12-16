<script setup lang="ts">
import { ref } from 'vue'
import { ApiError, request, type Account } from './auth'

type Managed = Account & { status: 'ACTIVE' | 'DISABLED' }
defineProps<{ operator: Account }>()
const emit = defineEmits<{ expired: [] }>()
const query = ref('')
const selected = ref<Managed | null>(null)
const role = ref<Account['role']>('STUDENT')
const status = ref<Managed['status']>('ACTIVE')
const busy = ref(false)
const message = ref('')
const error = ref('')

function reset() {
  selected.value = null
  message.value = error.value = ''
}

async function perform(action: () => Promise<Managed>, success: string) {
  if (busy.value) return
  busy.value = true
  reset()
  try {
    const account = await action()
    selected.value = account
    role.value = account.role
    status.value = account.status
    message.value = success
  } catch (reason) {
    if (reason instanceof ApiError && reason.status === 401) emit('expired')
    else error.value = reason instanceof ApiError ? reason.message : '连接失败，请重新查询'
  } finally {
    busy.value = false
  }
}

function lookup() {
  void perform(() => request<Managed>('/admin/accounts?username=' + encodeURIComponent(query.value.trim())), '')
}

function update() {
  const account = selected.value
  if (!account || !window.confirm('确认更新「' + account.username + '」的角色和状态？')) return
  void perform(() => request<Managed>('/admin/accounts/' + account.id, 'PUT', {
    previousRole: account.role, previousStatus: account.status, role: role.value, status: status.value,
  }), '账号权限已更新')
}
</script>

<template>
  <section class="empty management">
    <h2>账号维护</h2>
    <form @submit.prevent="lookup">
      <label>目标用户名
        <input v-model="query" required :disabled="busy" @input="reset" autocomplete="off">
      </label>
      <button class="primary" :disabled="busy || !query.trim()">{{ busy ? '处理中…' : '查询账号' }}</button>
    </form>
    <template v-if="selected">
      <strong>{{ selected.username }} · 编号 {{ selected.id }}</strong>
      <p v-if="selected.id === operator.id">请由另一位管理员维护你的权限。</p>
      <form v-else @submit.prevent="update">
        <label>角色
          <select v-model="role">
            <option value="STUDENT">学生</option>
            <option value="TEACHER">教师</option>
            <option value="ADMIN">管理员</option>
          </select>
        </label>
        <label>状态
          <select v-model="status">
            <option value="ACTIVE">启用</option>
            <option value="DISABLED">停用</option>
          </select>
        </label>
        <button class="primary" :disabled="busy || (role === selected.role && status === selected.status)">保存权限</button>
      </form>
    </template>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="message" class="notice" role="status">{{ message }}</p>
  </section>
</template>
