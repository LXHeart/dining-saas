<template>
  <view class="page">
    <!-- ===== 余额 ===== -->
    <asset-resource :state="balanceState" label="本金与赠送金" @retry="loadAssets()">
    <view v-if="stored" class="hero">
      <view class="row hero-row">
        <view class="hero-col">
          <text class="hero-val">¥{{ fen(stored.principal) }}</text>
          <text class="muted light">本金</text>
        </view>
        <view class="hero-col">
          <text class="hero-val">¥{{ fen(stored.gift) }}</text>
          <text class="muted light">赠送金</text>
        </view>
      </view>
      <text v-if="stored.frozen > 0" class="frozen">冻结中 ¥{{ fen(stored.frozen) }}</text>
    </view>
    </asset-resource>
    <view v-if="identityError" class="card"><text>{{ identityError }}</text><button class="plain-action" @click="initialize">重新确认身份与原请求</button></view>
    <view v-if="pending" class="card recovery" aria-live="polite">
      <text class="sec-title">{{ operationTitle }}</text>
      <text class="record-line">{{ operationView && operationView.rechargeNo || '原请求已保存在本机' }}</text>
      <text v-if="operationView && operationView.rechargeAmount != null" class="record-line">本金 ¥{{ fen(operationView.rechargeAmount) }} · 赠送金 ¥{{ fen(operationView.giftAmount) }}</text>
      <text class="record-line muted">{{ operationMessage }}</text>
      <text v-if="operationError" class="record-line error-text">{{ operationError }}</text>
      <button class="plain-action query-recharge" :disabled="paying" @click="queryOriginal">查询原充值结果</button>
      <button v-if="canResumeOriginal" class="btn resume-recharge" :disabled="paying" @click="resumeOriginal">{{ paying ? '正在核对原请求…' : '按原内容继续支付' }}</button>
    </view>

    <!-- ===== 充值档位 ===== -->
    <view class="card">
      <text class="sec-title">充值档位</text>
      <view class="plans">
        <view
          v-for="p in plans"
          :key="p.planId"
          class="plan"
          :class="{ on: curPlan === p.planId }"
          @click="!hasUnresolved && (curPlan = p.planId)"
        >
          <text v-if="p.hot" class="hot">HOT</text>
          <text class="plan-amount">¥{{ fen(p.amount) }}</text>
          <text class="plan-gift">送 ¥{{ fen(p.gift) }}</text>
        </view>
        <!-- 请求失败（REC-02）：错误态优先于空态，不能把「加载不出来」说成「没配档位」 -->
        <view v-if="plansError" class="plan-error">
          <text class="muted">档位加载失败，请检查网络</text>
          <text class="plan-retry" @click="retry">重试</text>
        </view>
        <!-- 商户还没配档位：给一句话而不是空区块（recharge 有 curPlan 守卫不会误提交） -->
        <text v-else-if="!plans.length" class="muted plan-empty">暂无可选充值档位，请联系店家开通</text>
      </view>
      <text class="record-line muted">赠送金与本金分别记账；退款由商户受理，赠送金不退不折现。</text>
      <text v-if="hasUnresolved" class="record-line muted">请先核对原充值结果，暂不能新发起。</text>
      <text v-else-if="!salesEnabled" class="record-line muted">当前未开放新充值，仍可查询原单与余额。</text>
      <button class="btn recharge" :disabled="paying || hasUnresolved || !salesEnabled || !recovery || !curPlan" @click="recharge">{{ paying ? '正在核对…' : '发起一笔新充值' }}</button>
    </view>

    <view class="card">
      <text class="sec-title">核对历史充值</text>
      <text class="record-line muted">旧操作结果未知时，填写已保存的原充值单号查询；不要重新充值。</text>
      <input class="legacy-input" v-model="legacyNo" placeholder="原充值单号（RC…）" maxlength="64" />
      <button class="plain-action" :disabled="paying || !recovery || !legacyNo" @click="queryLegacy">查询历史原单</button>
      <text v-if="legacyMessage" class="record-line">{{ legacyMessage }}</text>
    </view>

    <view class="card">
      <view class="row"><button class="plain-action" :class="{ active: flowKind === 'PRINCIPAL' }" @click="flowKind = 'PRINCIPAL'">本金明细</button><button class="plain-action" :class="{ active: flowKind === 'GIFT' }" @click="flowKind = 'GIFT'">赠送金明细</button></view>
      <asset-flow-list ref="assetFlows" :kind="flowKind" :active="flowActive" />
    </view>
  </view>
</template>

<script>
import { markRaw } from 'vue'
import AssetFlowList from '../../components/asset-flow-list.vue'
import AssetResource from '../../components/asset-resource.vue'
import { useShopStore } from '../../store/shop.js'
import { fmtFen } from '../../common/money.js'
import * as api from '../../api/mini.js'
import { getToken, captureMiniIdentity, isCurrentMiniIdentity, onMiniIdentityChange } from '../../api/http.js'
import { requestPayment, prepayParams } from '../../common/payment.js'
import { APP_ID, BASE_URL, USE_MOCK } from '../../api/config.js'
import { FEATURES } from '../../config/features.js'
import { createRechargeRecovery, rechargeFinished, rechargeScope, rechargeStatus, safeRechargeView } from '../../common/recharge-recovery.mjs'

export default {
  components: { AssetResource, AssetFlowList },
  data() { return { stored: null, balanceState: { status: 'IDLE', value: null, error: '', receivedAt: 0 }, balancePending: null, balanceSequence: 0, plans: [], flowKind:'PRINCIPAL', flowActive:false, curPlan: '', paying: false, plansError: false,
    recovery: null, recoveryVersion: 0, activeToken: '', activeIdentity:null, identityUnsubscribe:null, pending: null, operationView: null, operationError: '', identityError: '',
    legacyNo: '', legacyEntryNo: '', legacyMessage: '', legacyUnresolved: false, legacyStorageKey: '' } },
  computed: {
    salesEnabled() { return FEATURES.stored && !USE_MOCK },
    hasUnresolved() { return this.legacyUnresolved || !!this.pending && !rechargeFinished(this.operationView) },
    canResumeOriginal() { return !!this.pending && !!this.recovery && !rechargeFinished(this.operationView)
      && (this.operationView?.canResume === true || !this.operationView) },
    operationTitle() { return rechargeStatus(this.operationView) },
    operationMessage() {
      if (rechargeFinished(this.operationView)) return '此状态来自原充值单记录，余额与流水可在下方核对。'
      if (this.operationView?.state === 'BLOCKED') return '当前资格或原支付条件不允许继续。原记录已保留，请查询或联系商户核对。'
      if (this.operationView?.state === 'PREPARING') return '原请求仍在处理中，请先查询结果。'
      return '未收到入账确认。继续操作会沿用原充值单与原金额，不生成第二单。'
    }
  },
  onLoad(options) { if (options?.rechargeNo) this.legacyEntryNo = options.rechargeNo },
  onShow() { this.flowActive=true;this.initialize() },
  onHide() { this.flowActive=false;this.recoveryVersion++; this.recovery = null },
  onUnload() { this.flowActive=false;this.recoveryVersion++; this.recovery = null;this.identityUnsubscribe?.();this.identityUnsubscribe=null },
  onReachBottom() { this.$refs.assetFlows?.loadMore() },
  onPageScroll(event) { this.$refs.assetFlows?.rememberScroll(event.scrollTop) },
  methods: {
    live(version) { return version === this.recoveryVersion && this.activeToken === getToken() && isCurrentMiniIdentity(this.activeIdentity) },
    async initialize() {
      if(!this.identityUnsubscribe)this.identityUnsubscribe=onMiniIdentityChange(()=>{
        this.recoveryVersion++;this.recovery=null;this.pending=null;this.operationView=null;this.paying=false
        this.stored=null;this.balanceSequence++;this.balancePending=null;this.balanceState={status:'IDLE',value:null,error:'',receivedAt:0};this.plans=[];this.curPlan='';this.operationError=''
        this.legacyNo='';this.legacyEntryNo='';this.legacyMessage='';this.legacyUnresolved=false;this.legacyStorageKey=''
        this.identityError='身份已变化，请重新确认身份与原请求'
      })
      const version = ++this.recoveryVersion
      this.recovery = null; this.pending = null; this.operationView = null; this.identityError = ''; this.operationError = ''; this.paying = false
      this.stored = null; this.balanceSequence++; this.balancePending = null; this.balanceState = {status:'IDLE',value:null,error:'',receivedAt:0}; this.plans = []; this.curPlan = ''
      this.legacyNo = ''; this.legacyMessage = ''; this.legacyUnresolved = false; this.legacyStorageKey = ''
      this.activeToken = getToken()
      this.activeIdentity = captureMiniIdentity()
      try {
        const identity = await api.getCustomerIdentity({ retryAuth: false })
        if (version !== this.recoveryVersion) return
        if (!this.live(version)) throw new Error('身份已变化，请重新确认身份与原请求')
        const scope = rechargeScope(BASE_URL, APP_ID, identity)
        if (!scope) throw new Error('请先确认会员身份，再查询本人充值记录')
        this.legacyStorageKey = `dining.recharge.legacy.${scope}`
        const legacy = uni.getStorageSync(this.legacyStorageKey)
        if (legacy?.rechargeNo) { this.legacyNo = legacy.rechargeNo; this.legacyUnresolved = true }
        else if (this.legacyEntryNo) { this.legacyNo = this.legacyEntryNo; this.legacyUnresolved = true }
        this.legacyEntryNo = ''
        this.recovery = markRaw(createRechargeRecovery({ scope,
          storage: { get: key => uni.getStorageSync(key), set: (key, value) => uni.setStorageSync(key, value) },
          submit: api.storedRecharge, query: api.getRechargeRequest, isCurrent: () => this.live(version) }))
        this.syncPending()
        this.loadAssets(version); this.loadPlans(version)
        if (this.pending) await this.queryOriginal()
        if (this.legacyUnresolved && this.legacyNo) await this.queryLegacy()
      } catch (error) { if (version === this.recoveryVersion) this.identityError = error?.msg || error?.message || '身份暂未确认，请重新读取' }
    },
    syncPending() {
      this.pending = this.recovery?.pending || null
      this.operationView = this.pending?.view || null
    },
    loadAssets(version = this.recoveryVersion) {
      if (this.balancePending) return this.balancePending
      const shop = useShopStore(), context = JSON.stringify([shop.shopId, shop.shopEpoch]), sequence = ++this.balanceSequence
      const live = () => this.live(version) && sequence === this.balanceSequence && context === JSON.stringify([shop.shopId, shop.shopEpoch])
      this.balanceState = { ...this.balanceState, status: 'LOADING', error: '' }
      this.balancePending = api.getStoredAccount({ retryAuth: false }).then(account => {
        if (!live()) return
        this.stored = account; this.balanceState = { status: 'SUCCESS', value: account, error: '', receivedAt: Date.now() }
      }).catch(error => { if (live()) this.balanceState = { ...this.balanceState, status: 'ERROR', error: error?.msg || '余额读取失败，请重试' } })
        .finally(() => { if (sequence === this.balanceSequence) this.balancePending = null })
      return this.balancePending
    },
    loadPlans(version = this.recoveryVersion) {
      this.plansError = false
      return api.getStoredPlans({ retryAuth: false }).then(rows => {
        if (!this.live(version)) return
        this.plans = rows; this.curPlan = rows.find(p => p.hot)?.planId || rows[0]?.planId || ''
      }).catch(() => { if (this.live(version)) this.plansError = true })
    },
    retry() { this.loadPlans() },
    fen(value) { return fmtFen(value || 0) },
    async runOriginal(action, allowPayment) {
      if (this.paying || !this.recovery) return
      const version = this.recoveryVersion, recovery = this.recovery
      if (!this.live(version)) { this.identityError = '身份已变化，请重新确认身份与原请求'; return }
      this.paying = true; this.operationError = ''
      try {
        const result = await action(recovery)
        if (!this.live(version)) return
        this.syncPending()
        if (allowPayment && result?.paymentParameters) {
          const paid = await requestPayment(prepayParams(result.paymentParameters))
          if (!this.live(version)) return
          if (!paid.ok) this.operationError = paid.cancelled ? '已取消调起支付，原充值仍待核对。' : '支付结果尚未确认，请查询原充值。'
          // Always query this recharge. Balance changes cannot prove this particular request succeeded.
          await recovery.query()
          if (!this.live(version)) return
          this.syncPending()
        }
        if (rechargeFinished(this.operationView)) { await this.loadAssets(version); if (this.live(version)) this.$refs.assetFlows?.refresh() }
      } catch (error) {
        if (this.live(version)) { this.syncPending(); this.operationError = error?.code === 404
          ? '暂未查到原请求，请保留原内容；可按原内容重试提交。'
          : error?.msg || error?.message || '结果尚未确认，请查询原充值。' }
      } finally { if (this.live(version)) this.paying = false }
    },
    recharge() {
      if (!this.salesEnabled || this.hasUnresolved || !this.curPlan) return
      return this.runOriginal(recovery => recovery.start(this.curPlan), true)
    },
    queryOriginal() { return this.runOriginal(recovery => recovery.query(), false) },
    resumeOriginal() { return this.runOriginal(recovery => recovery.resume(), true) },
    async queryLegacy() {
      if (this.paying || !this.recovery || !this.legacyNo) return
      const version = this.recoveryVersion
      if (!this.live(version)) { this.identityError = '身份已变化，请重新确认身份与原请求'; return }
      this.paying = true; this.legacyUnresolved = true
      try {
        uni.setStorageSync(this.legacyStorageKey, { rechargeNo: this.legacyNo.trim() })
        const result = await api.getRechargeOrder(this.legacyNo.trim())
        if (!this.live(version)) return
        this.legacyMessage = rechargeStatus(safeRechargeView(result)) + ' · ' + (result.rechargeNo || this.legacyNo)
        this.legacyUnresolved = !rechargeFinished(result)
        if (!this.legacyUnresolved) uni.removeStorageSync(this.legacyStorageKey)
      } catch (error) { if (this.live(version)) this.legacyMessage = error?.code === 404 ? '未查到可访问的原单，请联系商户核对，暂不能新充值。' : '历史原单暂未查清，请保留单号稍后查询。' }
      finally { if (this.live(version)) this.paying = false }
    }
  }
}


</script>

<style scoped>
.page {
  min-height: 100vh;
  background: var(--bg);
  padding-bottom: 40rpx;
}

.hero {
  background: #B23909;
  padding: 40rpx 28rpx;
  color: #fff;
}

.hero-row {
  justify-content: space-around;
}

.hero-col {
  text-align: center;
}

.hero-val {
  display: block;
  font-size: 44rpx;
  font-weight: 700;
}

.light {
  color: rgba(255, 255, 255, 0.85);
}

.frozen {
  display: block;
  text-align: center;
  margin-top: 20rpx;
  font-size: 22rpx;
  color: #FFE7B0;
}

.sec-title {
  font-size: 28rpx;
  font-weight: 600;
  display: block;
  margin-bottom: 16rpx;
}

.plans {
  display: flex;
  flex-wrap: wrap;
  gap: 20rpx;
}

.plan {
  width: 200rpx;
  border: 2rpx solid var(--line);
  border-radius: 12rpx;
  padding: 24rpx 0;
  text-align: center;
  position: relative;
}

.plan.on {
  border-color: var(--brand);
  background: var(--brand-soft);
}

.hot {
  position: absolute;
  right: -6rpx;
  top: -12rpx;
  background: var(--red);
  color: #fff;
  font-size: 18rpx;
  padding: 2rpx 10rpx;
  border-radius: 8rpx;
}

.plan-amount {
  display: block;
  font-size: 34rpx;
  font-weight: 700;
  color: var(--brand);
}

.plan-gift {
  display: block;
  font-size: 22rpx;
  color: var(--gold);
  margin-top: 6rpx;
}

.recharge {
  margin-top: 28rpx;
}

.flow {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 20rpx 0;
  border-bottom: 2rpx solid var(--line);
}

.flow-remark {
  display: block;
  font-size: 26rpx;
}

.flow-right {
  text-align: right;
}

.flow-amt {
  display: block;
  font-size: 30rpx;
  font-weight: 700;
  color: var(--green);
}

.flow-amt.minus {
  color: var(--red);
}

.plan-error {
  padding: 20rpx 0;
  text-align: center;
}

.plan-retry {
  display: inline-block;
  margin-left: 16rpx;
  color: var(--brand);
  font-weight: 600;
}
.record-line { display: block; margin: 16rpx 0; line-height: 1.6; overflow-wrap: anywhere; }
.plain-action { background: #fff; color: #B23909; border: 1px solid #E3DCD5; margin-top: 20rpx; min-height: 96rpx; font-size: 28rpx; }
.recovery { border-left: 6rpx solid #8A5B00; }
.error-text { color: #A8231B; }
.legacy-input { min-height: 96rpx; border: 1px solid #E3DCD5; border-radius: 16rpx; padding: 0 20rpx; margin-top: 16rpx; }
.resume-recharge { margin-top: 20rpx; }
button[disabled] { opacity: .65; }
</style>
