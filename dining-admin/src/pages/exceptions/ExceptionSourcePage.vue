<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useExceptionContext } from './context.js'
import { returnPath, persist, requestId, label, showTime } from './model.js'
import { UiButton } from '@/components/ui/index.js'
import OriginalPlan from './OriginalPlan.vue'
import './exceptions.css'
const route = useRoute(), router = useRouter(), context = useExceptionContext(), api = context.api
const type = computed(() => String(route.params.sourceType)), id = computed(() => String(route.params.sourceId)), source = ref(null), loading = ref(false), busy = ref(false), error = ref(''), pending = ref(null)
let generation = 0, disposed = false
const state = () => `${generation}:${type.value}:${id.value}:${context.snapshot()}`
const current = value => !disposed && value === state()
const key = () => `exception-source:v1:${context.identity()}:${type.value}:${id.value}`
const back = computed(() => returnPath(route.query.returnTo, '/report/daily-check'))
function open(no) { if (context.can('view')) router.push({ path: `/exceptions/${encodeURIComponent(no)}`, query: { returnTo: back.value } }) }
function accept(value) { if (!value || value.sourceType !== type.value || value.sourceId !== id.value || !Array.isArray(value.allowedActions)) throw Error('原来源未核对，请重新读取'); source.value = value }
async function load() {
  if (!context.can('source') || busy.value) return
  generation++; const captured = state(); loading.value = true; error.value = ''
  try {
    const saved = sessionStorage.getItem(key()); pending.value = saved ? JSON.parse(saved) : null
    if (pending.value && (!pending.value.requestId || Object.keys(pending.value).length !== 1)) throw Error('原来源请求记录无法识别，请保留核对')
    const value = await api.source(type.value, id.value); if (!current(captured)) return; accept(value)
    if (value.caseNo && pending.value) { persist(key(), null); pending.value = null }
  } catch (value) { if (current(captured)) { error.value = value.message || '读取来源失败'; if ([2001,2002,2003,2004].includes(value.code)) source.value = null } }
  finally { if (current(captured)) loading.value = false }
}
async function create() {
  if (busy.value || loading.value || !source.value || !context.can('handle') || !context.can('view')) return
  const captured = state(); busy.value = true; error.value = ''
  try {
    const fresh = await api.source(type.value, id.value); if (!current(captured)) return; accept(fresh)
    if (fresh.caseNo) { persist(key(), null); pending.value = null; open(fresh.caseNo); return }
    if (!pending.value) { const body = { requestId: requestId() }; persist(key(), body); pending.value = body }
    const value = await api.create(type.value, id.value, pending.value); if (!current(captured)) return
    if (!value?.caseNo || value.source?.sourceType !== type.value) throw Error('尚未核对到同源工单，请读取原来源')
    persist(key(), null); pending.value = null; open(value.caseNo)
  } catch (value) { if (current(captured)) { error.value = `${value.message || '结果未知'}。请读取原来源，保留原请求号`; if ([2001,2002,2003,2004].includes(value.code)) source.value = null } }
  finally { if (current(captured)) busy.value = false }
}
function reset() { generation++; source.value = null; pending.value = null; loading.value = false; busy.value = false; error.value = ''; load() }
watch(() => `${type.value}:${id.value}:${context.snapshot()}`, reset, { flush: 'sync' }); onMounted(load); onBeforeUnmount(() => { generation++; disposed = true })
</script>
<template><main class="ex-page"><header class="ex-head"><h1>可信异常来源</h1><UiButton class="ex-button" @click="router.push(back)">返回原来源查询</UiButton></header><p v-if="error" class="ex-error" role="alert">{{ error }}</p><p v-if="pending" class="ex-note">原请求 {{ pending.requestId }} 已保留，先读取同一来源确认。</p><div class="ex-actions"><UiButton class="ex-button" :disabled="busy || loading || !context.can('source')" @click="load">读取原来源</UiButton></div><section v-if="source" class="ex-card"><dl class="ex-grid"><div><dt>来源</dt><dd>{{ source.sourceType }} · {{ source.sourceId }}</dd></div><div><dt>原业务号</dt><dd>{{ source.businessNo || '可信关联未建立' }}</dd></div><div><dt>原店</dt><dd>{{ source.shopId || '关联缺失' }}</dd></div><div><dt>原状态 / 当前业务</dt><dd>{{ source.observedStatus }} / {{ source.currentBusinessStatus }}</dd></div><div><dt>发生时间</dt><dd>{{ showTime(source.occurredAt) }}</dd></div></dl><h2>待核事实</h2><ul><li v-for="gap in source.unknownFacts" :key="gap">{{ label(gap) }}</li></ul><details><summary>查看已知来源事实</summary><pre>{{ JSON.stringify(source.knownFacts, null, 2) }}</pre></details><UiButton v-if="source.caseNo && context.can('view')" class="ex-button ex-primary" @click="open(source.caseNo)">打开同源工单 {{ source.caseNo }}</UiButton><UiButton v-else-if="context.can('handle') && context.can('view')" class="ex-button ex-primary" :disabled="busy || loading" @click="create">{{ pending ? '查询后按原请求打开工单' : '按可信来源创建 / 打开工单' }}</UiButton><p v-else>当前权限仅可核对来源，请由有处置权限人员跟进。</p><OriginalPlan v-if="!context.platform" :source="source" :case-no="source.caseNo || `source:${type}:${id}`" @refreshed="load" /></section></main></template>
