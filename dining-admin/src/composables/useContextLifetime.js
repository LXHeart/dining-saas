import { onBeforeUnmount } from 'vue'
import { captureContext, isCurrentContext } from '@/api/index.js'

/** A late callback may finish its old request, but cannot write into a new page. */
export function useContextLifetime() {
  const snapshot = captureContext()
  let alive = true
  onBeforeUnmount(() => { alive = false })
  return () => alive && isCurrentContext(snapshot)
}
