<script setup>
import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, captureIdentity, isCurrentIdentity, onIdentityChange } from '@/api/index.js'
import { openingId, validateOpening } from '@/utils/shopOpening.js'
const route = useRoute(), router = useRouter(), source = computed(() => route.query.openingShop)
const verified = ref(false), error = ref(''), loading = ref(false)
let alive = true, sequence = 0
async function load() {
  const shop = source.value, identity = captureIdentity(), own = ++sequence
  verified.value = false; error.value = ''; loading.value = true
  if (!openingId(shop)) { error.value = '来源门店标识不正确，请返回门店列表'; loading.value = false; return }
  try {
    validateOpening(await api.shopOpening.get(shop), shop)
    if (alive && sequence === own && source.value === shop && isCurrentIdentity(identity)) verified.value = true
  } catch { if (alive && sequence === own && isCurrentIdentity(identity)) error.value = '来源门店或授权无法确认，请返回门店列表核对' }
  finally { if (alive && sequence === own) loading.value = false }
}
watch(source, load, { immediate: true })
const unsubscribe = onIdentityChange(() => { sequence++; verified.value = false; error.value = '身份已变化，请重新进入' })
onBeforeUnmount(() => { alive = false; sequence++; unsubscribe() })
</script>
<template>
  <aside class="opening-origin" role="status"><div><strong>来自门店 #{{ source }} 的开业检查</strong><p>{{ loading ? '正在核对来源门店…' : error || (['account','account-detail'].includes(route.name) ? '请明确选择要调整的账号，并在门店范围中核对本店。' : ['pay-config','service'].includes(route.name) ? '此页配置与服务属于整个商户，变更可能影响其他门店。' : '请核对当前门店的资料与营业日历。') }}</p></div><button class="origin-btn" @click="router.push(verified ? `/shop/${source}/opening` : '/shop')">{{ verified ? '返回本店开业检查' : '返回门店列表' }}</button></aside>
  <slot v-if="verified" />
</template>
<style scoped>
.opening-origin{display:flex;align-items:center;justify-content:space-between;gap:16px;padding:16px;margin:0 0 20px;border:1px solid var(--border);border-radius:12px;background:var(--brand-50);font-size:14px;line-height:22px;overflow-wrap:anywhere}.opening-origin p{font-size:13px;margin:5px 0 0;color:var(--n-700)}.origin-btn{flex:none;min-height:44px;border:1px solid var(--border);border-radius:999px;background:var(--card-bg);padding:10px 14px;color:var(--n-800);font:inherit;cursor:pointer}.origin-btn:focus-visible{outline:2px solid var(--brand-600);outline-offset:2px}@media(max-width:700px){.opening-origin{align-items:flex-start;flex-direction:column}.origin-btn{min-height:48px}}
</style>
