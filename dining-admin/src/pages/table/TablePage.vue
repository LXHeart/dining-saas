<script setup>
/**
 * /table 桌台（02 §2.5 / §5.1 / §5.2）
 * - 手机 2 列 / 平板 3 列 / 桌面 4 列
 * - ★ 桌台卡 4 个槽位**按状态动态填**：空闲显示「可坐 4 人」而不是 ¥0.00
 * - 选中后底部操作条浮出（§4.2）：开台 / 并台 / 转台 / 清台 / 结账，主操作实心、其余 secondary
 * - 并台 / 转台走目标选择模式（§4.3）：不可选的桌台点击要给**具体原因**
 * - 结账 / 交接班权限：服务员没有（waiter 不含 order:settle/order:refund，权限层已保证）
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import {
  UiButton,
  UiChip,
  UiSwitch,
  UiTag,
  UiDrawer,
  UiStepper,
  ActionBar,
  SelectBanner,
  ConfirmSheet,
} from '@/components/ui/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { useToastStore } from '@/stores/toast.js'
import { useUiStore } from '@/stores/ui.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { api, getToken } from '@/api/index.js'
import { money } from '@/utils/format.js'
import { operationKey } from '@/utils/fundsOperation.js'
import { PERM } from '@/constants/permission.js'
import QrSheet from './QrSheet.vue'

const perm = usePermissionStore()
const toast = useToastStore()
const ui = useUiStore()
const router = useRouter()

const active = useContextLifetime()
const loadError = ref('')
const loading = ref(true)
const tables = ref([])
const zone = ref('全部')
const selectedId = ref(null)
const detailOpen = ref(false)

/* 开台 Sheet */
const openSheet = ref(false)
const openPax = ref(2)
const openBusy = ref(false), openError = ref('')
/**
 * ★ T-FIX-ADM-01（TABLE-01）开台幂等键：
 * - Sheet 打开时备一枚键（operationKey('table-open') → "table-open-<uuid>"，47 字符，落在 1–64 安全字符约定内）；
 * - 同一 Sheet 内 (tableId, pax) 不变 → 复用同一枚键；桌台或人数任一变化 → 换新键
 *   （同键异参会被服务端幂等层以 1000 拒绝，不能拿旧键发新参数）；
 * - 成功或关闭后丢弃：一次开台操作 = 一枚键，下次开台是新操作 = 新键；
 * - 失败保留当前键：重试仍是同一次操作，服务端按同键回放首次结果（响应丢失不会开出第二个会话）。
 */
const openIdemKey = ref('')
const openIdemScope = ref('')
function openScopeOf(tableId, pax) { return `${tableId}|${pax}` }
function ensureOpenIdemKey(tableId, pax) {
  const scope = openScopeOf(tableId, pax)
  if (!openIdemKey.value || openIdemScope.value !== scope) {
    openIdemKey.value = operationKey('table-open')
    openIdemScope.value = scope
  }
  return openIdemKey.value
}
function discardOpenIdemKey() { openIdemKey.value = ''; openIdemScope.value = '' }
/* Sheet 关闭（遮罩 / 关闭钮 / Esc / 下滑 / 开台成功后的关闭）都走这条路 → 丢弃本次操作键 */
watch(openSheet, (v) => { if (!v) discardOpenIdemKey() })

/* ---------------- F-05 桌码物料 / F-01 会话改人数 ---------------- */
/* 桌码弹窗：batch=工具栏「批量生成桌码」入口；false=操作条「桌码」单桌入口 */
const qrSheetOpen = ref(false)
const qrBatchMode = ref(false)
/**
 * 商户小程序授权状态：1 已授权 / 0 未授权（桌码按钮置灰 + 引导，AC-03）/
 * null 未知（授权接口未就绪）—— 未知不拦截，物料侧自行降级占位码。
 * 拉取失败不阻塞页面加载（与桌台列表并行）。
 */
const qrAuthStatus = ref(null)

/* 改人数 Sheet：仅用餐中会话可改（D2：1~座位数封顶、可手输超出并提示） */
const paxSheetOpen = ref(false)
const paxValue = ref(2)
const paxSaving = ref(false)
function paxStorageKey() {
  // Per signed actor (tenant/type/id); never store a token or share intents across accounts.
  try { const payload = JSON.parse(atob(getToken().split('.')[1].replace(/-/g, '+').replace(/_/g, '/')))
    return `table.peopleIntent.${payload.mid || ''}.${payload.tt || ''}.${payload.sub}`
  } catch { return 'table.peopleIntent.anonymous' }
}
const originalPaxStorageKey = paxStorageKey()
function readPaxIntent() { try { return JSON.parse(sessionStorage.getItem(originalPaxStorageKey) || 'null') } catch { return null } }
let paxIntent = readPaxIntent()
const paxPending = ref(!!paxIntent)
function keepPaxIntent(value) {
  paxIntent = value
  paxPending.value = !!value
  try { if (value) sessionStorage.setItem(originalPaxStorageKey, JSON.stringify(value)); else sessionStorage.removeItem(originalPaxStorageKey) } catch {}
}

/* 目标选择模式：merge | transfer */
const pickMode = ref('')
const pickTarget = ref(null)
const confirmMerge = ref(false)

const canCheckout = computed(() => perm.can(PERM.CHECKOUT))
const canRefund = computed(() => perm.can(PERM.REFUND))

const rows = computed(() =>
  zone.value === '全部' ? tables.value : tables.value.filter((t) => t.zone === zone.value),
)

/** 区域 chips 取自桌台数据（R1-残5）：真实区域名来自 table.list，不再 import mock 常量 */
const zones = computed(() =>
  ['全部', ...new Set(tables.value.map((t) => t.zone).filter(Boolean))])
const selected = computed(() => tables.value.find((t) => t.id === selectedId.value) || null)

const summary = computed(() => {
  // disabled 必须有槽位：缺键时 s['disabled'] += 1 会把计数算成 NaN（复审 L2）
  const s = { idle: 0, dining: 0, clearing: 0, reserved: 0, disabled: 0 }
  tables.value.forEach((t) => (s[t.status] += 1))
  return s
})

/** 4 个槽位随状态填充（避免「空闲桌显示 ¥0.00」这种无意义信息） */
function slot3(t) {
  // 停用桌与空闲同走「可坐 N 人」（容量仍是真实信息），不落金额位显示 ¥0.00
  if (t.status === 'idle' || t.status === 'disabled') return `可坐 ${t.capacity} 人`
  if (t.status === 'reserved') return `预订 ${t.reserveAt || '--:--'}`
  return money(t.amount)
}
function slot4(t) {
  if (t.status === 'dining') return `已开台 ${t.openedMin} 分钟`
  if (t.status === 'clearing') return `已结账 ${t.paidMin ?? 0} 分钟`
  if (t.status === 'reserved') return '还有 40 分钟'
  return ''
}

async function loadTables() {
  loading.value = true; loadError.value = ''
  try { const rows = await api.table.list(); if (active()) tables.value = rows }
  catch (error) { if (!active()) return; if (active()) { tables.value = []; loadError.value = error.message || '桌台加载失败' } }
  finally { if (active()) loading.value = false }
}
onMounted(() => {
  loadTables()
  api.table.miniappAuth().then(d => { if (active()) qrAuthStatus.value = d?.authStatus ?? null }).catch(() => {})
})

function select(t) {
  if (pickMode.value) {
    onPickTarget(t)
    return
  }
  selectedId.value = selectedId.value === t.id ? null : t.id
}

/* ---------------- 目标选择（并台 / 转台） ---------------- */
/** 准入规则前置（02 §5.2）：进模式就写进 banner，不让用户逐个试错 */
const PICK_RULE = {
  merge: { want: 'dining', text: '请选择要并入的目标桌台', rule: '只能合并到「用餐中」的桌台' },
  transfer: { want: 'idle', text: '请选择要转入的目标桌台', rule: '只能转到「空闲」的桌台' },
}

function startPick(mode) {
  pickMode.value = mode
}

function onPickTarget(t) {
  const from = selected.value
  const mode = pickMode.value
  const rule = PICK_RULE[mode]
  if (!from) {
    toast.info('请先选择源桌台')
    return
  }
  if (t.id === from.id) {
    toast.info('不能选择自己')
    return
  }
  if (t.status === 'reserved') {
    active() && toast.error(`${t.no} 已预订 ${t.reserveAt}，请先取消预订`)
    return
  }
  if (t.status === 'clearing') {
    active() && toast.error(`${t.no} 正在结账中，请先完成清台`)
    return
  }
  if (t.status !== rule.want) {
    active() && toast.error(`${t.no} 不是${mode === 'merge' ? '用餐中' : '空闲'}桌台，${rule.rule}`)
    return
  }
  pickTarget.value = t
  confirmMerge.value = true
}

function cancelPick() {
  pickMode.value = ''
  selectedId.value = null
}

async function doMerge() {
  const target = pickTarget.value
  const from = selected.value
  if (!from || !target) return
  await api.table[pickMode.value === 'merge' ? 'merge' : 'transfer']({ from: from.id, to: target.id })
  if (!active()) return
  active() && toast.show({
    type: 'success',
    text: `${from.no} 已${pickMode.value === 'merge' ? '并入' : '转到'} ${target.no}`,
  })
  confirmMerge.value = false
  pickTarget.value = null
  cancelPick()
}

/* ---------------- 开台 ---------------- */
function openTable() {
  if (!selected.value) return
  openPax.value = selected.value.capacity || 2
  openError.value = ''
  ensureOpenIdemKey(selected.value.id, openPax.value) // Sheet 打开即备键（本次开台操作 = 一枚键）
  openSheet.value = true
}

async function confirmOpen() {
  const t=selected.value,pax=openPax.value
  if(!t||openBusy.value)return
  openBusy.value=true;openError.value=''
  try{
    // 同键同参回放首次结果、同键异参 1000 拒绝 → 键随 (桌台,人数) 变，人数改了就换新键
    await api.table.open({id:t.id,pax,idemKey:ensureOpenIdemKey(t.id,pax)})
    if(!active()||selected.value?.id!==t.id)return
    t.status='dining';t.pax=pax;t.openedMin=0;t.amount=0
    openSheet.value=false;toast.success(`${t.no} 已开台 · ${pax} 人`)
    router.push(`/table/${t.id}/order`)
  }catch(e){if(active())openError.value=e.message||'开台结果暂未确认，请刷新原桌核对'}
  finally{if(active())openBusy.value=false}
}

async function clearTable() {
  const t = selected.value
  await api.table.clear(t.id)
  if (!active()) return
  t.status = 'idle'
  t.amount = 0
  t.pax = 0
  active() && toast.show({ type: 'success', text: `${t.no} 已清台` })
  selectedId.value = null
}

/* ---------------- F-05 桌码物料 ---------------- */
function openQr() {
  if (!selected.value) return
  qrBatchMode.value = false
  qrSheetOpen.value = true
}

function openQrBatch() {
  // 按钮已 aria-disabled 拦截点击，这里是二道兜底（AC-03：不出报错，给引导）
  if (qrAuthStatus.value === 0) {
    toast.warning('请先完成小程序授权，再批量生成桌码物料')
    return
  }
  qrBatchMode.value = true
  qrSheetOpen.value = true
}

/** 重置桌码成功后：列表该桌标「旧物料作废」（AC-04）；真实模式后端列表无此标记，靠本地置位 */
function onQrReset(tableId) {
  const t = tables.value.find((x) => String(x.id) === String(tableId))
  if (t) t.qrReset = true
}

/* ---------------- F-01 规则 3：会话改人数（与 C 端点餐页写同一 people_count） ---------------- */
/** 快速点选封顶 = 座位数（D2），超出的走步进器手输 */
const paxChips = computed(() => {
  const cap = (selected.value && selected.value.capacity) || 6
  return Array.from({ length: Math.min(cap, 10) }, (_, i) => i + 1)
})
/** 超出座位数：提示但允许保存（D2：人数仅作记录，不驱动计费） */
const paxOver = computed(() => {
  const t = selected.value
  return !!t && t.capacity > 0 && paxValue.value > t.capacity
})

function openPaxEdit() {
  const t = selected.value
  if (!t || t.status !== 'dining') return
  paxValue.value = paxIntent?.sessionNo === t.sessionNo ? paxIntent.pax : (t.pax || 1)
  paxSheetOpen.value = true
}

async function confirmPax() {
  const t = selected.value
  if (!t || paxSaving.value) return
  paxSaving.value = true
  try {
    if (paxIntent && (paxIntent.sessionNo !== t.sessionNo || paxIntent.pax !== paxValue.value)) {
      active() && toast.error('上次保存结果待确认，请先返回原桌台重试原人数')
      return
    }
    if (!paxIntent) {
      keepPaxIntent({ id: t.id, sessionNo: t.sessionNo, pax: paxValue.value,
        expectedVersion: t.peopleVersion || 0,
        requestId: `people_${Date.now()}_${Math.random().toString(36).slice(2)}` })
    }
    const saved = await api.table.updatePax(paxIntent)
    if (!active()) return
    // A replay proves that request succeeded then; reload the current session instead of showing an old receipt as current.
    const current = (await api.table.list()).find(row => row.id === t.id)
    if (!active()) return
    if (current) Object.assign(t, current)
    keepPaxIntent(null)
    paxSheetOpen.value = false
    if (saved?.sessionActive === false || t.sessionNo !== saved?.sessionNo) toast.info('原人数保存已确认，该会话已结束或桌台已变化')
    else active() && toast.success(`${t.no} 人数保存已确认，当前 ${t.pax || '未设置'} 人`)
  } catch (e) {
    if (!active()) return
    if (e?.code === 3014 || e?.code === 3015) {
      const current = (await api.table.list()).find(row => row.id === t.id)
    if (!active()) return
      if (current) Object.assign(t, current)
      keepPaxIntent(null)
      active() && toast.error(e.code === 3014 ? `人数已变化，当前 ${t.pax || '未设置'} 人，请重新确认` : '会话已结束或桌台已变化，请重新查看')
    } else {
      if (e?.code > 0 && e?.code < 4000) keepPaxIntent(null)
      active() && toast.error(e?.msg || e?.message || '保存结果暂未确认，请重试原请求')
    }
  } finally {
    if (active()) paxSaving.value = false
  }
}

async function recoverPax() {
  if (!paxIntent || paxSaving.value) return
  paxSaving.value = true
  try {
    await api.table.updatePax(paxIntent)
    if (!active()) return
    tables.value = await api.table.list()
    if (!active()) return
    keepPaxIntent(null)
    active() && toast.success('上次人数保存结果已确认，已刷新当前桌台')
  } catch (e) {
    if (!active()) return
    if (e?.code > 0 && e?.code < 4000) {
      keepPaxIntent(null)
      tables.value = await api.table.list()
    if (!active()) return
    }
    active() && toast.error(e?.msg || e?.message || '保存结果仍待确认，请稍后重试')
  } finally { if (active()) paxSaving.value = false }
}

/**
 * ★ R4：吸底操作条可见性 = 「有选中桌台 且 不在并台/转台目标选择模式」。
 * 这是**唯一来源** —— ActionBar 的 `show` 与内容区的预留 padding 共用它，
 * 保证「条出现时正好有预留、条消失时正好没有留白」，不会再出现两套口径打架。
 * 并台 / 转台模式会清掉 selectedId（startPick），所以条件天然成立。
 */
const actionBarVisible = computed(() => !!selected.value && !pickMode.value)

// 操作数量随桌台状态和权限变化；预留实际高度，避免换行后遮住最后一行桌台。
const tableActions = ref(null)
const actionBarHeight = ref(null)
let actionBarObserver
watch(tableActions, (element) => {
  actionBarObserver?.disconnect()
  actionBarHeight.value = null
  if (!element) return
  const bar = element.parentElement
  const measure = () => { actionBarHeight.value = bar.getBoundingClientRect().height }
  measure()
  actionBarObserver = new ResizeObserver(measure)
  actionBarObserver.observe(bar)
}, { flush: 'post' })
onBeforeUnmount(() => actionBarObserver?.disconnect())
</script>

<template>
  <section v-if="loading || loadError" role="status"><p>{{ loading ? '正在加载门店桌台…' : loadError }}</p><UiButton v-if="loadError" @click="loadTables">重试</UiButton></section>
  <!--
    ★ R4（05 §D5-M3/M4）：操作条是**选中后才出现**的动态元素，
    而 `route.meta.actionBar` 是静态的 —— 静态 true 则未选中时白留 88px，
    静态 false 则选中后最后一行被压住。因此这里用动态类，并且
    **只用这一处来源**（不同时改 meta，避免两套口径打架）。
    注意 `route.meta.actionBar` 已从 /table 的 meta 中移除（见 router/index.js）。
  -->
  <div v-if="!loading && !loadError" class="tb" :class="{ 'has-actionbar': actionBarVisible }" :style="{ '--table-actionbar-h': actionBarHeight === null ? undefined : `${actionBarHeight}px` }">
    <div v-if="paxPending" class="tb__summary" role="status">
      <span>上次人数保存结果待确认</span>
      <UiButton variant="ghost" size="sm" :loading="paxSaving" @click="recoverPax">重试上次保存</UiButton>
    </div>
    <!-- B 区域筛选 -->
    <div class="tb__zones">
          <UiChip v-for="z in zones" :key="z" :selected="zone === z" @click="zone = z">{{ z }}</UiChip>
    </div>

    <!-- C 状态汇总 + 门店日结（服务员无此权限 → 不渲染） -->
    <div class="tb__summary">
      <span class="tb__sum-item" @click="zone = '全部'">空闲 {{ summary.idle }}</span>
      <span class="tb__sep">·</span>
      <span class="tb__sum-item">用餐 {{ summary.dining }}</span>
      <span class="tb__sep">·</span>
      <span class="tb__sum-item">待清台 {{ summary.clearing }}</span>
      <span class="tb__sep">·</span>
      <span class="tb__sum-item">预订 {{ summary.reserved }}</span>
      <!-- 停用桌计数（T01 status=3）：有为数才显示，避免常态下多一条噪音（复审 L2） -->
      <template v-if="summary.disabled">
        <span class="tb__sep">·</span>
        <span class="tb__sum-item">停用 {{ summary.disabled }}</span>
      </template>
      <UiButton v-if="perm.can(PERM.RECONCILE)" variant="ghost" size="sm" @click="router.push('/table/settlement')">
        门店日结
      </UiButton>
      <!-- F-05：批量生成桌码；未授权置灰 + 引导（AC-03）——aria-disabled 保留可聚焦，文案说明原因。
           权限点 account:manage（IF-SF-018-B：物料面回显 qr_token，与 T06 重置同族，不开放给 table:operate） -->
      <UiButton
        v-if="perm.can(PERM.ACCOUNT)"
        variant="ghost"
        size="sm"
        :aria-disabled="qrAuthStatus === 0"
        @click="openQrBatch"
      >
        批量生成桌码
      </UiButton>
      <span v-if="qrAuthStatus === 0 && perm.can(PERM.ACCOUNT)" class="tb__qr-hint">需先完成小程序授权</span>
    </div>

    <!-- 目标选择模式提示条：准入规则前置（§5.2），不让用户点错桌才知道 -->
    <SelectBanner
      :show="!!pickMode"
      :text="pickMode ? PICK_RULE[pickMode].text : ''"
      @cancel="cancelPick"
    >
      {{ pickMode ? PICK_RULE[pickMode].rule : '' }}
    </SelectBanner>

    <!-- D 桌台栅格：手机 2 / 平板 3 / 桌面 4 -->
    <div class="tb__grid">
      <button
        v-for="t in rows"
        :key="t.id"
        type="button"
        class="tb__card"
        :class="[`is-${t.status}`, { 'is-selected': selectedId === t.id, 'is-picking': !!pickMode }]"
        @click="select(t)"
      >
        <span v-if="t.status === 'clearing'" class="tb__stripe" aria-hidden="true" />
        <div class="tb__top">
          <span class="tb__no num">{{ t.no }}</span>
          <UiTag
            v-if="t.status !== 'idle'"
            :tone="t.status"
            size="sm"
          >
            {{ { idle: '空闲', dining: '用餐中', clearing: '待清台', reserved: '已预订', disabled: '停用' }[t.status] }}
          </UiTag>
        </div>
        <span v-if="t.qrReset" class="tb__qrstale">桌码已重置 · 旧物料作废</span>
        <span class="tb__slot3" :class="{ num: t.status === 'dining' || t.status === 'clearing' }">{{ slot3(t) }}</span>
        <span v-if="slot4(t)" class="tb__slot4">{{ slot4(t) }}</span>
        <span v-if="t.pax" class="tb__p1">{{ t.pax }} 人 · {{ t.waiter || '—' }}</span>
      </button>
    </div>

    <!-- E 选中后的底部操作条（主操作实心，其余 secondary）+ 详情 Sheet -->
    <ActionBar :show="actionBarVisible" :above-tab="ui.form === 'mobile'">
      <div ref="tableActions" class="tb__actions">
      <UiButton variant="ghost" size="md" @click="detailOpen = true">详情</UiButton>
      <!-- F-05：桌码物料入口（补物料/重置码与用餐状态无关）；停用桌除外——不参与码图生成（复审 L2）。
           权限点 account:manage（IF-SF-018-A：物料面回显 qr_token，不开放给 table:operate） -->
      <UiButton v-if="selected?.status !== 'disabled' && perm.can(PERM.ACCOUNT)" variant="ghost" size="md" @click="openQr">桌码</UiButton>
      <UiButton
        v-if="selected?.status === 'idle'"
        variant="primary"
        size="md"
        @click="openTable"
      >
        开台
      </UiButton>
      <UiButton
        v-if="selected?.status === 'dining'"
        variant="primary"
        size="md"
        @click="router.push(`/table/${selected.id}/order`)"
      >
        点单
      </UiButton>
      <!-- F-01 规则 3：用餐中可改人数（小程序端与商户端写同一会话字段） -->
      <UiButton
        v-if="selected?.status === 'dining'"
        variant="ghost"
        size="md"
        @click="openPaxEdit"
      >
        改人数
      </UiButton>
      <UiButton
        v-if="selected?.status === 'dining' && canCheckout"
        variant="secondary"
        size="md"
        @click="router.push(`/table/${selected.id}/checkout`)"
      >
        结账
      </UiButton>
      <!-- 桌台操作条是退款主入口（§5.4）；服务员无 refund → 不渲染 -->
      <UiButton
        v-if="(selected?.status === 'dining' || selected?.status === 'clearing') && canRefund"
        variant="ghost"
        size="md"
        @click="router.push(`/table/${selected.id}/refund`)"
      >
        退款
      </UiButton>
      <UiButton v-if="selected?.status === 'dining'" variant="secondary" size="md" @click="startPick('merge')">
        并台
      </UiButton>
      <UiButton v-if="selected?.status === 'dining'" variant="secondary" size="md" @click="startPick('transfer')">
        转台
      </UiButton>
      <!-- R8：待清桌可清台；用餐中但已全部自付（顾客扫码付完走了）也给出清台入口，
           否则该桌没有任何终结路径（close 拒/settle 拒） -->
      <UiButton
        v-if="selected?.status === 'clearing' || (selected?.status === 'dining' && selected?.allPaid)"
        variant="primary" size="md" @click="clearTable">
        清台
      </UiButton>
      </div>
    </ActionBar>

    <!-- 详情 Sheet（手机 60vh） -->
    <UiDrawer v-model="detailOpen" :title="selected ? `${selected.no} 详情` : ''">
      <div v-if="selected" class="tb__detail">
        <p><b>状态</b> {{ { idle: '空闲', dining: '用餐中', clearing: '待清台', reserved: '已预订', disabled: '停用' }[selected.status] }}</p>
        <p><b>区域</b> {{ selected.zone }}</p>
        <p><b>人数</b> {{ selected.pax || '—' }}</p>
        <p><b>服务员</b> {{ selected.waiter || '—' }}</p>
        <p><b>消费金额</b> {{ money(selected.amount) }}</p>
        <p><b>翻台次数</b> {{ selected.turnover }}</p>
      </div>
    </UiDrawer>

    <!-- 开台 Sheet：人数 chips + 步进器 -->
    <UiDrawer v-model="openSheet" :title="`开台 · ${selected?.no || ''}`">
      <p v-if="openError" role="alert">{{ openError }}</p>
      <p class="tb__label">用餐人数</p>
      <div class="tb__pax">
        <UiChip v-for="n in [1, 2, 3, 4, 6, 8]" :key="n" :selected="openPax === n" @click="openPax = n">
          {{ n }}
        </UiChip>
      </div>
      <div class="tb__stepper">
        <UiStepper v-model="openPax" :min="1" :max="20" />
      </div>
      <template #footer>
        <UiButton block variant="primary" size="md" :loading="openBusy" @click="confirmOpen">
          确认开台 · {{ selected?.no }}
        </UiButton>
      </template>
    </UiDrawer>

    <!-- 并台 / 转台二次确认（禁止点遮罩关闭） -->
    <ConfirmSheet
      v-model="confirmMerge"
      :title="`确认${pickMode === 'merge' ? '并台' : '转台'}：${selected?.no} → ${pickTarget?.no || ''}？`"
      :confirm-text="`确认${pickMode === 'merge' ? '并台' : '转台'}`"
      consequence="并台后两桌账单合并，转台后原桌自动空闲。"
      @confirm="doMerge"
      @cancel="confirmMerge = false"
    >
      清台后桌台将恢复空闲，请先确认顾客已离桌。
    </ConfirmSheet>

    <!-- F-01 规则 3 / D2：会话改人数（快速点选封顶=座位数，步进器可手输超出并提示） -->
    <UiDrawer v-model="paxSheetOpen" :title="`修改人数 · ${selected?.no || ''}`">
      <p class="tb__label">当前 {{ selected?.pax || '—' }} 人 · 座位数 {{ selected?.capacity || '—' }}（人数仅作记录，不计费）</p>
      <div class="tb__pax">
        <UiChip v-for="n in paxChips" :key="n" :selected="paxValue === n" @click="paxValue = n">
          {{ n }}
        </UiChip>
      </div>
      <div class="tb__stepper">
        <UiStepper v-model="paxValue" :min="1" :max="99" />
      </div>
      <p v-if="paxOver" class="tb__pax-over">该桌座位数 {{ selected?.capacity }}，已选 {{ paxValue }} 人（仍可保存）</p>
      <template #footer>
        <UiButton block variant="primary" size="md" :loading="paxSaving" @click="confirmPax">
          保存 · {{ paxValue }} 人
        </UiButton>
      </template>
    </UiDrawer>

    <!-- F-05 桌码物料弹窗（单桌预览/下载/重置码 + 按区域批量打包） -->
    <QrSheet
      v-model="qrSheetOpen"
      :batch="qrBatchMode"
      :table="qrBatchMode ? null : selected"
      :tables="tables"
      :auth-status="qrAuthStatus"
      :shop-name="perm.materialShopName"
      @reset="onQrReset"
    />
  </div>
</template>

<style scoped>
.tb {
  display: flex;
  flex-direction: column;
  gap: 12px;
  /*
   * ★ R4：预留只在**操作条真的在**时才加。
   * 原来是常驻 `padding-bottom: calc(--actionbar-h + 32px + --safe-b)` = 88px+safe，
   * 而操作条是选中桌台后才出现的 —— 未选中时底部就白留 88px 空白。
   */
}
/* 手机端还要叠加 Tab 栏高度（ActionBar 是 fixed 且浮在 Tab 之上） */
.tb.has-actionbar {
  padding-bottom: calc(var(--table-actionbar-h, var(--actionbar-h)) + 32px + var(--safe-b));
}
.tb__actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
  width: 100%;
  min-width: 0;
}
@media (max-width: 768px) {
  .tb__actions {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(96px, 1fr));
  }
}

.tb__zones {
  display: flex;
  gap: 8px;
  overflow-x: auto;
  scrollbar-width: none;
}
.tb__zones::-webkit-scrollbar {
  display: none;
}

.tb__summary {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-caption);
  /* 落在页面底 #F7F4F1 上：--n-600 只有 4.33 → --n-700（6.85） */
  color: var(--n-700);
}
.tb__sum-item {
  cursor: pointer;
}
.tb__sep {
  color: var(--n-400);
}
/* F-05：未授权时紧挨置灰按钮的引导（12px，说得清为什么不能点） */
.tb__qr-hint {
  font-size: var(--fs-label);
  color: var(--warning-text);
  white-space: nowrap;
}

/* 手机 2 列 → 平板 3 → 桌面 4 */
.tb__grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
@media (min-width: 769px) {
  .tb__grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 16px;
  }
}
@media (min-width: 1025px) {
  .tb__grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

.tb__card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-height: 96px;
  padding: 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
  text-align: left;
  cursor: pointer;
  overflow: hidden;
  transition: background-color var(--dur-micro) var(--ease), border-color var(--dur-micro) var(--ease);
}
.tb__card:active {
  background: var(--ui-active-bg);
}
.tb__card.is-selected {
  border-color: var(--brand-500);
  border-width: 1.5px;
  background: var(--brand-50);
}
/* 状态色块主导 */
.tb__card.is-dining {
  background: var(--state-dining-bg);
  border-color: var(--state-dining-border);
}
.tb__card.is-clearing {
  background: var(--state-clearing-bg);
  border-color: var(--state-clearing-border);
}
.tb__card.is-reserved {
  background: var(--state-reserved-bg);
  border-color: var(--state-reserved-border);
}
/* 停用桌：整体降透明，一屏可辨「这桌不可用」（badge 的灰走 tones.js disabled 别名） */
.tb__card.is-disabled {
  opacity: 0.55;
}
.tb__card.is-picking {
  cursor: crosshair;
}
/* 待清台：左上角 3px 琥珀竖条（1 米外可扫到） */
.tb__stripe {
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 3px;
  background: var(--warning);
}

.tb__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}
.tb__no {
  font-size: 24px;
  font-weight: 800;
  color: var(--n-900);
}
.tb__slot3 {
  font-size: var(--fs-body);
  font-weight: 700;
  color: var(--n-900);
}
/*
 * 桌台卡辅助文字（「已开台 45 分钟」/「4 人 · 李服务」）：
 * 卡底是状态色块（用餐中 #FFF5F0 / 待清台 #FFF4E0 / 预订 #F1ECFF / 选中 #FFF5F0），
 * 按最差那个底取色：--n-600 在 #F1ECFF 上只有 4.11 ❌ → --n-700（6.50 ✅）。
 */
.tb__slot4,
.tb__p1 {
  font-size: var(--fs-caption);
  color: var(--n-700);
}
/* F-05 / AC-04：重置过桌码的桌台标「旧物料作废」（warning 文字色，落在状态色块底上仍可读） */
.tb__qrstale {
  font-size: var(--fs-label);
  font-weight: 600;
  color: var(--warning-text);
}
.tb__p1 {
  font-size: var(--fs-label);
  margin-top: 2px;
}
@media (max-width: 768px) {
  .tb__p1 {
    display: none; /* P1 手机隐藏，md+ 显示 */
  }
}

.tb__label {
  margin: 0 0 8px;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.tb__pax {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.tb__stepper {
  margin-bottom: 8px;
}
/* 改人数：超出座位数的提示（D2：提示但允许保存） */
.tb__pax-over {
  margin: 0 0 8px;
  font-size: var(--fs-caption);
  color: var(--warning-text);
}
.tb__detail p {
  margin: 0 0 6px;
  font-size: var(--fs-body);
  color: var(--n-800);
}
</style>
