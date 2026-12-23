// Launch context is memory-only: storage must never silently select the last merchant.
let active = ''
let generation = 0
export const currentEntry = () => active
export const entrySnapshot = () => ({ token: active, generation })
export const isCurrentEntry = value => value?.token === active && value?.generation === generation
export function selectEntry(value) { active = String(value || ''); generation++; return entrySnapshot() }
export function parseEntry(options) {
  if (!options || typeof options !== 'object') return ''
  for (const key of ['entryToken', 'qrToken']) if (typeof options[key] === 'string' && options[key]) return options[key]
  let raw = options.scene || options.path || options.result || options.q || ''
  if (typeof raw !== 'string') return ''
  try { raw = decodeURIComponent(raw) } catch { return '' }
  raw = raw.trim()
  if (/^(?:s_[0-9a-f]{30}|[a-z0-9]{16})$/.test(raw)) return raw
  const query = raw.includes('?') ? raw.slice(raw.indexOf('?') + 1) : raw
  const values = query.split('&').filter(x => /^(entryToken|qrToken)=/.test(x))
  if (values.length !== 1) return ''
  return values[0].slice(values[0].indexOf('=') + 1)
}

// Official WeChat recent/app-list/desktop entry scenes start a fresh shop selection.
// Returning from payment, settings or another app retains the active in-memory visit.
export const isDirectLaunch = options => [1001, 1023, 1089, 1090, 1103, 1104].includes(Number(options?.scene))
export function shareEntryPath() {
  return /^s_[0-9a-f]{30}$/.test(active)
    ? '/pages/home/index?entryToken=' + encodeURIComponent(active) : '/pages/home/index'
}
