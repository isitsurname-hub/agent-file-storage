<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { ApiError, message, request, stat, type Entry } from '../api'
import { quota } from '../session'
import { date, size } from '../components/format'
import Icon from '../components/Icon.vue'
import Dialog from '../components/Dialog.vue'
import Breadcrumbs from '../components/Breadcrumbs.vue'
import { folders } from '../features/tree/folders'
import { download, upload } from '../features/transfer/files'
import MoveDialog from '../features/move/MoveDialog.vue'
import IssueDialog from '../features/tokens/IssueDialog.vue'

const { trail, current, items, next, loading, problem, load } = folders()
const titles = { mkdir:'Новая папка', rename:'Переименование', replace:'Заменить файл?', remove:'Удалить объект?' }
type Action = keyof typeof titles | 'move' | 'issue'
const dialog = ref<Action>()
const target = ref<Entry>()
const name = ref('')
const file = ref<File>()
const failure = ref('')
const status = ref('')
const working = ref('')
const locked = computed(() => !!working.value || loading.value)
const transfer = ref<AbortController>()
const picker = ref<HTMLInputElement>()
const rows = computed(() => [...items.value].sort((a,b) => a.kind === b.kind ? 0 : a.kind === 'D' ? -1 : 1))
onBeforeUnmount(() => transfer.value?.abort())

function open(action?: Action, item?: Entry) {
  dialog.value = action
  target.value = item
  failure.value = status.value = ''
  name.value = item?.name ?? ''
  file.value = undefined
}
async function refresh() {
  open()
  await Promise.all([load(), quota().catch(e => { failure.value = message(e) })])
}
async function done(text: string) {
  await refresh()
  status.value = text
}
async function run(label: string, operation: () => Promise<void>) {
  if (locked.value) return
  working.value = label
  failure.value = status.value = ''
  try { await operation() }
  catch (e) {
    failure.value = message(e)
    if (transfer.value || e instanceof ApiError && ['UNKNOWN_COMMIT','NOT_FOUND'].includes(e.code)) {
      await Promise.allSettled([load(), quota()])
    }
  } finally { transfer.value = undefined; working.value = '' }
}
function selectFile(event: Event) {
  const input = event.target as HTMLInputElement
  const chosen = input.files?.[0]
  input.value = ''
  if (chosen) run('Загружаем файл…', async () => {
    transfer.value = new AbortController()
    await upload(current.value.id, chosen, transfer.value.signal)
    await done('Файл загружен.')
  })
}
function save(item: Entry) {
  run('Скачиваем файл…', async () => {
    transfer.value = new AbortController()
    await download(item, transfer.value.signal)
    status.value = 'Файл передан браузеру.'
  })
}
function confirm() {
  run('Выполняем операцию…', async () => {
    const item = target.value
    if (dialog.value === 'mkdir') {
      await request('folders/' + current.value.id + '/children', {method:'POST', body:{name:name.value}})
      await done('Папка создана.')
    } else if (item && dialog.value === 'rename') {
      await request('nodes/' + item.id, {method:'PATCH', body:{name:name.value}})
      await done('Имя изменено.')
    } else if (item && dialog.value === 'remove') {
      await request('nodes/' + item.id, {method:'DELETE'})
      await done('Объект удалён.')
    } else if (item && dialog.value === 'replace' && file.value) {
      transfer.value = new AbortController()
      try {
        await upload(current.value.id, file.value, transfer.value.signal, item)
      } catch (e) {
        if (!(e instanceof ApiError && [412,428].includes(e.status))) throw e
        file.value = undefined
        const fresh = await stat(item.id)
        target.value = fresh.node
        await load()
        failure.value = 'Редакция изменилась. Проверьте текущий файл, выберите замену и подтвердите заново.'
        return
      }
      await done('Содержимое файла заменено.')
    }
  })
}
refresh()
</script>
<template>
  <header>
    <h1>Мои файлы</h1>
    <input ref="picker" hidden type="file" aria-label="Загрузить файл" @change="selectFile" />
    <button class="primary" :disabled="locked" @click="picker?.click()"><Icon name="upload" />Загрузить</button>
    <button :disabled="locked" @click="open('mkdir')"><Icon name="plus" />Новая папка</button>
    <button :disabled="locked" aria-label="Обновить" title="Обновить" @click="refresh"><Icon name="refresh" /></button>
  </header>
  <Breadcrumbs v-if="trail.length > 1" :trail="trail" :disabled="locked" @jump="open(); load($event)" />
  <p v-if="problem || (failure && !dialog)" role="alert">{{ problem || failure }}</p>
  <p v-if="locked && !dialog" role="status">{{ working || 'Загрузка…' }}
    <button v-if="transfer" @click="transfer.abort()">Остановить</button>
  </p>
  <p v-else-if="status" role="status">{{ status }}</p>
  <div class="table"><table class="files">
    <thead><tr><th>Название</th><th>Размер</th><th>Изменено</th><th>Действия</th></tr></thead>
    <tbody><tr v-for="item in rows" :key="item.id">
      <td>
        <button class="plain filename" :class="{file:item.kind==='F'}" :disabled="locked" @click="open(); item.kind==='D' ? load([...trail,item]) : save(item)">
          <Icon :name="item.kind==='D' ? 'folder' : 'file'" />{{ item.name }}
        </button>
      </td>
      <td>{{ size(item.bytes) }}</td><td>{{ date(item.modifiedAt) }}</td>
      <td><div class="tools">
        <template v-if="item.kind==='F'">
          <button title="Скачать" aria-label="Скачать" :disabled="locked" @click="save(item)"><Icon name="download" /></button>
          <button title="Заменить" aria-label="Заменить" :disabled="locked" @click="open('replace', item)"><Icon name="upload" /></button>
        </template>
        <button v-else title="Создать токен" aria-label="Создать токен" :disabled="locked" @click="open('issue',item)"><Icon name="key" /></button>
        <button title="Переименовать" aria-label="Переименовать" :disabled="locked" @click="open('rename',item)"><Icon name="edit" /></button>
        <button title="Переместить" aria-label="Переместить" :disabled="locked" @click="open('move',item)"><Icon name="move" /></button>
        <button title="Удалить" aria-label="Удалить" :disabled="locked" @click="open('remove',item)"><Icon name="trash" /></button>
      </div></td>
    </tr></tbody>
  </table>
  <div v-if="!items.length && !locked && !problem" class="empty">
    <Icon name="folder" /><h2>Папка пуста</h2>Загрузите файл или создайте папку.
  </div></div>
  <button v-if="next" :disabled="locked" @click="load(trail,true)">Загрузить ещё</button>

  <MoveDialog v-if="dialog==='move' && target" :source="target" :parent="current.id" @close="open()" @done="done('Объект перемещён.')" />
  <IssueDialog v-else-if="dialog==='issue'" :folder="target" @close="open()" />
  <Dialog v-else-if="dialog && dialog !== 'move'" :title="titles[dialog]" :busy="locked" :error="failure" @close="open()">
    <form v-if="dialog==='mkdir' || dialog==='rename'" id="name" @submit.prevent="confirm">
      <label>Название<input v-model="name" autofocus required :disabled="locked" /></label>
      <small>До 120 символов, без разделителей пути, «.» и «..».</small>
    </form>
    <template v-else-if="dialog==='replace' && target">
      <p><b>{{ target.name }}</b> · редакция {{ target.revision }} · {{ size(target.bytes) }}</p>
      <p>Прежнее содержимое будет потеряно. Имя файла сохранится.</p>
      <label>Новый файл<input :key="target.etag ?? ''" type="file" :disabled="locked" @change="file=($event.target as HTMLInputElement).files?.[0]" /></label>
    </template>
    <template v-else-if="target">
      <p>Удалить «{{ target.name }}» без возможности восстановления?</p>
      <p v-if="target.kind==='D'" class="warning">Удалить можно только пустую папку. Все выданные для неё токены перестанут действовать.</p>
    </template>
    <p v-if="working" role="status">{{ working }}</p>
    <template #actions>
      <button v-if="transfer" @click="transfer.abort()">Остановить</button>
      <button v-else-if="dialog==='remove'" class="danger" :disabled="locked" @click="confirm">Удалить</button>
      <button v-else-if="dialog==='replace'" class="primary" :disabled="locked || !file" @click="confirm">Заменить</button>
      <button v-else class="primary" form="name" :disabled="locked || !name.trim()">{{ dialog==='mkdir' ? 'Создать' : 'Сохранить' }}</button>
    </template>
  </Dialog>
</template>
