export interface Account {
  id: number
  username: string
  role: 'STUDENT' | 'TEACHER' | 'ADMIN'
}

type Login = { token: string, user: Account }
const storageKey = 'teampulse.session'

export class ApiError extends Error {
  constructor(readonly status: number, message: string, readonly code?: string, readonly data?: unknown) {
    super(message)
  }
}

export async function request<T>(path: string, method = 'GET', data?: unknown, authenticated = true): Promise<T> {
  const headers = new Headers()
  const token = authenticated ? sessionStorage.getItem(storageKey) : null
  if (token) headers.set('Authorization', 'Bearer ' + token)
  if (data !== undefined) headers.set('Content-Type', 'application/json')
  const response = await fetch('/api' + path, {
    method, headers, body: data !== undefined ? JSON.stringify(data) : undefined,
    signal: AbortSignal.timeout(12000),
  })
  if (authenticated && response.status === 401 && token && sessionStorage.getItem(storageKey) === token) {
    clearSession()
  }
  const result = await response.json().catch(() => null)
  if (!response.ok || result?.code !== 'OK') {
    throw new ApiError(response.status, result?.message || '服务暂时不可用，请稍后再试', result?.code, result?.data)
  }
  return result.data as T
}

export async function upload<T>(path: string, form: FormData): Promise<T> {
  const headers = new Headers()
  const token = sessionStorage.getItem(storageKey)
  if (token) headers.set('Authorization', 'Bearer ' + token)
  const response = await fetch('/api' + path, {
    method: 'POST', headers, body: form,
    signal: AbortSignal.timeout(20000),
  })
  if (response.status === 401 && token && sessionStorage.getItem(storageKey) === token) {
    clearSession()
  }
  const result = await response.json().catch(() => null)
  if (!response.ok || result?.code !== 'OK') {
    throw new ApiError(response.status, result?.message || '文件上传失败，请稍后再试', result?.code, result?.data)
  }
  return result.data as T
}

export async function downloadFile(path: string, fallbackName: string): Promise<void> {
  const headers = new Headers()
  const token = sessionStorage.getItem(storageKey)
  if (token) headers.set('Authorization', 'Bearer ' + token)
  const response = await fetch('/api' + path, { headers, signal: AbortSignal.timeout(20000) })
  if (response.status === 401 && token && sessionStorage.getItem(storageKey) === token) {
    clearSession()
  }
  if (!response.ok) {
    const err = await response.json().catch(() => null)
    throw new ApiError(response.status, err?.message || '下载失败，请检查权限后重试')
  }
  const blob = await response.blob()
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fallbackName || 'evidence'
  document.body.appendChild(link)
  link.click()
  link.remove()
  URL.revokeObjectURL(url)
}

export function clearSession() {
  sessionStorage.removeItem(storageKey)
}

export function register(username: string, password: string, confirmPassword: string) {
  return request<Account>('/auth/register', 'POST', { username, password, confirmPassword }, false)
}

export async function login(username: string, password: string) {
  const result = await request<Login>('/auth/login', 'POST', { username, password }, false)
  sessionStorage.setItem(storageKey, result.token)
  return result.user
}

export async function resume() {
  return sessionStorage.getItem(storageKey) ? request<Account>('/auth/me') : null
}

export function logout() {
  const notification = request('/auth/logout', 'POST')
  clearSession()
  return notification.catch(() => undefined)
}
