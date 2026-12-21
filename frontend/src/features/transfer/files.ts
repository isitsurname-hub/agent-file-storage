import { request, ApiError, type Entry } from '../../api'

export async function upload(parent: string, file: File, signal: AbortSignal, target?: Entry) {
  if (file.size > 67108864) throw new ApiError(413, 'FILE_LIMIT')
  if (target) {
    if (!target.etag) throw new ApiError(428, 'MATCH_REQUIRED')
    return request<Entry>('files/' + target.id + '/content', {method: 'PUT', body: file, signal, match: target.etag})
  }
  return request<Entry>('folders/' + parent + '/files?' + new URLSearchParams({ name: file.name }),
    {method: 'POST', body: file, signal})
}

export async function download(file: Entry, signal: AbortSignal) {
  const blob = await request<Blob>('files/' + file.id + '/content', { binary: true, signal })
  const link = document.createElement('a')
  link.download = file.name
  link.href = URL.createObjectURL(blob)
  link.click()
  setTimeout(() => URL.revokeObjectURL(link.href), 30000)
}
