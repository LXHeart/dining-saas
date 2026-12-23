/**
 * 功能开关 —— 直接服务于「审核通过率」。
 *
 * <p><b>为什么要有这一层</b>：小程序提审时，审核员会顺着主流程点一遍。
 * 任何一个「点了没反应」「只弹 toast」「提示敬请期待」的入口，
 * 都可能被判定为「功能不完整」而拒审 —— 这是最常见的拒审理由之一。
 *
 * <p><b>正确做法不是把没做完的功能藏得更深，而是别让它出现在包里。</b>
 * 后端接口没 ready、资质没办下来的功能，统统设 false，等齐了再开。
 *
 * <p>各开关说明见下表，改动后重新编译即可生效。
 */
export const FEATURES = {
  /**
   * 会员储值充值。
   *
   * <p>⚠️ <b>这是本项目风险最高的功能</b>。会员储值属于预付资金，
   * 微信小程序所在类目下涉及预付卡/储值时，审核常要求提供相应资质材料
   * （各地要求不同，务必先在 mp 后台确认类目资质要求）。
   * <b>首版建议关闭</b>，等功能验证 + 资质确认后再打开。
   */
  stored: true,

  /**
   * 绑定手机号 / 游客开通会员（M05 /mini/member/bind-phone）。
   *
   * <p>后端路由已在代码中登记（接口路由.generated: MiniMemberController:65），
   * 但尚未联调 —— 联调通过前置 true。false 时「我的」页开通按钮降级为提示文案，
   * 不拉起微信手机号授权（否则审核员点了只得到一句失败 toast，正是拒审理由）。
   */
  bindPhone: false,

  /** 成长值（纯前端已可用） */
  growth: true,

  /** 积分（依赖后端 M29-M31，后端已实现） */
  point: true,

  /** 优惠券（Mock 下完整可用；切真后端前若核销链路没联调完，改成 false 更稳） */
  coupon: true,

  /** 订单列表 / 订单详情（后端已实现） */
  order: true,

  /** 加菜（依赖后端 M17） */
  addDish: true
}

/**
 * 页面守卫：开关关闭时不允许进入。
 * 用在页面的 onLoad 里，避免「入口藏了但还能被直接 navigateTo 跳进来」。
 *
 * @returns {boolean} true = 已拦截（调用方直接 return）
 */
export function guard(feature, tip = '该功能暂未开放') {
  if (FEATURES[feature]) return false
 uni.showToast({ title: tip, icon: 'none', duration: 1500 })
  setTimeout(() => {
    const pages = getCurrentPages()
    if (pages.length > 1) uni.navigateBack()
    else uni.reLaunch({ url: '/pages/home/index' })
  }, 1200)
  return true
}
