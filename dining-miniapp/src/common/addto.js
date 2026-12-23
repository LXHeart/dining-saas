/**
 * 加菜模式的订单号传递。
 *
 * <p>★ <b>为什么不用 URL 参数</b>：目标页「菜单」是 tabBar 页，
 * 微信规定 tabBar 页面只能用 <code>switchTab</code> 跳转，
 * 而 <code>switchTab</code> <b>不支持带参数</b>（url 后面不能跟 ?query）。
 * 用 <code>navigateTo</code> 跳 tabBar 页会直接报：
 * <code>navigateTo:fail can not navigateTo a tabbar page</code>。
 *
 * <p>这是小程序最常见的跳转坑。解决办法是用本地存储传状态：
 * 发起方写、目标页 onShow 读、结束时清。
 *
 * <p>用 onShow 而不是 onLoad 的原因：tabBar 页在首次创建后不会重新执行 onLoad，
 * 只有 onShow 每次都会触发。
 */

const KEY = 'dining_addto_order'

/** 发起加菜：记下订单号 */
export function setAddTo(orderNo) {
  try {
    uni.setStorageSync(KEY, orderNo || '')
  } catch (e) { /* 存储不可用时降级为不加菜模式 */ }
}

/** 读取当前加菜订单号；空串表示不在加菜模式 */
export function getAddTo() {
  try {
    return uni.getStorageSync(KEY) || ''
  } catch (e) {
    return ''
  }
}

/** 加菜完成或放弃时清除，否则下次进菜单会一直停在加菜模式 */
export function clearAddTo() {
  try {
    uni.removeStorageSync(KEY)
  } catch (e) { /* ignore */ }
}
