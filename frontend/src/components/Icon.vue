<script setup lang="ts">
const paths = {
  cloud: 'M6 19a5 5 0 0 1-1-10 7 7 0 0 1 13.6 1A4.5 4.5 0 0 1 18 19Z',
  folder: 'M2 7V5a1 1 0 0 1 1-1h6l3 3h9a1 1 0 0 1 1 1v11a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1Z M2 9h20',
  file: 'M5 3h9l5 5v13H5Z M14 3v6h5 M9 13h6 M9 17h4',
  key: 'M14 14a6 6 0 1 0-4-4L2 18v4h5v-3h3v-2Z M16 8h.1',
  clock: 'M3 12a9 9 0 1 0 9-9 9 9 0 0 0-9 9 M12 7v5l4 2',
  upload: 'M12 16V3m-5 5 5-5 5 5 M4 15v5h16v-5',
  download: 'M12 3v13m-5-5 5 5 5-5 M4 16v4h16v-4',
  refresh: 'M20 10a8 8 0 1 0 0 5 M20 4v6h-6',
  plus: 'M5 12h14M12 5v14',
  exit: 'M10 4H4v16h6 M9 12h12m-5-5 5 5-5 5',
  move: 'M3 6h9M3 12h18l-5-5m5 5-5 5M3 18h9',
  edit: 'M4 16 17 3l4 4L8 20l-5 1Z M14 6l4 4',
  trash: 'M3 6h18M9 6V3h6v3m-9 0 1 15h10l1-15M10 10v7m4-7v7'
}
defineProps<{ name: keyof typeof paths }>()
</script>
<template>
  <svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path :d="paths[name]" /></svg>
</template>
