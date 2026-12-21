export type User = { id: string; login: string }
export type Workspace = { rootId: string; usedBytes: string; quotaBytes: string }
export type Folder = { id: string; name: string }
export type Entry = Folder & { kind: 'D' | 'F'; modifiedAt: string; bytes: string | null; revision: string | null; etag: string | null }
export type Metadata = { node: Entry; path: string }
export type Cursor = { beforeId: string; beforeTime: string }
export type Page<T, C = Cursor> = { items: T[]; next: C | null }
export type Preview = { previewId: string; expiresAt: string; gained: string[]; lost: string[]; following: string[] }
export type Grant = {
  id: string; rootId: string | null; label: string; mode: 'READ' | 'READ_WRITE'
  issuedAt: string; expiresAt: string; state: 'ACTIVE' | 'REVOKED' | 'EXPIRED' | 'ROOT_GONE' | 'RESTORE'
}
export type Audit = {
  id: string; opId: string; occurredAt: string; actor: 'OWNER' | 'TOKEN' | 'SYSTEM'
  tokenId: string | null; action: string; objectId: string | null; outcome: string
  reason: string | null; transferred: string | null
}

const errors: Record<string, string> = {
  INVALID_INPUT: 'Проверьте введённые данные.', LOGIN_TAKEN: 'Этот логин уже занят.',
  UNAUTHORIZED: 'Неверный логин или пароль.', FORBIDDEN: 'Действие запрещено. Обновите страницу.',
  NAME_TAKEN: 'В этой папке уже есть объект с таким именем.', NOT_EMPTY: 'Сначала освободите папку.',
  NOT_FOUND: 'Объект больше недоступен. Обновите список.', CYCLE: 'Нельзя переместить папку в себя или в её подпапку.',
  QUOTA: 'Недостаточно места в хранилище.', DISK_LIMIT: 'На сервере недостаточно места.',
  FILE_LIMIT: 'Размер файла превышает 64 МиБ.', NODE_LIMIT: 'Достигнут предел числа объектов.',
  TOKEN_LIMIT: 'Достигнут предел числа токенов.', DEPTH_LIMIT: 'Превышена допустимая глубина вложения.',
  RATE_LIMIT: 'Слишком много запросов. Повторите позже.', BUSY: 'Сервер занят. Повторите позже.',
  PREVIEW_REQUIRED: 'Подтверждение устарело. Заново выберите папку.',
  TREE_CHANGED: 'Содержимое папки изменилось. Обновите список.', CHANGED: 'Объект изменился. Обновите список.',
  UNKNOWN_COMMIT: 'Результат не подтверждён. Перед повтором проверьте список и историю.',
  REVOCATION_UNCONFIRMED: 'Отзыв не подтверждён. Проверьте состояние токена.',
  UNAVAILABLE: 'Сервис временно недоступен. Проверьте результат перед повтором.',
  TIMEOUT: 'Время ожидания истекло. Проверьте результат перед повтором.'
}
export class ApiError extends Error {
  constructor(public status: number, public code: string, public preview?: Preview) {
    super(errors[code] ?? (status === 413 ? errors.FILE_LIMIT : 'Не удалось выполнить операцию. Обновите данные.'))
  }
}
export function message(e: unknown) {
  return e instanceof ApiError ? e.message : e instanceof DOMException && e.name === 'AbortError'
    ? 'Передача остановлена. Проверьте список и историю перед повтором.'
    : 'Связь с сервером прервана. Проверьте состояние и историю перед повтором.'
}

let csrf = ''
let context = new AbortController()
export function reset() {
  context.abort()
  context = new AbortController()
  csrf = ''
}

type Options = { method?: 'POST' | 'PATCH' | 'PUT' | 'DELETE'; body?: object; match?: string; signal?: AbortSignal; binary?: boolean }
export async function request<T>(path: string, options: Options = {}): Promise<T> {
  const { method, body, match, signal, binary } = options
  const headers = new Headers()
  if (method) {
    if (!csrf) throw new ApiError(403, 'FORBIDDEN')
    headers.set('X-CSRF-TOKEN', csrf)
    if (body) headers.set('Content-Type', body instanceof File ? 'application/octet-stream' : 'application/json')
    if (match) headers.set('If-Match', match)
  }
  const scope = context.signal
  const response = await fetch('/api/browser/' + path, {
    method, headers, credentials: 'same-origin', cache: 'no-store', redirect: 'error',
    body: body instanceof File ? body : JSON.stringify(body),
    signal: signal ? AbortSignal.any([scope, signal]) : scope
  })
  if (!response.ok) {
    const error = await response.json().catch(() => ({}))
    scope.throwIfAborted()
    const failure = new ApiError(response.status, error.code, error.preview)
    if ((response.status === 401 || response.status === 403) && path !== 'csrf' &&
        !(path === 'session' && (!method || method === 'POST' && response.status === 401))) {
      window.dispatchEvent(new Event('session-invalid'))
    }
    throw failure
  }
  const result = response.status === 204 ? undefined : binary ? await response.blob() : await response.json()
  scope.throwIfAborted()
  return result
}
export async function protect() {
  csrf = (await request<{ token: string }>('csrf')).token
}
export const stat = (id: string) => request<Metadata>('nodes/' + id)
export const children = (id: string, after?: string) =>
  request<Page<Entry, string>>('folders/' + id + '/children' + (after ? '?' + new URLSearchParams({ after }) : ''))
export const page = <T>(path: 'history' | 'tokens', cursor?: Cursor) =>
  request<Page<T>>(path + '?' + new URLSearchParams({ limit: '20', ...cursor }))
