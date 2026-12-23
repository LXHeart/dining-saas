import { defineStore } from 'pinia'
import * as api from '../api/mini.js'
import { settle } from '../common/settlement.js'
import { evalCoupon } from '../common/coupon.js'
import { idiv } from '../common/money.js'
import { useMemberStore } from './member.js'
import { BASE_URL, APP_ID, USE_MOCK } from '../api/config.js'
import { acceptCustomerIdentity, beginCustomerIdentityRead, isCurrentMiniIdentity, onCustomerIdentityChange, onMiniIdentityChange } from '../api/http.js'
import { checkoutScope } from '../common/order-checkout-recovery.mjs'
import { quoteSnapshot, sameCheckoutSelection } from '../common/order-quote.mjs'

/**
 * 购物车。
 *
 * <p>两条约定：
 * <ol>
 *   <li><b>购物车只存「选了什么」，不存「要付多少」</b> —— 金额一律由结算引擎算，
 *       购物车自己累加迟早和后端对不上；</li>
 *   <li>同一菜品 + 同一规格 + 同一 sku 才算同一行，靠 key 合并数量。</li>
 * </ol>
 */
/** 生成幂等键：一次结算周期内不变（R07/R10 —— 网络重试不得下出第二单） */
function genIdemKey() {
  return 'idem-' + Date.now() + '-' + Math.random().toString(36).slice(2, 10)
}

const contextKey = ({ shopId, sessionNo }) => JSON.stringify([String(shopId || ''), String(sessionNo || '')])
const requestItems = (items) => items.map(i => ({ dishId: i.dishId, skuId: i.skuId || null, qty: i.qty, specIds: [...(i.specIds || [])] }))
function checkoutRequest(draft, sessionNo, identityType = draft.ownerIdentityType) {
  const member = identityType === 'MEMBER'
  // IF-SF-004: GUEST never sends a member benefit on a new request.
  return { sessionNo, items: requestItems(draft.items), couponNo: member ? draft.couponNo || '' : '',
    usePoint: member && draft.pointEnabled ? draft.usePoint : 0, useStored: member && draft.useStored }
}

function decodePreview(data, identityType, pointValue) {
  const lines = data?.lines ?? (USE_MOCK ? data?.discountDetail : null)
  const fields = ['originAmount', 'discountAmount', 'pointAmount', 'storedPrincipalAmount', 'storedGiftAmount', 'wxpayAmount', 'payAmount']
  if (!Array.isArray(lines) || fields.some(field => !Number.isSafeInteger(data[field]) || data[field] < 0)) {
    throw new Error('服务端金额回执不完整，请重新核对')
  }
  const { originAmount, discountAmount, pointAmount, storedPrincipalAmount, storedGiftAmount, wxpayAmount, payAmount } = data
  if (originAmount - discountAmount !== payAmount || pointAmount + storedPrincipalAmount + storedGiftAmount + wxpayAmount !== payAmount) {
    throw new Error('服务端金额构成不一致，请重新核对')
  }
  let memberDiscount = 0, couponDiscount = 0
  const otherDiscounts = []
  for (const line of lines) {
    const source = line?.source || ''
    const amount = Number(line?.amount) || 0
    if (source === '会员价') memberDiscount += amount
    else if (source === '优惠券') couponDiscount += amount
    else if (source !== '积分抵现') otherDiscounts.push({ source, amount })
  }
  if (identityType === 'GUEST' && (memberDiscount || couponDiscount || pointAmount || storedPrincipalAmount || storedGiftAmount
    || otherDiscounts.some(line => line.source === '付费卡权益' && line.amount > 0))) {
    throw Object.assign(new Error('报价与当前顾客身份不一致，请重新核对'), { identityChanged: true })
  }
  // M14 pointUsed is a quantity; older mock responses still need a conversion.
  return { ...data, memberDiscount, couponDiscount, otherDiscounts,
    pointUsed: data.pointUsed ?? idiv(pointAmount, pointValue) }
}

export const useCartStore = defineStore('cart', {
  state: () => ({
    /** @type {Array} 行：{ key, dishId, skuId, specIds, qty, dishName, unitPrice, vipPrice, isCombo, emoji, bg, skuName, specNames } */
    items: [],
    ownerScope: '', ownerContext: '', ownerIdentity: null, ownerIdentityType: '', ownerIdentityVersion: 0, subjectSequence: 0,
    subjectUnsubscribe: null, archivedDrafts: {}, previewSequence: 0,
    quarantinedDraft: null,
    /**
     * 本次结算的幂等键：确认页下单、重试、回到确认页再点，都用这一枚；
     * clear()（下单成功/换桌）时换新 —— 同内容再下单是新结算，不能回放旧结果。
     */
    checkoutIdemKey: genIdemKey(),
    draftVersion: 0,
    /** 选中的券号（限 1 张） */
    couponNo: '',
    /**
     * 是否启用积分抵现。
     *
     * <p>★ <b>必须和 <code>usePoint</code> 分开存</b>。
     * 早期版本用「usePoint > 0」判断开关，结果用户把输入框清空想重填时，
     * 数字一变 0 开关就自己关了、输入区整块消失 —— 典型的把数值当状态用。
     * 「要不要用」和「用多少」是两件事，得分开。
     */
    pointEnabled: false,
    /** 本次想用的积分数量（真正能抵多少由结算引擎裁决） */
    usePoint: 0,
    /** 是否使用储值 */
    useStored: true,
    /** 服务端报价与对应的请求一起保存。 */
    serverQuote: null,
    loading: false
  }),

  getters: {
    totalQty: (s) => s.items.reduce((a, i) => a + i.qty, 0),

    /** 转成 M14 请求体格式 */
    requestItems: (s) => requestItems(s.items),

    /** 是否全是套餐 —— 全是套餐时券不可用（套餐不可叠加券） */
    allCombo: (s) => s.items.length > 0 && s.items.every((i) => i.isCombo === 1),

    checkoutRequest: (s) => s.ownerIdentityType && s.ownerContext && isCurrentMiniIdentity(s.ownerIdentity)
      ? checkoutRequest(s, JSON.parse(s.ownerContext)[1]) : null,
    effectivePoint() { return this.checkoutRequest?.usePoint ?? 0 },
    effectiveCouponNo() { return this.checkoutRequest?.couponNo ?? '' },
    effectiveUseStored() { return this.checkoutRequest?.useStored ?? false },

    /**
     * 本地即时试算 —— 同步、无网络，加菜减菜时立刻给出金额。
     *
     * <p>按已知会员价、套餐及券封顶规则计算；M32 未提供完整商品范围，
     * 本地预估不能替代服务端对限定商品与当前资格的判定。
     *
     * <p>但它只是展示值：<b>提交前仍要调一次 M14 预览以后端为准</b>
     * （确认订单页 refreshPreview 会覆盖 preview 字段）。
     */
    localPreview() {
      const request = this.checkoutRequest
      if (!request?.items.length) return null
      const m = useMemberStore()
      const items = this.items.map((i) => ({
        dishId: i.dishId,
        dishName: i.dishName,
        qty: i.qty,
        unitPrice: i.unitPrice,
        vipPrice: i.vipPrice,
        combo: i.isCombo === 1
      }))
      const coupon = request.couponNo ? m.usableCoupons.find((c) => c.couponNo === request.couponNo) : null
      const ce = evalCoupon(items, coupon)
      const rule = m.pointRule || {}
      const stored = m.currentStored
      const result = settle(items, {
        member: this.ownerIdentityType === 'MEMBER',
        couponDiscount: ce.usable ? ce.discountAmount : 0,
        cardDiscount: 0,
        pointBalance: m.pointBalance,
        usePoint: request.usePoint,
        pointValue: rule.pointValue || 1,
        maxDeductPercent: rule.maxDeductPercent ?? 20,
        storedPrincipal: stored?.principal ?? 0,
        storedGift: stored?.gift ?? 0,
        useStored: request.useStored
      })
      if (this.ownerIdentityType === 'MEMBER' && (m.pointBalance == null || stored == null)) {
        result.notes.push('部分资产尚未核对，本地金额未计未知资产；原选择保留，以确认页报价为准')
      }
      return result
    }
  },

  actions: {
    watchIdentity() {
      if(this.subjectUnsubscribe)return
      this.subjectUnsubscribe=onMiniIdentityChange(()=>this.detachSubject())
      onCustomerIdentityChange(({ identity, version }) => {
        if (!this.ownerScope) return
        if (checkoutScope(BASE_URL, APP_ID, identity) !== this.ownerScope) this.detachSubject()
        else this.applyIdentity(identity.identityType, version)
      })
      useMemberStore().watchIdentity()
    },
    applyIdentity(identityType, version) {
      if (this.ownerIdentityType === identityType && this.ownerIdentityVersion === version) return
      this.ownerIdentityType = identityType
      this.ownerIdentityVersion = version
      this.invalidatePreview()
    },
    invalidatePreview() {
      this.previewSequence++
      this.serverQuote = null
      this.loading = false
    },
    draftChanged() {
      this.draftVersion++
      this.invalidatePreview()
    },
    detachSubject() {
      const draft = { items: this.items, checkoutIdemKey: this.checkoutIdemKey, draftVersion: this.draftVersion,
        couponNo: this.couponNo, pointEnabled: this.pointEnabled, usePoint: this.usePoint, useStored: this.useStored,
        ownerIdentityType: this.ownerIdentityType }
      if (this.ownerScope) this.archivedDrafts[JSON.stringify([this.ownerScope, this.ownerContext])] = draft
      else if (this.items.length) this.quarantinedDraft = JSON.parse(JSON.stringify(draft))
      this.clear()
      this.ownerScope = ''; this.ownerContext = ''; this.ownerIdentity = null
      this.ownerIdentityType = ''; this.ownerIdentityVersion = 0; this.useStored = true
    },
    activateSubject(scope, who, context, identityType, identityVersion = 0) {
      this.watchIdentity()
      if (!scope || !isCurrentMiniIdentity(who) || !['MEMBER', 'GUEST'].includes(identityType)) throw new Error('请先重新确认点餐身份')
      const ownerContext = contextKey(context)
      if(!this.ownerScope && this.items.length)this.detachSubject()
      if(this.ownerScope && (this.ownerScope!==scope||this.ownerContext!==ownerContext))this.detachSubject()
      if(!this.ownerScope){
        const key=JSON.stringify([scope,ownerContext]),saved=this.archivedDrafts[key]
        if(saved){Object.assign(this,saved);delete this.archivedDrafts[key]}
      }
      this.ownerScope=scope;this.ownerContext=ownerContext;this.ownerIdentity=who
      this.applyIdentity(identityType, identityVersion)
    },
    ownsCheckoutContext(scope, context) {
      return !!scope && this.ownerScope === scope && this.ownerContext === contextKey(context) && isCurrentMiniIdentity(this.ownerIdentity)
    },
    async prepareSubject(context, { isCurrent = () => true } = {}) {
      this.watchIdentity()
      if(!isCurrent())throw new Error('点餐上下文已变化，请重试')
      if (this.ownsCheckoutContext(this.ownerScope, context)) return
      const seq = ++this.subjectSequence, who = beginCustomerIdentityRead()
      const identity=await api.getCustomerIdentity({retryAuth:false})
      if(seq!==this.subjectSequence||!isCurrentMiniIdentity(who)||!isCurrent())throw new Error('点餐上下文已变化，请重试')
      const verified = acceptCustomerIdentity(who, identity)
      if (!verified) throw new Error('请先重新确认点餐身份')
      this.activateSubject(checkoutScope(BASE_URL, APP_ID, verified.identity), who, context, verified.identity.identityType, verified.version)
    },
    clearOriginal(scope, requestId, request, { draftVersion } = {}) {
      const sameRequest = (draft) => {
        if (draftVersion !== undefined) return draft.draftVersion === draftVersion
        // Legacy pending records did not record the draft version. Compare the
        // body using member semantics when the original contains member benefits.
        const type = request.couponNo || request.usePoint > 0 || request.useStored ? 'MEMBER' : draft.ownerIdentityType
        return sameCheckoutSelection(checkoutRequest(draft, request.sessionNo, type), request)
      }
      for(const [key,draft] of Object.entries(this.archivedDrafts)){
        const [owner,context]=JSON.parse(key)
        if(owner!==scope||draft.checkoutIdemKey!==requestId||JSON.parse(context)[1]!==request.sessionNo)continue
        if(sameRequest(draft))delete this.archivedDrafts[key]
        else draft.checkoutIdemKey=genIdemKey()
      }
      if(this.ownerScope!==scope||!isCurrentMiniIdentity(this.ownerIdentity)||this.checkoutIdemKey!==requestId||JSON.parse(this.ownerContext)[1]!==request.sessionNo)return
      if(sameRequest(this))this.clear()
      else this.checkoutIdemKey=genIdemKey()
    },
    newQuoteKey() { return genIdemKey() },
    activateRejectedDraft(scope, who, context, identityType, identityVersion, original, { restoreSelection = false } = {}) {
      if (original.scope !== scope || original.request.sessionNo !== context.sessionNo || !original.rejection || original.orderNo) {
        throw new Error('请返回原桌台重新核对报价')
      }
      this.activateSubject(scope, who, context, identityType, identityVersion)
      // An empty process cannot prove whether the customer cleared their draft.
      // Keep the rejection and require an explicit restore before rebuilding it.
      if (!this.items.length && restoreSelection) {
        this.items = original.request.items.map((row, index) => {
          const quoted = original.quoteSnapshot?.items?.find(item => sameCheckoutSelection(
            { sessionNo: '', items: [{ ...item, qty: row.qty }] }, { sessionNo: '', items: [row] }))
          return { ...row, specIds: [...(row.specIds || [])], key: `recovered-${index}`,
            dishName: quoted?.dishName || `菜品 ${row.dishId}`, unitPrice: quoted?.unitOriginAmount || 0,
            vipPrice: quoted?.unitMemberAmount ?? null, skuName: quoted?.specText || '', specNames: [], isCombo: 0 }
        })
        this.checkoutIdemKey = original.requestId
        this.draftVersion = original.draftVersion ?? 0
        this.couponNo = original.request.couponNo || ''
        this.usePoint = original.request.usePoint || 0
        this.pointEnabled = this.usePoint > 0
        this.useStored = !!original.request.useStored
        this.invalidatePreview()
      }
    },
    rebindRejectedDraft(record) {
      const binding = record.draftBinding
      if (!binding || this.ownerScope !== record.scope || !isCurrentMiniIdentity(this.ownerIdentity)
        || this.ownerContext !== binding.context || this.ownerIdentityType !== binding.identityType
        || this.ownerIdentityVersion !== binding.identityVersion || this.draftVersion !== record.draftVersion
        || ![binding.checkoutKey, record.requestId].includes(this.checkoutIdemKey)
        || !sameCheckoutSelection(this.checkoutRequest, record.request)) {
        throw new Error('已确认草稿归属尚未核实，请保留原申请并返回原身份与桌台核对')
      }
      // Retrying a failed binding receipt is safe when this exact draft is already on K2.
      this.checkoutIdemKey = record.requestId
      this.invalidatePreview()
      return true
    },
    /** @param {Object} dish 菜品（含 skus / specs） @param {Object} sku @param {Array} specs */
    add(dish, sku = null, specs = []) {
      if(!this.ownerScope||!isCurrentMiniIdentity(this.ownerIdentity))throw new Error('请先确认点餐身份')
      if (dish.skuOptionsIncomplete || !Array.isArray(dish.skus) || !dish.skus.length) throw new Error('规格信息待更新，请重新读取菜单')
      const selected = dish.skus.find(s => s.skuId === sku?.skuId)
      if (!selected || selected.status !== 1 || typeof selected.skuId !== 'string'
        || !/^[1-9]\d*$/.test(selected.skuId) || !Number.isSafeInteger(selected.deltaPrice)) throw new Error('请选择可用规格')
      // Price and identity come from the selected menu row, never a caller-supplied copy.
      sku = selected
      specs = [...new Map(specs.map(s => [s.specId, s])).values()].sort((a, b) => String(a.specId).localeCompare(String(b.specId)))
      const key = [dish.dishId, sku.skuId, specs.map((s) => s.specId).join('-')].join('_')
      const delta = sku.deltaPrice + specs.reduce((a, s) => a + (s.deltaPrice || 0), 0)
      const exist = this.items.find((i) => i.key === key)
      if (exist) {
        exist.qty += 1
      } else {
        this.items.push({
          key,
          dishId: dish.dishId,
          skuId: sku.skuId,
          specIds: specs.map((s) => s.specId),
          qty: 1,
          dishName: dish.name,
          emoji: dish.emoji,
          bg: dish.bg,
          unitPrice: (dish.price || 0) + delta,
          vipPrice: dish.isCombo === 1 ? null : (dish.vipPrice != null ? dish.vipPrice + delta : null),
          isCombo: dish.isCombo || 0,
          skuName: sku ? sku.name : '',
          specNames: specs.map((s) => s.name)
        })
      }
      this.draftChanged()
    },

    setQty(key, qty) {
      if(!isCurrentMiniIdentity(this.ownerIdentity))return
      const it = this.items.find((i) => i.key === key)
      if (!it) return
      if (qty <= 0) {
        this.items = this.items.filter((i) => i.key !== key)
      } else {
        it.qty = qty
      }
      this.draftChanged()
    },

    inc(key) {
      const it = this.items.find((i) => i.key === key)
      if (it) this.setQty(key, it.qty + 1)
    },

    dec(key) {
      const it = this.items.find((i) => i.key === key)
      if (it) this.setQty(key, it.qty - 1)
    },

    remove(key) {
      if(!isCurrentMiniIdentity(this.ownerIdentity))return
      this.items = this.items.filter((i) => i.key !== key)
      this.draftChanged()
    },

    clear() {
      this.subjectSequence++
      this.items = []
      this.couponNo = ''
      this.pointEnabled = false
      this.usePoint = 0
      this.draftVersion = 0
      this.invalidatePreview()
      this.checkoutIdemKey = genIdemKey()
    },

    setCoupon(couponNo) {
      if(!isCurrentMiniIdentity(this.ownerIdentity))return
      const next = couponNo || ''
      if (this.couponNo === next) return
      this.couponNo = next
      this.draftChanged()
    },

    setUsePoint(p) {
      if(!isCurrentMiniIdentity(this.ownerIdentity))return
      const next = Math.max(0, Number(p) || 0)
      if (this.usePoint === next) return
      this.usePoint = next
      this.draftChanged()
    },

    /** 开关积分抵现。关闭时数量归零，但「开关状态」单独保留 */
    setPointEnabled(on) {
      if(!isCurrentMiniIdentity(this.ownerIdentity))return
      const pointEnabled = !!on
      const usePoint = pointEnabled ? this.usePoint : 0
      if (this.pointEnabled === pointEnabled && this.usePoint === usePoint) return
      this.pointEnabled = pointEnabled
      this.usePoint = usePoint
      this.draftChanged()
    },

    setUseStored(v) {
      if(!isCurrentMiniIdentity(this.ownerIdentity))return
      const next = !!v
      if (this.useStored === next) return
      this.useStored = next
      this.draftChanged()
    },

    /** M14 报价只属于当前身份、桌台和完整请求。资产缓存更新不影响报价。 */
    async refreshPreview(sessionNo, { isCurrent = () => true, requestId = this.checkoutIdemKey } = {}) {
      const request = this.checkoutRequest
      if (!isCurrent() || !sessionNo || request?.sessionNo !== sessionNo || !request.items.length) return null
      this.invalidatePreview()
      const seq = this.previewSequence, who = this.ownerIdentity, identityType = this.ownerIdentityType
      const draftVersion = this.draftVersion, checkoutKey = this.checkoutIdemKey, identityVersion = this.ownerIdentityVersion
      const live = () => seq === this.previewSequence && isCurrentMiniIdentity(who) && isCurrent()
        && this.draftVersion === draftVersion && this.checkoutIdemKey === checkoutKey && this.ownerIdentityVersion === identityVersion
      this.loading = true
      try {
        const data = await api.cartPreview(request, requestId)
        if (!live()) return null
        const amounts = decodePreview(data, identityType, useMemberStore().pointRule?.pointValue || 1)
        const snapshot = quoteSnapshot(data, request, requestId)
        this.serverQuote = { request: { ...request, quoteProof: data.quote.proof }, requestId, amounts, snapshot,
          draftVersion, checkoutKey, identityVersion, scope: this.ownerScope, context: this.ownerContext, identityType }
        return this.serverQuote
      } catch (error) {
        if (live()) throw error
        return null
      } finally {
        if (seq === this.previewSequence) this.loading = false
      }
    }
  }
})
