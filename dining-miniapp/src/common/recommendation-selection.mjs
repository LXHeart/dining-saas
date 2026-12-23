import { captureMiniIdentity, currentCustomerIdentity } from '../api/http.js'
// One navigation intent only: never a cart line, persisted draft or payment request.
let pending = null
export function recommendationScope(shop) {
  const identity = captureMiniIdentity()
  return JSON.stringify([String(shop.shopId), shop.shopEpoch, identity.token, identity.epoch, currentCustomerIdentity()?.version])
}
export function queueRecommendation(dishId, shop) {
  pending = dishId == null ? null : { dishId: String(dishId), scope: recommendationScope(shop) }
}
export function takeRecommendation(shop) {
  const item = pending; pending = null
  return item?.scope === recommendationScope(shop) ? item.dishId : null
}
export function clearRecommendation() { pending = null }
