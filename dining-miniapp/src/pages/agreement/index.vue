<template>
  <view class="page">
    <view class="card">
      <text class="title">{{ doc.title }}</text>
      <text class="muted date">更新日期：{{ doc.date }}</text>

      <view v-for="(sec, i) in doc.sections" :key="i" class="sec">
        <text class="sec-title">{{ sec.h }}</text>
        <text v-for="(p, j) in sec.p" :key="j" class="para">{{ p }}</text>
      </view>

      <view class="tip-box">
        <text class="tip">{{ doc.tip }}</text>
      </view>
    </view>
  </view>
</template>

<script>
/**
 * 协议 / 规则说明页。
 *
 * <p><b>为什么单独做一个真页面而不是弹窗</b>：小程序审核会顺着入口点，
 * 「用户协议」「隐私政策」「储值规则」这几项如果没有可见可读的内容，
 * 是常见的拒审理由（涉及用户资金与个人信息时尤其严格）。
 *
 * <p>⚠️ 这里的文本是<b>占位文案</b>，上线前必须换成经过法务确认的版本，
 * 并在 mp 后台提交对应的《服务条款》与《隐私指引》。
 */
const DOCS = {
  member: {
    title: '会员储值服务协议',
    date: '2026-10-21',
    tip: '储值余额退款仅退本金部分，赠送金不予退还；退款请到店联系商户受理。',
    sections: [
      {
        h: '一、服务内容',
        p: [
          '会员储值是指会员预先向商户支付一定金额，用于在指定门店消费时进行抵扣的服务。',
          '储值金额分为「本金」与「赠送金」两部分：本金为会员实际支付的部分，赠送金为商户按活动规则赠予的部分。'
        ]
      },
      {
        h: '二、使用规则',
        p: [
          '消费结算时按「先本金、后赠送金」的顺序抵扣。',
          '储值金额不可提现、不可转赠、不可跨商户使用。',
          '储值金额不产生利息，不可用于购买预付类权益商品。'
        ]
      },
      {
        h: '三、订单退款规则',
        p: [
          '订单发生退款时，退款金额按原支付方式的比例原路退回：微信支付部分退回微信，储值本金部分退回本金余额，赠送金部分退回赠送金余额，积分抵扣部分退回积分账户。',
          '使用赠送金或积分抵扣的部分，退款时只退回对应的赠送金余额或积分账户，不折算现金、不退回微信。',
          '消费所获得的积分与成长值，将按退款比例自动冲正收回；其中积分以退款时账户可用余额为限收回，余额不足部分不再追扣。',
          '全额退款的订单，本单所使用的优惠券同时作废。'
        ]
      },
      {
        h: '四、储值余额退款规则',
        p: [
          '储值余额的退款由商户受理：请到店或联系商户提出申请，经商户核实后在商户端办理。',
          '储值余额仅本金部分可退，赠送金不予退还、不折算现金；退款后赠送金仍保留在账户内，可继续消费使用。',
          '退款按原充值渠道退回：自充值支付成功之日起一年内的充值可线上原路退回；超过一年的部分需与商户协商线下处理。',
          '存在进行中订单时，被冻结的金额不可退，需待订单完成或取消后再申请。',
          '退款受理通过后，款项将于 3 个工作日内退回原支付渠道。'
        ]
      },
      {
        h: '五、风险提示',
        p: [
          '请妥善保管个人账户与支付密码，因账户保管不善造成的损失由会员自行承担。',
          '商户发生停业、转让等情形时，将提前十五日在本平台公示，并保障会员本金余额的退还。'
        ]
      }
    ]
  },
  privacy: {
    title: '用户隐私保护说明',
    date: '2026-10-13',
    tip: '我们仅在实现点餐与会员服务所必需的范围内收集与使用个人信息。',
    sections: [
      {
        h: '一、收集的信息',
        p: [
          '为实现下单与配送通知，我们会在你授权后获取微信手机号。',
          '为完成支付，我们会使用微信支付能力，不会接触你的银行卡等支付敏感信息。'
        ]
      },
      {
        h: '二、信息用途',
        p: [
          '用于创建会员账户、完成订单结算、提供售后服务。',
          '不会用于其他用途，不会向第三方出售或披露，法律法规另有规定的除外。'
        ]
      },
      {
        h: '三、你的权利',
        p: [
          '你可以随时撤回授权，也可联系我们查询、更正、删除个人信息。',
          '撤回授权后，部分依赖该信息的功能将无法继续使用。'
        ]
      }
    ]
  }
}

export default {
  data() {
    return { doc: DOCS.member }
  },
  onLoad(q) {
    const type = (q && q.type) || 'member'
    this.doc = DOCS[type] || DOCS.member
    uni.setNavigationBarTitle({ title: this.doc.title })
  }
}
</script>

<style scoped>
.page {
  min-height: 100vh;
  background: var(--bg);
  padding-bottom: 40rpx;
}

.title {
  font-size: 36rpx;
  font-weight: 700;
  display: block;
}

.date {
  display: block;
  margin-top: 8rpx;
}

.sec {
  margin-top: 32rpx;
}

.sec-title {
  display: block;
  font-size: 28rpx;
  font-weight: 600;
  margin-bottom: 12rpx;
}

.para {
  display: block;
  font-size: 26rpx;
  color: var(--text2);
  line-height: 1.8;
  margin-bottom: 10rpx;
}

.tip-box {
  margin-top: 36rpx;
  background: var(--brand-soft);
  border-radius: 12rpx;
  padding: 22rpx;
}

.tip {
  font-size: 25rpx;
  color: var(--brand-dark);
  line-height: 1.7;
}
</style>
