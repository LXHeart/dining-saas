<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { UiButton, UiDrawer } from '@/components/ui/index.js'
import { api, API_BASE, requireShopContext, isCurrentContext, onIdentityChange } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { PERM } from '@/constants/permission.js'
import { money } from '@/utils/format.js'
import { defaultSkuView, validateDefaultSkuResult, readDefaultSkuUnknown, markDefaultSkuUnknown, clearDefaultSkuUnknown } from '@/utils/defaultSku.js'

const perm = usePermissionStore(), shops = useShopContextStore()
const visible = ref(false), target = ref(null), detail = ref(null), view = ref(null)
const loading = ref(false), busy = ref(false), unknown = ref(false), checked = ref(false)
const error = ref(''), message = ref(''), committed = ref(null)
let context = null, generation = 0, readGeneration = 0, alive = true
const canWrite = computed(() => perm.can(PERM.PRICE_EDIT))
const canSubmit = computed(() => canWrite.value && view.value?.state === 'MISSING' && !loading.value && !busy.value && (!unknown.value || checked.value))
const price = computed(() => Number.isSafeInteger(detail.value?.dish?.price) && detail.value.dish.price >= 0 ? money(detail.value.dish.price / 100) : '售价待完善')
function live(turn = generation) { return alive && visible.value && turn === generation && context && isCurrentContext(context) && canWrite.value }
function close() { generation++; readGeneration++; visible.value = false; target.value = null; detail.value = null; view.value = null; context = null; loading.value = false; busy.value = false; unknown.value = false; checked.value = false; error.value = ''; message.value = ''; committed.value = null }
async function open(row) {
  close()
  if (!canWrite.value) return
  try {
    context = { ...requireShopContext(), environment: new URL(API_BASE || '/', window.location.origin).href }
    target.value = { id: String(row.id), name: String(row.name), shopName: context.shopName }
    visible.value = true; unknown.value = !!readDefaultSkuUnknown(context, target.value.id)
    await refresh()
  } catch { error.value = '请先选择可访问门店，再核对菜品配置' }
}
async function refresh() {
  if (!live() || busy.value) return
  const turn = generation, read = ++readGeneration, scope = context, dishId = target.value.id
  loading.value = true; error.value = ''; checked.value = false; detail.value = null; view.value = null
  try {
    const data = await api.dish.detail(dishId)
    const observed = defaultSkuView(data, scope, dishId)
    if (!live(turn) || read !== readGeneration) return
    detail.value = data; view.value = observed; checked.value = true
  } catch (failure) {
    if (!live(turn) || read !== readGeneration) return
    error.value = failure.code === 2003 ? '当前无权查看该菜品，请核对门店和权限' : committed.value ? '标准份配置已提交，详情刷新失败；可继续只读核对' : '菜品详情读取失败，请重试核对当前配置'
  } finally { if (live(turn) && read === readGeneration) loading.value = false }
}
async function submit() {
  if (!live() || !canSubmit.value) return
  const turn = generation, scope = context, dishId = target.value.id
  const marker = markDefaultSkuUnknown(scope, dishId)
  busy.value = true; unknown.value = true; checked.value = false; error.value = ''; message.value = ''; committed.value = null; readGeneration++
  let reload = false
  try {
    const result = validateDefaultSkuResult(await api.dish.ensureDefaultSku(dishId), scope, dishId)
    clearDefaultSkuUnknown(scope, dishId, marker)
    if (!live(turn)) return
    unknown.value = false; committed.value = result; message.value = '标准份配置已提交'; reload = true
  } catch (failure) {
    const rejected = [1000,1001,2001,2002,2003,2004,3013,3014].includes(failure.code)
    if (rejected) clearDefaultSkuUnknown(scope, dishId, marker)
    if (!live(turn)) return
    unknown.value = !rejected
    error.value = failure.code === 3013 ? '当前配置不适用或标准份能力尚未开放，请核对后再操作'
      : failure.code === 2003 ? '当前无权配置该菜品，请核对门店和权限'
      : rejected ? '本次配置未提交，请刷新核对后再操作' : '本次请求结果未确认，请先核对当前配置'
    reload = failure.code === 3013
  } finally { if (live(turn)) busy.value = false }
  if (live(turn) && reload) {
    const savedError = error.value
    await refresh()
    if (live(turn) && savedError) error.value = savedError
  }
}
const stopIdentity = onIdentityChange(close)
watch(() => [shops.epoch, shops.identityVersion, canWrite.value], close, { flush: 'sync' })
onBeforeUnmount(() => { alive = false; close(); stopIdentity() })
defineExpose({ open })
</script>

<template>
  <UiDrawer :model-value="visible" title="标准份配置" placement="right" @update:model-value="close">
    <div v-if="target" class="default-sku">
      <p class="default-sku__shop">{{ target.shopName }}</p>
      <h3>{{ detail?.dish.name || target.name }}</h3>
      <p v-if="busy" role="status">正在提交标准份配置…</p>
      <p v-else-if="loading" role="status">正在读取当前配置…</p>
      <p v-if="error" class="default-sku__error" role="alert">{{ error }}</p>
      <p v-if="message" role="status">{{ message }}</p>
      <div v-if="unknown && !busy" class="default-sku__unknown" role="status">
        <strong>上次请求结果未确认</strong>
        <p>核对只显示当前配置，无法确认上次请求是否成功。</p>
        <p v-if="checked && view?.state === 'MISSING'">当前尚未看到标准份，原请求仍可能在途。再次配置会作为一次新的操作提交。</p>
      </div>
      <template v-if="view">
        <h4>{{ view.state === 'CONFIGURED' ? '标准份已配置' : view.state === 'MISSING' ? '标准份待配置' : '当前配置不适用' }}</h4>
        <p v-if="view.state === 'UNSUPPORTED'">{{ view.reason }}</p>
        <template v-else>
          <div class="default-sku__summary"><span>标准份</span><strong class="num">{{ price }}</strong></div>
          <p>沿用该菜品售价，无规格加价。</p>
          <p v-if="view.state === 'CONFIGURED'" class="default-sku__note">当前默认份已启用，无需重复配置。</p>
          <p v-else class="default-sku__note">配置标准份后，菜品的上架与售罄状态保持当前设置。</p>
        </template>
      </template>
    </div>
    <template #footer>
      <UiButton v-if="canSubmit" :loading="busy" @click="submit">{{ unknown ? '再次配置标准份' : '配置标准份' }}</UiButton>
      <UiButton v-else-if="busy" loading>正在配置</UiButton>
      <UiButton variant="secondary" :disabled="busy || loading" @click="refresh">核对当前配置</UiButton>
      <UiButton variant="ghost" @click="close">返回菜品列表</UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.default-sku { display: grid; gap: 14px; overflow-wrap: anywhere; padding: 10px 0; }
.default-sku p, .default-sku h3, .default-sku h4 { margin: 0; }
.default-sku h3 { font-size: var(--fs-title-section); color: var(--n-900); }
.default-sku h4 { font-size: var(--fs-body); color: var(--n-900); }
.default-sku__shop, .default-sku__note { color: var(--n-600); font-size: var(--fs-caption); }
.default-sku__summary { display: flex; justify-content: space-between; gap: 16px; padding: 16px 0; border-block: 1px solid var(--divider); }
.default-sku__unknown { padding: 12px; background: var(--warning-bg); color: var(--warning-text); border-radius: var(--r-sm); }
.default-sku__unknown p { margin-top: 8px; }
.default-sku__error { color: var(--danger-text); }
</style>
