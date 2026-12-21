<script setup lang="ts">
import { ref } from 'vue'
import { message, request, stat, type Grant } from '../api'
import { date, modeName } from '../components/format'
import Icon from '../components/Icon.vue'
import Dialog from '../components/Dialog.vue'
import IssueDialog from '../features/tokens/IssueDialog.vue'
import { useList } from '../features/history/list'

const states = { ACTIVE:'Активен', REVOKED:'Отозван', EXPIRED:'Истёк', ROOT_GONE:'Папка удалена', RESTORE:'Закрыт при восстановлении' }
const { items, next, busy, error, load } = useList<Grant>('tokens')
const paths = ref<Record<string,string>>({})
const issue = ref(false)
const selected = ref<Grant>()
const saving = ref(false)
const failure = ref('')
const status = ref('')
async function refresh(more = false) {
  if (!more) paths.value = {}
  await load(more)
  const map = paths.value
  const ids = new Set(items.value.map(t => t.rootId))
  await Promise.all([...ids].map(async id => {
    if (!id || map[id]) return
    try { map[id] = (await stat(id)).path }
    catch { map[id] = id }
  }))
}
async function revoke() {
  if (saving.value || !selected.value) return
  saving.value = true
  try {
    await request('tokens/' + selected.value.id, { method: 'DELETE' })
    selected.value = undefined
    status.value = 'Токен отозван.'
    await refresh()
  } catch (e) { failure.value = message(e) }
  finally { saving.value = false }
}
refresh()
</script>
<template>
  <header><h1>Доступ агентов</h1>
    <button class="primary" :disabled="busy" @click="issue = true; status = ''"><Icon name="plus" />Новый токен</button>
    <button title="Обновить" aria-label="Обновить" :disabled="busy" @click="refresh()"><Icon name="refresh" /></button>
  </header>
  <p>Каждый токен даёт агенту доступ по API к одной папке и её содержимому.</p>
  <p v-if="error" role="alert">{{ error }}</p><p v-if="status" role="status">{{ status }}</p>
  <div class="table"><table>
    <thead><tr><th>Токен и папка</th><th>Права</th><th>Действует до</th><th>Статус</th><th></th></tr></thead>
    <tbody><tr v-for="item in items" :key="item.id">
      <td><b>{{ item.label }}</b><small>{{ item.rootId ? paths[item.rootId] || item.rootId : 'Папка удалена' }}</small>
        <details><summary>Подробнее</summary><small>ID {{ item.id }}</small><small>Выдан {{ date(item.issuedAt) }}</small></details>
      </td>
      <td>{{ modeName(item.mode) }}</td><td>{{ date(item.expiresAt) }}</td>
      <td><span class="badge" :class="{ok:item.state==='ACTIVE'}">{{ states[item.state] }}</span></td>
      <td><button v-if="item.state==='ACTIVE'" class="dangerText" :disabled="busy" @click="selected=item; failure=''">Отозвать</button></td>
    </tr></tbody>
  </table>
  <div v-if="!items.length && !busy && !error" class="empty"><Icon name="key" /><h2>Токенов пока нет</h2>Создайте токен для доступа к папке.</div></div>
  <p v-if="busy" role="status">Загрузка…</p>
  <button v-else-if="next" @click="refresh(true)">Загрузить ещё</button>
  <IssueDialog v-if="issue" @close="issue=false" @issued="refresh()" />
  <Dialog v-if="selected" title="Отозвать токен?" :error="failure" :busy="saving" @close="selected=undefined">
    <p>«{{ selected.label }}» больше не сможет начать операцию. Уже начатое скачивание может завершиться.</p>
    <small>{{ selected.id }}</small>
    <template #actions><button class="danger" :disabled="saving" @click="revoke">{{ saving ? 'Отзываем…' : 'Отозвать' }}</button></template>
  </Dialog>
</template>
