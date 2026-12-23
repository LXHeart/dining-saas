<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useExceptionContext } from './context.js'
import { checkedPage, returnPath, showTime } from './model.js'
import { UiButton } from '@/components/ui/index.js'
import './exceptions.css'
const route = useRoute(), router = useRouter(), context = useExceptionContext(), api = context.api
const checkId = computed(() => route.params.checkId ? String(route.params.checkId) : '')
const result = ref(null), page = ref(1), dateStart = ref(route.query.dateStart || ''), dateEnd = ref(route.query.dateEnd || ''), loading = ref(false), error = ref(''), pageNotice = ref('')
let generation = 0, disposed = false, attempted = null, lastQuery = '', sequence = 0
const state = () => `${generation}:${checkId.value}:${context.snapshot()}`
const current = value => !disposed && value === state()
function query() { return { page: Math.max(1, Number(route.query.page) || 1), pageSize: 20, ...(route.query.dateStart ? { dateStart: String(route.query.dateStart) } : {}), ...(route.query.dateEnd ? { dateEnd: String(route.query.dateEnd) } : {}), ...(context.selectedShop() ? { shopId: context.selectedShop() } : route.query.shopId ? { shopId: String(route.query.shopId) } : {}) } }
async function load(candidate = attempted || query()) {
  if (!context.can('report')) return
  const captured = state(), request = ++sequence; const valid = () => current(captured) && request === sequence; loading.value = true; error.value = ''; attempted = { ...candidate }
  const params = { ...candidate }
  try {
    let value
    while (true) {
      value = checkedPage(await (checkId.value ? api.sources(checkId.value, params) : api.daily(params)), params.page)
      if (!valid()) return
      const last = Math.max(1, Math.ceil(value.total / params.pageSize))
      if (params.page <= last) break
      params.page = last; attempted = { ...params }
    }
    result.value = value; page.value = value.page; attempted = null
    pageNotice.value = params.page !== candidate.page ? value.total ? `当前筛选结果已变化，已返回第 ${value.page} 页。` : '当前筛选已无记录，已返回第 1 页。' : ''
    const next = { ...route.query, ...Object.fromEntries(Object.entries(params).filter(([key,value]) => key !== 'pageSize' && value !== '').map(([key,value]) => [key,String(value)])) }
    if (!params.dateStart) delete next.dateStart; if (!params.dateEnd) delete next.dateEnd
    lastQuery = JSON.stringify(next); if (JSON.stringify(route.query) !== lastQuery) await router.replace({ path: route.path, query: next })
  } catch (value) { if (valid()) { error.value = value.message || '对账来源加载失败，请重试本次查询'; if ([2001,2002,2003,2004].includes(value.code)) result.value = null } }
  finally { if (valid()) loading.value = false }
}
function open(row) { router.push({ path: checkId.value ? `/exception-sources/${row.sourceType}/${row.sourceId}` : `/report/daily-check/${row.id}`, query: { ...route.query, page: '1', returnTo: route.fullPath } }) }
function reset() { generation++; attempted = null; lastQuery = ''; result.value = null; loading.value = false; error.value = ''; pageNotice.value = ''; load(query()) }
watch(() => `${checkId.value}:${context.snapshot()}`, reset, { flush: 'sync' })
watch(() => JSON.stringify(route.query), value => { if (value !== lastQuery) { attempted = null; load(query()) } })
onMounted(load); onBeforeUnmount(() => { disposed = true; generation++ })
</script>
<template><main class="ex-page"><header class="ex-head"><div><p class="ex-eyebrow">当前有权原店 · COUNT · 上海时间</p><h1>{{ checkId ? '本次对账的可信来源' : '通知对账与异常来源' }}</h1></div><UiButton v-if="checkId" class="ex-button" @click="router.push(returnPath(route.query.returnTo, '/report/daily-check'))">返回原日期查询</UiButton></header><p>数量只计当前有权来源。通知处理失败使用条数；原金额类对账尚未接入本页来源核查。</p><p v-if="!context.can('report')">当前账号无报表查看权限</p><p v-if="error" class="ex-error" role="alert">{{ error }}</p><p v-if="pageNotice" class="ex-note" role="status">{{ pageNotice }}</p><form v-if="!checkId" class="ex-card ex-filters" @submit.prevent="load({ ...query(), page: 1, dateStart, dateEnd })"><label>开始日（上海）<input v-model="dateStart" type="date"></label><label>结束日（上海）<input v-model="dateEnd" type="date"></label><UiButton class="ex-button ex-primary" :disabled="loading" type="submit">查询</UiButton></form><div class="ex-actions"><UiButton class="ex-button" :disabled="loading || !context.can('report')" @click="load()">{{ loading ? '读取中…' : error ? '重试本次查询' : '刷新当前查询' }}</UiButton><RouterLink v-if="context.can('view')" class="ex-button" to="/exceptions">进入异常工作台</RouterLink></div><section v-if="result" class="ex-card"><template v-if="checkId"><p>核查 {{ showTime(result.checkedAt) }}</p><p>窗口 {{ showTime(result.windowFrom) }} 至 {{ showTime(result.windowTo) }}</p><p v-if="result.coverage">覆盖说明 {{ typeof result.coverage === 'string' ? result.coverage : JSON.stringify(result.coverage) }}</p></template><p>第 {{ page }} 页 · {{ result.total }} 条当前有权记录</p><p v-if="!result.records.length">当前查询没有有权来源。</p><ul class="ex-records"><li v-for="row in result.records" :key="row.id || row.sourceId"><template v-if="!checkId"><strong>{{ row.checkDate }} · 通知处理失败 {{ row.authorizedFailedCount }} 条</strong><p>{{ showTime(row.checkedAt) }}</p><p>可信窗口 {{ showTime(row.windowFrom) }} 至 {{ showTime(row.windowTo) }}</p></template><template v-else><strong>{{ row.sourceType }} · {{ row.businessNo || '可信业务关联尚未建立' }}</strong><p>原记录 {{ row.observedStatus }} · 当前业务 {{ row.currentBusinessStatus }}</p><p>原店 {{ row.shopId || '关联缺失' }} · {{ row.exceptionCode }}</p></template><UiButton class="ex-button" @click="open(row)">{{ checkId ? '核对原来源' : '查看本次来源' }}</UiButton></li></ul></section><footer class="ex-actions ex-pager"><UiButton class="ex-button" :disabled="loading || page <= 1" @click="load({ ...query(), page: page - 1 })">上一页</UiButton><UiButton class="ex-button" :disabled="loading || !result || page * 20 >= result.total" @click="load({ ...query(), page: page + 1 })">下一页</UiButton></footer></main></template>
