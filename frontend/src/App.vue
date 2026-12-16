<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError, login, logout, register, resume, type Account } from './auth'
import './style.css'
import AccountAdmin from './AccountAdmin.vue'
import CourseWorkspace from './CourseWorkspace.vue'

const user = ref<Account | null>(null)
const busy = ref(false)
const loading = ref(true)
const signup = ref(false)
const username = ref('')
const password = ref('')
const confirmation = ref('')
const error = ref('')
const notice = ref('')
const roles = { STUDENT: '学生', TEACHER: '教师', ADMIN: '管理员' }

function resetForm() {
  password.value = ''
  confirmation.value = ''
  error.value = ''
  notice.value = ''
}

function switchMode(mode: boolean) {
  resetForm()
  signup.value = mode
}

function showFailure(reason: unknown) {
  error.value = reason instanceof ApiError ? reason.message : '连接失败，请检查网络后重试'
}

onMounted(async () => {
  try {
    user.value = await resume()
  } catch (reason) {
    showFailure(reason)
  } finally {
    loading.value = false
  }
})

async function submit() {
  if (busy.value) return
  notice.value = ''
  error.value = ''
  username.value = username.value.trim()
  if (!username.value || !password.value.trim()) {
    error.value = '请填写用户名和密码'
    return
  }
  if (signup.value && password.value !== confirmation.value) {
    error.value = '两次密码不一致'
    return
  }
  busy.value = true
  try {
    if (signup.value) {
      const account = await register(username.value, password.value, confirmation.value)
      username.value = account.username
      switchMode(false)
      notice.value = '注册成功，请用刚才的密码登录'
    } else {
      user.value = await login(username.value, password.value)
    }
  } catch (reason) {
    showFailure(reason)
  } finally {
    password.value = ''
    confirmation.value = ''
    busy.value = false
  }
}

function signOut() {
  void logout()
  user.value = null
  username.value = ''
  switchMode(false)
  notice.value = '已退出登录'
}

function expired() {
  user.value = null
  switchMode(false)
  error.value = '登录已失效，请重新登录'
}
</script>

<template>
  <header>
    <div class="brand">
      <svg viewBox="0 0 40 40" width="35" height="35" fill="none" aria-hidden="true">
        <rect width="40" height="40" rx="12" fill="#165b50"/>
        <path d="M6 21h7l4-10 6 18 4-8h7" stroke="#c5f9ce" stroke-width="3" stroke-linejoin="round"/>
      </svg>
      TeamPulse
    </div>
    <span v-if="!user">课程项目协作平台</span>
    <button v-else class="link" @click="signOut">退出登录</button>
  </header>
  <main v-if="loading" role="status">正在确认登录状态…</main>
  <main v-else-if="user" class="overview">
    <p class="eyebrow">{{ roles[user.role] }} · {{ user.username }}</p>
    <h1>进度总览</h1>
    <AccountAdmin v-if="user.role === 'ADMIN'" :operator="user" @expired="expired" />
    <CourseWorkspace v-else :teacher="user.role === 'TEACHER'" :account-id="user.id" @expired="expired" />
  </main>
  <main v-else class="access">
    <section class="intro">
      <p class="eyebrow">课程小组项目</p>
      <h1>看清进度，<br>看见每一份贡献。</h1>
      <p class="description">与小组一起安排任务、记录工作、复核成果。</p>
      <svg viewBox="0 0 440 156" class="chart" aria-hidden="true">
        <path v-for="n in 8" :key="n" :d="'M' + (n*55-37) + ' 4v148'" stroke="#bbd4c9" stroke-dasharray="3 6"/>
        <path d="M18 31h114q18 0 18 18v12q0 18 18 18h110q18 0 18 18v12q0 18 18 18h89"
          fill="none" stroke="#6c978c" stroke-width="2"/>
        <rect x="18" y="18" width="106" height="26" rx="13" fill="#165b50"/>
        <rect x="162" y="66" width="116" height="26" rx="13" fill="#61ad8f"/>
        <rect x="308" y="114" width="95" height="26" rx="13" fill="#e7b75a"/>
        <path d="m31 31 4 4 8-9m132 53 4 4 8-9" stroke="white" fill="none" stroke-width="2.5"/>
        <circle cx="323" cy="127" r="5" fill="#754413"/>
      </svg>
    </section>
    <section class="panel">
      <h2>{{ signup ? '注册学生账号' : '账号登录' }}</h2>
      <p>{{ signup ? '教师和管理员身份由授权管理员分配。' : '登录后进入你的进度总览。' }}</p>
      <form @submit.prevent="submit">
        <fieldset :disabled="busy">
          <label>用户名
            <input v-model="username" name="username" autocomplete="username" placeholder="请输入用户名" required>
          </label>
          <label>密码
            <input v-model="password" name="password" type="password"
              :autocomplete="signup ? 'new-password' : 'current-password'" placeholder="请输入密码" required>
          </label>
          <label v-if="signup">确认密码
            <input v-model="confirmation" name="confirmPassword" type="password"
              autocomplete="new-password" placeholder="请再次输入密码" required>
          </label>
          <p v-if="error" class="error" role="alert">{{ error }}</p>
          <p v-if="notice" class="notice" role="status">{{ notice }}</p>
          <button class="primary" type="submit">{{ busy ? '处理中…' : signup ? '注册' : '登录' }}</button>
        </fieldset>
      </form>
      <p class="alternate">
        {{ signup ? '已有账号？' : '还没有账号？' }}
        <button class="link" :disabled="busy" @click="switchMode(!signup)">{{ signup ? '返回登录' : '去注册' }}</button>
      </p>
    </section>
  </main>
</template>
