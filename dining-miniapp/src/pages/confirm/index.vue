<template>
  <view class="page">
    <service-notice :message="serviceMessage" :loading="businessLoading" :view="serviceView" @refresh="refreshBusiness" @orders="goOwnOrders" />
    <scroll-view class="body" scroll-y>
      <view v-if="checkoutStatus" class="card">
        <text class="block-tip">{{ checkoutStatus }}</text>
        <text v-if="checkoutPending && checkoutPending.orderNo" class="block-tip">原订单：{{ checkoutPending.orderNo }}</text>
        <!-- D-FIX-03：待支付原单的走秒倒计时（pending 态下桌台卡不渲染，倒计时挂在本卡） -->
        <text v-if="payCountdownTip" class="block-tip countdown">{{ payCountdownTip }}</text>
        <button v-if="!checkoutReady || ((!checkoutPending || rejectedPending) && !checkoutMatchesCart)" @click="initializeCheckout">重新确认身份与原单</button>
        <button v-else-if="(!checkoutPending || rejectedPending) && items.length && !confirmedQuote" :disabled="quoteCalibrating || submitting" @click="calibrate">重新核对金额</button>
        <button v-if="checkoutPending && checkoutPending.orderNo" :disabled="submitting" @click="queryOriginalOrder">查询原订单</button>
      </view>
      <template v-if="!checkoutPending || rejectedPending">
      <view v-if="rejectedPending || quoteChanges.length" class="card">
        <text class="sec-title">请重新确认本次报价</text>
        <text v-if="rejectedPending" class="block-tip">{{ rejectionNotice }}</text>
        <text v-for="(change, index) in quoteChanges" :key="index" class="block-tip">{{ change }}</text>
        <text v-if="rejectedPending && confirmedQuote && !quoteChanges.length" class="block-tip">本次显示金额与原报价相同，仍需再次明确确认。</text>
        <text class="block-tip">确认前不会按本次报价重新下单；返回后保留原申请和选餐。</text>
        <button v-if="rejectedPending && !items.length" :disabled="submitting || quoteCalibrating" @click="restoreRejectedSelection">恢复原申请选餐</button>
        <button v-if="rejectedPending" @click="editRejectedSelection">返回购物车调整选择</button>
      </view>
      <!-- ===== 桌台 ===== -->
      <view class="card">
        <view class="between">
          <view>
            <text class="big">{{ shop.name || '门店' }}</text>
            <!-- F-03：确认页带桌号（含人数；非扫码单如实显示 —） -->
            <!-- D-FIX-03：无订单事实（pre-create）走静态指引，不显示走秒；有待支付原单则显示走秒 -->
            <text v-if="payCountdownTip" class="block-tip countdown">{{ payCountdownTip }}</text>
            <text v-else class="muted block-tip">{{ staticDeadlineTip }}</text>
          </view>
          <text class="clock">⏱</text>
        </view>
      </view>

      <!-- ===== 菜品清单 ===== -->
      <view class="card">
        <text class="sec-title">菜品清单</text>
        <view v-for="it in displayedItems" :key="it.key" class="line">
          <dish-thumb :emoji="it.emoji" :bg="it.bg" size="90rpx" />
          <view class="line-info">
            <text class="line-name">{{ it.dishName }}</text>
            <text v-if="it.skuName || it.specNames.length" class="muted">
              {{ [it.skuName, it.specNames.join('/')].filter(Boolean).join(' · ') }}
            </text>
          </view>
          <text class="qty">×{{ it.qty }}</text>
          <view><text class="line-price">¥{{ fen(it.unitPrice * it.qty) }}</text><text v-if="it.quotedMemberPrice != null" class="block-tip muted">会员单价 ¥{{ fen(it.quotedMemberPrice) }}</text></view>
        </view>

        <template v-if="p">
          <view class="divider" />
          <view class="fee"><text>商品合计</text><text>¥{{ fen(p.originAmount) }}</text></view>
          <!-- F-02 A4：自动应用会员价，服务端报价优先。 -->
          <view v-if="p.memberDiscount > 0" class="fee fee-cut"><text>会员价优惠（已自动应用）</text><text>-¥{{ fen(p.memberDiscount) }}</text></view>
          <view v-if="p.couponDiscount > 0" class="fee fee-cut"><text>优惠券</text><text>-¥{{ fen(p.couponDiscount) }}</text></view>
          <view v-for="d in p.otherDiscounts" :key="d.source" class="fee fee-cut"><text>{{ d.source }}</text><text>-¥{{ fen(d.amount) }}</text></view>
          <view v-if="p.pointAmount > 0" class="fee fee-cut"><text>积分抵现</text><text>-¥{{ fen(p.pointAmount) }}</text></view>
          <text v-for="(note, index) in p.notes" :key="index" class="block-tip muted">{{ note }}</text>
        </template>
      </view>

      <!-- ===== 支付方式分解 ★ 组合支付（F-02 游客单只有微信支付一行） ===== -->
      <view v-if="p" class="card">
        <text class="sec-title">{{ confirmedQuote ? '预计付款构成' : '本地试算构成（非最终金额）' }}</text>
        <view v-if="isMember" class="pay-row">
          <text class="pay-name">储值本金</text>
          <text class="pay-val">¥{{ fen(p.storedPrincipalAmount) }}</text>
        </view>
        <view v-if="isMember" class="pay-row">
          <text class="pay-name">储值赠送金</text>
          <text class="pay-val">¥{{ fen(p.storedGiftAmount) }}</text>
        </view>
        <view v-if="isMember" class="pay-row">
          <text class="pay-name">积分抵现（{{ p.pointUsed }} 分）</text>
          <text class="pay-val">¥{{ fen(p.pointAmount) }}</text>
        </view>
        <view class="pay-row highlight">
          <text class="pay-name">微信支付</text>
          <text class="pay-val">¥{{ fen(p.wxpayAmount) }}</text>
        </view>
        <view v-if="isCombined" class="tip">
          ★ 本单为组合支付：储值与积分在下单时先冻结，付款结果未确认时请先查询原单；取消和退款以服务端原单结果为准
        </view>
      </view>

      <view v-if="isMember" class="card">
        <text class="muted">下单即代表同意《会员储值服务协议》</text>
      </view>
      </template>
    </scroll-view>

    <view class="foot">
      <view v-if="p" class="foot-left">
        <text class="muted">{{ confirmedQuote ? '应付 ' : '估算应付 ' }}</text>
        <text class="foot-price">¥{{ fen(p.payAmount) }}</text>
      </view>
      <button class="foot-btn" :class="{ disabled: submitDisabled || (!checkoutPending && !salesAllowed) }" :disabled="submitDisabled" @click="submit">
        {{ submitting ? '正在核对…' : rejectedPending ? '确认本次报价并重新下单' : checkoutPending ? '继续原申请' : salesAllowed ? '确认下单并支付' : '核对接单状态' }}
      </button>
    </view>
  </view>
</template>

<script>
import serviceStatusPage from '../../common/service-status-page.js'
import ServiceNotice from '../../components/service-notice.vue'
import { mapStores } from 'pinia'
import { markRaw } from 'vue'
import { useCartStore } from '../../store/cart.js'
import { useShopStore } from '../../store/shop.js'
import DishThumb from '../../components/dish-thumb.vue'
import { fmtFen } from '../../common/money.js'
import { BASE_URL, APP_ID } from '../../api/config.js'
import { acceptCustomerIdentity, beginCustomerIdentityRead, isCurrentMiniIdentity, onCustomerIdentityChange, onMiniIdentityChange } from '../../api/http.js'
import { checkoutScope, createCheckoutRecovery } from '../../common/order-checkout-recovery.mjs'
import { quoteDifferences, sameCheckoutSelection } from '../../common/order-quote.mjs'
import { payOrder } from '../../common/payment.js'
import * as api from '../../api/mini.js'

/**
 * D-FIX-03 支付倒计时（api-contract 1.29.0）
 * ────────────────────────────────────────────────────────────
 * 唯一口径：payDeadline（服务端权威截止，与超时取消任务同一推导）。
 * 红线：无真实倒计时的状态一律不显示假时间 ——
 *   · pre-create（无原单）：静态指引，不走秒；
 *   · 读单失败 / 非待支付 / 缺 payDeadline / 设备钟差异常：降级静态文案；
 *   · 归零后不重启倒计时，只有拿到新的服务端 payDeadline 才重新走秒。
 */

/** 支付窗口上限（服务端 15min）＋ 1min 钟差容差；剩余超出即视为设备钟差异常 → 降级静态文案 */
const PAY_WINDOW_SECONDS = 16 * 60
const QUOTE_REQUIRED = '服务端金额暂未确认，请重新核对后再下单'

export default {
  mixins: [serviceStatusPage],
  components: { ServiceNotice, DishThumb },
  data() {
    return {
      replacementKey: '', quotePreviousSnapshot: null, checkoutIdentity: null,
      submitting: false, checkoutReady: false, checkoutRecovery: null, checkoutPending: null,
      checkoutScope: '', checkoutError: '', checkoutWho: null, checkoutSequence: 0, checkoutUnsubscribe: null, quoteCalibrating: false,
      // 倒计时三态：idle=无倒计时事实（静态指引）/ running=走秒 / expired=已到时（以服务端为准）/ cancelled=已取消
      countdownState:'idle', countdownText:'', countdownDeadline:0, countdownSeq:0,
      countdownTimer:null, countdownRefreshTimer:null, countdownRefreshRounds:0
    }
  },
  computed: {
    ...mapStores(useCartStore, useShopStore),
    items() {
      return this.cartStore.items
    },
    rejectedPending() { return this.checkoutPending?.rejection ? this.checkoutPending : null },
    displayedItems() {
      const rows = this.confirmedQuote?.snapshot?.items
      return rows ? rows.map((row, index) => ({ key: `quote-${index}`, dishName: row.dishName, qty: row.qty,
        unitPrice: row.unitOriginAmount, quotedMemberPrice: row.unitMemberAmount, skuName: row.specText || '', specNames: [] })) : this.items
    },
    quoteChanges() {
      if (!this.confirmedQuote || (!this.quotePreviousSnapshot && !this.rejectedPending)) return []
      return quoteDifferences(this.quotePreviousSnapshot, this.confirmedQuote.snapshot)
    },
    rejectionNotice() {
      const rejection = this.rejectedPending?.rejection
      const message = { QUOTE_CHANGED: '原报价已变化，原申请未受理。', QUOTE_CONTEXT_CHANGED: '身份或会员权益已变化，原申请未受理。',
        QUOTE_UNAVAILABLE: '原选择中有菜品或优惠已不可用，请调整选择后重新报价。', QUOTE_REQUIRED: '原申请缺少报价凭证且已确认未受理，请核对本次报价。' }[rejection?.reason] || ''
      const labels = { DISH: '菜品', SKU: '规格', SPEC: '选项', COUPON: '优惠券' }
      return message + (rejection?.affected.length ? ` 涉及：${rejection.affected.map(item => {
        const row = this.rejectedPending.quoteSnapshot?.items?.find(row => row.dishId === item.id || row.skuId === item.id || row.specIds.includes(item.id))
        return row?.dishName || `${labels[item.type]} ${item.id}`
      }).join('、')}` : '')
    },
    shop() {
      return this.shopStore.shop || {}
    },
    /** 桌号文案（F-03）：「A01 · 3 人」/ 无绑桌 — */
    tableText() {
      const t = this.shopStore.tableNo || this.shop.tableNo
      if (!t) return '—'
      return this.shopStore.peopleCount ? `${t} · ${this.shopStore.peopleCount} 人` : t
    },
    checkoutMatchesCart() {
      return this.checkoutReady && (!this.checkoutPending || !!this.rejectedPending) && this.cartStore.ownsCheckoutContext(this.checkoutScope, this.shopStore)
    },
    isMember() {
      return this.checkoutMatchesCart && this.cartStore.ownerIdentityType === 'MEMBER'
    },
    confirmedQuote() {
      return this.checkoutMatchesCart ? this.cartStore.serverQuote : null
    },
    checkoutStatus() {
      if (this.checkoutError) return this.checkoutError
      if (this.rejectedPending) return this.quoteCalibrating ? '原申请已确认未受理，正在获取本次报价…' : '原申请已确认未受理，请核对本次报价并再次确认'
      if (this.checkoutPending) return '原点单申请已保留，请核对原单后继续'
      if (!this.checkoutReady) return '正在确认点餐身份与原申请…'
      if (!this.checkoutMatchesCart) return '点餐身份或桌台已变化，请重新确认'
      if (!this.items.length) return '当前没有新选菜品，请返回菜单选菜'
      if (this.quoteCalibrating) return '正在确认服务端金额…'
      return this.confirmedQuote ? '' : QUOTE_REQUIRED
    },
    submitDisabled() {
      return this.submitting || !this.checkoutReady || ((!this.checkoutPending || !!this.rejectedPending) && !this.confirmedQuote)
    },
    /** 身份未确认时不展示金额。M14 暂缺时，本地金额仅为估算。 */
    p() {
      return this.checkoutMatchesCart ? this.confirmedQuote?.amounts ?? this.cartStore.localPreview : null
    },
    isCombined() {
      const p = this.p
      return !!p && (p.storedPrincipalAmount > 0 || p.storedGiftAmount > 0 || p.pointAmount > 0)
        && p.wxpayAmount > 0
    },
    /**
     * D-FIX-03 倒计时文案（空串＝无倒计时事实，调用方回落静态指引）。
     * running=走秒；expired=已到时但不判死（服务端分钟 tick 前仍可能可支付）；
     * cancelled=服务端已取消。
     */
    payCountdownTip() {
      if (this.countdownState === 'running') return `请在 ${this.countdownText} 内完成支付`
      if (this.countdownState === 'expired') return '支付时间已到，订单即将自动取消，以服务端核对为准'
      if (this.countdownState === 'cancelled') return '订单已超时取消'
      return ''
    },
    /** pre-create 静态指引：无订单事实，15 分钟口径与服务端一致（是承诺不是倒计时） */
    staticDeadlineTip() {
      return `桌号 ${this.tableText} · 下单后 15 分钟内未支付将自动取消`
    }
  },
  onShow(){this.submitting=false;this.initializeCheckout()},
  onHide(){this.checkoutSequence++;this.quoteCalibrating=false;this.clearCountdown()},
  onUnload() {
    this.checkoutSequence++;this.checkoutUnsubscribe?.();this.clearCountdown()
  },
  methods: {
    async initializeCheckout() {
      const seq = ++this.checkoutSequence, who = beginCustomerIdentityRead()
      const context = () => JSON.stringify([this.shopStore.shopEpoch, this.shopStore.shopId, this.shopStore.sessionNo])
      const initialContext = context()
      this.checkoutWho = who; this.checkoutReady = false; this.checkoutScope = ''
      this.checkoutRecovery = null; this.checkoutPending = null; this.checkoutError = ''; this.quoteCalibrating = false
      this.replacementKey = ''; this.quotePreviousSnapshot = null; this.checkoutIdentity = null
      this.clearCountdown()
      if (!this.checkoutUnsubscribe) {
        const reset = () => {
          this.checkoutSequence++; this.checkoutReady = false; this.checkoutScope = ''
          this.checkoutRecovery = null; this.checkoutPending = null; this.checkoutError = '身份已变化，请重新确认原订单'
          this.submitting = false; this.quoteCalibrating = false; this.clearCountdown()
        }
        const stopToken = onMiniIdentityChange(reset)
        const stopCustomer = onCustomerIdentityChange(({ identity }) => {
          if (this.checkoutScope && this.checkoutScope !== checkoutScope(BASE_URL, APP_ID, identity)) reset()
        })
        this.checkoutUnsubscribe = () => { stopToken(); stopCustomer() }
      }
      const pageLive = () => seq === this.checkoutSequence && isCurrentMiniIdentity(who)
      const live = () => pageLive() && initialContext === context()
      try {
        const identity = await api.getCustomerIdentity({ retryAuth: false })
        if (!pageLive()) return
        if (!live()) throw new Error('桌台已变化，请重新确认身份与原单')
        const verified = acceptCustomerIdentity(who, identity)
        const scope = checkoutScope(BASE_URL, APP_ID, verified?.identity)
        if (!scope) throw new Error('请先确认点餐身份')
        this.checkoutRecovery=markRaw(createCheckoutRecovery({scope,storage:{get:key=>uni.getStorageSync(key)||null,set:(key,value)=>uni.setStorageSync(key,value)},create:api.orderCreate,query:api.getOrder,isCurrent:live,
          bindDraft: record => this.cartStore.rebindRejectedDraft(record)}))
        this.checkoutScope = scope
        this.checkoutIdentity = verified
        this.checkoutPending = this.checkoutRecovery.pending()
        if (!this.checkoutPending) {
          this.cartStore.activateSubject(scope, who, this.shopStore, verified.identity.identityType, verified.version)
          this.cartStore.invalidatePreview()
        }
        this.checkoutReady = true
        if (!this.checkoutPending) await this.calibrate()
        else if (this.rejectedPending) await this.prepareRejectedQuote()
        // D-FIX-03：pending 有原单 → 静默补读一次权威截止并起表（失败静默降级静态文案，不阻塞按钮）
        else if (this.checkoutPending.orderNo) await this.refreshPayDeadline(live)
      } catch (e) {
        if (pageLive()) {
          this.checkoutReady = false
          this.checkoutError = e?.msg || e?.message || '原订单暂未确认，请重新读取'
        }
      }
    },
    async prepareRejectedQuote(restoreSelection = false) {
      const original = this.rejectedPending, verified = this.checkoutIdentity
      if (!original || !verified || !this.checkoutReady || !isCurrentMiniIdentity(this.checkoutWho)) return
      this.cartStore.activateRejectedDraft(this.checkoutScope, this.checkoutWho, this.shopStore,
        verified.identity.identityType, verified.version, original, { restoreSelection })
      this.quotePreviousSnapshot = original.quoteSnapshot || null
      this.replacementKey = this.cartStore.newQuoteKey()
      this.cartStore.invalidatePreview()
      // An unavailable selection requires a customer edit; never retry by
      // silently removing its coupon/dish or changing payment preferences.
      const request = this.cartStore.checkoutRequest
      if (original.rejection.reason === 'QUOTE_UNAVAILABLE' && request && sameCheckoutSelection(request, original.request)) {
        this.checkoutError = this.rejectionNotice
        return
      }
      await this.calibrate()
    },
    async restoreRejectedSelection() {
      if (!this.rejectedPending || this.items.length || this.submitting || this.quoteCalibrating) return
      try { await this.prepareRejectedQuote(true) }
      catch (error) { this.checkoutError = error?.message || '请重新确认原申请' }
    },
    editRejectedSelection() {
      if (this.rejectedPending && !this.submitting && isCurrentMiniIdentity(this.checkoutWho)) uni.navigateTo({ url: '/pages/cart/index' })
    },
    goOriginalOrder(){
      if(!isCurrentMiniIdentity(this.checkoutWho))return
      if(this.checkoutPending?.orderNo)uni.navigateTo({url:'/pages/order/index?orderNo='+encodeURIComponent(this.checkoutPending.orderNo)})
    },
    async queryOriginalOrder(){
      if(this.submitting||!this.checkoutReady||!this.checkoutPending?.orderNo)return
      const pageLive=this.captureServiceAction()
      try{await this.checkoutRecovery.read();if(!pageLive()||!isCurrentMiniIdentity(this.checkoutWho))return;this.goOriginalOrder()}
      catch(e){if(pageLive()&&isCurrentMiniIdentity(this.checkoutWho))this.checkoutError=e?.msg||e?.message||'原订单查询失败'}
    },
    /**
     * D-FIX-03：ISO-8601 无偏移串（Asia/Shanghai 墙钟）→ 本地钟毫秒时间戳。
     * 兼容两种精度：M16 create＝内存微秒（…15.123456）、M19 detail＝DB 毫秒（…15.123）。
     * 小数位截到毫秒、'T' 换空格（iOS 宿主不认 'T' 串）、秒缺省补 00；
     * 语义＝按本地钟解读（不做 UTC 解析），与服务端 15 分钟口径同钟域。
     * 解析不出（缺字段/格式异常/带偏移）→ null → 降级静态文案，不显示假时间。
     */
    parsePayDeadline(raw) {
      if (typeof raw !== 'string') return null
      const s = raw.trim().replace('T', ' ').replace(/\s+/g, ' ')
      const m = s.match(/^(\d{4})-(\d{2})-(\d{2}) (\d{2}):(\d{2})(?::(\d{2}))?(?:\.(\d+))?$/)
      if (!m) return null
      const frac = m[7] ? Math.floor(Number('0.' + m[7]) * 1000) : 0
      const t = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), Number(m[4]), Number(m[5]), Number(m[6] || 0), frac)
      return Number.isNaN(t.getTime()) ? null : t.getTime()
    },
    /** 停表（单实例）：走秒 interval 与归零补读 timeout 一起清 */
    stopCountdown() {
      if (this.countdownTimer) { clearInterval(this.countdownTimer); this.countdownTimer = null }
      if (this.countdownRefreshTimer) { clearTimeout(this.countdownRefreshTimer); this.countdownRefreshTimer = null }
    },
    /** 复位为「无倒计时事实」：停表 + 清文案（调用方回落静态指引） */
    clearCountdown() {
      this.stopCountdown()
      this.countdownState = 'idle'
      this.countdownText = ''
      this.countdownDeadline = 0
      this.countdownRefreshRounds = 0
    },
    /** 起表：以服务端给的绝对截止为锚，逐秒重算剩余（不做客户端计数递减，避免漂移） */
    startCountdown(deadlineMs) {
      this.stopCountdown()
      this.countdownDeadline = deadlineMs
      this.countdownSeq = this.checkoutSequence
      this.countdownRefreshRounds = 0
      const tick = () => {
        const remaining = Math.ceil((this.countdownDeadline - Date.now()) / 1000)
        if (remaining <= 0) { this.expireCountdown(); return }
        const mm = Math.floor(remaining / 60), ss = remaining % 60
        this.countdownText = `${String(mm).padStart(2, '0')}:${String(ss).padStart(2, '0')}`
        this.countdownState = 'running'
      }
      tick()
      if (this.countdownState !== 'running') return
      this.countdownTimer = setInterval(tick, 1000)
    },
    /** 归零：停表 + 切「已到时，以服务端核对为准」+ 触发静默读单（不判死、不禁用继续按钮） */
    expireCountdown() {
      const already = this.countdownState === 'expired'
      this.stopCountdown()
      this.countdownState = 'expired'
      this.countdownText = ''
      this.countdownSeq = this.checkoutSequence   // 归零后的补读以当前页面/身份序号为守卫
      if (!already) this.countdownRefreshRounds = 0
      this.scheduleDeadlineRefresh(0)
    },
    /**
     * 归零后的服务端核对刷新（有界，至多两轮）：
     * 立即读一次；若服务端仍是待支付，按其分钟 tick 节奏再读一次。
     * 读到已取消 → 「订单已超时取消」；服务端给出新的未来 payDeadline → 重新走秒。
     */
    scheduleDeadlineRefresh(delayMs) {
      if (this.countdownRefreshRounds >= 2) return
      this.countdownRefreshRounds += 1
      if (this.countdownRefreshTimer) clearTimeout(this.countdownRefreshTimer)
      const seq = this.countdownSeq
      this.countdownRefreshTimer = setTimeout(async () => {
        this.countdownRefreshTimer = null
        const live = () => this.checkoutSequence === seq && isCurrentMiniIdentity(this.checkoutWho)
        if (!live()) return
        const detail = await this.readOriginalDetail(live)
        if (!live()) return
        if (!detail) return                 // 读单失败：保留「已到时」文案，不显示走秒
        const status = detail.status
        if (status === 5) {                // FE 5 已取消（服务端 status=4）
          this.stopCountdown(); this.countdownState = 'cancelled'; this.countdownText = ''
          return
        }
        if (status === 1) {
          const deadline = this.parsePayDeadline(detail.payDeadline)
          if (deadline != null && deadline - Date.now() > 0) { this.startCountdown(deadline); return }
          this.scheduleDeadlineRefresh(60000)   // 仍是待支付：等下一个分钟 tick 再核对
          return
        }
        this.clearCountdown()
      }, delayMs)
    },
    /** 静默读一次原单（失败返回 null；绝不抛错、不打断既有流程） */
    async readOriginalDetail(live) {
      const orderNo = this.checkoutPending?.orderNo
      if (!orderNo) return null
      try {
        const detail = await api.getOrder(orderNo)
        if (live && !live()) return null
        return detail || null
      } catch (e) { return null }
    },
    /**
     * 起表前的统一闸门（两条起表路径共用）：
     * · 剩余超出「窗口上限+1min」→ 设备钟差异常 → 降级静态文案（宁缺勿假）；
     * · 剩余≤0 → 归零态（停表 + 以服务端核对为准）。
     */
    anchorDeadline(deadlineMs) {
      if (deadlineMs == null) { this.clearCountdown(); return }
      const remaining = Math.ceil((deadlineMs - Date.now()) / 1000)
      if (remaining > PAY_WINDOW_SECONDS) { this.clearCountdown(); return }
      if (remaining <= 0) { this.expireCountdown(); return }
      this.startCountdown(deadlineMs)
    },
    /** 读单结果 → 三态（FE 状态：1 待支付 / 5 已取消） */
    applyOrderDetail(detail) {
      const status = Number.isInteger(detail?.status) ? detail.status : null
      const deadline = this.parsePayDeadline(detail?.payDeadline)
      if (status === 1 && deadline != null) { this.anchorDeadline(deadline); return }
      if (status === 5) { this.stopCountdown(); this.countdownState = 'cancelled'; this.countdownText = ''; return }
      this.clearCountdown()               // 非待支付 / 缺 payDeadline → 无倒计时事实
    },
    /**
     * 静默补读原单并锚定倒计时（pending 有 orderNo 时用）。
     * 受 checkoutSequence ＋ 身份双守卫；读单失败或字段缺失一律降级静态文案，不阻塞既有按钮。
     */
    async refreshPayDeadline(live) {
      const detail = await this.readOriginalDetail(live)
      if (live && !live()) return
      if (!detail) { this.clearCountdown(); return }
      this.applyOrderDetail(detail)
    },
    fen(v) {
      return fmtFen(v || 0)
    },
    /** 每次确认都先取服务端金额。请求失败时保留估算和重试入口。 */
    async calibrate() {
      if (!this.checkoutMatchesCart || !this.items.length || this.quoteCalibrating || this.submitting) return
      const pageLive = this.captureServiceAction(), seq = this.checkoutSequence, shopEpoch = this.shopStore.shopEpoch
      const currentRound = () => pageLive() && seq === this.checkoutSequence
      const live = () => currentRound() && shopEpoch === this.shopStore.shopEpoch && this.checkoutMatchesCart
      this.quoteCalibrating = true
      this.checkoutError = ''
      try {
        if (this.confirmedQuote && !this.rejectedPending) this.quotePreviousSnapshot = this.confirmedQuote.snapshot
        await this.cartStore.refreshPreview(this.shopStore.sessionNo, { isCurrent: live, requestId: this.rejectedPending ? this.replacementKey : this.cartStore.checkoutIdemKey })
      } catch (e) {
        if (!live()) return
        this.showServiceError(e)
        this.checkoutError = e?.code === 3016 || e?.identityChanged ? '点餐身份可能已变化，请重新确认后再下单' : QUOTE_REQUIRED
        if (e?.code === 3016 || e?.identityChanged) this.checkoutReady = false
        uni.showToast({ title: e?.msg || e?.message || '结算失败', icon: 'none' })
      } finally {
        if (currentRound()) this.quoteCalibrating = false
      }
    },
    async submit() {
      if(this.submitting||!this.checkoutReady||!this.checkoutRecovery||!isCurrentMiniIdentity(this.checkoutWho))return
      const originalRejected = this.rejectedPending
      const quote = this.checkoutPending && !originalRejected ? null : this.confirmedQuote
      if ((!this.checkoutPending || originalRejected) && !quote) { this.checkoutError = QUOTE_REQUIRED; return }
      this.submitting=true;this.checkoutError=''
      const who = this.checkoutWho, pageLive = this.captureServiceAction(), seq = this.checkoutSequence
      const live = () => pageLive() && seq === this.checkoutSequence && isCurrentMiniIdentity(who)
      try {
        let r
        if(this.checkoutPending && !originalRejected){
          if(!this.checkoutPending.orderNo&&this.checkoutPending.request.sessionNo!==this.shopStore.sessionNo){this.checkoutError='请返回原桌台核对上次点单申请，暂不能在另一桌续发';return}
          r=await this.checkoutRecovery.resume()
          if(!live()||!r)return
          this.checkoutPending=this.checkoutRecovery.pending()
          // Query returns the adapted detail state; a terminal original never creates a replacement silently.
          if([2,3,4,5,6,7].includes(r.status)){
            if ([2, 3, 4, 5, 7].includes(r.status)) this.finishOriginal(r.orderNo)
            this.goOriginalOrder();return
          }
          this.goOriginalOrder();return
        }else{
          const shopId = String(this.shopStore.shopId || ''), shopEpoch = this.shopStore.shopEpoch
          const request = { ...quote.request, ...(originalRejected && Object.prototype.hasOwnProperty.call(originalRejected.request, 'remark') ? { remark: originalRejected.request.remark } : {}) }, { sessionNo } = request
          const { checkoutIdemKey, draftVersion } = this.cartStore
          const quoteIsCurrent = () => {
            if (!live()) return false
            if (this.confirmedQuote === quote && this.cartStore.checkoutIdemKey === checkoutIdemKey && quote.checkoutKey === checkoutIdemKey
              && shopEpoch === this.shopStore.shopEpoch && this.cartStore.draftVersion === quote.draftVersion
              && this.cartStore.ownerIdentityVersion === quote.identityVersion
              && quote.scope === this.checkoutScope && quote.context === this.cartStore.ownerContext
              && quote.identityType === this.cartStore.ownerIdentityType && sameCheckoutSelection(this.cartStore.checkoutRequest, request)
              && quote.requestId === (originalRejected ? this.replacementKey : checkoutIdemKey)) return true
            this.checkoutError = '点餐条件已变化，请重新核对金额后再下单'
            return false
          }
          if (!await this.requireNewOrderService() || !quoteIsCurrent()) return
          const session = await api.getSession(sessionNo)
          if (!quoteIsCurrent()) return
          if (session?.sessionNo !== sessionNo || String(session?.shopId || '') !== shopId || session.status !== 1) {
            throw new Error('桌台会话尚未核实，请重新扫码或查询原申请')
          }
          if (originalRejected) {
            r = await this.checkoutRecovery.startReplacement(originalRejected, request, quote.requestId, draftVersion, quote.snapshot, {
              // K1 authorizes replacement; the explicitly confirmed quote identifies
              // the consumed draft, which may have a new key after clearing the cart.
              checkoutKey: quote.checkoutKey, context: quote.context, identityType: quote.identityType, identityVersion: quote.identityVersion
            })
          } else r = await this.checkoutRecovery.start(request, quote.requestId, draftVersion, quote.snapshot)
        }
        if(!live()||!r)return
        this.checkoutPending=this.checkoutRecovery.pending()
        // D-FIX-03：已有原单 → M19 静默补读权威截止并起表（唯一锚点路径：不 await，不拖慢拉起支付）。
        // 不用 create 响应的 payDeadline 起表 —— M19 的口径与超时取消任务逐字同源，避免 UI 早于服务端归零。
        if(this.checkoutPending?.orderNo)this.refreshPayDeadline(live)
        if(Number(r.wxpayAmount)>0){
          const paid=await payOrder(r.orderNo,{isCurrent:live})
          if(!live())return
          if(!paid.ok){this.checkoutError=paid.cancelled?'支付已取消，原订单已保留，可查询后继续支付':'付款结果待核对，请查询原订单，暂勿重新下单';if(this.checkoutPending?.orderNo)this.refreshPayDeadline(live);return}   // AD-1：取消支付后 prepay 已写 expire_at → return 前重锚一次（双守卫+静默降级，不改按钮可用性、不新增轮询）
        }else{
          const status=await api.payStatus(r.orderNo)
          if(!live())return
          if(status?.paid!==true){this.checkoutError='原订单付款结果尚未确认，请先查询';return}
        }
        this.finishOriginal(r.orderNo)
        this.checkoutPending = null
        uni.redirectTo({url:'/pages/payok/index?orderNo='+encodeURIComponent(r.orderNo)})
      }catch(e){
        if(!live())return
        this.checkoutPending=this.checkoutRecovery?.pending()||null
        if (this.rejectedPending) {
          this.checkoutError = this.rejectionNotice
          this.submitting = false
          try { await this.initializeCheckout() }
          catch (prepareError) { if (live()) this.checkoutError = prepareError?.message || '原申请未受理，请返回原桌台重新核对报价' }
          return
        }
        if (e?.code === 3016 && this.checkoutPending && !this.checkoutPending.orderNo) {
          this.checkoutError = '本次提交被拒绝，原申请结果仍待核对。请联系店员核对，或继续原申请。'
          return
        }
        // D-FIX-03：下单/支付异常后原单仍在 → 静默补读截止并起表
        if(this.checkoutPending?.orderNo)this.refreshPayDeadline(live)
        this.showServiceError(e)
        const message = e?.msg || e?.message || '下单或支付结果待核对'
        this.checkoutError = this.checkoutPending ? `${message}；原申请已保留，请查询原单或继续原申请。` : message
      }finally{if(live())this.submitting=false}
    },
    finishOriginal(orderNo) {
      const { scope, requestId, request, draftVersion } = this.checkoutPending
      this.checkoutRecovery.finish(orderNo)
      this.cartStore.clearOriginal(scope, requestId, request, { draftVersion })
    }
  }
}
</script>

<style scoped>
.page {
  height: 100vh;
  display: flex;
  flex-direction: column;
  background: var(--bg);
}

.body {
  flex: 1;
  padding-bottom: 200rpx;
}

.big {
  font-size: 30rpx;
  font-weight: 700;
}

.block-tip {
  display: block;
  margin-top: 6rpx;
}

/* D-FIX-03：支付倒计时行（走秒 / 已到时 / 已取消）——比静态指引醒目 */
.countdown {
  color: var(--brand-dark);
  font-weight: 600;
}

.clock {
  font-size: 44rpx;
}

.sec-title {
  font-size: 28rpx;
  font-weight: 600;
  display: block;
  margin-bottom: 12rpx;
}

.line {
  display: flex;
  align-items: center;
  gap: 14rpx;
  padding: 14rpx 0;
}

.line-info {
  flex: 1;
}

.line-name {
  display: block;
  font-size: 26rpx;
  font-weight: 600;
}

.qty {
  color: var(--text3);
  font-size: 24rpx;
}

.line-price {
  font-size: 26rpx;
  font-weight: 600;
  min-width: 120rpx;
  text-align: right;
}

.fee {
  display: flex;
  justify-content: space-between;
  padding: 8rpx 0;
  font-size: 26rpx;
  color: var(--text2);
}

.fee-cut {
  color: var(--green);
}

.pay-row {
  display: flex;
  justify-content: space-between;
  padding: 14rpx 0;
  font-size: 26rpx;
  color: var(--text2);
}

.pay-row.highlight {
  color: var(--text);
  font-weight: 600;
}

.pay-val {
  color: var(--text);
}

.tip {
  margin-top: 16rpx;
  background: var(--brand-soft);
  border-radius: 10rpx;
  padding: 16rpx;
  font-size: 22rpx;
  color: var(--brand-dark);
  line-height: 1.6;
}

/* 高度自适应 + 只给底部留安全区：固定 height 会让按钮浮在栏的中间 */
.foot {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  background: #fff;
  display: flex;
  align-items: center;
  padding: 18rpx 28rpx;
  padding-bottom: calc(18rpx + env(safe-area-inset-bottom));
  border-top: 2rpx solid var(--line);
}

.foot-left {
  flex: 1;
}

.foot-price {
  color: var(--brand);
  font-size: 38rpx;
  font-weight: 700;
}

.foot-btn {
  background: var(--brand);
  color: #fff;
  margin: 0;
  line-height: 1.4;
  padding: 20rpx 56rpx;
  border-radius: 40rpx;
  font-size: 30rpx;
  font-weight: 600;
}

.foot-btn::after {
  border: none;
}

.foot-btn.disabled {
  background: #D8D8DD;
}
</style>
