import { usePermissionStore } from '@/stores/permission.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { api, getToken } from '@/api/index.js'
export function useExceptionContext() {
  const perm = usePermissionStore(), shops = useShopContextStore()
  const can = action => action === 'assign' ? perm.can('exception:assign') : action === 'report' ? perm.can('report:view') : action === 'source' ? perm.can('report:view') || perm.can('exception:view') : action === 'policy' ? perm.shopScope?.mode === 'ALL' && perm.can('account:manage') && perm.can('exception:assign') : action === 'refund' ? perm.can('order:refund') : perm.can(`exception:${action}`)
  const actorId = () => String(perm.user?.id || '')
  const identity = () => `ADMIN:${perm.user?.merchantId || ''}:${actorId()}`
  return { api: api.exceptions, platform: false, actorType: 'ADMIN', actorId, identity, can, shops,
    snapshot: () => JSON.stringify([getToken(), identity(), perm.shopScope, shops.epoch, shops.selection, ...['view','handle','assign','report','source','policy','refund'].map(can)]),
    selectedShop: () => shops.selection?.mode === 'SHOP' ? shops.selection.shopId : undefined,
  }
}
