<script setup lang="ts">
import { ref } from 'vue'
import { message, request } from '../api'
import { changeSession, notice } from '../session'
import Icon from '../components/Icon.vue'

const register = ref(false)
const login = ref('')
const password = ref('')
const error = ref('')
const busy = ref(false)
function toggle() {
  register.value = !register.value
  error.value = password.value = notice.value = ''
}
async function submit() {
  if (busy.value) return
  const length = [...password.value].length
  if (length < 15 || length > 128) {
    error.value = 'Пароль должен содержать от 15 до 128 символов.'
    return
  }
  busy.value = true
  error.value = notice.value = ''
  const body = { login: login.value, password: password.value }
  password.value = ''
  try {
    if (register.value) {
      await request('users', { method: 'POST', body })
      toggle()
      notice.value = 'Аккаунт создан. Введите пароль для входа.'
    } else await changeSession(body)
  } catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
</script>

<template>
  <div class="center">
    <form class="auth" @submit.prevent="submit">
      <div class="brand"><Icon name="cloud" />Хранилище</div>
      <h1>{{ register ? 'Регистрация' : 'Вход в хранилище' }}</h1>
      <p v-if="notice" role="status">{{ notice }}</p><p v-if="error" role="alert">{{ error }}</p>
      <label>Логин<input v-model="login" required autocomplete="username" pattern="[A-Za-z0-9_]{3,48}" :disabled="busy" />
        <small>3–48 символов, латинские буквы, цифры и _</small>
      </label>
      <label>Пароль<input v-model="password" type="password" required :autocomplete="register ? 'new-password' : 'current-password'" :disabled="busy" />
        <small>От 15 до 128 символов</small>
      </label>
      <button class="primary" :disabled="busy">{{ busy ? 'Подождите…' : register ? 'Зарегистрироваться' : 'Войти' }}</button>
      <button type="button" class="link" :disabled="busy" @click="toggle">{{ register ? 'Вернуться ко входу' : 'Создать аккаунт' }}</button>
    </form>
  </div>
</template>
