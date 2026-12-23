<template>
  <view class="page">
    <service-notice :message="serviceMessage" :loading="businessLoading" :view="serviceView" @refresh="refreshBusiness" @orders="goOwnOrders" />
    <button class="shop-entry" @click="goHome"><text>{{ shopStore.shop?.name || '门店首页' }}</text><text class="muted">门店信息 ›</text></button>
    <!-- ===== F-01/F-03 桌台信息栏：桌号 + 人数（可改）+ 我的订单入口（扫码会话中常驻） ===== -->
    <view v-if="shopStore.inSession" class="tblbar">
      <view class="tblbar-left" @click="openPeopleSheet">
        <text class="tblbar-no">{{ shopStore.tableNo }}</text>
        <text class="tblbar-ppl">{{ shopStore.peopleText || '未设置人数' }}</text>
        <text class="tblbar-edit">改人数 ›</text>
        <text v-if="!shopStore.peopleSynced" class="tblbar-warn">待同步</text>
      </view>
      <view class="tblbar-orders" @click="goMyOrders">我的订单 ›</view>
    </view>

    <view class="tblbar">
      <text v-if="addTo" class="muted">旧版加菜申请请先核对原单</text>
      <view class="tblbar-orders" @click="goCheckoutRecovery">核对上次点单 ›</view>
    </view>

    <view v-if="shopStore.loading" class="card menu-state">
      <text class="muted">正在读取菜单…</text>
    </view>
    <view v-else-if="shopStore.loadError" class="card menu-state">
      <text>{{ shopStore.loadError }}</text>
      <button class="btn btn-ghost" @click="retryMenu">重新读取菜单</button>
    </view>
    <view v-else-if="shopStore.loaded && !dishes.length" class="card menu-state">
      <text class="muted">本店暂无可展示的菜品</text>
    </view>
    <view v-else-if="shopStore.loaded" class="main">
    <!-- ===== 左侧分类 ===== -->
    <scroll-view class="cats" scroll-y>
      <view
        v-for="c in categories"
        :key="c.categoryId"
        class="cat"
        :class="{ active: currentCat === c.categoryId }"
        @click="pickCat(c.categoryId)"
      >
        <text>{{ c.name }}</text>
      </view>
    </scroll-view>

    <!--
      ===== 右侧菜品：全量展示，滚动到哪、左侧分类就跟到哪 =====
      原来按分类筛选只显示当前分类，用户看不到全貌，也失去了「上下浏览找菜」的直觉。
      改成全量 + 分类吸顶标题 + 滚动联动（点左侧跳到对应分类）。
    -->
    <scroll-view
      class="dishes"
      scroll-y
      :scroll-into-view="anchor"
      :scroll-with-animation="true"
      @scroll="onScroll"
    >
      <view
        v-for="g in grouped"
        :key="g.categoryId"
        :id="'cat-' + g.categoryId"
        class="cat-block"
      >
        <view class="cat-title">{{ g.name }}</view>
        <view v-for="d in g.dishes" :key="d.dishId" class="dish">
          <dish-thumb :emoji="d.emoji" :bg="d.bg" size="130rpx" :sold-out="d.soldOut" />

          <view class="info">
            <view class="row">
              <text class="name">{{ d.name }}</text>
              <text v-if="d.isCombo === 1" class="tag">套餐</text>
            </view>
            <text class="desc">{{ d.desc }}</text>
            <text class="muted">月售 {{ d.monthSales || 0 }}</text>

            <view class="row price-row">
              <text class="price">¥{{ fen(d.price) }}</text>
              <text v-if="d.vipPrice && d.vipPrice < d.price" class="tag tag-gold">会员 ¥{{ fen(d.vipPrice) }}</text>
            </view>
          </view>

          <view class="op">
            <!-- 套餐不叠加会员价、不可叠加券，这里给个明示 -->
            <qty-stepper
              v-if="countOf(d.dishId) > 0 && !needSpec(d)"
              :qty="countOf(d.dishId)"
              :disabled="d.soldOut || !salesAllowed"
              @inc="quickAdd(d)"
              @dec="quickDec(d)"
            />
            <view v-else class="pick" :class="{ disabled: d.soldOut || !salesAllowed }" @click="openSpec(d)">
              {{ needSpec(d) ? '选规格' : '＋' }}
            </view>
          </view>
        </view>
      </view>

      <view class="tail"><text class="muted">— 没有更多了 —</text></view>
    </scroll-view>
    </view>
    <!-- 身份更新会废弃整组旧读取；无当前结果时仍须保留同页恢复入口。 -->
    <view v-else class="card menu-state">
      <text>菜单需要重新读取，请重试</text>
      <button class="btn btn-ghost" @click="retryMenu">重新读取菜单</button>
    </view>

    <!-- 普通点餐：底部购物车栏；加菜模式：底部确认加菜 -->
    <cart-bar v-if="!addTo" :restricted="!salesAllowed" />

    <!-- 加菜模式：底部条常驻，否则一件都没选时用户出不去 -->
    <view v-else class="add-foot">
      <view class="add-exit" @click="exitAddMode">退出</view>
      <view class="add-left">
        <text v-if="cartStore.totalQty > 0" class="muted">已选 {{ cartStore.totalQty }} 件 · </text>
        <text class="muted" v-else>请选择菜品 · </text>
        <text class="add-price">¥{{ addTotalText }}</text>
      </view>
      <view class="add-btn" @click="confirmAddDish">
        查看原订单
      </view>
    </view>

    <!-- ===== 规格选择弹层 ===== -->
    <view v-if="specVisible" class="mask" @click="closeSpec">
      <view class="sheet" @click.stop>
        <text class="sheet-title">{{ curDish.name }}</text>

        <view v-if="(curDish.skus || []).length" class="group">
          <text class="group-title">规格</text>
          <view class="opts">
            <!-- 用 view 而非 text：text 上的 padding 在小程序里不生效，点击区会缩到只有文字 -->
            <view
              v-for="s in curDish.skus"
              :key="s.optionKey || s.skuId"
              class="opt"
              :class="{ on: curSku && curSku.skuId === s.skuId, disabled: s.status !== 1 || curDish.skuOptionsIncomplete }"
              @click="pickSku(s)"
            >{{ s.name }}<text v-if="s.status !== 1">（暂不可选）</text><text v-if="s.deltaPrice"> +¥{{ fen(s.deltaPrice) }}</text></view>
          </view>
        </view>

        <!-- 规格组：单选组（辣度）互斥，多选组（加料）可叠加；都可以不选 -->
        <view v-for="g in (curDish.specGroups || [])" :key="g.groupId" class="group">
          <view class="row">
            <text class="group-title">{{ g.groupName }}</text>
            <text class="group-tag">{{ g.multi ? '可多选' : '单选' }} · {{ g.required ? '必选' : '可不选' }}</text>
          </view>
          <view class="opts">
            <view
              v-for="s in g.items"
              :key="s.optionKey || s.specId"
              class="opt"
              :class="{ on: isSpecOn(s), disabled: curDish.specOptionsIncomplete }"
              @click="toggleSpec(g, s)"
            >{{ s.name }}<text v-if="s.deltaPrice"> +¥{{ fen(s.deltaPrice) }}</text></view>
          </view>
        </view>

        <text v-if="curDish.specOptionsIncomplete" class="spec-warning">规格信息不完整，请重新读取菜单后选择。</text>
        <text v-if="skuMessage" class="spec-warning">{{ skuMessage }}</text>
        <view class="sheet-foot">
          <view>
            <text class="muted">单价 </text>
            <text class="sheet-price">¥{{ fen(computedPrice) }}</text>
          </view>
          <view v-if="curDish.specOptionsIncomplete || skuMessage" class="sheet-btn" @click="refreshSpecMenu">重新读取菜单</view>
          <view v-else class="sheet-btn" @click="confirmAdd">加入购物车</view>
        </view>
      </view>
    </view>

    <!-- 人数修改采用版本检查，结果未知保留原请求。 -->
    <view v-if="peopleVisible" class="mask" @click="closePeopleSheet">
      <view class="sheet" @click.stop>
        <text class="sheet-title">修改用餐人数 · {{ shopStore.tableNo }} 桌</text>

        <view class="group">
          <view class="row">
            <text class="group-title">用餐人数（1–99）</text>
            <text v-if="shopStore.seats" class="group-tag">本桌座位数 {{ shopStore.seats }}</text>
          </view>
          <view class="people-row">
            <view class="people-stepper" @click="stepPeople(-1)">−</view>
            <input
              v-model="peopleText"
              class="people-input"
              type="number"
              maxlength="2"
              placeholder="1"
              @input="onPeopleInput"
            />
            <view class="people-stepper" @click="stepPeople(1)">＋</view>
            <text class="muted">人</text>
          </view>
          <text v-if="peopleOverSeats" class="people-hint">
            该桌座位数 {{ shopStore.seats }}，已选 {{ peopleValue || '—' }} 人——超出请与店员确认加座
          </text>
        </view>

        <view v-if="shopStore.peopleIntent" class="people-recovery">
          <text>上次保存 {{ shopStore.peopleIntent.peopleCount }} 人的结果待确认</text>
          <button :disabled="peopleSaving" @click="retryPeople">重试上次保存</button>
        </view>
        <view class="sheet-foot">
          <text class="muted">商户端桌台页修改会同步到这里</text>
          <view class="sheet-btn" :class="{ disabled: !peopleValue || peopleSaving }" @click="savePeople">
            {{ peopleSaving ? '保存中…' : '保存' }}
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script>
import serviceStatusPage from '../../common/service-status-page.js'
import ServiceNotice from '../../components/service-notice.vue'
import { mapStores } from 'pinia'
import { useShopStore } from '../../store/shop.js'
import { useCartStore } from '../../store/cart.js'
import DishThumb from '../../components/dish-thumb.vue'
import QtyStepper from '../../components/qty-stepper.vue'
import CartBar from '../../components/cart-bar.vue'
import { fmtFen } from '../../common/money.js'
import * as api from '../../api/mini.js'
import { takeRecommendation, clearRecommendation, recommendationScope } from '../../common/recommendation-selection.mjs'
import { getAddTo, setAddTo, clearAddTo } from '../../common/addto.js'

export default {
  mixins: [serviceStatusPage],
  components: { ServiceNotice, DishThumb, QtyStepper, CartBar },
    data() {
      return {
        currentCat: 0,
        specVisible: false,
      recommendationSelecting: false,
      recommendationContext: '',
        curDish: {},
        curSku: null,
        curSpecs: [],
        /** 加菜模式的订单号；为空则是普通点餐 */
        addTo: '',
        /** scroll-into-view 的锚点 id */
        anchor: '',
        /** 当前滚动位置 */
        scrollTop: 0,
        /** 每个分类在内容坐标系里的 top，用于判断当前处于哪个分类 */
        offsets: [],
        lastCalc: 0,
        anchorTimer: null,
        /** F-01 改人数弹层：显隐 / 输入值（字符串，允许清空重填）/ 保存中 */
        peopleVisible: false,
        peopleText: '',
        peopleSaving: false
      }
    },
  computed: {
    ...mapStores(useShopStore, useCartStore),
    categories() {
      return this.shopStore.categories
    },
    dishes() {
      return this.shopStore.dishes
    },
    /**
     * 按分类分组的全量菜品。
     * 空分类过滤掉，否则点击左侧会跳到一个空白锚点。
     *
     * <p>⚠️ 菜品上百道时全量渲染会掉帧，那时要上虚拟列表（recycle-list）。
     * 当前十来道菜，全量渲染反而最顺。
     */
    grouped() {
      return this.categories
        .map((c) => ({
          categoryId: c.categoryId,
          name: c.name,
          dishes: this.dishes.filter((d) => d.categoryId === c.categoryId)
        }))
        .filter((g) => g.dishes.length > 0)
    },

    /**
     * 菜品 → 份数 的索引表。
     *
     * <p>原来是在 v-for 里遍历购物车求和，复杂度 O(菜单项 × 购物车项)，
     * 菜单一长就明显掉帧。改成索引表后渲染时是 O(1)，
     * 而且这个 computed 只在购物车变化时重算一次。
     */
    qtyMap() {
      const map = {}
      for (const it of this.cartStore.items) {
        map[it.dishId] = (map[it.dishId] || 0) + it.qty
      }
      return map
    },

    skuMessage() {
      if (this.curDish.skuOptionsIncomplete || !(this.curDish.skus || []).length) return '规格信息待更新，请重新读取菜单后选择。'
      if (!this.curDish.skus.some(s => s.status === 1)) return '暂无可选规格，请重新读取菜单后选择。'
      return ''
    },
    computedPrice() {
      const d = this.curDish
      const delta = (this.curSku ? this.curSku.deltaPrice || 0 : 0)
        + this.curSpecs.reduce((a, s) => a + (s.deltaPrice || 0), 0)
      return (d.price || 0) + delta
    },
    /** 加菜金额：只算商品合计减会员价（加菜不参与券与积分，避免与已付部分混淆） */
    addTotalText() {
      const p = this.cartStore.localPreview
      if (!p) return '0.00'
      return fmtFen(p.originAmount - p.memberDiscount)
    },
    /** 弹层输入的人数（数字，0 = 未填/非法） */
    peopleValue() {
      return Math.min(99, Math.max(0, Math.floor(Number(this.peopleText) || 0)))
    },
    /** 手输超出座位数 → 提示但允许保存（D2 同人数选择页规则） */
    peopleOverSeats() {
      return !!this.peopleValue && !!this.shopStore.seats && this.peopleValue > this.shopStore.seats
    }
  },
  onLoad(q) {
    // 兼容直接带参跳转（虽然 tabBar 页实际收不到），正式链路走 setAddTo + switchTab
    if (q && q.addTo) setAddTo(q.addTo)
    this.syncAddMode()
    const cats = this.shopStore.categories
    this.currentCat = cats.length ? cats[0].categoryId : 0

    // 菜单到位后测量分类位置（联动要用）；已加载时也要测一次，否则 watch 不会触发
    Promise.resolve(this.shopStore.loaded ? null : this.shopStore.load())
      .then(() => this.measureOffsets())
      .catch(() => {})
  },
  onShow() {
    const selectionLive = this.captureServiceAction()
    this.peopleSaving=false
    // tabBar 页首次创建后不会再走 onLoad，加菜模式的进出统一在这里判断
    this.syncAddMode()
    // tabBar 页面可能一直存活；App 隐藏或身份/门店失效后由当前页补齐菜单。
    // onLoad 与 onShow 的同上下文读取由 store 合并。
    Promise.resolve(this.shopStore.load())
      .then(() => { this.measureOffsets(); if (selectionLive()) this.consumeRecommendation() })
      .catch(() => {})
    // F-01：店员端改人数/清台后静默回拉会话（M13），信息栏跟着变（AC-07 反向同步）
    if (this.shopStore.inSession) this.shopStore.refreshSession()
  },
  onHide() { clearRecommendation(); this.specVisible = false },
  watch: {
    categories(v) {
      if (!v.some(c => c.categoryId === this.currentCat)) this.currentCat = v.length ? v[0].categoryId : 0
    },
    grouped(v) {
      if (!this.currentCat && v.length) this.currentCat = v[0].categoryId
      this.measureOffsets()
    }
  },
  methods: {
    consumeRecommendation() {
      if (!this.shopStore.loaded) return
      const dishId = takeRecommendation(this.shopStore)
      if (dishId == null) return
      const dish = this.dishes.find(item => String(item.dishId) === dishId)
      if (!dish || dish.soldOut) { uni.showToast({title:dish ? '该菜品已售罄' : '该推荐菜品已下架，请重新选择',icon:'none'}); return }
      this.recommendationContext = recommendationScope(this.shopStore)
      this.curDish = dish; this.curSku = null; this.curSpecs = []; this.recommendationSelecting = true; this.specVisible = true
      this.pickCat(dish.categoryId)
    },
    async retryMenu() {
      if (this.shopStore.loading) return
      const selectionLive = this.captureServiceAction()
      try { await this.shopStore.load(true); this.measureOffsets(); if (selectionLive()) this.consumeRecommendation() } catch (_) { /* store 提供可重试错误态 */ }
    },
    async addForSubject(dish,sku,specs){
      if(this.addTo){uni.showToast({title:'请先核对旧版原订单，退出后重新选菜',icon:'none'});return false}
      if(!await this.requireNewOrderService())return false
      const live=this.captureServiceAction(),context={shopId:this.shopStore.shopId,sessionNo:this.shopStore.sessionNo,epoch:this.shopStore.shopEpoch}
      const current=()=>live()&&this.salesAllowed&&context.epoch===this.shopStore.shopEpoch&&context.shopId===this.shopStore.shopId&&context.sessionNo===this.shopStore.sessionNo
      try{await this.cartStore.prepareSubject(context,{isCurrent:current});if(!current())return false;this.cartStore.add(dish,sku,specs);return true}
      catch(e){if(live())uni.showToast({title:e?.msg||e?.message||'请重新确认点餐身份',icon:'none'});return false}
    },
    /**
     * 同步加菜模式。
     * <b>只在「进入」时清空购物车一次</b> —— 放进 onShow 里无条件 clear，
     * 会把用户刚选好的菜一起清掉。
     */
    syncAddMode() {
      const v = getAddTo()
      if (v && v !== this.addTo) {
        this.addTo = v
        uni.setNavigationBarTitle({ title: '核对原订单' })
      } else if (!v && this.addTo) {
        this.addTo = ''
        uni.setNavigationBarTitle({ title: '点餐' })
      }
    },

    /** 放弃加菜：清掉状态，回到普通点餐 */
    exitAddMode() {
      clearAddTo()
      this.addTo = ''
      this.cartStore.clear()
      uni.setNavigationBarTitle({ title: '点餐' })
    },
    /** ===== F-03 我的订单入口：本人订单（拼桌隔离，列表页标注） ===== */
    goMyOrders() {
      uni.switchTab({ url: '/pages/order/list' })
    },
    goHome(){uni.navigateTo({url:'/pages/home/index'})},
    goCheckoutRecovery(){uni.navigateTo({url:'/pages/confirm/index'})},
    /** ===== F-01 改人数弹层 ===== */
    openPeopleSheet() {
      this.peopleText = this.shopStore.peopleCount ? String(this.shopStore.peopleCount) : ''
      this.peopleVisible = true
    },
    closePeopleSheet() {
      this.peopleVisible = false
    },
    onPeopleInput(e) {
      const raw = String((e && e.detail && e.detail.value) || '').replace(/\D/g, '')
      let v = raw
      if (Number(v) > 99) v = '99'
      if (raw !== v) this.$nextTick(() => { this.peopleText = v })
    },
    /** 步进 ±1（夹在 1–99） */
    stepPeople(d) {
      const v = Math.min(99, Math.max(1, (this.peopleValue || 1) + d))
      this.peopleText = String(v)
    },
    /** 保存人数：版本冲突需重新确认，未知结果只重试原请求 */
    async retryPeople() {
      if (!this.shopStore.peopleIntent) return
      this.peopleText = String(this.shopStore.peopleIntent.peopleCount)
      await this.savePeople()
    },
    async savePeople() {
      if (this.peopleSaving) return
      const n = this.peopleValue
      if (!n || n < 1) {
        uni.showToast({ title: '请输入 1–99 的人数', icon: 'none' })
        return
      }
      this.peopleSaving = true
      const live=this.captureServiceAction()
      try {
        const r = await this.shopStore.savePeople(n)
        if(!live())return
        if (r !== 'ok') {
          uni.showToast({ title: '用餐会话已变化，请查看当前桌台', icon: 'none' })
          return
        }
        uni.showToast({ title: `人数已确认：${this.shopStore.peopleCount} 人`, icon: 'none' })
        this.peopleVisible = false
      } catch (e) {
        if(!live())return
        this.showServiceError(e)
        uni.showToast({ title: (e && e.msg) || '保存失败，请重试', icon: 'none' })
      } finally {
        if(live())this.peopleSaving = false
      }
    },
    fen(v) {
      return fmtFen(v || 0)
    },
    /**
     * 点左侧分类 → 右侧滚过去。
     *
     * <p>★ 坑：<code>scroll-into-view</code> 只在<b>值变化</b>时触发，
     * 连点同一个分类不会有任何反应。所以先置空再赋值。
     */
    pickCat(id) {
      this.currentCat = id
      this.anchor = ''
      this.$nextTick(() => {
        this.anchor = 'cat-' + id
        // 动画结束后清掉锚点，避免后续手动滚动时被反复拉回
        if (this.anchorTimer) clearTimeout(this.anchorTimer)
        this.anchorTimer = setTimeout(() => { this.anchor = '' }, 700)
      })
    },

    /**
     * 滚动 → 反推当前分类，高亮左侧。
     *
     * <p>@scroll 每帧都会触发，必须节流，否则每次滚动都在跑循环 + 触发渲染。
     */
    onScroll(e) {
      this.scrollTop = e.detail.scrollTop || 0
      const now = Date.now()
      if (now - this.lastCalc < 80) return
      this.lastCalc = now

      if (!this.offsets.length) return
      let cur = this.offsets[0].id
      for (const o of this.offsets) {
        // 留 4px 容差，滚到标题刚露头时就算进入该分类
        if (this.scrollTop >= o.top - 4) cur = o.id
      }
      if (cur !== this.currentCat) this.currentCat = cur
    },

    /** 测量各分类的位置（必须等渲染完成，小程序渲染是异步的，留一帧） */
    measureOffsets() {
      if (!this.grouped.length) return
      setTimeout(() => {
        const q = uni.createSelectorQuery().in(this)
        q.select('.dishes').boundingClientRect()
        for (const g of this.grouped) {
          q.select('#cat-' + g.categoryId).boundingClientRect()
        }
        q.exec((res) => {
          if (!res || res.length < 2) return
          const container = res[0]
          // 视口坐标 → 内容坐标：减去容器 top，再加上当前已滚动的距离
          this.offsets = this.grouped.map((g, i) => ({
            id: g.categoryId,
            top: (res[i + 1] ? res[i + 1].top : 0) - (container ? container.top : 0) + this.scrollTop
          }))
        })
      })
    },
    /** 是否需要弹规格层：多个 sku 或有规格组 */
    needSpec(d) {
      return d.specOptionsIncomplete || d.skuOptionsIncomplete || !this.defaultSku(d)
        || (d.specGroups && d.specGroups.length > 0)
    },
    defaultSku(d) {
      if (d.skuOptionsIncomplete || d.skus?.length !== 1) return null
      return d.skus.find(s => s.skuId === d.defaultSkuId && s.status === 1) || null
    },
    pickSku(s) {
      if (this.curDish.skuOptionsIncomplete || s.status !== 1 || !this.curDish.skus.includes(s)) return
      this.curSku = s
    },
    /** 该菜品在购物车里的总份数（按菜品聚合，不含规格维度） */
    countOf(dishId) {
      return this.qtyMap[dishId] || 0
    },
    async quickAdd(d) {
      if (d.soldOut) return
      if (this.needSpec(d)) return this.openSpec(d)
      await this.addForSubject(d, this.defaultSku(d), [])
    },
    quickDec(d) {
      const line = this.cartStore.items.filter((i) => i.dishId === d.dishId)[0]
      if (line) this.cartStore.dec(line.key)
    },
    async openSpec(d) {
      this.recommendationSelecting = false
      if (d.soldOut) {
        uni.showToast({ title: '该菜品已售罄', icon: 'none' })
        return
      }
      this.curDish = d
      this.curSku = this.defaultSku(d)
      this.curSpecs = []
      // 单一规格且无口味时直接加，不打扰用户
      if (!this.needSpec(d)) {
        if(!await this.addForSubject(d, this.curSku, []))return
        uni.showToast({ title: `已加入 ${d.name}`, icon: 'none', duration: 1000 })
        return
      }
      this.specVisible = true
    },
    isSpecOn(s) {
      return this.curSpecs.indexOf(s) >= 0
    },
    /**
     * 选择规格。
     * 单选组（辣度）互斥：选新的会替掉同组旧的；再点一次已选中的取消 —— 因为组是「可不选」的。
     * 多选组（加料）叠加：点一次加、再点一次取消。
     */
    toggleSpec(g, s) {
      if (this.curDish.specOptionsIncomplete || this.skuMessage) return
      if (g.multi) {
        const i = this.curSpecs.indexOf(s)
        if (i >= 0) this.curSpecs.splice(i, 1)
        else this.curSpecs.push(s)
        return
      }
      const already = this.curSpecs.indexOf(s) >= 0
      // 单选组：先清掉本组其他选项
      this.curSpecs = this.curSpecs.filter((x) => (g.items || []).indexOf(x) < 0)
      if (!already) this.curSpecs.push(s)
    },
    closeSpec() {
      this.specVisible = false
    },
    async refreshSpecMenu() {
      this.closeSpec()
      await this.retryMenu()
    },
    async confirmAdd() {
      if (this.curDish.specOptionsIncomplete || this.skuMessage) return
      if (this.recommendationSelecting && this.recommendationContext !== recommendationScope(this.shopStore)) { this.specVisible = false; uni.showToast({title:'门店或身份已变化，请重新选择',icon:'none'}); return }
      if (!this.curSku || this.curSku.status !== 1) { uni.showToast({title:'请选择规格',icon:'none'}); return }
      // 必选组没选就挡下来（当前数据里没有必选组，留着给以后加「必选口味」用）
      for (const g of (this.curDish.specGroups || [])) {
        if (!g.required) continue
        const picked = this.curSpecs.some((s) => (g.items || []).indexOf(s) >= 0)
        if (!picked) {
          uni.showToast({ title: `请选择${g.groupName}`, icon: 'none' })
          return
        }
      }
      if(!await this.addForSubject(this.curDish, this.curSku, [...this.curSpecs]))return
      this.specVisible = false
      uni.showToast({ title: `已加入 ${this.curDish.name}`, icon: 'none', duration: 1000 })
    },
    /** Legacy add-to has no idempotency contract. Retain its inputs and only open the original. */
    confirmAddDish() {
      const orderNo = this.addTo
      if (!orderNo) return
      uni.navigateTo({url:'/pages/order/index?orderNo='+encodeURIComponent(orderNo)})
    }
  }
}
</script>

<style scoped>
/*
 * F-01 桌台信息栏后改为纵向两段：上信息栏、下「分类+菜品」横向区。
 * .main 必须显式 min-height:0，否则内容区会被 scroll-view 撑破 100vh。
 */
.page {
  height: 100vh;
  display: flex;
  flex-direction: column;
}

.menu-state {
  text-align: center;
}
.shop-entry { flex-shrink:0;display:flex;align-items:center;justify-content:space-between;gap:16rpx;min-height:88rpx;margin:0;padding:12rpx 24rpx;border-radius:0;background:#fff;font-size:28rpx;line-height:1.5;text-align:left; }
.shop-entry::after { border:0; }
.shop-entry text:first-child { min-width:0;overflow-wrap:anywhere;font-weight:600; }
.shop-entry .muted { flex-shrink:0;font-size:24rpx; }
.menu-state .btn {
  margin-top: 24rpx;
}

/* ===== 桌台信息栏（F-01-AC-02/04/07） ===== */
.tblbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: #fff;
  border-bottom: 2rpx solid var(--line);
  padding: 16rpx 24rpx;
}

.tblbar-left {
  display: flex;
  align-items: center;
  gap: 14rpx;
  /* 点击区撑满左侧（text 的点击区只有文字本身） */
  padding: 6rpx 0;
}

.tblbar-no {
  font-size: 32rpx;
  font-weight: 700;
  color: var(--brand-dark);
}

.tblbar-ppl {
  font-size: 26rpx;
  color: var(--text2);
}

.tblbar-edit {
  font-size: 22rpx;
  color: var(--text3);
  background: #F3F4F6;
  border-radius: 20rpx;
  padding: 4rpx 14rpx;
}

.tblbar-warn {
  font-size: 20rpx;
  color: var(--gold);
  background: #FBF3E4;
  border-radius: 6rpx;
  padding: 2rpx 10rpx;
}

.tblbar-orders {
  font-size: 24rpx;
  color: var(--brand-dark);
  background: var(--brand-soft);
  border-radius: 26rpx;
  padding: 10rpx 22rpx;
}

.main {
  flex: 1;
  min-height: 0;
  display: flex;
}

.cats {
  width: 180rpx;
  background: #F0F1F3;
}

.cat {
  padding: 32rpx 20rpx;
  font-size: 26rpx;
  color: var(--text2);
  text-align: center;
}

.cat.active {
  background: #fff;
  color: var(--brand-dark);
  font-weight: 700;
  position: relative;
}

.cat.active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 32rpx;
  bottom: 32rpx;
  width: 6rpx;
  background: var(--brand);
  border-radius: 3rpx;
}

.dishes {
  flex: 1;
  background: #fff;
  padding: 0 20rpx 200rpx;
}

/* 分类标题吸顶：滚动时始终能看到自己在哪个分类 */
.cat-title {
  position: sticky;
  top: 0;
  z-index: 5;
  background: #fff;
  padding: 20rpx 4rpx 12rpx;
  font-size: 26rpx;
  font-weight: 700;
  color: var(--text2);
  border-bottom: 2rpx solid var(--line);
}

.dish {
  display: flex;
  padding: 24rpx 0;
  border-bottom: 2rpx solid var(--line);
}

.info {
  flex: 1;
  margin-left: 20rpx;
}

.name {
  font-size: 28rpx;
  font-weight: 600;
  margin-right: 10rpx;
}

.desc {
  display: block;
  font-size: 22rpx;
  color: var(--text3);
  margin: 6rpx 0;
}

.price-row {
  margin-top: 8rpx;
}

.op {
  display: flex;
  align-items: center;
}

.pick {
  background: var(--brand);
  color: #fff;
  font-size: 24rpx;
  padding: 10rpx 24rpx;
  border-radius: 28rpx;
}

.pick.disabled {
  background: #D8D8DD;
}

.tail {
  text-align: center;
  padding: 30rpx 0;
}

/* ===== 规格弹层 ===== */
.mask {
  position: fixed;
  left: 0;
  right: 0;
  top: 0;
  bottom: 0;
  background: rgba(0, 0, 0, 0.45);
  z-index: 1000;
  display: flex;
  align-items: flex-end;
}

.sheet {
  width: 100%;
  background: #fff;
  border-radius: 24rpx 24rpx 0 0;
  padding: 32rpx 28rpx calc(32rpx + env(safe-area-inset-bottom));
}

.sheet-title {
  font-size: 32rpx;
  font-weight: 700;
}

.group {
  margin-top: 28rpx;
}

.group-title {
  display: block;
  font-size: 24rpx;
  color: var(--text3);
  margin-bottom: 14rpx;
}

/* 规格组的辅助说明（可多选/必选）与人数弹层的座位数说明共用 */
.group-tag {
  font-size: 20rpx;
  color: var(--text3);
  background: #F3F4F6;
  border-radius: 6rpx;
  padding: 2rpx 10rpx;
}

.opts {
  display: flex;
  flex-wrap: wrap;
  gap: 16rpx;
}

.opt {
  padding: 12rpx 28rpx;
  border-radius: 30rpx;
  background: #F3F4F6;
  font-size: 26rpx;
  color: var(--text2);
}

.spec-warning {
  display: block;
  color: var(--text2);
  margin-top: 20rpx;
}

.opt.disabled {
  color: var(--text3);
}

.opt.on {
  background: var(--brand-soft);
  color: var(--brand-dark);
  font-weight: 600;
}

.sheet-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 36rpx;
}

.sheet-price {
  color: var(--brand);
  font-size: 36rpx;
  font-weight: 700;
}

.sheet-btn {
  background: var(--brand);
  color: #fff;
  padding: 18rpx 48rpx;
  border-radius: 36rpx;
  font-size: 28rpx;
  font-weight: 600;
}

.sheet-btn.disabled {
  background: #D8D8DD;
}

/* ===== F-01 改人数弹层 ===== */
.people-row {
  display: flex;
  align-items: center;
  gap: 16rpx;
}

.people-stepper {
  width: 64rpx;
  height: 64rpx;
  line-height: 60rpx;
  text-align: center;
  border-radius: 12rpx;
  background: #F3F4F6;
  font-size: 34rpx;
  color: var(--text2);
}

.people-input {
  width: 160rpx;
  height: 64rpx;
  background: #F3F4F6;
  border-radius: 10rpx;
  padding: 0 20rpx;
  text-align: center;
  font-size: 30rpx;
}

.people-hint {
  display: block;
  margin-top: 14rpx;
  font-size: 22rpx;
  color: var(--gold);
  line-height: 1.6;
}

/* ===== 加菜模式底部条 ===== */
.add-foot {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  background: #2B2B2F;
  display: flex;
  align-items: center;
  /*
   * ★ tabBar 页不要加 env(safe-area-inset-bottom)：
   * 视口不含 tabBar，安全区已经被 tabBar 吃掉了，这里再让一次就凭空撑高一截。
   * （cart / confirm 是非 tabBar 页，才需要加。）
   */
  padding: 16rpx 28rpx;
  z-index: 900;
}

.add-exit {
  font-size: 24rpx;
  color: rgba(255, 255, 255, 0.7);
  padding-right: 20rpx;
}

.add-left {
  flex: 1;
}

.add-price {
  color: #fff;
  font-size: 34rpx;
  font-weight: 700;
}

.add-btn {
  background: var(--brand);
  color: #fff;
  padding: 14rpx 40rpx;
  border-radius: 34rpx;
  font-size: 28rpx;
  font-weight: 600;
}

.add-btn.disabled {
  background: #6B6B73;
}
.people-recovery { padding: 24rpx; background: #FFF4E0; color: #8A5B00; font-size: 26rpx; }
.people-recovery button { margin-top: 12rpx; min-height: 88rpx; font-size: 28rpx; color: var(--brand-dark); background: white; }
</style>
