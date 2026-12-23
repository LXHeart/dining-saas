<script setup>
/**
 * 开通详情抽屉（PO02 GET /platform/onboarding/{id}）—— 六步时间线。
 * - steps[].done/note 全部按 PO02 返回渲染，不自行推断完成状态（F-04 业务规则 1）；
 * - 第 2/3 步为商户自助步：不渲染推进按钮，用文案解释原因（支付密钥只能商户自己填）；
 * - 推进/驳回只 emit 给父页统一处理（确认弹窗 + PO03/PO04 + 列表刷新），
 *   PO03 成功后父页回调 applyDetail(newDetail) 原地刷新时间线（推进返回结构同 PO02）；
 * - 联系人 / 注册时间来自 PO01 行数据（PO02 不含这两个字段）。
 */
import { onBeforeUnmount, ref, watch } from 'vue'
import { Check, X } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth.js'
import { getToken } from '@/api/client.js'
import { getOnboardingDetail } from './api.js'
import { fmtDateTime } from '@/utils/format.js'

const props = defineProps({
  /** PO01 行数据：{ merchantId, merchantNo, name, contactName, createdAt } */
  row: { type: Object, required: true },
  /** 父页推进请求进行中（PO03 已发出，等待返回）——按钮置 loading，防重复点击 */
  advancing: { type: Boolean, default: false },
})
const emit = defineEmits(['close', 'advance', 'reject'])

const auth = useAuthStore()

const detail = ref(null)
const loading = ref(true)
const loadError = ref(false)
let generation = 0, disposed = false

/** 六步名称（与 PO02 steps[].name 一致；列表/兜底展示用） */
const STEP_NAMES = [
  '销售/自助注册',
  '收款开通',
  '平台应用配置',
  '系统初始化',
  '平台版本发布',
  '商户登录后台开业',
]

/** 商户状态 Tag（PD6 色映射）：1正常=ok / 2待开通=pur / 0停用=中性 / 3历史欠费标记=bad */
const STATUS_META = {
  1: { label: '正常', cls: 'tag--ok' },
  2: { label: '待开通', cls: 'tag--pur' },
  0: { label: '停用', cls: '' },
  3: { label: '历史欠费标记', cls: 'tag--bad' },
}

const statusMeta = () => STATUS_META[detail.value?.merchantStatus] || STATUS_META[2]
const stepName = (i) => STEP_NAMES[i - 1] || `第 ${i} 步`
/** 平台可代推进的步骤（PO03：第 2/3 步后端直接拒绝） */
const platformStep = (i) => i === 4 || i === 5 || i === 6
const selfService = (i) => i === 2 || i === 3

/** 催办指引（第 2/3 步当前步时展示） */
const urgeText = (i) => {
  if (i === 2) {
    return '需商户自助：在商户后台填写商户号（mch_id、APIv3 密钥与证书），并完成配置检查。证书检查不证明真实支付、退款或 AppID 关联已通过。'
  }
  return '需商户自助：在第三方平台授权页扫码确认，授权完成后本步自动完成。'
}

function stateOf(s) {
  if (s.done) return 'done'
  if (!detail.value.completed && s.step === detail.value.currentStep) return 'now'
  return 'future'
}

async function load() {
  const request = { generation: ++generation, id: String(props.row.merchantId), session: auth.sessionVersion, token: getToken() }
  const current = () => !disposed && request.generation === generation && request.id === String(props.row.merchantId) && request.session === auth.sessionVersion && request.token === getToken()
  loading.value = true
  loadError.value = false
  detail.value = null
  try {
    const result = await getOnboardingDetail(request.id, { onErrorToast: () => {} })
    if (!current()) return
    if (String(result?.merchantId) !== request.id) throw new Error('开通详情与当前商户不一致')
    detail.value = result
  } catch (e) {
    // 商户不存在等（client 已 toast 具体原因）；抽屉内给出重试入口
    if (current()) loadError.value = true
  } finally {
    if (current()) loading.value = false
  }
}

/** PO03 推进成功后由父页回调：原地刷新时间线（返回结构同 PO02） */
function applyDetail(d) {
  if (!disposed && String(d?.merchantId) === String(props.row.merchantId)) {
    ++generation; detail.value = d; loading.value = false; loadError.value = false
  }
}

watch(
  [() => props.row, () => auth.sessionVersion],
  () => load(),
  { immediate: true },
)
onBeforeUnmount(() => { disposed = true; ++generation; detail.value = null })

defineExpose({ applyDetail })

function onAdvance() {
  if (props.advancing || loading.value || loadError.value || !auth.can('onboard:operate') || String(detail.value?.merchantId) !== String(props.row.merchantId)) return
  emit('advance', { ...detail.value, name: props.row.name })
}
function onReject() {
  emit('reject', { ...props.row })
}
function close() {
  emit('close')
}
</script>

<template>
  <Teleport to="body">
    <div class="ob-mask" @click="close" />
    <aside class="ob-drawer" role="dialog" aria-modal="true" :aria-label="`开通详情 · ${row.name}`">
      <header class="ob-drawer__head">
        <div class="ob-drawer__title">
          <h3>开通详情 · {{ row.name }}</h3>
          <span class="mono sub">{{ row.merchantNo }}</span>
        </div>
        <button type="button" class="icon-btn ui-focusable" aria-label="关闭详情" @click="close">
          <X :size="16" aria-hidden="true" />
        </button>
      </header>

      <!-- 加载 / 错误态 -->
      <div v-if="loading" class="ob-drawer__state">加载中…</div>
      <div v-else-if="loadError || !detail" class="ob-drawer__state">
        <p>详情加载失败，稍后重试。</p>
        <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="load">重新加载</button>
      </div>

      <div v-else class="ob-drawer__body">
        <p class="meta">
          <span v-if="detail.merchantStatus !== undefined" class="tag" :class="statusMeta().cls">
            {{ statusMeta().label }}
          </span>
          <span>联系人（催办找他）：{{ row.contactName || '—' }}</span>
          <span>· 注册于 {{ fmtDateTime(row.createdAt) }}</span>
        </p>

        <div v-if="detail.completed" class="done-banner">
          <Check :size="16" aria-hidden="true" />
          <div>
            <strong>开通已完成</strong>
            <p>开通配置已完成，服务资格仍需核对当前合同；此步骤不会生成服务期。</p>
          </div>
        </div>
        <div v-else-if="detail.blockingReason" class="block-banner">
          <strong>当前阻塞</strong>
          <p>{{ detail.blockingReason }}</p>
        </div>

        <ol class="steps">
          <li
            v-for="s in detail.steps"
            :key="s.step"
            class="step"
            :class="`is-${stateOf(s)}`"
          >
            <span class="step__dot" :aria-hidden="true">
              <Check v-if="stateOf(s) === 'done'" :size="13" />
              <template v-else>{{ s.step }}</template>
            </span>
            <div class="step__body">
              <div class="step__name">
                {{ s.step }}. {{ s.name || stepName(s.step) }}
                <span v-if="!s.done && selfService(s.step)" class="tag tag--pur tag--sm">商户自助</span>
                <span
                  v-else-if="stateOf(s) === 'now' && platformStep(s.step)"
                  class="tag tag--sm"
                >平台可推进</span>
              </div>
              <p class="step__note">
                <template v-if="s.done">{{ s.note || '已完成' }}</template>
                <template v-else-if="stateOf(s) === 'now'">{{ s.note || '进行中' }}</template>
                <template v-else>{{ s.note || '待前置步骤完成' }}</template>
              </p>
              <!-- 第 2/3 步为当前步：催办指引（无推进按钮，文案解释原因） -->
              <div v-if="stateOf(s) === 'now' && selfService(s.step)" class="step__urge">
                <p>{{ urgeText(s.step) }}</p>
                <p>
                  催办提示：{{ row.contactName ? `请联系联系人「${row.contactName}」` : '请联系商户联系人' }}尽快完成；
                  支付密钥与授权只能商户本人操作，平台无法代填/代推进。
                </p>
              </div>
              <!-- 第 4 步：给操作者初始化内容预期（F-04 业务规则 7） -->
              <p v-if="stateOf(s) === 'now' && s.step === 4" class="step__note">
                初始化内容：默认角色（店长 / 收银员）、普通会员等级、「大厅」桌台区域、「默认分类」菜品分类——新商户登录后台第一眼不是空白页。
              </p>
            </div>
          </li>
        </ol>
      </div>

      <footer v-if="!loading && !loadError && detail" class="ob-drawer__foot">
        <button
          v-if="auth.can('onboard:operate') && !detail.completed"
          type="button"
          class="btn btn--danger-text ui-focusable"
          @click="onReject"
        >
          驳回
        </button>
        <span v-else class="foot__spacer" />

        <button
          v-if="auth.can('onboard:operate') && !detail.completed && platformStep(detail.currentStep)"
          type="button"
          class="btn btn--primary ui-focusable"
          :disabled="advancing"
          @click="onAdvance"
        >
          {{ advancing ? '推进中…' : detail.currentStep === 4 ? '执行初始化并推进' : detail.currentStep === 5 ? '确认已部署并推进' : '完成开通配置' }}
        </button>
        <span
          v-else-if="!detail.completed && selfService(detail.currentStep)"
          class="foot__hint"
        >当前步骤需商户自助完成，平台无法代推进</span>
        <span v-else-if="detail.completed" class="foot__hint">流程已完成，无待办操作</span>
      </footer>
    </aside>
  </Teleport>
</template>

<style scoped>
/* 层级：抽屉压过布局（z-topbar 档，Teleport 到 body 末尾、同值后出现者居上），
   但低于共享 ConfirmDialog（z-confirm 105）/ 域内弹窗（z-mask 100 + overlay 101）/ Toast（110）——
   抽屉内触发「推进」的二次确认必须盖在抽屉之上 */
.ob-mask {
  position: fixed;
  inset: 0;
  z-index: var(--z-topbar);
  background: var(--mask);
}
.ob-drawer {
  position: fixed;
  top: 0;
  right: 0;
  bottom: 0;
  z-index: var(--z-topbar);
  width: min(560px, 94vw);
  display: flex;
  flex-direction: column;
  background: var(--card-bg);
  border-left: 1px solid var(--border);
  box-shadow: var(--sh-lg);
  animation: ob-in var(--dur-panel) var(--ease);
}
@keyframes ob-in {
  from {
    transform: translateX(24px);
    opacity: 0.4;
  }
}
.ob-drawer__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 16px 20px;
  border-bottom: 1px solid var(--divider);
}
.ob-drawer__title {
  display: flex;
  align-items: baseline;
  gap: 10px;
  min-width: 0;
}
.ob-drawer__title h3 {
  margin: 0;
  font-size: var(--fs-title-section);
  font-weight: 600;
  color: var(--n-900);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.sub {
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.mono {
  font-family: var(--font-mono);
}
.icon-btn {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  color: var(--n-700);
  cursor: pointer;
}
.icon-btn:hover {
  background: var(--n-100);
}
.ob-drawer__state {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  color: var(--n-700);
  font-size: var(--fs-body-sm);
  padding: 32px;
}
.ob-drawer__body {
  flex: 1;
  overflow-y: auto;
  padding: 20px;
}
.meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0 0 16px;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.done-banner,
.block-banner {
  display: flex;
  gap: 10px;
  align-items: flex-start;
  padding: 12px 14px;
  border-radius: var(--r-md);
  margin-bottom: 16px;
  font-size: var(--fs-body-sm);
}
.done-banner {
  background: var(--success-bg);
  border: 1px solid var(--success-border);
  color: var(--success-text);
}
.done-banner p,
.block-banner p {
  margin: 2px 0 0;
}
.block-banner {
  background: var(--warning-bg);
  border: 1px solid var(--warning-border);
  color: var(--warning-text);
}

/* ---------- 六步时间线 ---------- */
.steps {
  list-style: none;
  margin: 0;
  padding: 0;
}
.step {
  position: relative;
  display: flex;
  gap: 12px;
  padding-bottom: 22px;
}
.step::before {
  /* 连接线 */
  content: '';
  position: absolute;
  left: 13px;
  top: 28px;
  bottom: 0;
  width: 2px;
  background: var(--n-200);
}
.step:last-child::before {
  display: none;
}
.step:last-child {
  padding-bottom: 4px;
}
.step__dot {
  flex: none;
  width: 28px;
  height: 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  border: 2px solid var(--n-300);
  background: var(--card-bg);
  color: var(--n-700);
  font-size: var(--fs-caption);
  font-weight: 600;
}
.step.is-done .step__dot {
  border-color: var(--success);
  background: var(--success);
  color: #ffffff;
}
.step.is-now .step__dot {
  border-color: var(--brand-500);
  color: var(--brand-700);
  box-shadow: 0 0 0 4px var(--brand-50);
}
.step__body {
  min-width: 0;
  padding-top: 3px;
}
.step__name {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: var(--fs-body);
  font-weight: 600;
  color: var(--n-900);
}
.step.is-future .step__name {
  color: var(--n-700);
  font-weight: 500;
}
.tag--sm {
  height: 20px;
  padding: 0 8px;
  font-size: var(--fs-micro);
}
.step__note {
  margin: 4px 0 0;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.step__urge {
  margin-top: 10px;
  padding: 10px 12px;
  border-radius: var(--r-sm);
  background: var(--purple-bg);
  border: 1px solid var(--purple-border);
}
.step__urge p {
  margin: 0 0 4px;
  font-size: var(--fs-caption);
  line-height: 1.6;
  color: var(--purple-text);
}
.step__urge p:last-child {
  margin-bottom: 0;
}

.ob-drawer__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 20px;
  border-top: 1px solid var(--divider);
  background: var(--card-bg);
}
.foot__spacer {
  flex: 1;
}
.foot__hint {
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}

/* 文字态危险按钮（驳回）：页面级 scoped 样式，不依赖共享文件 */
.btn--danger-text {
  background: var(--card-bg);
  border-color: var(--danger-border);
  color: var(--danger-text);
}
.btn--danger-text:not(:disabled):hover {
  background: var(--danger-bg);
  border-color: var(--danger);
}
</style>
