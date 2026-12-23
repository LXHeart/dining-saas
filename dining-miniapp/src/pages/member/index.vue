<template>
  <view class="page">
    <scroll-view class="body" scroll-y>
      <!-- ===== 游客态（F-02 D1/F-02-AC-03）：不显示资产数据，给开通引导 ===== -->
      <view v-if="!memberStore.identity && !profileError" class="card"><text>正在确认身份…</text></view>
      <template v-else-if="isGuest">
        <view class="hero">
          <view class="row">
            <view class="avatar">客</view>
            <view class="hero-info">
              <text class="nick">微信用户</text>
              <text class="muted light">游客态 · 未开通会员</text>
            </view>
          </view>
        </view>

        <view class="card vipcard">
          <text class="vip-title">自愿加入会员</text>
          <text class="muted vip-desc">
            阅读并同意会员协议后授权手机号，开通后新订单可享对应会员权益
          </text>
          <view v-if="identity.membershipAvailable" class="consent-box">
            <view class="entry" @click="consentExpanded = !consentExpanded">
              <text>会员协议</text><text>{{ consentExpanded ? '收起' : '阅读' }}</text>
            </view>
            <scroll-view v-if="consentExpanded" class="consent-body" scroll-y>
              <text class="consent-text">{{ identity.consentText }}</text>
            </scroll-view>
            <checkbox-group @change="onConsent">
              <label class="consent-check"><checkbox value="agree" :checked="hasConsent" />我已阅读并同意会员协议</label>
            </checkbox-group>
          </view>
          <view v-if="joinPending" class="vip-btn" @click="checkJoin">查询上次开通结果</view>
          <template v-else>
            <!-- #ifdef MP-WEIXIN -->
            <button v-if="phoneAuthReady" class="vip-btn" open-type="getPhoneNumber" :disabled="opening" :loading="opening" @getphonenumber="onPhone">
              授权手机号 · 开通会员
            </button>
            <view v-else class="vip-btn" @click="onMemberClosed">授权手机号 · 开通会员</view>
            <!-- #endif -->
            <!-- #ifndef MP-WEIXIN -->
            <view class="vip-btn" @click="onOpenMemberFallback">授权手机号 · 开通会员</view>
            <!-- #endif -->
          </template>
          <text class="muted vip-note">不开通也能点餐和支付，会员完全可选</text>
        </view>
      </template>

      <!-- ===== 会员档案加载失败（网络/系统错误，区别于游客态）：给重试，不伪装成游客 ===== -->
      <view v-else-if="profileError && !memberStore.hasMemberIdentity" class="card vipcard">
        <text class="vip-title">会员信息加载失败</text>
        <text class="muted vip-desc">网络异常时无法确认会员身份，点餐支付不受影响</text>
        <view class="vip-btn" @click="reload">重新加载</view>
      </view>

      <!-- ===== 会员卡头 ===== -->
      <template v-else>
      <asset-resource :state="memberStore.resourceState('profile')" label="会员档案" @retry="memberStore.retryResource('profile')">
      <view class="hero">
        <view class="row">
          <view class="avatar">{{ profile.avatarText || '我' }}</view>
          <view class="hero-info">
            <view class="row">
              <text class="nick">{{ nick }}</text>
              <text v-if="profile.levelName" class="level">{{ profile.levelIcon }} {{ profile.levelName }}</text>
            </view>
            <text class="muted light">{{ profile.phone || '未绑定手机号' }}</text>
          </view>
        </view>

        <!-- 成长值进度 -->
        <view class="growth">
          <view class="between">
            <text class="growth-text">成长值 {{ profile.growth || 0 }}</text>
            <text class="growth-text">
              {{ !profile.levelName ? '会员等级暂未配置' : growthToNext > 0 ? `距 ${profile.nextLevelName} 还差 ${growthToNext}` : '已达最高等级' }}
            </text>
          </view>
          <view v-if="profile.levelName" class="bar">
            <view class="bar-in" :style="{ width: growthPercent + '%' }" />
          </view>
        </view>
      </view>
      </asset-resource>

      <!-- ===== 资产四宫格 ===== -->
      <!-- ★ 四类资产永不交叉兑换：储值本金 / 赠送金 / 积分 / 成长值 -->
      <view class="card assets">
        <view class="asset" @click="goAsset('stored')">
          <asset-resource :state="memberStore.resourceState('storedAccount')" label="本金" @retry="memberStore.retryResource('storedAccount')">
          <text class="asset-val">¥{{ fen(stored.principal) }}</text>
          <text class="muted">储值本金</text>
          </asset-resource>
        </view>
        <view class="asset" @click="goAsset('stored')">
          <asset-resource :state="memberStore.resourceState('storedAccount')" label="赠送金" @retry="memberStore.retryResource('storedAccount')">
          <text class="asset-val">¥{{ fen(stored.gift) }}</text>
          <text class="muted">赠送金</text>
          </asset-resource>
        </view>
        <view class="asset" @click="go('/pages/point/index')">
          <asset-resource :state="memberStore.resourceState('pointAccount')" label="积分" @retry="memberStore.retryResource('pointAccount')">
          <text class="asset-val">{{ memberStore.pointAccount && memberStore.pointAccount.balance }}</text>
          <text class="muted">积分</text>
          </asset-resource>
        </view>
        <view class="asset" @click="go('/pages/coupon/index')">
          <text class="asset-val">{{ couponCount }}</text>
          <text class="muted">优惠券</text>
        </view>
      </view>
      </template>

      <!-- ===== 入口（按功能开关渲染：没做完的功能不出现在包里；游客态只留「我的订单」） ===== -->
      <view class="card">
        <view v-for="e in entries" :key="e.url" class="entry" @click="go(e.url)">
          <text>{{ e.icon }} {{ e.name }}</text><text class="arrow">›</text>
        </view>
      </view>

      <!-- ★ 协议与隐私入口常驻可见：这两项是审核必查项，不能藏在二级菜单里 -->
      <view class="card">
        <view class="entry" @click="onPrivacy">
          <text>🔒 用户隐私保护指引</text><text class="arrow">›</text>
        </view>
        <view class="entry" @click="go('/pages/agreement/index?type=privacy')">
          <text>🛡️ 隐私保护说明</text><text class="arrow">›</text>
        </view>
        <view class="entry" @click="go('/pages/agreement/index?type=member')">
          <text>📄 会员储值服务协议</text><text class="arrow">›</text>
        </view>
      </view>
    </scroll-view>
  </view>
</template>

<script>
import { mapStores } from 'pinia'
import AssetResource from '../../components/asset-resource.vue'
import { useMemberStore } from '../../store/member.js'
import { fmtFen } from '../../common/money.js'
import { FEATURES } from '../../config/features.js'
import { openPrivacyContract } from '../../common/privacy.js'
import * as api from '../../api/mini.js'

export default {
  components: { AssetResource },
  data() {
    return {
      /** 开通会员请求中（防重复点击） */
      opening: false,
      acceptedVersion: '',
      acceptedHash: '',
      consentExpanded: false,
      joinPending: null
    }
  },
  computed: {
    ...mapStores(useMemberStore),
    /** F-02 游客态：加载过、无档案、且不是网络错误（真会员弱网别误判成游客） */
    isGuest() {
      return this.memberStore.isGuest
    },
    identity() { return this.memberStore.identity || {} },
    hasConsent() { return !!this.identity.consentVersion && this.acceptedVersion === this.identity.consentVersion && this.acceptedHash === this.identity.consentHash },
    phoneAuthReady() {
      return !!this.identity.membershipAvailable && this.hasConsent && !this.joinPending
    },
    profileError() {
      return this.memberStore.profileNetworkError && !this.memberStore.profile
    },
    profile() {
      return this.memberStore.profile || {}
    },
    /**
     * 昵称兜底：有会员没昵称（扫码自动建档）显示「会员+尾号」，
     * 不能用「未登录」占位——那是真没登录时的语义，混用会误导。
     */
    nick() {
      if (!this.profile.memberId) return '未登录'
      return this.profile.nickname || ('会员' + String(this.profile.memberId).slice(-4))
    },
    stored() {
      return this.memberStore.storedAccount || {}
    },
    pointBalance() {
      return this.memberStore.pointBalance
    },
    couponCount() {
      return this.memberStore.couponsCurrent ? this.memberStore.usableCoupons.length : '—'
    },
    growthToNext() {
      return this.memberStore.growthToNext
    },
    growthPercent() {
      return this.memberStore.growthPercent
    },
    /** 按功能开关渲染入口：后端没 ready / 资质没办下来的功能不出现；游客态只留「我的订单」 */
    entries() {
      const F = FEATURES
      if (this.isGuest) {
        return F.order ? [{ icon: '🧾', name: '我的订单', url: '/pages/order/list' }] : []
      }
      const list = []
      if (F.growth) list.push({ icon: '📈', name: '成长值明细', url: '/pages/growth/index' })
      if (F.point) list.push({ icon: '⭐', name: '积分明细', url: '/pages/point/index' })
      if (F.stored) list.push({ icon: '💳', name: '储值充值', url: '/pages/stored/index' })
      if (F.coupon) list.push({ icon: '🎟️', name: '我的券包', url: '/pages/coupon/index' })
      if (F.order) list.push({ icon: '🧾', name: '我的订单', url: '/pages/order/list' })
      return list
    }
  },
  async onShow() {
    await this.memberStore.load(true)
    this.restoreJoin()
    if (this.joinPending) await this.checkJoin()
  },
  methods: {
    fen(v) {
      return fmtFen(v || 0)
    },
    go(url) {
      if(url==='/pages/order/list')uni.switchTab({url})
      else uni.navigateTo({ url })
    },
    goAsset(kind) {
      if (kind === 'stored' && !FEATURES.stored) return
      this.go('/pages/stored/index')
    },
    /** 会员档案加载失败重试 */
    async reload() {
      await this.memberStore.load(true)
      this.restoreJoin()
    },
    onConsent(e) {
      this.acceptedVersion = e.detail.value.includes('agree') ? this.identity.consentVersion : ''
      this.acceptedHash = e.detail.value.includes('agree') ? this.identity.consentHash : ''
    },
    joinKey() { return `member.join.${this.identity.customerId || 'none'}` },
    restoreJoin() {
      try { this.joinPending = uni.getStorageSync(this.joinKey()) || null } catch { this.joinPending = null }
    },
    keepJoin(value) {
      this.joinPending = value
      try { if (value) uni.setStorageSync(this.joinKey(), value); else uni.removeStorageSync(this.joinKey()) } catch {}
    },
    async checkJoin() {
      if (!this.joinPending || this.opening) return
      this.opening = true
      const pending = this.joinPending
      try {
        const receipt = await api.getJoinRequest(pending.requestId)
        if (receipt.status === 'VERIFIED') await api.resumeJoin(pending.requestId)
        if (receipt.status === 'SUCCEEDED' || receipt.status === 'VERIFIED') {
          this.keepJoin(null)
          await this.memberStore.load(true)
          uni.showToast({ title: '会员开通结果已确认', icon: 'none' })
        } else if (receipt.status === 'FAILED' || receipt.status === 'UNKNOWN') {
          this.keepJoin(null)
          uni.showToast({ title: '上次申请未完成，请重新阅读协议并主动授权', icon: 'none', duration: 2400 })
          this.acceptedVersion = ''
        } else {
          uni.showToast({ title: '开通仍在处理中，请稍后查询', icon: 'none' })
        }
      } catch (e) {
        if (e?.code === 3014 || e?.code === 3013 || e?.code === 3017 || (e?.code === 3000 && Date.now() - pending.createdAt > 60000)) {
          this.keepJoin(null); this.acceptedVersion = ''; await this.memberStore.load(true)
        }
        uni.showToast({ title: e?.msg || '结果暂未确认，请稍后查询', icon: 'none' })
      } finally { this.opening = false }
    },
    /** Explicit consent precedes WeChat phone authorization; persist only the receipt ID. */
    async onPhone(e) {
      if (!this.phoneAuthReady) { this.onMemberClosed(); return }
      const code = e?.detail?.code
      if (!code) {
        const declined = /deny|denied|cancel/i.test(e?.detail?.errMsg || '')
        uni.showToast({ title: declined ? '已取消授权，可继续游客点餐' : '手机号验证暂不可用，可继续游客点餐', icon: 'none', duration: 2400 })
        return
      }
      if (this.opening) return
      this.opening = true
      const requestId = `join_${Date.now()}_${Math.random().toString(36).slice(2)}`
      this.keepJoin({ requestId, createdAt: Date.now() })
      try {
        await api.joinMember(code, this.acceptedVersion, this.acceptedHash, requestId)
        this.keepJoin(null)
        await this.memberStore.load(true)
        uni.showToast({ title: '开通成功，新订单可享会员权益', icon: 'none', duration: 2400 })
      } catch (err) {
        if ([1000, 1001, 3013, 3014, 3017].includes(err?.code)) this.keepJoin(null)
        if (err?.code === 3014) { this.acceptedVersion = ''; await this.memberStore.load(true) }
        uni.showToast({ title: err?.msg || '开通结果暂未确认，可查询原申请', icon: 'none', duration: 2400 })
      } finally { this.opening = false }
    },
    onMemberClosed() {
      const title = this.identity.membershipAvailable ? '请先阅读并同意会员协议' : '会员开通暂未开放，点餐支付不受影响'
      uni.showToast({ title, icon: 'none', duration: 2200 })
    },
    /** 非微信环境（H5 调试）没有 getPhoneNumber，降级提示 */
    onOpenMemberFallback() {
      uni.showToast({ title: '请在微信小程序内授权手机号开通会员', icon: 'none', duration: 2200 })
    },
    /** 打开 mp 后台配置的隐私指引（未配置时会提示，便于自查） */
    onPrivacy() {
      openPrivacyContract()
    }
  }
}
</script>

<style scoped>
.consent-box { margin: 24rpx 0; width: 100%; text-align: left; }
.consent-body { max-height: 360rpx; background: var(--bg); padding: 16rpx; box-sizing: border-box; }
.consent-text { white-space: pre-wrap; font-size: 26rpx; line-height: 1.6; }
.consent-check { display: flex; align-items: center; padding: 16rpx 0; font-size: 25rpx; }

.page {
  height: 100vh;
  background: var(--bg);
}

.hero {
  background: var(--brand);
  padding: 40rpx 28rpx 32rpx;
  color: #fff;
}

.avatar {
  width: 100rpx;
  height: 100rpx;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.25);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 40rpx;
  font-weight: 600;
}

.hero-info {
  margin-left: 20rpx;
  min-width: 0;
}
.hero-info > .nick, .hero-info > .light { display: block; }
.hero-info > .light { margin-top: 8rpx; }

.nick {
  font-size: 34rpx;
  font-weight: 700;
}

.level {
  margin-left: 14rpx;
  background: rgba(255, 255, 255, 0.25);
  padding: 4rpx 14rpx;
  border-radius: 20rpx;
  font-size: 22rpx;
}

.light {
  color: rgba(255, 255, 255, 0.85);
}

/* ===== F-02 游客态开通会员引导卡 ===== */
.vipcard {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  padding: 44rpx 32rpx;
}

.vip-title {
  font-size: 32rpx;
  font-weight: 700;
  color: var(--text);
}

.vip-desc {
  display: block;
  margin-top: 14rpx;
  line-height: 1.7;
}

/* button 原生样式重置（去边框、去默认宽度），微信端与非微信端共用观感 */
.vip-btn {
  margin-top: 30rpx;
  width: 100%;
  min-height: 96rpx;
  line-height: 96rpx;
  text-align: center;
  border-radius: 42rpx;
  background: var(--brand);
  color: #fff;
  font-size: 30rpx;
  font-weight: 600;
  padding: 0;
  border: none;
}

.vip-btn::after {
  border: none;
}

.vip-note {
  display: block;
  margin-top: 22rpx;
}

.growth {
  margin-top: 32rpx;
}

.growth-text {
  font-size: 22rpx;
  color: rgba(255, 255, 255, 0.9);
}

.bar {
  margin-top: 12rpx;
  height: 10rpx;
  background: rgba(255, 255, 255, 0.3);
  border-radius: 5rpx;
  overflow: hidden;
}

.bar-in {
  height: 100%;
  background: #FFE7B0;
  border-radius: 5rpx;
}

.assets {
  display: flex;
  justify-content: space-around;
  text-align: center;
}

.asset-val {
  display: block;
  font-size: 36rpx;
  font-weight: 700;
  color: var(--brand);
}

.entry {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 26rpx 0;
  border-bottom: 2rpx solid var(--line);
  font-size: 28rpx;
}

.entry:last-child {
  border-bottom: none;
}

.arrow {
  color: var(--text3);
  font-size: 32rpx;
}
</style>
