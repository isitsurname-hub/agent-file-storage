<script setup lang="ts">
import type { Audit } from '../api'
import { date, size } from '../components/format'
import Icon from '../components/Icon.vue'
import { useList } from '../features/history/list'

const actions: Record<string,string> = {
  REGISTER:'Регистрация', MKDIR:'Создание папки', CREATE:'Загрузка файла', REPLACE:'Замена файла',
  DELETE:'Удаление', MOVE:'Перемещение', RENAME:'Переименование', ISSUE:'Выпуск токена',
  REVOKE:'Отзыв токена', EXPIRE:'Истечение токена', ROOT_GONE:'Закрытие доступа при удалении папки',
  RESTORE:'Закрытие доступа после восстановления', LIST:'Просмотр папки', STAT:'Сведения об объекте',
  DOWNLOAD:'Скачивание', HISTORY:'Просмотр истории', TOKENS:'Просмотр токенов'
}
const outcomes: Record<string,string> = {
  OK:'Успешно', DENIED:'Отказано', FAILED:'Ошибка', ADMITTED:'Разрешено',
  COMPLETED:'Отправлено', ABORTED:'Прервано', UNKNOWN:'Неизвестно'
}
const actors = { OWNER:'Вы', SYSTEM:'Система', TOKEN:'Агент' }
const { items, next, busy, error, load } = useList<Audit>('history')
load()
</script>
<template>
  <header><h1>История</h1><button :disabled="busy" @click="load()"><Icon name="refresh" />Обновить</button></header>
  <p>Новые события показаны первыми. Время местное.</p>
  <p v-if="error" role="alert">{{ error }}</p>
  <div class="table"><table>
    <thead><tr><th>Операция</th><th>Кто</th><th>Результат</th><th>Время</th></tr></thead>
    <tbody><tr v-for="item in items" :key="item.id">
      <td><details><summary>{{ actions[item.action] ?? item.action }}</summary>
        <small v-if="item.objectId">Объект {{ item.objectId }}</small>
        <small v-if="item.tokenId">Токен {{ item.tokenId }}</small>
        <small>Операция {{ item.opId }}</small>
        <small v-if="item.transferred !== null">Передано {{ size(item.transferred) }}</small>
        <small v-if="item.reason">Причина {{ item.reason }}</small>
      </details></td>
      <td>{{ actors[item.actor] }}</td>
      <td><span class="badge" :class="{ok:['OK','COMPLETED'].includes(item.outcome), bad:['FAILED','DENIED','ABORTED'].includes(item.outcome)}">{{ outcomes[item.outcome] }}</span></td>
      <td>{{ date(item.occurredAt) }}</td>
    </tr></tbody>
  </table><div v-if="!items.length && !busy && !error" class="empty">Событий пока нет</div></div>
  <p v-if="busy" role="status">Загрузка…</p>
  <button v-else-if="next" @click="load(true)">Загрузить ещё</button>
</template>
