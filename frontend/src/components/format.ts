export function size(bytes: string | number | null) {
  if (bytes === null) return '—'
  const value = Number(bytes)
  const unit = Math.min(3, Math.floor(Math.log(Math.max(1, value)) / Math.log(1024)))
  return (value / 1024 ** unit).toLocaleString('ru', { maximumFractionDigits: 2 }) + ' ' + ['Б','КиБ','МиБ','ГиБ'][unit]
}
const formatter = new Intl.DateTimeFormat('ru', { dateStyle: 'medium', timeStyle: 'medium' })
export const date = (value: string) => formatter.format(new Date(value))
export const modeName = (mode: string) => mode === 'READ' ? 'Чтение' : 'Чтение и запись'
