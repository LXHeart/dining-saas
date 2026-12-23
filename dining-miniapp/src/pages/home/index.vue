<template>
  <view class="page">
    <view v-if="needsEntry" class="scan-entry">
      <text class="scan-entry-title">扫码进入店铺</text>
      <text>请扫描店铺或桌台的小程序码，查看菜单并开始点餐。</text>
      <button class="btn" @click="scanShop">扫一扫</button>
      <text v-if="homeLoadError">{{ homeLoadError }}</text>
    </view>
    <template v-else>
    <service-notice :message="serviceMessage" :loading="businessLoading" :view="serviceView" @refresh="refreshBusiness" @orders="goOwnOrders" />
    <!-- ===== 门店头 ===== -->
    <view class="header">
      <view class="between">
        <view>
          <view class="row">
            <text class="shop-name">{{ shop.name || '加载中' }}</text>
            <text v-if="shopStore.tableLabel" class="table-tag">{{ shopStore.tableLabel }}</text>
          </view>
          <text class="sub">{{ hoursText ? hoursText + ' · ' : '' }}{{ openText }}</text>
        </view>
        <view class="avatar" @click="goMember">{{ avatarText }}</view>
      </view>
      <view v-if="shop.notice" class="notice">
        <text class="notice-icon">📢</text>
        <text class="notice-text">{{ shop.notice }}</text>
      </view>
    </view>

    <!--
      ★ 这里原本是 <scroll-view scroll-y>，外层纵向滚动里还套着横向 scroll-view 和 swiper，
      小程序里嵌套滚动容器是掉帧的头号原因。改成页面原生滚动后流畅度差别很大，
      而且 pages.json 里的 enablePullDownRefresh 也才真正生效（scroll-view 撑满时页面本身不滚动，下拉刷新是坏的）。
    -->
    <view class="body">
      <!-- #ifdef H5 -->
      <!--
        ===== 模拟扫码入口（H5 调试，F-01） =====
        真机/开发者工具走微信扫小程序码（scene=桌码串）落本页；
        H5 没有微信扫码，用这张卡模拟「扫哪张桌」，覆盖四类拦截演示码。
      -->
      <view class="mock-scan">
        <text class="mock-title">📷 模拟扫码（H5 调试）</text>
        <text class="muted">输入桌码 qrToken 模拟扫桌上二维码</text>
        <view class="mock-row">
          <input v-model="mockToken" class="mock-input" placeholder="桌码，如 qt_a01" confirm-type="go" @confirm="mockScan" />
          <view class="mock-btn" @click="mockScan">扫码进入</view>
        </view>
        <view class="mock-tiles">
          <view v-for="t in MOCK_TABLES" :key="t.token" class="mock-tile" @click="mockScan(t.token)">
            <text class="mock-tile-t">{{ t.name }}</text>
            <text class="mock-tile-s">{{ t.desc }}</text>
          </view>
        </view>
      </view>
      <!-- #endif -->

      <!-- 骨架屏：数据到位前先给结构。白屏是最差的加载态 -->
      <view v-if="!loaded && homeLoadError" class="recommendation-state">
        <text>{{ homeLoadError }}</text>
        <button @click="resumeHome(true)">重新加载首页</button>
      </view>
      <view v-else-if="!loaded" class="skeleton">
        <view class="sk-banner" />
        <view v-for="i in 4" :key="i" class="sk-row">
          <view class="sk-thumb" />
          <view class="sk-lines">
            <view class="sk-line" />
            <view class="sk-line short" />
          </view>
        </view>
      </view>

      <!-- ===== 区块渲染（M07 / M08） ===== -->
      <template v-if="loaded">
      <ShopDesign v-if="shopStore.design?.design" :render="shopStore.design" @select="selectDish($event)" />
      <view v-for="b in (shopStore.design?.design ? [] : blocks)" :key="b.blockId" class="block">
        <view v-if="b.itemsStatus === 'ERROR' || b.itemsStatus === 'LOADING'" class="recommendation-state">
          <text>{{ b.title }}</text><text class="muted">{{ b.itemsStatus === 'LOADING' ? '推荐内容读取中…' : b.itemsError }}</text>
          <text v-if="b.items.length" class="muted">上次读取 · 待刷新，当前不可选择</text>
          <button v-if="b.itemsStatus === 'ERROR'" @click="retryBlock(b)">重新读取推荐</button>
        </view>
        <template v-if="(b.itemsStatus !== 'ERROR' && b.itemsStatus !== 'LOADING') || b.items.length">
        <view v-if="b.type === 'DISH' && !b.items.length" class="recommendation-state">
          <text>暂无推荐</text><button @click="goMenu">查看完整菜单</button>
        </view>
        <!-- 轮播 banner -->
        <swiper
          v-else-if="b.type === 'BANNER'"
          class="banner"
          :indicator-dots="true"
          :autoplay="true"
          :circular="true"
          :interval="bannerInterval(b)"
          indicator-color="rgba(0,0,0,.2)"
          indicator-active-color="#FF6B35"
        >
          <swiper-item v-for="it in b.items" :key="it.itemId">
            <view class="banner-item" :style="bannerStyle(it)">
              <view class="banner-text">
                <text class="banner-title">{{ it.title }}</text>
                <text class="banner-sub">{{ it.sub }}</text>
              </view>
              <text class="banner-emoji">{{ it.emoji }}</text>
            </view>
          </swiper-item>
        </swiper>

        <!-- 其他区块：标题 + 内容 -->
        <template v-else>
          <view class="block-head">
            <text class="block-title">{{ b.title }}</text>
            <text v-if="b.type === 'COMBO'" class="block-more">左右滑动 ›</text>
          </view>

          <!-- ★ 套餐横向轮转：用户要求「多个推荐套餐可以轮转」 -->
          <scroll-view v-if="b.type === 'COMBO'" class="combo-scroll" scroll-x :show-scrollbar="false">
            <view class="combo-row">
              <view v-for="it in b.items" :key="it.itemId" class="combo-card" @click="addCombo(it, b)">
                <view class="combo-cover" :style="bannerStyle(it)">
                  <text class="combo-emoji">{{ it.emoji }}</text>
                  <text v-if="it.tag" class="combo-tag">{{ it.tag }}</text>
                </view>
                <text class="combo-name">{{ it.name }}</text>
                <text v-if="it.desc" class="combo-desc">{{ it.desc }}</text>
                <view class="row">
                  <text class="combo-price">¥{{ fen(it.price) }}</text>
                  <text v-if="it.originPrice && it.originPrice > it.price" class="combo-origin">¥{{ fen(it.originPrice) }}</text>
                </view>
              </view>
            </view>
          </scroll-view>

          <!-- 领券中心（type 4）：条目是券模板快照，首页做入口卡 + 首券引子 -->
          <view v-else-if="b.type === 'COUPON'" class="entry-card" @click="openCouponBlock(b)">
            <view class="entry-icon entry-icon-coupon"><text class="entry-emoji">🎟️</text></view>
            <view class="entry-info">
              <text class="entry-title">{{ b.title || '领券中心' }}</text>
              <text class="muted entry-sub">{{ couponLead(b) }}</text>
            </view>
            <text class="entry-arrow">›</text>
          </view>

          <!-- 储值入口（type 5）：无内容项，纯导航卡 -->
          <view v-else-if="b.type === 'STORED'" class="entry-card" @click="go('/pages/stored/index')">
            <view class="entry-icon entry-icon-stored"><text class="entry-emoji">💰</text></view>
            <view class="entry-info">
              <text class="entry-title">{{ b.title || '储值有礼' }}</text>
              <text class="muted entry-sub">充值享赠送金</text>
            </view>
            <text class="entry-arrow">›</text>
          </view>

          <!-- 菜品列表 -->
          <view v-else class="dish-list">
            <view v-for="it in b.items" :key="it.itemId" class="dish-row" :class="{ sold: it.soldOut || b.itemsStatus === 'ERROR' || b.itemsStatus === 'LOADING' }" @click="selectDish(it, b)">
              <view class="recommendation-cover">
                <image v-if="it.imageUrl && !imageFailures[it.itemId]" :src="it.imageUrl" mode="aspectFill" @error="imageFailures[it.itemId] = true" />
                <text v-else class="muted">暂无图片</text>
                <text v-if="it.soldOut" class="recommendation-sold">已售罄</text>
              </view>
              <view class="dish-info">
                <text class="dish-name">{{ it.name }}</text>
                <text class="muted">月售 {{ it.monthSales || 0 }}</text>
                <view class="row">
                  <text class="dish-price">¥{{ fen(it.price) }}</text>
                  <text v-if="it.vipPrice && it.vipPrice < it.price" class="tag tag-gold">
                    会员 ¥{{ fen(it.vipPrice) }}
                  </text>
                </view>
              </view>
              <view class="add-btn" :class="{ disabled: it.soldOut || !salesAllowed || b.itemsStatus === 'ERROR' || b.itemsStatus === 'LOADING' }" @click.stop="selectDish(it, b)">选</view>
            </view>
          </view>
        </template>
        </template>
      </view>

      <!-- F6：区块为空时的空态（此前主体直接白屏） -->
      <view v-if="loaded && !shopStore.design?.design && !blocks.length" class="blocks-empty">
        <text class="blocks-empty-emoji">🍽️</text>
        <text class="blocks-empty-title">今日暂无推荐</text>
        <text class="muted">完整菜单都在这里</text>
        <view class="blocks-empty-btn" @click="goMenu">去点餐</view>
      </view>

      </template>

      <view class="tail">
        <text class="muted">— 我是有底线的 —</text>
      </view>
    </view>

    <cart-bar :restricted="!salesAllowed" bottom="calc(100rpx + env(safe-area-inset-bottom))" />
    <view class="home-nav">
      <button @click="goMenu"><image src="/static/tabbar/home.png" /><text>点餐</text></button>
      <button @click="goOwnOrders"><image src="/static/tabbar/order.png" /><text>订单</text></button>
      <button @click="goMember"><image src="/static/tabbar/user.png" /><text>我的</text></button>
    </view>
    </template>
  </view>
</template>

<script>
import serviceStatusPage from '../../common/service-status-page.js'
import ServiceNotice from '../../components/service-notice.vue'
import ShopDesign from '../../components/shop-design.vue'
import { mapStores } from 'pinia'
import { useShopStore } from '../../store/shop.js'
import { useMemberStore } from '../../store/member.js'
import { useCartStore } from '../../store/cart.js'
import DishThumb from '../../components/dish-thumb.vue'
import CartBar from '../../components/cart-bar.vue'
import { fmtFen } from '../../common/money.js'
import * as api from '../../api/mini.js'
import { queueRecommendation } from '../../common/recommendation-selection.mjs'
import { currentEntry, selectEntry, parseEntry, shareEntryPath, entrySnapshot, isCurrentEntry } from '../../common/shop-entry.mjs'
import { getToken, setToken } from '../../api/http.js'

/** H5 模拟扫码的示例桌（F-01 四类拦截 + 正常桌；USE_MOCK 时 mock 层按 token 演绎） */
const MOCK_TABLES = [
  { token: 'qt_a01', name: 'A01 · 正常桌', desc: '空闲 · 大厅 4 座' },
  { token: 'qt_a02', name: 'A02 · 待清理', desc: '演示拦截文案' },
  { token: 'qt_b01', name: 'B01 · 停用', desc: '演示拦截文案' },
  { token: 'qt_invalid', name: '无效桌码', desc: '演示拦截文案' },
  { token: 'qt_closed', name: '打烊门店', desc: '演示拦截文案' }
]

export default {
  mixins: [serviceStatusPage],
  components: { ServiceNotice, DishThumb, CartBar, ShopDesign },
  data() {
    return {
      MOCK_TABLES,
      needsEntry: !currentEntry(),
      homeEntryPending: false,
      homeLoginPending: null,
      homeLoadError: '',
      imageFailures: {},
      /** H5 模拟扫码输入的桌码 */
      mockToken: ''
    }
  },
  computed: {
    ...mapStores(useShopStore, useMemberStore, useCartStore),
    shop() {
      return this.shopStore.shop || {}
    },
    blocks() {
      return this.shopStore.blocks || []
    },
    loaded() {
      return this.shopStore.loaded
    },
    openText() {
      return this.salesAllowed ? '接单中' : this.serviceMessage || '本店接单状态待核对'
    },
    // M-OBS-06：businessHours 空值/空数组不直出「[]」，只留营业状态
    hoursText() {
      const h = this.shop.businessHours
      if (!h || h === '[]' || (Array.isArray(h) && !h.length)) return ''
      return String(h)
    },
    avatarText() {
      const p = this.memberStore.profile
      return p ? (p.avatarText || p.nickname || '我') : '我'
    }
  },
  onShareAppMessage() { return { title: this.shopStore.shopName || '欢迎进店', path: shareEntryPath() } },
  onLoad(options) {
    this.homeEntryPending = true
    return this.enter(options).finally(() => { this.homeEntryPending = false })
  },
  onShow() {
    if (!this.homeEntryPending && !this.shopStore.loaded) return this.resumeHome()
  },
  onPullDownRefresh() {
    this.resumeHome(true).finally(() => uni.stopPullDownRefresh())
  },
  methods: {
    async resumeHome(force = false) {
      if (!currentEntry()) { this.needsEntry = true; return }
      const generation = this.serviceLifecycle
      const visible = () => this.serviceVisible && generation === this.serviceLifecycle
      if (!await this.ensureLogin()) return
      if (!visible()) return
      const token = getToken()
      await this.load(force)
      if (!visible()) return
      // A read may renew an expired identity and invalidate its first response.
      if (token !== getToken() && !this.shopStore.loaded) await this.load()
      if (visible()) await this.refreshBusiness()
    },
    fen(v) {
      return fmtFen(v || 0)
    },
    /**
     * 首页是小程序入口（扫桌码进来也落在首页）：先拿身份，再按是否有桌码分流，
     * 最后加载门店。扫码链路（F-01）不再「绑完留在首页」，而是按会话状态
     * 分流到人数选择页 / 点餐页 / 拦截页。
     */
    async enter(options) {
      const token = parseEntry(options)
      selectEntry(token)
      setToken('')
      this.shopStore.switchShop('')
      this.needsEntry = !token
      if (!token) return
      const entry = entrySnapshot()
      if (!await this.ensureLogin()) return
      if (!isCurrentEntry(entry)) return
      const live = this.captureServiceAction()
      await this.refreshService()
      if (!live()) return
      if (!token.startsWith('s_')) await this.scanEnter(token)
      else { await this.load(); if (live()) await this.refreshBusiness() }
    },
    async scanShop() {
      try {
        const result = await new Promise((resolve, reject) => uni.scanCode({ success: resolve, fail: reject }))
        const token = parseEntry(result)
        if (!token) { this.homeLoadError = '未识别到店铺码，请扫描店铺提供的小程序码'; return }
        await this.enter({ entryToken: token })
      } catch (e) { if (!String(e?.errMsg || '').includes('cancel')) this.homeLoadError = '扫码未成功，请重试' }
    },
    /**
     * 取桌码：支持两种进入形态（F-01/F-05）——
     * ① 普通链接参数 qrToken=xxx；② 微信小程序码的 scene（PRD：scene=桌码串）。
     * scene 经 encodeURIComponent 传递需先解码；兼容「k=v&k2=v2」与裸 token 两种内容。
     */
    pickQrToken(options) { return parseEntry(options) },
    /**
     * M12 扫码绑桌分流（F-01 主流程）：
     * 绑桌被拒 → 四类拦截页（无效/待清理/停用/打烊，文案对照 F-01 异常表）；
     * 会话无人数（首扫空桌）→ 人数选择页；有会话有人数（后扫者）→ 直进点餐页（D2）。
     * 门店打烊按现有口径由门店状态判断（A5：bind 拒绝路径 + 门店 status≠1 双保险）。
     */
    async scanEnter(qrToken) {
      const live=this.captureServiceAction()
      let vo = null
      let bindErr = null
      try {
        vo = await this.shopStore.bindTable(qrToken, undefined, { isCurrent: live })
      } catch (e) {
        if(!live() || e?.code === 4090)return
        this.showServiceError(e)
        bindErr = e
      }
      if(!live())return
      // 门店照常加载：拦截页要展示营业时间，人数页要门店名（失败不拦主流程）
      await this.load()
      if(!live())return
      if (bindErr) {
        if (this.showServiceError(bindErr)) return
        // 网络异常不是「四类拦截」：留在首页给一句提示即可，别把用户推去止步页
        if (bindErr.code === -1) {
          uni.showToast({ title: '网络异常，请重新扫码', icon: 'none', duration: 2200 })
          return
        }
        this.goBlocked(this.classifyBindError(bindErr))
        return
      }
      await this.refreshShopStatus()
      if(!live())return
      // Existing sessions and original orders remain reachable while new sales are closed.
      if (vo.isNew || vo.peopleCount == null) {
        uni.navigateTo({ url: '/pages/people/index' })
      } else {
        // 同桌后扫者：复用既有会话，不重选人数（F-01-AC-04）
        uni.showToast({ title: `已加入本桌点餐 · ${vo.tableNo}`, icon: 'none', duration: 1500 })
        uni.switchTab({ url: '/pages/menu/index' })
      }
    },
    /** 打烊副文案：带营业时间（F-01-AC-06 要求展示营业时间） */
    closedSub() {
      return '请以门店当前接单状态为准；原订单仍可从订单页查询'
    },
    /**
     * 绑桌失败 → 四类拦截（F-01 异常表）。后端 msg 口径与表文案不完全一致
     * （doc/02 M12 示例），按关键词归到 PRD 文案；归不进的如实透出后端 msg。
     */
    classifyBindError(e) {
      const msg = (e && e.msg) || ''
      if (msg.indexOf('打烊') >= 0) return { kind: 'closed', title: '门店已打烊', sub: this.closedSub() }
      if (msg.indexOf('清理') >= 0) return { kind: 'dirty', title: '该桌待清理', sub: '请联系店员处理后再扫码' }
      if (msg.indexOf('停用') >= 0) return { kind: 'off', title: '该桌暂不可用', sub: '请换一桌就座，或联系店员' }
      if (msg.indexOf('无效') >= 0 || msg.indexOf('桌码') >= 0 || (e && e.code === 1001)) {
        return { kind: 'invalid', title: '桌码无效', sub: '请联系店员重扫桌上二维码' }
      }
      return { kind: 'error', title: '暂时无法进入点餐', sub: msg || '请重新扫码或联系店员' }
    },
    /** 跳扫码拦截页（文案 encodeURIComponent，拦截页解码展示） */
    goBlocked(b) {
      const q = `kind=${b.kind}&title=${encodeURIComponent(b.title)}&sub=${encodeURIComponent(b.sub)}`
      uni.navigateTo({ url: '/pages/blocked/index?' + q })
    },
    /** H5 模拟扫码（F-01：真机扫码外的调试入口） */
    async mockScan(token) {
      const t = typeof token === 'string' ? token : this.mockToken
      if (!t || !t.trim()) {
        uni.showToast({ title: '请输入桌码', icon: 'none' })
        return
      }
      this.mockToken = t.trim()
      await this.enter({ qrToken: t.trim() })
    },
    /** 首页先核验缓存身份；仅凭证失效时重新登录，失败后不继续发业务请求。 */
    ensureLogin() {
      if (!currentEntry()) { this.needsEntry = true; return Promise.resolve(false) }
      if (this.homeLoginPending) return this.homeLoginPending
      this.homeLoadError = ''
      this.homeLoginPending = (async () => {
        let live = this.captureServiceAction()
        try {
          if (getToken()) {
            try {
              await api.getCustomerIdentity({ retryAuth: false })
              return live()
            } catch (e) {
              if (!live()) return false
              if (![2001, 2002].includes(e?.code)) throw e
              setToken('')
              live = this.captureServiceAction()
            }
          }
          const { code } = await new Promise((resolve, reject) =>
            uni.login({ success: resolve, fail: reject }))
          if (!live()) return false
          const entry = entrySnapshot()
          const r = await api.login(code, entry.token)
          if (!isCurrentEntry(entry)) return false
          if (!live()) return false
          if (!r?.token || !r?.shopId || !r?.merchantId) throw { msg: '登录响应不完整' }
          setToken(r.token)
          this.shopStore.switchShop(String(r.shopId))
          this.needsEntry = false
          return true
        } catch (e) {
          if (!live()) return false
          this.homeLoadError = e?.msg || '登录暂未成功，请重新加载首页'
          this.showServiceError(e)
          uni.showToast({ title: '登录失败，请下拉重试', icon: 'none' })
          return false
        }
      })().finally(() => { this.homeLoginPending = null })
      return this.homeLoginPending
    },
    async load(force = false) {
      const live=this.captureServiceAction()
      this.homeLoadError = ''
      try {
        await Promise.all([this.shopStore.load(force), this.memberStore.load()])
        if(!live())return
        // M-OBS-10：导航栏跟随真实门店名（pages.json 只留中性兜底「首页」）
        const name = this.shopStore.shop && this.shopStore.shop.name
        if (name) uni.setNavigationBarTitle({ title: name })
      } catch (e) {
        if(!live())return
        this.homeLoadError = e?.msg || '首页暂未读取成功，请重试'
        this.showServiceError(e)
        uni.showToast({ title: '加载失败，请下拉重试', icon: 'none' })
      }
    },
    async retryBlock(block) {
      if (block.itemsStatus === 'LOADING') return
      const live = this.captureServiceAction(), epoch = this.shopStore.shopEpoch, shopId = this.shopStore.shopId
      const current = () => live() && epoch === this.shopStore.shopEpoch && shopId === this.shopStore.shopId && this.blocks.includes(block)
      block.itemsStatus = 'LOADING'; block.itemsError = ''
      try { const items = await api.getHomeBlockItems(block.blockId); if (current()) { block.items = items; block.itemsStatus = 'SUCCESS' } }
      catch (error) {
        if (current()) {
          if (error?.retainPrevious !== true) block.items = []
          block.itemsStatus = 'ERROR'; block.itemsError = error?.msg || error?.message || '推荐内容读取失败'
        }
      }
      finally { if (block.itemsStatus === 'LOADING') { block.itemsStatus = 'ERROR'; block.itemsError = '读取已中断，请重试' } }
    },
    blockSelectable(block, item) {
      if (!block) return true // Existing non-block callers retain their original flow.
      const current = this.blocks.includes(block) && (!item || block.items.includes(item))
        && block.itemsStatus !== 'ERROR' && block.itemsStatus !== 'LOADING' && !this.shopStore.loading
      if (!current) uni.showToast({ title: '推荐内容待刷新，请重新读取后选择', icon: 'none' })
      return current
    },
    openCouponBlock(block) {
      if (this.blockSelectable(block)) this.go('/pages/coupon/index')
    },
    async selectDish(item, block) {
      if (!this.blockSelectable(block, item)) return
      if (item.soldOut) { uni.showToast({title:'该菜品已售罄',icon:'none'}); return }
      const live = this.captureServiceAction(), shopId = this.shopStore.shopId, epoch = this.shopStore.shopEpoch
      if (!await this.requireNewOrderService() || !live() || shopId !== this.shopStore.shopId || epoch !== this.shopStore.shopEpoch || !this.blockSelectable(block, item)) return
      queueRecommendation(item.dishId, this.shopStore)
      uni.switchTab({url:'/pages/menu/index'})
    },
    bannerStyle(it) {
      const c = it.bg || ['#FF8A4C', '#FF6B35']
      return `background:linear-gradient(135deg, ${c[0]} 0%, ${c[1]} 100%);`
    },
    /** banner 轮播间隔：区块 config.interval 秒（M07 契约），缺省 5s */
    bannerInterval(b) {
      return ((b && b.config && b.config.interval) || 5) * 1000
    },
    /** 领券入口引子：首个券条目的面额/门槛文案，无条目给通用文案 */
    couponLead(b) {
      const first = b.items && b.items[0]
      return (first && (first.sub || first.title)) || '领取优惠券'
    },
    go(url) {
      uni.navigateTo({ url })
    },
    goMenu() {
      uni.switchTab({ url: '/pages/menu/index' })
    },
    addCombo(it, block) {
      return this.selectDish(it, block)
    },
    goMember() {
      uni.switchTab({ url: '/pages/member/index' })
    }
  }
}
</script>

<style scoped>
.scan-entry { min-height: 70vh; padding: 64rpx; display: flex; flex-direction: column; align-items: stretch; justify-content: center; gap: 32rpx; text-align: center; }
.scan-entry-title { font-size: 44rpx; font-weight: 650; }
.home-nav { position:fixed;left:0;right:0;bottom:0;z-index:901;display:flex;height:calc(100rpx + env(safe-area-inset-bottom));box-sizing:border-box;padding-bottom:env(safe-area-inset-bottom);background:#fff;border-top:1rpx solid var(--line); }
.home-nav button { flex:1;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:4rpx;margin:0;padding:0;min-height:88rpx;border:0;border-radius:0;background:#fff;color:var(--text2);font-size:22rpx;line-height:1.2; }
.home-nav button::after { border:0; }
.home-nav image { width:48rpx;height:48rpx; }
.recommendation-state { padding:28rpx;background:var(--card);border-radius:16rpx; }
.recommendation-state text { display:block;margin-bottom:12rpx; }
.recommendation-state button { min-height:88rpx;font-size:26rpx; }
.recommendation-cover { width:110rpx;height:110rpx;flex-shrink:0;position:relative;background:var(--bg);display:flex;align-items:center;justify-content:center;border-radius:12rpx;overflow:hidden; }
.recommendation-cover image { width:100%;height:100%; }
.recommendation-cover>text { font-size:22rpx; }
.recommendation-sold { position:absolute;bottom:0;left:0;right:0;background:rgba(0,0,0,.6);color:#fff;text-align:center; }
.dish-row.sold { opacity:.6; }

/* 不锁 100vh、不自己造滚动容器：交给小程序原生页面滚动，性能最好 */
.page {
  min-height: 100vh;
  background: var(--bg);
}

.header {
  background: linear-gradient(135deg, #FF8A4C 0%, #FF6B35 100%);
  padding: 24rpx 28rpx 28rpx;
  color: #fff;
}

.shop-name {
  font-size: 34rpx;
  font-weight: 700;
}

.table-tag {
  margin-left: 14rpx;
  background: rgba(255, 255, 255, 0.25);
  padding: 4rpx 14rpx;
  border-radius: 8rpx;
  font-size: 22rpx;
}

.sub {
  display: block;
  margin-top: 8rpx;
  font-size: 22rpx;
  color: rgba(255, 255, 255, 0.85);
}

.avatar {
  width: 68rpx;
  height: 68rpx;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.25);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 28rpx;
  font-weight: 600;
}

.notice {
  margin-top: 20rpx;
  background: rgba(255, 255, 255, 0.18);
  border-radius: 10rpx;
  padding: 12rpx 16rpx;
  display: flex;
  align-items: center;
  gap: 10rpx;
}

.notice-text {
  font-size: 22rpx;
  color: rgba(255, 255, 255, 0.95);
  flex: 1;
}

.body {
  /* 给底部固定购物车栏留位置，否则最后一条内容会被挡住 */
  padding-bottom: calc(260rpx + env(safe-area-inset-bottom));
}

/* ===== H5 模拟扫码卡（仅 H5 编译产出，F-01 调试入口） ===== */
.mock-scan {
  margin: 20rpx 24rpx 0;
  background: linear-gradient(120deg, #FFF3EA, #fff);
  border: 2rpx dashed #F3C9B5;
  border-radius: 16rpx;
  padding: 24rpx;
}

.mock-title {
  display: block;
  font-size: 28rpx;
  font-weight: 600;
  margin-bottom: 6rpx;
}

.mock-row {
  display: flex;
  align-items: center;
  gap: 16rpx;
  margin-top: 16rpx;
}

.mock-input {
  flex: 1;
  height: 68rpx;
  background: #fff;
  border: 2rpx solid var(--line);
  border-radius: 10rpx;
  padding: 0 20rpx;
  font-size: 26rpx;
}

.mock-btn {
  background: var(--brand);
  color: #fff;
  font-size: 26rpx;
  padding: 0 28rpx;
  height: 68rpx;
  line-height: 68rpx;
  border-radius: 10rpx;
}

.mock-tiles {
  display: flex;
  flex-wrap: wrap;
  gap: 12rpx;
  margin-top: 16rpx;
}

.mock-tile {
  background: #fff;
  border: 2rpx solid var(--line);
  border-radius: 10rpx;
  padding: 10rpx 16rpx;
  display: flex;
  flex-direction: column;
}

.mock-tile-t {
  font-size: 24rpx;
  font-weight: 600;
}

.mock-tile-s {
  font-size: 20rpx;
  color: var(--text3);
}

/* ===== 骨架屏 ===== */
.skeleton {
  padding: 20rpx 24rpx;
}

.sk-banner {
  height: 220rpx;
  border-radius: 16rpx;
  background: #EDEEF0;
  animation: shimmer 1.2s infinite;
}

.sk-row {
  display: flex;
  margin-top: 24rpx;
  background: #fff;
  border-radius: 16rpx;
  padding: 20rpx;
}

.sk-thumb {
  width: 110rpx;
  height: 110rpx;
  border-radius: 12rpx;
  background: #EDEEF0;
  animation: shimmer 1.2s infinite;
}

.sk-lines {
  flex: 1;
  margin-left: 20rpx;
  padding-top: 10rpx;
}

.sk-line {
  height: 28rpx;
  border-radius: 8rpx;
  background: #EDEEF0;
  animation: shimmer 1.2s infinite;
}

.sk-line.short {
  width: 45%;
  margin-top: 20rpx;
  height: 24rpx;
}

@keyframes shimmer {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.5; }
}

.block {
  margin-top: 20rpx;
}

.banner {
  height: 220rpx;
  margin: 0 24rpx;
  border-radius: 16rpx;
  overflow: hidden;
}

.banner-item {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 36rpx;
}

.banner-title {
  display: block;
  color: #fff;
  font-size: 34rpx;
  font-weight: 700;
}

.banner-sub {
  display: block;
  color: rgba(255, 255, 255, 0.85);
  font-size: 22rpx;
  margin-top: 8rpx;
}

.banner-emoji {
  font-size: 76rpx;
}

.block-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 24rpx 28rpx 12rpx;
}

.block-title {
  font-size: 30rpx;
  font-weight: 700;
}

.block-more {
  font-size: 22rpx;
  color: var(--text3);
}

.combo-scroll {
  white-space: nowrap;
}

.combo-row {
  display: inline-flex;
  gap: 20rpx;
  padding: 0 28rpx;
}

.combo-card {
  width: 280rpx;
  background: #fff;
  border-radius: 16rpx;
  padding: 16rpx;
  white-space: normal;
}

.combo-cover {
  height: 150rpx;
  border-radius: 12rpx;
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
}

.combo-emoji {
  font-size: 56rpx;
}

.combo-tag {
  position: absolute;
  left: 10rpx;
  top: 10rpx;
  background: rgba(0, 0, 0, 0.35);
  color: #fff;
  font-size: 18rpx;
  padding: 2rpx 10rpx;
  border-radius: 6rpx;
}

.combo-name {
  display: block;
  font-size: 26rpx;
  font-weight: 600;
  margin-top: 12rpx;
}

.combo-desc {
  display: block;
  font-size: 20rpx;
  color: var(--text3);
  margin-top: 6rpx;
  height: 56rpx;
  overflow: hidden;
}

.combo-price {
  color: var(--brand);
  font-size: 30rpx;
  font-weight: 700;
}

.combo-origin {
  margin-left: 10rpx;
  font-size: 20rpx;
  color: var(--text3);
  text-decoration: line-through;
}

.dish-list {
  background: #fff;
  margin: 0 24rpx;
  border-radius: 16rpx;
  padding: 0 20rpx;
}

.dish-row {
  display: flex;
  align-items: center;
  padding: 20rpx 0;
  border-bottom: 2rpx solid var(--line);
}

.dish-row:last-child {
  border-bottom: none;
}

.dish-info {
  flex: 1;
  margin-left: 20rpx;
}

.dish-name {
  display: block;
  font-size: 28rpx;
  font-weight: 600;
}

.dish-price {
  color: var(--brand);
  font-size: 30rpx;
  font-weight: 700;
  margin-right: 12rpx;
}

.add-btn {
  width: 48rpx;
  height: 48rpx;
  line-height: 44rpx;
  text-align: center;
  border-radius: 50%;
  background: var(--brand);
  color: #fff;
  font-size: 30rpx;
}

.tail {
  text-align: center;
  padding: 40rpx 0 20rpx;
}

/* ===== 领券 / 储值入口卡（区块 type 4 / 5） ===== */
.entry-card {
  display: flex;
  align-items: center;
  gap: 20rpx;
  background: var(--card);
  border-radius: var(--radius);
  padding: 24rpx;
  margin-bottom: 24rpx;
}

.entry-icon {
  width: 88rpx;
  height: 88rpx;
  border-radius: 20rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.entry-icon-coupon {
  background: var(--brand-soft);
}

.entry-icon-stored {
  background: #F1E7FF;
}

.entry-emoji {
  font-size: 44rpx;
}

.entry-info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6rpx;
}

.entry-title {
  font-size: 30rpx;
  font-weight: 600;
  color: var(--text);
}

.entry-sub {
  font-size: 24rpx;
}

.entry-arrow {
  font-size: 40rpx;
  color: var(--text3);
}

/* ===== 区块空态（F6） ===== */
.blocks-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12rpx;
  padding: 100rpx 0 60rpx;
}

.blocks-empty-emoji {
  font-size: 88rpx;
}

.blocks-empty-title {
  font-size: 30rpx;
  font-weight: 600;
  color: var(--text);
}

.blocks-empty-btn {
  margin-top: 20rpx;
  background: var(--brand);
  color: #fff;
  font-size: 28rpx;
  padding: 16rpx 64rpx;
  border-radius: 999rpx;
}
</style>
