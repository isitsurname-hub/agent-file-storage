<script setup lang="ts">
import { ref } from 'vue'
import { changeSession, fatal, notice, ready, restore, space, user } from './session'
import { message } from './api'
import { section, sections } from './router'
import { size } from './components/format'
import Icon from './components/Icon.vue'
import AuthPage from './pages/AuthPage.vue'
import FilesPage from './pages/FilesPage.vue'
import TokensPage from './pages/TokensPage.vue'
import HistoryPage from './pages/HistoryPage.vue'
import './style.css'

const leaving = ref(false)
async function logout() {
  leaving.value = true
  try {
    await changeSession()
    history.replaceState(null, '', '/')
    section.value = sections[0]
  } catch (e) {
    await restore('Не удалось подтвердить выход. ' + message(e))
  } finally { leaving.value = false }
}
restore()
</script>

<template>
  <div v-if="!ready" class="center">
    <div v-if="fatal"><p role="alert">{{ fatal }}</p><button @click="restore()">Повторить</button></div>
    <p v-else role="status">Проверяем сессию…</p>
  </div>
  <AuthPage v-else-if="!user || !space" />
  <div v-else class="shell">
    <aside>
      <div class="brand"><Icon name="cloud" />Хранилище</div>
      <nav>
        <a v-for="item in sections" :key="item.id" :href="'#' + item.id" :aria-current="item.id === section.id ? 'page' : undefined">
          <Icon :name="item.icon" />{{ item.title }}
        </a>
      </nav>
      <div class="quota">
        <strong>Занято места</strong>
        <progress :max="Number(space.quotaBytes)" :value="Number(space.usedBytes)" aria-label="Занято места" />
        {{ size(space.usedBytes) }} из {{ size(space.quotaBytes) }}
      </div>
      <div class="account">
        <span>{{ user.login[0].toUpperCase() }}</span><strong>{{ user.login }}</strong>
        <button class="plain" title="Выйти" aria-label="Выйти" :disabled="leaving" @click="logout"><Icon name="exit" /></button>
      </div>
    </aside>
    <main>
      <p v-if="notice" role="status">{{ notice }} <button class="plain" aria-label="Скрыть" @click="notice = ''">✕</button></p>
      <FilesPage v-if="section.id === 'files'" />
      <TokensPage v-else-if="section.id === 'tokens'" />
      <HistoryPage v-else />
    </main>
  </div>
</template>
