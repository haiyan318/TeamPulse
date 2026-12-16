export interface Account {
  id: number
  username: string
  role: 'STUDENT' | 'TEACHER' | 'ADMIN'
}

type Login = { token: string, user: Account }
const storageKey = 'teampulse.session'

export class ApiError extends Error {
  constructor(readonly status: number, message: string) {
    super(message)
  }
}

export async function request<T>(path: string, method = 'GET', data?: unknown, authenticated = true): Promise<T> {
  const headers = new Headers()
  const token = authenticated ? sessionStorage.getItem(storageKey) : null
  if (token) headers.set('Authorization', 'Bearer ' + token)
  if (data) headers.set('Content-Type', 'application/json')
  const response = await fetch('/api' + path, {
    method, headers, body: data ? JSON.stringify(data) : undefined,
    signal: AbortSignal.timeout(12000),
  })
  if (authenticated && response.status === 401 && token && sessionStorage.getItem(storageKey) === token) {
    clearSession()
  }
  const result = await response.json().catch(() => null)
  if (!response.ok || result?.code !== 'OK') {
    throw new ApiError(response.status, result?.message || '服务暂时不可用，请稍后再试')
  }
  return result.data as T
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
