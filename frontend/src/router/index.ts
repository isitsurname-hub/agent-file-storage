import { ref } from 'vue'
export const sections = [
  { id: 'files', title: 'Мои файлы', icon: 'folder' },
  { id: 'tokens', title: 'Доступ агентов', icon: 'key' },
  { id: 'history', title: 'История', icon: 'clock' }
] as const
const current = () => sections.find(item => '#' + item.id === location.hash) ?? sections[0]
export const section = ref(current())
window.addEventListener('hashchange', () => { section.value = current() })
