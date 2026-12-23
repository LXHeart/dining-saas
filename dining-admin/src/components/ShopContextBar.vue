<script setup>
import { computed, ref, onBeforeUnmount, watch } from 'vue'
import { ConfirmSheet } from '@/components/ui/index.js'
import { useRoute } from 'vue-router'
import { useShopContextStore } from '@/stores/shopContext.js'
const route = useRoute(), shops = useShopContextStore()
const busy = ref(false), confirmOpen = ref(false), confirmText = ref('')
let resolveConfirmation = null
function askLeave(message) { confirmText.value = message; confirmOpen.value = true; return new Promise(resolve => { resolveConfirmation = resolve }) }
function answerLeave(value) { const resolve = resolveConfirmation; resolveConfirmation = null; confirmOpen.value = false; resolve?.(value) }
watch(confirmOpen, open => { if (!open && resolveConfirmation) answerLeave(false) }, { flush: 'sync' })
onBeforeUnmount(() => answerLeave(false))
async function reloadOptions() { if (busy.value) return; busy.value = true; try { await shops.requestReload(askLeave) } finally { busy.value = false } }
const policy = computed(() => route.meta.shopContext || 'NONE')
const labels = { TENANT_SERVICE: '全商户服务与权益', TENANT_SHARED: '本主体共享会员与资产', TENANT_CONFIG: '全商户支付配置', TENANT_AUDIT: '全商户操作记录', MANAGEMENT: '当前账号可管理范围', AUTHORIZED_SET_ONLY: '全部授权门店 · 按当前权限汇总' }
const scoped = computed(() => ['SHOP', 'AGGREGATE', 'OBJECT', 'SHOP_EDIT'].includes(policy.value))
const locked = computed(() => ['OBJECT', 'SHOP_EDIT'].includes(policy.value))
const value = computed(() => shops.selection.mode === 'SHOP' ? shops.selection.shopId : shops.selection.mode)
async function change(event) {
  const next = event.target.value
  event.target.value = value.value
  if (locked.value || busy.value) return
  busy.value = true
  try { await shops.requestSelection(next === 'ALL_AUTHORIZED' ? { mode: next } : { mode: 'SHOP', shopId: next }, askLeave) }
  finally { busy.value = false }
}
</script>
<template>
  <section v-if="policy !== 'NONE'" class="shop-context" aria-label="当前数据范围">
    <template v-if="scoped">
      <label v-if="!locked" class="shop-context__picker"><span>门店</span>
        <select aria-label="选择门店" :value="value" :disabled="shops.optionsState !== 'READY' || busy" @change="change">
          <option value="UNSELECTED" disabled>请选择门店</option>
          <option v-if="policy === 'AGGREGATE' || shops.selection.mode === 'ALL_AUTHORIZED'" value="ALL_AUTHORIZED">全部授权门店</option>
          <option v-for="shop in shops.options" :key="shop.id" :value="shop.id">{{ shop.label }}</option>
        </select>
      </label>
      <span v-else>{{ policy === 'OBJECT' ? '原单门店由下方记录核对' : `编辑门店：${shops.label}` }} · 返回列表后可切店</span>
      <span v-if="shops.optionsState === 'ERROR'" role="alert">门店列表未加载</span>
      <button v-if="!locked" type="button" :disabled="busy || shops.optionsState === 'LOADING'" @click="reloadOptions">{{ shops.optionsState === 'ERROR' ? '重试' : '刷新门店' }}</button>
    </template>
    <span v-else>{{ labels[policy] }}</span>
  </section>
  <ConfirmSheet v-model="confirmOpen" title="切换门店？" :consequence="confirmText" confirm-text="保留草稿并切换" @confirm="answerLeave(true)" @cancel="answerLeave(false)" />
</template>
<style scoped>
.shop-context { display:flex; flex-wrap:wrap; align-items:center; gap:8px 12px; margin:0 0 16px; padding:10px 12px; color:var(--n-700); background:var(--card-bg); border:1px solid var(--border); border-radius:var(--r-md); font-size:var(--fs-caption); }
.shop-context__picker { display:flex; align-items:center; gap:10px; flex:1; min-width:0; }
.shop-context__picker > span { flex-shrink:0; white-space:nowrap; }
select { min-width:0; width:100%; max-width:320px; min-height:44px; padding:0 10px; font:inherit; color:var(--n-900); background:var(--card-bg); border:1px solid var(--border); border-radius:var(--r-sm); }
button { min-height:44px; padding:0 12px; color:var(--brand-700); font:inherit; background:transparent; border:1px solid var(--border); border-radius:var(--r-sm); }
</style>
