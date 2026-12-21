<script setup lang="ts">
import { ref } from 'vue'
import { ApiError, message, page, request, stat, type Entry, type Folder, type Grant, type Preview, type Cursor } from '../../api'
import { date, modeName } from '../../components/format'
import Dialog from '../../components/Dialog.vue'
import FolderPicker from '../tree/FolderPicker.vue'

const props = defineProps<{ source: Entry; parent: string }>()
const emit = defineEmits<{ close: []; done: [] }>()
const dest = ref<Folder>()
const preview = ref<Preview>()
const from = ref('')
const to = ref('')
const changed = ref(false)
const busy = ref(false)
const error = ref('')
const labels = ref<Record<string,string>>({})
const groups = { gained: 'Получат доступ', lost: 'Потеряют доступ', following: 'Следуют за папкой' }
const base = 'nodes/' + props.source.id

async function show(plan: Preview, target: string) {
  // Keep the picker unmounted while updating an existing preview.
  const [a,b] = await Promise.all([stat(props.source.id), stat(target)])
  from.value = a.path
  to.value = b.path || 'Мои файлы'
  const ids = new Set([...plan.gained, ...plan.lost, ...plan.following])
  const names: Record<string,string> = {}
  let cursor: Cursor | undefined
  while (ids.size) {
    const list = await page<Grant>('tokens', cursor)
    for (const token of list.items) {
      if (ids.delete(token.id)) names[token.id] = token.label + ' · ' + modeName(token.mode)
    }
    if (!list.next) break
    cursor = list.next
  }
  labels.value = names
  preview.value = plan
}

async function submit() {
  if (!dest.value || busy.value) return
  const parentId = dest.value.id
  busy.value = true
  error.value = ''
  try {
    if (!preview.value) {
      changed.value = false
      await show(await request<Preview>(base + '/move-preview', {method:'POST', body:{parentId}}), parentId)
      return
    }
    try {
      await request(base + '/move', {method:'POST', body:{previewId: preview.value.previewId}})
      emit('done')
    } catch (e) {
      if (!(e instanceof ApiError && e.code === 'PREVIEW_CHANGED' && e.preview)) throw e
      changed.value = true
      await show(e.preview, parentId)
    }
  } catch (e) {
    preview.value = undefined
    error.value = message(e)
  }
  finally { busy.value = false }
}
</script>
<template>
  <Dialog title="Перемещение" :busy="busy" :error="error" @close="emit('close')">
    <template v-if="preview">
      <p v-if="changed" role="alert">Условия изменились. Проверьте путь и доступ ещё раз.</p>
      <p>Объект <b>{{ from }}</b></p><p>Куда <b>{{ to }}</b></p>
      <section v-for="(label,key) in groups" :key="key">
        <strong>{{ label }} · {{ preview[key].length }}</strong>
        <div v-for="id in preview[key]" :key="id">{{ labels[id] }} <small>{{ id }}</small></div>
      </section>
      <small>Подтверждение действует до {{ date(preview.expiresAt) }}</small>
    </template>
    <template v-else>
      <p>Выберите папку для «{{ source.name }}»</p>
      <FolderPicker allow-root :exclude="source.id" :disabled="busy" @select="dest = $event" />
    </template>
    <template #actions>
      <button class="primary" :disabled="busy || !dest || dest.id === parent" @click="submit">
        {{ busy ? 'Проверяем…' : !preview ? 'Проверить доступ' : changed ? 'Подтвердить заново' : 'Переместить' }}
      </button>
    </template>
  </Dialog>
</template>
