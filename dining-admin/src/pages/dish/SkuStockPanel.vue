<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { UiButton, UiDrawer, UiInput, UiSelect } from '@/components/ui/index.js'
import { api, API_BASE, requireShopContext, isCurrentContext, onIdentityChange } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { configurationJournal, configurationRejected, stockSkus, stockView } from '@/utils/configurationIntent.js'

const perm = usePermissionStore(), shops = useShopContextStore()
const visible = ref(false), target = ref(null), skus = ref([]), skuId = ref(''), date = ref('')
const current = ref(null), total = ref(''), pending = ref(null), loading = ref(false), busy = ref(false)
const error = ref(''), message = ref(''), checked = ref(false)
const canRead = computed(() => perm.can('dish:view')), canWrite = computed(() => perm.can('dish:price:edit'))
const options = computed(() => skus.value.map(sku => ({ value: sku.id, label: sku.label })))
const remaining = computed(() => current.value?.totalQty == null ? null : Math.max(0, current.value.totalQty - current.value.soldQty))
const canSave = computed(() => canWrite.value && checked.value && !!current.value && !pending.value && !loading.value && !busy.value)
let context = null, generation = 0, readGeneration = 0, alive = true
const live = (turn = generation) => alive && visible.value && turn === generation && context && isCurrentContext(context) && canRead.value
const journal = (id = skuId.value, day = date.value) => configurationJournal(context, 'sku-stock', `${id}:${day}`)
function close() { generation++; readGeneration++; visible.value = false; target.value = null; skus.value = []; skuId.value = ''; date.value = ''; current.value = null; context = null; pending.value = null; busy.value = false; loading.value = false; checked.value = false; error.value = ''; message.value = ''; total.value = '' }
async function open(row) {
  close()
  if (!canRead.value) return
  const turn = generation
  try {
    context = { ...requireShopContext(), environment: new URL(API_BASE || '/', window.location.origin).href }
    visible.value = true; target.value = { id: String(row.id), name: String(row.name), shopName: context.shopName }
    loading.value = true
    const detail = await api.dish.detail(target.value.id)
    if (!live(turn)) return
    skus.value = stockSkus(detail, context, target.value.id)
    skuId.value = skus.value[0]?.id || ''
    if (skuId.value) await refresh(false)
  } catch (failure) { if (live(turn)) error.value = failure.message || '菜品规格未读取，请重试' }
  finally { if (live(turn)) loading.value = false }
}
async function refresh(preserve = true, keepMessage = false) {
  if (!live() || busy.value || !skuId.value) return
  const turn = generation, read = ++readGeneration, id = skuId.value, day = date.value
  current.value = null; checked.value = false; loading.value = true
  if (!keepMessage) { error.value = ''; message.value = '' }
  try {
    const value = stockView(await api.skuStock.view(id, day), id, day)
    if (!live(turn) || read !== readGeneration) return
    date.value = value.stockDate
    const original = journal(id, value.stockDate).read()
    current.value = value; pending.value = original; checked.value = true
    if (original && Number.isSafeInteger(original.body.totalQty)) total.value = String(original.body.totalQty)
    else if (!preserve) total.value = value.totalQty == null ? '' : String(value.totalQty)
  } catch (failure) {
    if (live(turn) && read === readGeneration) error.value = failure.message || '日限量读取失败，请重试'
  } finally { if (live(turn) && read === readGeneration) loading.value = false }
}
function selectSku(value) { skuId.value = value; total.value = ''; pending.value = null; refresh(false) }
function selectDate(value) { date.value = value; total.value = ''; pending.value = null; refresh(false) }
function acknowledge() {
  if (!live() || !checked.value || !pending.value || busy.value || loading.value) return
  try { journal().clear(pending.value.id); pending.value = null; message.value = '已核对当前记录；再次保存会作为新的修改提交。' }
  catch (failure) { error.value = failure.message || '原请求记录未清理，请重试核对' }
}
async function save() {
  if (!live() || !canSave.value) return
  if (!/^\d+$/.test(total.value) || !Number.isSafeInteger(Number(total.value)) || Number(total.value) > 2147483647) { error.value = '限量须为 0 至 2147483647 的整数'; return }
  const turn = generation, id = skuId.value, day = date.value, store = journal(id, day)
  const body = { totalQty: Number(total.value), version: current.value.version }
  let marker
  try { marker = store.save(body) } catch (failure) { error.value = '无法保存原请求，尚未提交日限量修改'; return }
  pending.value = marker; busy.value = true; checked.value = false; readGeneration++; error.value = ''; message.value = ''
  try {
    stockView(await api.skuStock.set(id, day, body), id, day)
    store.clear(marker.id)
    if (!live(turn)) return
    pending.value = null; message.value = '日限量已保存；请以下方当前记录为准。'
  } catch (failure) {
    let rejected = configurationRejected(failure)
    if (rejected) {
      try { store.clear(marker.id) } catch { rejected = false }
    }
    if (!live(turn)) return
    if (rejected) pending.value = null
    error.value = rejected ? `${failure.message || '本次修改未提交'}；请核对当前记录后再保存。` : '上次修改结果未确认；只读取原规格、原日期，核对前不会再次提交。'
  } finally { if (live(turn)) busy.value = false }
  if (live(turn)) await refresh(true, true)
}
const stopIdentity = onIdentityChange(close)
watch(() => [shops.epoch, shops.identityVersion, canRead.value], close, { flush: 'sync' })
onBeforeUnmount(() => { alive = false; close(); stopIdentity() })
defineExpose({ open })
</script>

<template>
  <UiDrawer :model-value="visible" title="SKU 日限量" placement="right" @update:model-value="close">
    <div v-if="target" class="sku-stock">
      <p class="sku-stock__muted">{{ target.shopName }}</p><h3>{{ target.name }}</h3>
      <p>按所选日期和规格设置配额；未设置表示本日不限量，0 表示不再新增。</p>
      <UiSelect :model-value="skuId" :options="options" label="规格" :disabled="busy" @update:model-value="selectSku" />
      <UiInput :model-value="date" type="date" label="限量日期（上海时间）" :disabled="busy" @update:model-value="selectDate" />
      <p v-if="loading" role="status">正在读取当前记录…</p>
      <p v-if="!loading && skus.length === 0 && !error">尚未配置 SKU，请先完成菜品规格配置。</p>
      <p v-if="error" class="sku-stock__error" role="alert">{{ error }}</p>
      <p v-if="message" role="status">{{ message }}</p>
      <div v-if="pending" class="sku-stock__pending" role="status">
        <strong>原修改结果待核对</strong>
        <p>下方是当前记录，不代表原请求已成功。原输入已保留。</p>
        <UiButton v-if="checked && !busy && !loading" variant="secondary" @click="acknowledge">已核对，准备新修改</UiButton>
      </div>
      <dl v-if="current" class="sku-stock__facts">
        <div><dt>当前配额</dt><dd>{{ current.totalQty === null ? '未设置' : current.totalQty }}</dd></div>
        <div><dt>已占用 / 消耗</dt><dd>{{ current.soldQty }}</dd></div>
        <div><dt>当前可新增</dt><dd>{{ remaining === null ? '不限量' : remaining }}</dd></div>
      </dl>
      <p class="sku-stock__muted">首次设置从启用后按本记录计量，不包含设置前的历史销量。占用包含未付款订单；调低配额不会撤销已有订单。</p>
      <UiInput v-if="canWrite && skuId" v-model="total" label="设置配额（份）" inputmode="numeric" :disabled="busy" hint="填写 0 可停止新增；本入口不提供撤销限量。" />
      <p v-else-if="skuId" class="sku-stock__muted">当前为只读，修改需要菜品改价权限。</p>
    </div>
    <template #footer>
      <UiButton variant="ghost" @click="close">关闭</UiButton>
      <UiButton variant="secondary" :disabled="busy || loading || !skuId" @click="refresh(true)">读取当前记录</UiButton>
      <UiButton v-if="canWrite" :disabled="!canSave" :loading="busy" @click="save">保存配额</UiButton>
    </template>
  </UiDrawer>
</template>

<style scoped>
.sku-stock { display: grid; gap: 16px; }
.sku-stock h3, .sku-stock p { margin: 0; }
.sku-stock__muted { color: var(--n-600); font-size: var(--fs-caption); }
.sku-stock__error { color: var(--danger-text); }
.sku-stock__pending { padding: 12px; border-radius: var(--r-sm); background: var(--warning-bg); color: var(--warning-text); }
.sku-stock__pending p { margin: 8px 0; }
.sku-stock__facts { display: grid; gap: 8px; margin: 0; padding: 12px; border: 1px solid var(--border); border-radius: var(--r-sm); }
.sku-stock__facts div { display: flex; justify-content: space-between; gap: 12px; }
.sku-stock__facts dt { color: var(--n-600); }.sku-stock__facts dd { margin: 0; font-weight: 600; font-variant-numeric: tabular-nums; }
</style>
