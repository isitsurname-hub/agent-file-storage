import { computed, ref, shallowRef } from 'vue'
import { children, message, type Entry, type Folder } from '../../api'
import { space } from '../../session'

export function folders() {
  const trail = ref<Folder[]>([{ id: space.value!.rootId, name: 'Мои файлы' }])
  const current = computed(() => trail.value[trail.value.length - 1])
  const items = shallowRef<Entry[]>([])
  const next = ref<string | null>(null)
  const loading = ref(false)
  const problem = ref('')
  async function load(path = trail.value, more = false) {
    if (loading.value) return
    loading.value = true
    problem.value = ''
    try {
      const result = await children(path[path.length - 1].id, more && next.value || undefined)
      trail.value = path
      items.value = more ? [...items.value, ...result.items] : result.items
      next.value = result.next
    } catch (e) { problem.value = message(e) }
    finally { loading.value = false }
  }
  return { trail, current, items, next, loading, problem, load }
}
