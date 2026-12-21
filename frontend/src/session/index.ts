import { ref } from 'vue'
import { ApiError, message, protect, request, reset, type User, type Workspace } from '../api'

export const user = ref<User>()
export const space = ref<Workspace>()
export const ready = ref(false)
export const notice = ref('')
export const fatal = ref('')
const channel = new BroadcastChannel('storage-session')
let version = 0

export async function quota() {
  space.value = await request<Workspace>('workspace')
}

export async function restore(info = '') {
  const current = ++version
  reset()
  ready.value = false
  user.value = space.value = undefined
  fatal.value = ''
  notice.value = info
  try {
    // Tabs share one cookie. Only one should create the next anonymous session.
    await navigator.locks.request('storage-csrf', async () => {
      if (current !== version) return
      try {
        await protect()
      } catch (e) {
        if (!(e instanceof ApiError && e.status === 401)) throw e
        await protect()
      }
    })
    if (current !== version) return
    const owner = await request<User>('session').catch(e => {
      if (!(e instanceof ApiError && e.status === 401)) throw e
    })
    if (owner) {
      await quota()
      user.value = owner
    }
    if (current === version) ready.value = true
  } catch (e) {
    if (current === version) fatal.value = message(e)
  }
}
export async function changeSession(credentials?: {login: string; password: string}) {
  await request('session', credentials ? {method: 'POST', body: credentials} : {method: 'DELETE'})
  channel.postMessage('changed')
  await restore()
}
channel.onmessage = () => restore('Сессия изменена в другой вкладке.')
window.addEventListener('session-invalid', () => {
  channel.postMessage('changed')
  restore('Сессия истекла или изменилась. Проверьте вход.')
})
window.addEventListener('pageshow', event => { if (event.persisted) restore() })
