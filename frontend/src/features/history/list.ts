import { ref, shallowRef } from 'vue'
import { message, page, type Cursor } from '../../api'

export function useList<T>(path: 'history' | 'tokens') {
  const items = shallowRef<T[]>([])
  const next = ref<Cursor>()
  const error = ref('')
  const busy = ref(false)
  async function load(more = false) {
    if (busy.value) return
    error.value = ''
    busy.value = true
    try {
      const result = await page<T>(path, more ? next.value : undefined)
      items.value = more ? [...items.value, ...result.items] : result.items
      next.value = result.next ?? undefined
    } catch (e) { error.value = message(e) }
    finally { busy.value = false }
  }
  return { items, next, error, busy, load }
}
