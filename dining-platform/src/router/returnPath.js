/** Only return to an in-app business destination after login/recovery. */
export function safeReturnPath(value, fallback) {
  if (typeof value !== 'string' || !value.startsWith('/') || value.startsWith('//') || /[\\\s\u0000-\u001f]/.test(value)) return fallback
  const path = value.split(/[?#]/)[0].replace(/\/+$/, '') || '/'
  return ['/login', '/no-permission', '/session-unavailable'].includes(path) ? fallback : value
}
