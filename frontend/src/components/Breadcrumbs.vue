<script setup lang="ts">
import type { Folder } from '../api'
defineProps<{ trail: Folder[]; disabled?: boolean }>()
defineEmits<{ jump: [path: Folder[]] }>()
</script>
<template>
  <div class="crumbs" aria-label="Путь">
    <template v-for="(part,i) in trail" :key="part.id">
      <span v-if="i">›</span>
      <button class="link" :disabled="disabled" @click="$emit('jump',trail.slice(0,i+1))">{{ part.name }}</button>
    </template>
  </div>
</template>
