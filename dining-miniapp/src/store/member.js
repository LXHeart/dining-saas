import { defineStore } from 'pinia'
import * as api from '../api/mini.js'
import { acceptCustomerIdentity, beginCustomerIdentityRead, captureMiniIdentity, currentCustomerIdentity, isCurrentMiniIdentity, onCustomerIdentityChange, onMiniIdentityChange } from '../api/http.js'
import { useShopStore } from './shop.js'

const ASSET_TTL = 60 * 1000
const couponShopContext = () => { const shop = useShopStore(); return JSON.stringify([shop.shopId, shop.shopEpoch]) }
const resourceNames = ['profile', 'pointAccount', 'storedAccount', 'levels', 'pointRule']
const emptyResource = () => ({ status: 'IDLE', value: null, error: '', receivedAt: 0, identityVersion: 0, requestSeq: 0, context: '', pending: null })
const assetDefaults = () => ({ profile: null, profileNetworkError: false, levels: [], coupons: [],
  couponsLoaded: false, couponsLoading: false, couponsError: false, couponsRead: 0,
  couponContext: '', couponsPending: null, couponsPendingContext: '',
  pointAccount: null, pointRule: null, storedAccount: null, loaded: false, loadedAt: 0,
  resources: Object.fromEntries(resourceNames.map(name => [name, emptyResource()])) })

/**
 * 会员资产 —— 储值 / 积分 / 成长值 / 券。
 *
 * <p>★ 这四类资产永远不交叉兑换：储值本金、赠送金、积分、成长值各是各的。
 * 页面上任何「把 A 换成 B」的写法都是错的。
 */
export const useMemberStore = defineStore('member', {
  state: () => ({
    ...assetDefaults(),
    identity: null,
    identityVersion: 0,
    identityUnsubscribe:null, loadSequence:0, assetSequence:0, couponsSequence:0, pending:null, pendingContext:''
  }),

  getters: {
    /** 会员资格以 /mini/auth/me 为准；档案失败不降为游客，明确游客不采信旧档案。 */
    hasMemberIdentity: (s) => s.identity
      ? s.identity.identityType === 'MEMBER'
      : !!s.profile,
    /** 档案是否已就绪，保留给依赖档案内容的页面。 */
    isMember: (s) => !!s.profile,
    /**
     * F-02 游客态判定：加载过且无会员档案，且不是「网络/系统错误导致档案拉不到」——
     * 后者是真会员的临时故障，展示成游客会误导他重复开会员。
     */
    isGuest: (s) => s.loaded && s.identity?.identityType === 'GUEST' && !s.profileNetworkError,
    /** 储值可用总额（本金 + 赠送金，冻结的不算） */
    resourceState: (s) => (name) => {
      const resource = s.resources[name]
      return resource && resource.context === couponShopContext() && resource.identityVersion === s.identityVersion
        ? resource : { status: 'IDLE', value: null, error: '', receivedAt: 0 }
    },
    currentStored: (s) => s.resourceState('storedAccount').status === 'SUCCESS' ? s.storedAccount : null,
    storedAvailable: (s) => s.currentStored ? s.currentStored.principal + s.currentStored.gift : null,
    pointBalance: (s) => s.resourceState('pointAccount').status === 'SUCCESS' ? s.pointAccount.balance : null,
    /** 距离下一级还差多少成长值 */
    growthToNext: (s) => {
      if (s.resourceState('profile').status !== 'SUCCESS' || !s.profile) return null
      return Math.max(0, (s.profile.nextLevelGrowth || 0) - (s.profile.growth || 0))
    },
    growthPercent: (s) => {
      if (s.resourceState('profile').status !== 'SUCCESS' || !s.profile) return null
      if (!s.profile.nextLevelGrowth) return 0
      return Math.min(100, Math.floor(s.profile.growth * 100 / s.profile.nextLevelGrowth))
    },
    /**
     * 可选券 = 未用券（BUG-c7-02）：api 层 toCoupon 已把后端券实例状态
     * 0未用/1已用/2过期/3作废 显式映射为前端 1可用/2已使用/3已过期/4已作废，
     * 这里按映射后的状态 + usable 位双重过滤 —— 已用/过期/作废一律不可进结算选券。
     */
    couponsCurrent: (s) => s.couponsLoaded && s.couponContext === couponShopContext(),
    usableCoupons: (s) => s.couponsCurrent ? s.coupons.filter((c) => c.status === 1 && c.usable !== false) : []
  },

  actions: {
    watchIdentity(){
      if(this.identityUnsubscribe)return
      this.identityUnsubscribe=onMiniIdentityChange(()=>{
        this.loadSequence++;this.assetSequence++;this.couponsSequence++;this.pending=null
        this.identity=null;this.identityVersion=0
        Object.assign(this, assetDefaults())
      })
      const adopt = (verified) => {
        if (verified.version !== this.identityVersion) {
          this.assetSequence++;this.couponsSequence++
          Object.assign(this, assetDefaults())
        }
        this.identityVersion = verified.version
        this.identity = verified.identity
      }
      onCustomerIdentityChange(adopt)
      const known = currentCustomerIdentity()
      if (known) adopt(known)
    },
    /**
     * @param {boolean} force true = 忽略缓存强制拉取（支付/充值/退款之后用）
     *
     * F-02：资格先由 /me 确认。资产逐项读取，只用于会员页和本地试算。
     */
    async load(force = false) {
      this.watchIdentity()
      const context = couponShopContext()
      const fresh = this.loaded && (Date.now() - this.loadedAt) < ASSET_TTL
        && (this.isGuest || (this.couponsCurrent && resourceNames.every(name => this.resourceState(name).status === 'SUCCESS')))
      if (fresh && !force) return

      // 已经在请求中就别重复发：并发只会让弱网更慢
      if (this.pending && this.pendingContext === context) return this.pending
      const who=beginCustomerIdentityRead(),seq=++this.loadSequence,live=()=>isCurrentMiniIdentity(who)&&seq===this.loadSequence&&context===couponShopContext()
      this.pendingContext = context

      this.pending = (async () => {
        try {
          const identity = await api.getCustomerIdentity({retryAuth:false})
          if(!live())return
          const verified = acceptCustomerIdentity(who, identity)
          if (!verified) return
          if (verified.identity.identityType === 'MEMBER') {
            await this.readAssets(true, live, force)
          } else {
            this.profileNetworkError = false
            this.loaded = true
            this.loadedAt = Date.now()
          }
        } catch (e) {
          if(!live())return
          this.profileNetworkError = true
          this.loaded = false
        }
      })().finally(() => { if(seq===this.loadSequence)this.pending = null })

      return this.pending
    },

    /** 支付、充值或退款后可刷新资产。普通读取不会改写已核对的 M14 金额。 */
    async refreshAssets() {
      this.watchIdentity()
      if (this.identity?.identityType !== 'MEMBER') return
      const version = this.identityVersion
      await this.readAssets(false, () => version === this.identityVersion)
    },

    async readAssets(full, isCurrent, force = true) {
      await Promise.all([
        ...resourceNames.filter(name => full || ['profile', 'pointAccount', 'storedAccount'].includes(name))
          .map(name => this.loadResource(name, force, isCurrent)),
        ...(full ? [this.loadCoupons(force)] : [])
      ])
      if (!isCurrent()) return
      this.loaded = true
      // This is identity/read orchestration freshness, not any failed resource's TTL.
      this.loadedAt = Date.now()
    },

    async loadResource(name, force = false, parentCurrent = () => true) {
      this.watchIdentity()
      if (!resourceNames.includes(name) || !this.hasMemberIdentity) return
      const context = couponShopContext(), version = this.identityVersion, who = captureMiniIdentity()
      let resource = this.resources[name]
      if (resource.context !== context || resource.identityVersion !== version) {
        this.resources[name] = { ...emptyResource(), context, identityVersion: version }
        resource = this.resources[name]
        this[name] = name === 'levels' ? [] : null
      }
      if (resource.pending) return resource.pending
      if (!force && resource.status === 'SUCCESS' && Date.now() - resource.receivedAt < ASSET_TTL) return
      const seq = ++resource.requestSeq
      const live = () => parentCurrent() && isCurrentMiniIdentity(who) && version === this.identityVersion
        && context === couponShopContext() && this.resources[name] === resource && resource.requestSeq === seq
      resource.status = 'LOADING'; resource.error = ''
      const readers = { profile: api.getMemberProfile, pointAccount: api.getPointAccount, storedAccount: api.getStoredAccount,
        levels: api.getLevels, pointRule: api.getPointRule }
      resource.pending = (async () => {
        try {
          const value = await readers[name]()
          if (!live()) return
          if (value == null || (name === 'pointAccount' && !Number.isSafeInteger(value.balance))
            || (name === 'storedAccount' && (!Number.isSafeInteger(value.principal) || !Number.isSafeInteger(value.gift)))
            || (name === 'levels' && !Array.isArray(value))) throw new Error('响应不完整，请重试')
          this[name] = value; resource.value = value; resource.status = 'SUCCESS'; resource.receivedAt = Date.now()
          if (name === 'profile') this.profileNetworkError = false
        } catch (error) {
          if (!live()) return
          resource.status = 'ERROR'; resource.error = error?.msg || error?.message || '读取失败，请重试'
          if (name === 'profile') this.profileNetworkError = true
        } finally { if (this.resources[name] === resource && resource.requestSeq === seq) resource.pending = null }
      })()
      return resource.pending
    },

    retryResource(name) { return this.loadResource(name, true) },

    async loadCoupons(force = false) {
      if (!this.hasMemberIdentity) return
      const context = couponShopContext()
      if (this.couponsPending && this.couponsPendingContext === context) return this.couponsPending
      if (!force && this.couponsCurrent) return
      const who = captureMiniIdentity(), version = this.identityVersion, sequence = ++this.couponsSequence
      const live = () => isCurrentMiniIdentity(who) && version === this.identityVersion
        && sequence === this.couponsSequence && context === couponShopContext()
      this.coupons = []; this.couponsLoaded = false; this.couponsLoading = true; this.couponsError = false; this.couponsRead = 0
      this.couponsPendingContext = context
      this.couponsPending = (async () => {
        try {
          const coupons = await api.getAllCoupons(0, { isCurrent: live,
            onProgress: ({ loaded }) => { if (live()) this.couponsRead = loaded } })
          if (!live()) return
          this.coupons = coupons; this.couponContext = context; this.couponsLoaded = true
        } catch (e) {
          if (live()) this.couponsError = true
        } finally {
          if (sequence === this.couponsSequence) { this.couponsLoading = false; this.couponsPending = null }
        }
      })()
      return this.couponsPending
    }
  }
})
