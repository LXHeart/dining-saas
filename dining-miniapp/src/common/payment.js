/**
 * 微信支付调用。
 *
 * <p>三条容易做错、而且<b>做错直接伤用户体验和转化</b>：
 * <ol>
 *   <li><b>取消 ≠ 失败</b> —— 用户按了取消，订单还是「待支付」，应该让他能回来继续付。
 *       当成失败去提示「支付失败」甚至重新下单，是最常见的错误；</li>
 *   <li><b>失败不要重新下单</b> —— 订单已经在服务端冻结了储值与积分，
 *       再下一次单会出现两份冻结，必须用<b>同一个 orderNo 再调一次支付</b>，
 *       配合幂等键才不会重复扣款；</li>
 *   <li><b>`package` 字段名别写错</b> —— 微信 JSAPI 调起参数是 `package`（值是 prepay_id=xxx），
 *       写成 packageValue / prepayId 会直接调起失败。</li>
 * </ol>
 */

import * as api from '../api/mini.js'
import { shopSales, shopSalesMessage } from './shop-sales.mjs'
import { USE_MOCK } from '../api/config.js'
import { captureMiniIdentity, isCurrentMiniIdentity } from '../api/http.js'

/**
 * 平铺的 PrepayResult → uni.requestPayment 参数。
 * 后端字段 pkg（package 是 Java/JS 保留字）映射到微信调起参数 package。
 */
export function prepayParams(res) {
  return {
    timeStamp: res.timeStamp,
    nonceStr: res.nonceStr,
    package: res.pkg,
    signType: res.signType || 'RSA',
    paySign: res.paySign
  }
}

/**
 * 轮询等支付确认（R07）：前端 requestPayment 成功 ≠ 账务成功，
 * 必须等后端收到微信回调、订单状态翻转后才算数。
 * @returns {Promise<Object|null>} PayStatusResult；超时返回 null（页面按"确认中"处理）
 */
export async function waitPaid(orderNo, { tries = 7, intervalMs = 1500, identity = captureMiniIdentity(), isCurrent = () => true } = {}) {
  for (let i = 0; i < tries; i++) {
    if (!isCurrentMiniIdentity(identity) || !isCurrent()) throw {code:4090,msg:'页面或身份已变化，请重新查询原订单'}
    try {
      const s = await api.payStatus(orderNo)
      if (!isCurrentMiniIdentity(identity) || !isCurrent()) throw {code:4090,msg:'页面或身份已变化，请重新查询原订单'}
      if (s?.paid===true) return s
      if (s?.status===4 || s?.status===6) return null
    } catch (e) { if ([2001,2002,2003,2004,4090].includes(e?.code)) throw e }
    if (i < tries - 1) await new Promise((r) => setTimeout(r, intervalMs))
  }
  return null
}

/**
 * 调起微信支付。
 * @param {Object} p 调起参数 { timeStamp, nonceStr, package, signType, paySign }
 * @returns {Promise<{ok:boolean, cancelled:boolean, msg?:string}>}
 */
export function requestPayment(p) {
  return new Promise((resolve) => {
    uni.requestPayment({
      timeStamp: String(p.timeStamp),
      nonceStr: p.nonceStr,
      package: p.package,
      signType: p.signType || 'RSA',
      paySign: p.paySign,
      success: () => resolve({ ok: true, cancelled: false }),
      fail: (err) => {
        const msg = (err && err.errMsg) || ''
        // errMsg 形如 "requestPayment:fail cancel"
        if (msg.indexOf('cancel') >= 0) {
          resolve({ ok: false, cancelled: true })
        } else {
          resolve({ ok: false, cancelled: false, msg })
        }
      }
    })
  })
}

/**
 * 支付、并处理三种结果。
 *
 * @param {Object} opt
 * @param {() => Promise<Object>} opt.doPay 调 truly 支付的函数，返回 { needWxpay, params }
 * @param {(r:Object) => void} opt.onSuccess
 * @param {(reason:string, extra?:Object) => void} opt.onFail reason: 'cancel' | 'error'
 */
export async function payAndHandle({ doPay, onSuccess, onFail }) {
  let r
  try {
    r = await doPay()
  } catch (e) {
    onFail('error', e)
    return
  }

  if (!r.needWxpay) {
    onSuccess(r)
    return
  }

  const res = await requestPayment(r.params)
  if (res.ok) {
    onSuccess(r)
  } else if (res.cancelled) {
    // ★ 取消：不提示失败，交给调用方引导用户「稍后继续支付」
    onFail('cancel', res)
  } else {
    onFail('error', res)
  }
}

/**
 * 完整支付流程（R07 对齐后端契约后的统一入口，三个页面共用）：
 * <ol>
 *   <li>Mock 环境直接模拟支付成功回调；</li>
 *   <li>真环境：prepay 平铺结果 → prepayParams 映射 → uni.requestPayment；
 *       取消 ≠ 失败，返回 cancelled 让页面引导"稍后继续支付"；</li>
 *   <li>成功后轮询 pay-status 等服务端回调确认，防止前端成功但回调延迟
 *       就跳成功页（成功页还会再兜一次底）。</li>
 * </ol>
 * @returns {Promise<{ok:boolean, cancelled:boolean, msg?:string, confirmed?:Object|null}>}
 */
export async function payOrder(orderNo, { isCurrent = () => true } = {}) {
  const identity=captureMiniIdentity()
  const ensure=()=>{if(!isCurrentMiniIdentity(identity)||!isCurrent())throw {code:4090,msg:'页面或身份已变化，请重新查询原订单'}}
  ensure()
  if (USE_MOCK) {
    await api.mockPaySuccess(orderNo)
    ensure()
    return { ok: true, cancelled: false, confirmed: { paid: true } }
  }
  // Read the original first: a closed shop must not hide an already confirmed payment.
  const status = await api.payStatus(orderNo)
  ensure()
  if (status?.paid === true) return { ok: true, cancelled: false, confirmed: status }
  const order = await api.getOrder(orderNo)
  ensure()
  if (order?.orderNo !== orderNo || !order.shopId) throw { code: 5000, msg: '原订单门店待核对，请重新查询' }
  if (order.status !== 1) return { ok: false, cancelled: false, unknown: true }
  const shop = await api.getShop(String(order.shopId))
  ensure()
  if (String(shop?.shopId || '') !== String(order.shopId) || !shopSales(shop).canAcceptNewOrder)
    throw { code: 3011, msg: shopSalesMessage(shop) || '原订单门店暂不能新增收款，请查询原单或联系店员' }
  const pre = await api.pay(orderNo)
  ensure()
  const res = await requestPayment(prepayParams(pre))
  ensure()
  if (!res.ok) return res
  const confirmed = await waitPaid(orderNo,{identity,isCurrent})
  return { ok:confirmed?.paid===true,cancelled:false,unknown:confirmed?.paid!==true,confirmed }
}
