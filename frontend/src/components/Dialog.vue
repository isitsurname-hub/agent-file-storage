<script setup lang="ts">
import { onMounted, ref } from 'vue'
defineProps<{ title: string; busy?: boolean; error?: string }>()
defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement>()
onMounted(() => dialog.value?.showModal())
</script>

<template>
  <dialog ref="dialog" :aria-label="title" @cancel.prevent="!busy && $emit('close')">
    <header><h2>{{ title }}</h2><button class="plain" aria-label="Закрыть" :disabled="busy" @click="$emit('close')">✕</button></header>
    <p v-if="error" role="alert">{{ error }}</p>
    <slot />
    <footer><button :disabled="busy" @click="$emit('close')"><slot name="cancel">Отмена</slot></button>
      <slot name="actions" />
    </footer>
  </dialog>
</template>
