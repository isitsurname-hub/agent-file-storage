<script setup lang="ts">
import { computed, watch } from 'vue'
import { folders } from './folders'
import Breadcrumbs from '../../components/Breadcrumbs.vue'
import Icon from '../../components/Icon.vue'
import type { Folder } from '../../api'
const props = defineProps<{ exclude?: string; allowRoot?: boolean; disabled?: boolean }>()
const emit = defineEmits<{ select: [folder?: Folder] }>()
const { trail, current, items, next, loading, problem, load } = folders()
const dirs = computed(() => items.value.filter(item => item.kind === 'D' && item.id !== props.exclude))
watch([current,loading,problem], () => {
  emit('select', !loading.value && !problem.value && (props.allowRoot || trail.value.length > 1) ? current.value : undefined)
})
load()
</script>
<template>
  <div class="picker">
    <Breadcrumbs :trail="trail" :disabled="loading || disabled" @jump="load($event)" />
    <p v-if="problem" role="alert">{{ problem }}</p>
    <button v-for="dir in dirs" :key="dir.id" class="plain" :disabled="loading || disabled" @click="load([...trail, dir])"><Icon name="folder" />{{ dir.name }}</button>
    <small v-if="loading">Загрузка…</small>
    <small v-else-if="!dirs.length && !next">{{ !allowRoot && trail.length === 1 ? 'Сначала создайте папку в разделе «Мои файлы».' : 'Нет доступных подпапок' }}</small>
    <button v-if="next" :disabled="loading || disabled" @click="load(trail,true)">Загрузить ещё</button>
  </div>
</template>
