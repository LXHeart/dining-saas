<template>
  <view class="page">
    <service-notice :message="serviceMessage" :loading="businessLoading" :view="serviceView" @refresh="refreshBusiness" @orders="goOwnOrders" />
    <!-- ===== 桌台信息头（门店名 / 桌号大字 / 区域 · 座位数） ===== -->
    <view class="head">
      <view class="tbl">{{ shopStore.tableNo || '桌台' }}</view>
      <view class="sub">
        {{ [shopStore.areaName, seatsText, shopName].filter(Boolean).join(' · ') }}
      </view>
    </view>

    <view class="card">
      <text class="q">本次几位用餐？</text>
      <text class="muted">人数只作服务记录，不参与计费。</text>

      <!-- 快速点选：1 ~ 座位数（D2：封顶=座位数；超过走「更多」手输） -->
      <view class="pgrid">
        <view
          v-for="n in quickMax"
          :key="n"
          :id="'people-' + n"
          class="pcell"
          :class="{ on: picked === n && !manual }"
          @click="pick(n)"
        >{{ n }}</view>
        <view class="pcell more" :class="{ on: !!manual }" @click="openManual">更多…</view>
      </view>

      <!-- 手输（1–99）：座位数装不下时从这里输入（D2：超出允许继续，仅提示） -->
      <view v-if="manualOpen" class="pinput">
        <input
          v-model="manual"
          class="pinput-field"
          type="number"
          placeholder="输入人数（1–99）"
          maxlength="2"
          @input="onManual"
        />
        <text class="muted">人</text>
      </view>

      <!-- 超出座位数提示（F-01-AC-03）：提示但不拦截 -->
      <view class="hint" :class="{ show: overSeats }">
        该桌座位数 {{ shopStore.seats }}，已选 {{ picked }} 人——超出座位数请与店员确认加座
      </view>

      <view v-if="shopStore.peopleIntent" class="recovery">
        <text>上次保存 {{ shopStore.peopleIntent.peopleCount }} 人的结果待确认</text>
        <button class="recovery-btn" :disabled="opening" @click="retryPeople">重试上次保存</button>
      </view>
      <view class="btn-start" :class="{ disabled: !picked || opening }" @click="startOrder">
        {{ opening ? '开台中…' : `开始点餐（${picked || '—'} 人）` }}
      </view>

      <text class="tip">人数之后可在点餐页修改 · 同桌后扫码的人不再重选</text>
    </view>
  </view>
</template>

<script>
import serviceStatusPage from '../../common/service-status-page.js'
import ServiceNotice from '../../components/service-notice.vue'
import { mapStores } from 'pinia'
import { useShopStore } from '../../store/shop.js'

export default {
  mixins: [serviceStatusPage],
  components:{ServiceNotice},
  data() {
    return {
      /** 快速点选的人数（0 = 未选） */
      picked: 0,
      /** 手输值（字符串，允许清空重填）；非空时优先生效 */
      manual: '',
      manualOpen: false,
      opening: false
    }
  },
  computed: {
    ...mapStores(useShopStore),
    shopName() {
      return (this.shopStore.shop && this.shopStore.shop.name) || ''
    },
    /** 座位数未知时不误导（M12 契约 seats 必返，这里只是兜底） */
    seatsText() {
      return this.shopStore.seats ? `${this.shopStore.seats} 座` : ''
    },
    /** 快速点选格数：座位数封顶，最多 8 格（再多不如手输） */
    quickMax() {
      const seats = this.shopStore.seats
      if (!seats) return 6
      return Math.max(1, Math.min(seats, 8))
    },
    /** 手输超出座位数 → 提示（仍可继续，D2） */
    overSeats() {
      if (!this.picked || !this.shopStore.seats) return false
      return this.picked > this.shopStore.seats
    }
  },
  onLoad() {
    // 门店名/区域兜底：扫码链路里首页已 bind + load；直接打开本页（H5 调试）时补一次
    if (!this.shopStore.loaded) this.shopStore.load().catch(() => {})
    if (!this.shopStore.seats && this.shopStore.inSession) this.shopStore.refreshSession()
  },
  onShow(){this.opening=false},
  methods: {
    async retryPeople() {
      if (!this.shopStore.peopleIntent) return
      this.picked = this.shopStore.peopleIntent.peopleCount
      await this.startOrder()
    },
    pick(n) {
      this.picked = n
      this.manual = ''
    },
    openManual() {
      this.manualOpen = true
      this.picked = 0
    },
    /** 手输只留数字并夹在 1–99（D2 规则），非法输入按 0 处理由按钮拦下 */
    onManual(e) {
      const raw = String((e && e.detail && e.detail.value) || '').replace(/\D/g, '')
      let v = raw
      if (Number(v) > 99) v = '99'
      this.manual = v
      this.picked = Number(v) || 0
      // 超出时回写，避免显示 123 实际按 99 提交
      if (raw !== v) {
        this.$nextTick(() => { this.manual = v })
      }
    },
    /** 人数经服务端确认后进入点餐；结果未知时保留原请求。 */
    async startOrder() {
      if (this.opening) return
      const n = this.picked
      if (!n || n < 1) {
        uni.showToast({ title: '请先选择用餐人数', icon: 'none' })
        return
      }
      const live=this.captureServiceAction()
      if (!this.shopStore.inSession && !await this.requireNewOrderService()) return
      if(!live())return
      this.opening = true
      try {
        const r = await this.shopStore.savePeople(n)
        if(!live())return
        if (r !== 'ok') {
          uni.showToast({ title: '用餐会话已变化，请查看当前桌台', icon: 'none' })
          return
        }
        uni.showToast({ title: `人数已确认：${this.shopStore.peopleCount} 人`, icon: 'none' })
        uni.switchTab({ url: '/pages/menu/index' })
      } catch (e) {
        if(!live())return
        this.showServiceError(e)
        uni.showToast({ title: (e && e.msg) || '开台失败，请重试', icon: 'none', duration: 2200 })
      } finally {
        if(live())this.opening = false
      }
    }
  }
}
</script>

<style scoped>
.page {
  min-height: 100vh;
  background: var(--bg);
}

.head {
  background: var(--card);
  padding: 56rpx 28rpx 44rpx;
  text-align: center;
  color: var(--text);
}

.tbl {
  font-size: 44rpx;
  font-weight: 700;
  letter-spacing: 4rpx;
}

.head .sub {
  display: block;
  margin-top: 14rpx;
  font-size: 24rpx;
  color: var(--text2);
}

.card {
  background: var(--card);
  border-radius: var(--radius);
  margin: 24rpx;
  padding: 36rpx 28rpx;
}

.q {
  display: block;
  font-size: 34rpx;
  font-weight: 700;
  margin-bottom: 14rpx;
}

/* 人数点选网格：4 列，格子用 view 保证点击区 */
.pgrid {
  margin-top: 28rpx;
  display: flex;
  flex-wrap: wrap;
  gap: 20rpx;
}

.pcell {
  width: calc((100% - 60rpx) / 4);
  height: 96rpx;
  line-height: 96rpx;
  text-align: center;
  border-radius: 14rpx;
  background: #F3F4F6;
  font-size: 30rpx;
  color: var(--text2);
  box-sizing: border-box;
}

.pcell.on {
  background: var(--brand-soft);
  color: var(--brand-dark);
  font-weight: 700;
  border: 2rpx solid var(--brand);
}

.pcell.more {
  background: #FBF3E4;
  color: #8A6A2F;
}

.pinput {
  display: flex;
  align-items: center;
  gap: 14rpx;
  margin-top: 24rpx;
}

.pinput-field {
  flex: 1;
  height: 76rpx;
  background: #F3F4F6;
  border-radius: 12rpx;
  padding: 0 24rpx;
  font-size: 30rpx;
}

.hint {
  margin-top: 22rpx;
  font-size: 22rpx;
  color: var(--gold);
  line-height: 1.6;
  display: none;
}

.hint.show {
  display: block;
}

.btn-start {
  margin-top: 36rpx;
  height: 92rpx;
  line-height: 92rpx;
  text-align: center;
  border-radius: 46rpx;
  background: var(--brand);
  color: #fff;
  font-size: 32rpx;
  font-weight: 600;
}

.btn-start.disabled {
  background: #D8D8DD;
}

.tip {
  display: block;
  margin-top: 20rpx;
  text-align: center;
  font-size: 22rpx;
  color: var(--text3);
}
.recovery { margin-top: 24rpx; padding: 20rpx; background: #FFF4E0; color: #8A5B00; font-size: 26rpx; }
.recovery-btn { margin-top: 12rpx; min-height: 88rpx; font-size: 28rpx; color: var(--brand-dark); background: white; }
</style>
