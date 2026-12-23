import { useAuthStore } from '@/stores/auth.js'
import { getToken } from '@/api/client.js'
import { exceptionsApi } from './api.js'
export function useExceptionContext() {
  const auth = useAuthStore()
  const can = action => !['refund','report','source'].includes(action) && auth.can(`platform:exception:${['assign','policy'].includes(action) ? 'config' : action}`)
  const actorId = () => String(auth.userId || '')
  const identity = () => `PLATFORM:${actorId()}`
  return { api: exceptionsApi, platform: true, actorType: 'PLATFORM', actorId, identity, can,
    snapshot: () => JSON.stringify([getToken(), identity(), auth.sessionVersion, ...['view','handle','assign','policy'].map(can)]), selectedShop: () => undefined,
  }
}
