/**
 * 隐私授权 —— 微信小程序审核的硬门槛。
 *
 * <p><b>背景</b>：2023 年 9 月起，微信要求所有使用了「隐私接口」的小程序，
 * 必须在 mp 后台配置《小程序用户隐私保护指引》，并在代码里走授权。
 * 不配置会出现两种情况：
 * <ul>
 *   <li>调隐私接口直接失败（拿不到手机号）；</li>
 *   <li>提审被拒 —— 理由通常是「未提供隐私协议」或「隐私协议不可访问」。</li>
 * </ul>
 *
 * <p><b>涉及本项目的隐私接口</b>：M05 绑定手机号（`getPhoneNumber`）。
 * 所以这一层不能省。
 *
 * <p>三条实践原则：
 * <ol>
 *   <li><b>不要在 App.onLaunch 里弹授权</b> —— 用户刚打开就弹窗，既骚扰也容易被审核认为过度索取；
 *       应该在用户真正要用到时（点「绑定手机号」）再要；</li>
 *   <li>隐私指引入口要常驻可见（会员中心），审核会看能不能找到；</li>
 *   <li>授权状态每次要用之前查一次，别缓存 —— 用户可以随时在设置里撤回。</li>
 * </ol>
 */

const wxApi = () => (typeof wx !== 'undefined' ? wx : null)

/** 当前环境是否支持隐私接口（基础库 2.32.3+；H5 下不支持直接放行） */
export function privacySupported() {
  const w = wxApi()
  return !!(w && w.getPrivacySetting && w.requirePrivacyAuthorize)
}

/**
 * 查询是否需要授权。
 * @returns {Promise<{need:boolean, contractName:string}>}
 */
export function getPrivacyStatus() {
  return new Promise((resolve) => {
    const w = wxApi()
    if (!privacySupported()) {
      resolve({ need: false, contractName: '' })
      return
    }
    w.getPrivacySetting({
      success: (res) => {
        // needAuthorization: 是否需要弹出授权（已同意过的会是 false）
        resolve({
          need: !!res.needAuthorization,
          contractName: res.privacyContractName || '《用户隐私保护指引》'
        })
      },
      fail: () => resolve({ need: false, contractName: '' })
    })
  })
}

/**
 * 拉起隐私授权弹窗，返回用户是否同意。
 * <b>必须在用户手势里调用</b>（点击事件链路内），否则微信可能不弹。
 */
export function requirePrivacy(contractName = '《用户隐私保护指引》') {
  return new Promise((resolve) => {
    const w = wxApi()
    if (!privacySupported()) {
      resolve(true)
      return
    }
    w.requirePrivacyAuthorize({
      success: () => resolve(true),
      fail: (err) => {
        // errMsg 含 "deny" 是拒绝，"require privacy name" 之类是没配指引 —— 都当不同意，别静默继续
        console.warn('[privacy] requirePrivacyAuthorize fail:', err)
        resolve(false)
      }
    })
  })
}

/** 打开 mp 后台配置的隐私指引页面（审核会检查能否打开） */
export function openPrivacyContract() {
  const w = wxApi()
  if (w && w.openPrivacyContract) {
    w.openPrivacyContract({
      fail: () => {
        if (w.showToast) {
          w.showToast({
            title: '尚未配置隐私保护指引，请先在 mp 后台配置',
            icon: 'none'
          })
        }
      }
    })
  }
}

/**
 * 组合方法：调用隐私接口前先走一遍。
 * 用法（在点击事件里）：
 *
 * ```js
 * const ok = await ensurePrivacy()
 * if (!ok) return  // 用户拒绝，别继续调 getPhoneNumber
 * ```
 */
export async function ensurePrivacy() {
  const { need } = await getPrivacyStatus()
  if (!need) return true
  return requirePrivacy()
}
