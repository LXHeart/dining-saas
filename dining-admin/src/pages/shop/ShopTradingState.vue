<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { api, captureIdentity, isCurrentIdentity, onIdentityChange } from '@/api/index.js'
import { tradingText } from '@/utils/shopCalendarIntent.js'

const props = defineProps({ target: { type: Object, required: true } })
const emit = defineEmits(['close'])
const view = ref(null), loading = ref(false), error = ref('')
let alive = true, sequence = 0, timer = null
const message = computed(() => loading.value ? '正在核对接单状态…' : error.value || tradingText(view.value, props.target.id))
const observedAt = computed(() => Number.isSafeInteger(view.value?.evaluatedAt) ? new Date(view.value.evaluatedAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }) : '')
function clearTimer() { if (timer !== null) clearTimeout(timer); timer = null }
async function load() {
  clearTimer()
  const who = captureIdentity(), target = props.target.id, own = ++sequence
  const live = () => alive && sequence === own && props.target.id === target && isCurrentIdentity(who)
  view.value = null; error.value = ''; loading.value = true
  try {
    const value = await api.shopCalendar.trading(target)
    if (!live()) return
    if (tradingText(value, target) === '接单状态待核对') throw new Error('门店状态需要重新核对')
    view.value = value
    const delta = value.nextBoundaryAt === null ? 60000 : value.nextBoundaryAt - value.evaluatedAt
    timer = setTimeout(() => { timer = null; if (live()) load() }, Math.max(1, Math.min(60000, delta)))
  } catch { if (live()) error.value = '暂未读取当前接单状态，请重新核对' }
  finally { if (live()) loading.value = false }
}
watch(() => props.target.id, load)
const unsubscribe = onIdentityChange(() => { clearTimer(); sequence++; view.value = null; loading.value = false; error.value = '身份已变化，请重新进入门店页' })
onMounted(load)
onBeforeUnmount(() => { alive = false; sequence++; clearTimer(); unsubscribe() })
</script>

<template>
  <section class="trading-panel" aria-label="当前接单状态" :aria-busy="loading">
    <header><div><h2>接单状态 · {{ target.name }}</h2><p>门店 #{{ target.id }} · 中国标准时间（上海）</p></div><button class="btn" @click="emit('close')">关闭状态</button></header>
    <p class="state" role="status">{{ message }}</p>
    <p v-if="observedAt">读取时刻 {{ observedAt }} · 日历版本 {{ view.calendarVersion }}</p>
    <p>接单状态由门店启停、服务资格和营业日历共同决定。</p>
    <button class="btn" :disabled="loading" @click="load">重新核对接单状态</button>
  </section>
</template>

<style scoped>
.trading-panel{padding:20px;margin:20px 0;border:1px solid var(--border);border-radius:12px;background:var(--card-bg);overflow-wrap:anywhere}header{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}h2{font-size:16px;line-height:24px;margin:0}p{font-size:13px;line-height:22px;color:var(--n-700)}.state{padding:16px;background:var(--brand-50);border-radius:8px;font-size:16px;font-weight:600;color:var(--n-900)}.btn{min-height:44px;border:1px solid var(--border);border-radius:999px;padding:10px 16px;background:var(--card-bg);color:var(--n-800);font:inherit;cursor:pointer}.btn:focus-visible{outline:2px solid var(--brand-600);outline-offset:2px}.btn:disabled{opacity:.6;cursor:wait}@media(max-width:700px){.trading-panel{padding:16px}.btn{min-height:48px}}
</style>
