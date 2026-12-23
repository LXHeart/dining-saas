<script setup>
import OpeningCheckPanel from './OpeningCheckPanel.vue'
import { invalidationText } from '@/utils/openingCheckIntent.js'
import OpeningProfileEditor from './OpeningProfileEditor.vue'
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, captureIdentity, isCurrentIdentity, onIdentityChange } from '@/api/index.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { usePermissionStore } from '@/stores/permission.js'
import { openingId, validateOpening, openingDelay, openingStatus, openingExplanation, repairRoutes, repairLabels } from '@/utils/shopOpening.js'
import { tradingText } from '@/utils/shopCalendarIntent.js'
const route = useRoute(), router = useRouter(), shops = useShopContextStore(), perm = usePermissionStore()
const checkPanel = ref(null)
const view = ref(null), loading = ref(false), error = ref(''), navigating = ref(false)
const target = computed(() => typeof route.params.id === 'string' ? route.params.id : '')
const targetName = computed(() => shops.options.find(s => s.id === target.value)?.name || `门店 #${target.value}`)
const local = computed(() => view.value?.items.filter(i => !['APP_SUBJECT','APP_CATEGORY_TRADE','APP_PRIVACY_LOGIN','APP_AUTH_RELEASE','PAYMENT_REAL','SCAN_REAL','FULFILLMENT_REAL'].includes(i.code)) || [])
const external = computed(() => view.value?.items.filter(i => !local.value.includes(i)) || [])
const observedAt = computed(() => view.value ? new Date(view.value.evaluatedAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }) : '')
let alive = true, sequence = 0, timer = null
function invalidate(message = '') { sequence++; if (timer !== null) clearTimeout(timer); timer = null; view.value = null; loading.value = false; error.value = message }
async function load() {
  invalidate()
  if (!openingId(target.value)) { error.value = '门店标识不正确，请返回门店列表重新进入'; return }
  if (document.visibilityState === 'hidden') return
  const identity = captureIdentity(), shop = target.value, epoch = shops.epoch, own = sequence
  const current = () => alive && sequence === own && target.value === shop && epoch === shops.epoch && isCurrentIdentity(identity)
  loading.value = true
  const started = performance.now()
  try {
    const result = await api.shopOpening.get(shop)
    if (!current()) return
    validateOpening(result, shop, String(perm.user.merchantId))
    const remaining = openingDelay(result) - Math.max(0, performance.now() - started)
    if (remaining <= 0) throw new Error('本次结果已到失效边界')
    view.value = result
    timer = setTimeout(load, remaining)
  } catch { if (current()) error.value = '开业配置读取失败，当前结论已失效。请重新读取。' }
  finally { if (current()) loading.value = false }
}
async function repair(item) {
  if (!view.value || navigating.value || !item.repair.enabled || !repairRoutes[item.repair.routeKey]) return
  const key = item.repair.routeKey, shop = target.value, identity = captureIdentity(), epoch = shops.epoch
  const permission = { SHOP:'account:manage', STAFF:'account:manage', SERVICE:'service:view', PAYMENT:'pay:config' }[key]
  if (!perm.can(permission)) return
  navigating.value = true
  try {
    const fresh = validateOpening(await api.shopOpening.get(shop), shop, String(perm.user.merchantId))
    if (!alive || !isCurrentIdentity(identity) || epoch !== shops.epoch || target.value !== shop) return
    if (!fresh.items.find(i => i.code === item.code)?.repair.enabled) { invalidate('权限已变化，请重新读取检查结果'); return }
    await router.push({ path: repairRoutes[key], query: { openingShop: shop } })
  } catch { invalidate('暂时无法核对目标权限，请重新读取后再试') }
  finally { navigating.value = false }
}
function visibility() { if (document.visibilityState === 'hidden') invalidate(); else load() }
function offline() { invalidate('网络已断开，当前结论已失效。恢复网络后请重新读取。') }
watch(() => [target.value, shops.epoch], load)
const unsubscribe = onIdentityChange(() => invalidate('身份已变化，请重新进入开业检查'))
onMounted(() => { load(); document.addEventListener('visibilitychange', visibility); window.addEventListener('focus', load); window.addEventListener('offline', offline); window.addEventListener('online', load) })
onBeforeUnmount(() => { alive = false; invalidate(); unsubscribe(); document.removeEventListener('visibilitychange', visibility); window.removeEventListener('focus', load); window.removeEventListener('offline', offline); window.removeEventListener('online', load) })
</script>

<template>
  <main class="opening-page" :aria-busy="loading">
    <header class="page-head"><div><h1>开业检查</h1><p>{{ targetName }} · 门店 #{{ target }}</p></div><div class="actions"><button class="btn" @click="router.push('/shop')">返回门店列表</button><button class="btn primary" :disabled="loading || navigating" @click="load">{{ loading ? '正在读取…' : '刷新当前配置' }}</button></div></header>
    <section class="qualification"><strong>真实开业前置：尚未验证</strong><p>{{ !view ? '当前配置暂不可读，请重新读取后核对。' : view.latestRunId ? '已保存本地检查记录，请逐项核对当前有效性。' : view?.supportedOperations.includes('CHECK_RUN') ? '当前页面展示本次读取的配置情况，可在下方保存检查记录。' : '当前页面展示本次读取的配置情况，检查记录保存入口尚未开放。' }}真实收退款、扫码、发布与出餐仍需验证。</p></section>
    <p v-if="loading" class="notice" role="status">正在读取本店当前配置…</p>
    <p v-else-if="error" class="error" role="alert">{{ error }}</p>
    <template v-else-if="view">
      <div class="reading"><span>读取时刻 {{ observedAt }}（上海）</span><span>{{ tradingText(view.trading, target) }}</span></div>
      <section v-for="group in [{ title:'本地配置', items:local }, { title:'真实链路验证', items:external }]" :key="group.title" class="check-section">
        <h2>{{ group.title }}</h2>
        <article v-for="item in group.items" :key="item.code" class="check-row">
          <div class="check-copy"><h3>{{ item.title }} <span v-if="item.requiredForRehearsal" class="required">演练必需</span></h3><p>{{ openingExplanation(item) }}</p><p v-if="item.last" class="detail">上次保存：{{ new Date(item.last.checkedAt).toLocaleString('zh-CN', {timeZone:'Asia/Shanghai',hour12:false}) }} · 未知</p><p v-for="reason in item.invalidationReasons.filter(r=>r!=='CHECK_NOT_SAVED')" :key="reason" class="detail">{{ invalidationText(reason) }}</p><p v-if="item.code === 'PAYMENT_CONFIG' && item.live.facts.some(f => f.key === 'validationSource' && f.value === 'STUB')" class="detail">当前为模拟验证来源。</p></div>
          <span class="badge" :class="item.live.result.toLowerCase()">{{ openingStatus[item.live.result] }}</span>
          <div class="repair"><button v-if="view.supportedOperations.includes('MATERIAL_ADD') && external.includes(item)" class="btn" @click="checkPanel?.openMaterial(item.code)">补充材料说明</button><a v-else-if="item.repair.enabled && item.repair.routeKey === 'OPENING'" class="btn" href="#opening-profile-editor">设置本店资料</a><button v-else-if="item.repair.enabled && repairLabels[item.repair.routeKey]" class="btn" :disabled="navigating" @click="repair(item)">{{ repairLabels[item.repair.routeKey] }}</button><p v-else>{{ item.repair.disabledReason === 'TARGET_PERMISSION_REQUIRED' ? '需要目标功能权限' : '此项处理入口尚未开放' }}</p></div>
        </article>
      </section>
    </template>
    <OpeningCheckPanel ref="checkPanel" :key="'checks-'+target" :target="target" :view="view" @saved="load" />
    <OpeningProfileEditor :key="target" :target="target" :view="view" @saved="load" />
  </main>
</template>

<style scoped>
.opening-page{max-width:1200px;margin:auto;color:var(--n-800);min-width:0}.page-head{display:flex;justify-content:space-between;align-items:center;gap:16px;margin-bottom:24px}h1{font-size:20px;line-height:28px;margin:0}p{font-size:13px;line-height:20px;color:var(--n-700);margin:6px 0 0;overflow-wrap:anywhere}.actions{display:flex;gap:10px;flex-wrap:wrap}.btn{min-height:44px;border:1px solid var(--border);border-radius:999px;padding:9px 16px;color:var(--n-800);background:var(--card-bg);font:inherit;font-size:14px;cursor:pointer}.btn:focus-visible{outline:2px solid var(--brand-600);outline-offset:2px}.btn:disabled{opacity:.55;cursor:wait}.primary{color:#fff;background:var(--brand-600);border-color:var(--brand-600)}.qualification{padding:16px 20px;background:#FFF4E0;border:1px solid #E9D0A4;border-radius:12px}.qualification strong{font-size:16px;line-height:24px;color:#8A5B00}.reading{display:flex;flex-wrap:wrap;gap:8px 24px;font-size:13px;line-height:22px;color:var(--n-700);margin:18px 0}.check-section{margin:24px 0;border:1px solid var(--border);border-radius:12px;background:var(--card-bg);overflow:hidden}.check-section h2{font-size:16px;line-height:24px;padding:16px 20px;margin:0}.check-row{display:grid;grid-template-columns:minmax(0,1fr) 112px 176px;align-items:center;gap:20px;padding:18px 20px;border-top:1px solid var(--border)}h3{font-size:14px;line-height:22px;margin:0}.required{font-size:12px;font-weight:400;color:var(--n-700);margin-left:8px;white-space:nowrap}.badge{display:inline-flex;justify-content:center;align-items:center;justify-self:start;line-height:18px;font-size:12px;border-radius:999px;padding:3px 9px;white-space:nowrap}.pass{color:#0B7440;background:#E8F6EE}.fail{color:#A8231B;background:#FFE9E7}.unknown{color:#8A5B00;background:#FFF4E0}.repair p{font-size:12px;line-height:18px;margin:0}.error{color:#A8231B;padding:20px 0}.notice{padding:20px 0}.detail{color:#8A5B00}@media(max-width:700px){.page-head{align-items:flex-start;flex-direction:column;gap:14px}.btn{min-height:48px}.qualification{padding:16px}.reading{display:block}.reading span{display:block}.check-section h2{padding:16px}.check-row{grid-template-columns:minmax(0,1fr) auto;gap:12px;padding:16px}.check-copy{grid-column:1/-1}.repair{justify-self:end;min-width:0;text-align:right}.repair .btn{font-size:13px}.required{display:inline-block}}
</style>
