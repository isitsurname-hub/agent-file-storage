<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
import { message, request, type Folder, type Grant } from '../../api'
import Dialog from '../../components/Dialog.vue'
import FolderPicker from '../tree/FolderPicker.vue'
import { date } from '../../components/format'

const props = defineProps<{ folder?: Folder }>()
const emit = defineEmits<{ close: []; issued: [] }>()
const selected = ref(props.folder)
const label = ref('')
const mode = ref<Grant['mode']>('READ')
const ttlSeconds = ref(86400)
const busy = ref(false)
const error = ref('')
const secret = ref('')
const expires = ref('')
const copied = ref(false)

function clear() { secret.value = '' }
function close() { clear(); emit('close') }
window.addEventListener('pagehide', clear)
window.addEventListener('popstate', close)
onBeforeUnmount(() => {
  clear()
  window.removeEventListener('pagehide', clear)
  window.removeEventListener('popstate', close)
})
async function issue() {
  if (!selected.value || busy.value || secret.value) return
  busy.value = true
  error.value = ''
  try {
    const result = await request<{token: Grant; secret: string}>('tokens', {method: 'POST', body: {
      rootId: selected.value.id, label: label.value, mode: mode.value, ttlSeconds: ttlSeconds.value
    }})
    secret.value = result.secret
    expires.value = date(result.token.expiresAt)
    emit('issued')
  } catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
async function copy() {
  try {
    await navigator.clipboard.writeText(secret.value)
    copied.value = true
  } catch { error.value = 'Выделите и скопируйте секрет вручную.' }
}
</script>

<template>
  <Dialog :title="secret ? 'Токен создан' : 'Новый токен'" :busy="busy" :error="error" @close="close">
    <template v-if="secret">
      <p>Скопируйте секрет сейчас. После закрытия окна он больше не будет доступен.</p>
      <code class="secret">{{ secret }}</code>
      <small>Действует до {{ expires }}</small>
    </template>
    <template v-else>
      <p v-if="folder">Папка <b>{{ folder.name }}</b></p>
      <template v-else>
        <p>Откройте папку, к которой нужен доступ.</p>
        <FolderPicker :disabled="busy" @select="selected = $event" />
      </template>
      <form id="grant" @submit.prevent="issue">
        <label>Название токена<input v-model="label" placeholder="Например, Аналитик" required :disabled="busy" /><small>До 64 символов</small></label>
        <div class="pair">
          <label>Права<select v-model="mode" :disabled="busy"><option value="READ">Только чтение</option><option value="READ_WRITE">Чтение и запись</option></select></label>
          <label>Срок действия<select v-model="ttlSeconds" :disabled="busy">
            <option :value="3600">1 час</option><option :value="86400">1 день</option><option :value="259200">3 дня</option><option :value="604800">7 дней</option>
          </select></label>
        </div>
      </form>
      <small>Доступ охватывает все текущие и будущие вложения и сохраняется при переносе папки.</small>
      <p v-if="mode === 'READ_WRITE'" class="warning">Агент сможет создавать папки и файлы, а также заменять содержимое файлов без сохранения прошлых версий.</p>
    </template>
    <template #cancel>{{ secret ? 'Закрыть' : 'Отмена' }}</template>
    <template #actions>
      <button v-if="secret" class="primary" @click="copy">{{ copied ? 'Скопировано' : 'Скопировать' }}</button>
      <button v-else class="primary" form="grant" :disabled="busy || !selected || !label.trim() || [...label].length > 64">{{ busy ? 'Создаём…' : 'Создать токен' }}</button>
    </template>
  </Dialog>
</template>
