import { onBeforeUnmount, ref } from 'vue'

/** Partial candidates stay private until the caller receives a complete result. */
export function useCandidateLoad(active) {
  const state = ref({ phase: 'idle', loaded: 0, total: null, error: '' })
  let sequence = 0, running = false, task = null, decide = null, retryRequested = false
  const cancel = () => {
    sequence++
    retryRequested = false
    decide?.(false); decide = null
    if (active()) state.value = { ...state.value, phase: 'cancelled', error: '' }
  }
  onBeforeUnmount(cancel)
  async function run(nextTask = task) {
    if (running || !active() || !nextTask) return
    task = nextTask; running = true
    const generation = ++sequence
    state.value = { phase: 'loading', loaded: 0, total: null, error: '' }
    const checkActive = () => {
      if (!active() || generation !== sequence) throw new Error('加载已取消或页面已切换，列表尚未完整')
    }
    try {
      await task({ checkActive,
        onProgress: progress => { checkActive(); state.value = { ...progress, phase: 'loading', error: '' } },
        onContinue: progress => {
          checkActive(); state.value = { ...progress, phase: 'waiting', error: '' }
          return new Promise(resolve => { decide = resolve })
        },
      })
      checkActive(); state.value = { ...state.value, phase: 'done' }
    } catch (error) {
      if (generation === sequence) {
        sequence++
        decide?.(false); decide = null
        if (active()) state.value = { ...state.value, phase: 'error', error: error.message || '加载失败' }
      }
    } finally {
      running = false
      if (retryRequested && active()) { retryRequested = false; return run() }
    }
  }
  function continueLoad() {
    if (!active()) return
    if (state.value.phase === 'waiting') {
      state.value = { ...state.value, phase: 'loading' }
      const resolve = decide; decide = null; resolve?.(true)
    } else if (running) {
      retryRequested = true
      state.value = { ...state.value, phase: 'loading' }
    } else return run()
  }
  return { state, run, cancel, continueLoad }
}
