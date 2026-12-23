<script setup>
/**
 * F-07 操作日志与审计（PL03 GET /platform/merchant/logs，⚠️ 路径偏差见 doc/09 附录 #1）
 * ============================================================================
 * - 只读审计页（本域无任何写操作，无确认弹窗需求）：
 *   · 模块/动作显示中文标签（映射自 doc/09「留痕约定」表，未知枚举回退原文）；
 *   · 行展开 before/after JSON 快照对照：按 key 排序、值有变化/仅一侧存在高亮、
 *     非法 JSON 容错、金额字段附元换算注释；
 *   · 模块筛选 chips + 「仅看代入（高危）」——代入（impersonate=1）行内红色 Tag 标记；
 *   · 出账（bill/generate）行内展示 created/skipped/failed 摘要；
 *   · 脚注：表只增不改、保留 180 天、不属任何租户（平台侧追责唯一依据）。
 * - D4 过渡（PRD §8）：PL03 固定返回最近 50 条、无分页/过滤参数 → 前端全量拉取后
 *   本地过滤 + 截断，页面顶部放「数据量增长后需接口分页」轻提示。
 * - 「被操作商户」列用 PM01 做 id→名称富化：仅 merchant:view 持有者加载，
 *   失败/无权限降级为 #id 展示（PL03 只回 merchantId）。
 * - 雪花 id（日志/商户/账单主键）全程按字符串处理与传参（CONVENTIONS §9），
 *   不做任何数值运算（超 JS 安全整数）。
 */
import { computed, onMounted, ref } from 'vue'
import { AlertTriangle, ChevronRight, Inbox, Info, RefreshCw } from 'lucide-vue-next'
import { useAuthStore } from '@/stores/auth.js'
import { useToastStore } from '@/stores/toast.js'
import { fmtDateTime, money } from '@/utils/format.js'
import { fetchLogs, fetchMerchantNames } from './api.js'
import LogSnapshot from './LogSnapshot.vue'

const auth = useAuthStore()
const toast = useToastStore()

/* ---------- 中文标签映射（doc/09 §2 PL03 响应字段 / 留痕约定表） ---------- */
const MODULE_CN = { merchant: '商户管理', onboard: '开通流程', plan: '套餐', bill: '账单' }
const ACTION_CN = {
  create: '创建',
  edit: '编辑',
  disable: '停用',
  enable: '启用',
  change: '变更套餐',
  feature: '功能开关',
  impersonate: '代入查看',
  advance: '推进开通',
  reject: '驳回',
  generate: '生成账单',
  paid: '标记收款',
}
const TARGET_TYPE_CN = { merchant: '商户', saas_package: '套餐', platform_bill: '账单' }
/** 动作 Tag 语义色（PD6）：代入=红（另在「高危」列红标「代入」）；停用/驳回=警示金；其余中性（中文标签自明） */
const WARN_ACTIONS = new Set(['disable', 'reject'])
/** 快照中已知的 int64 分值字段：原文保真展示 + 附「≈ ¥xx.xx」注释 */
const MONEY_KEYS = new Set(['amount', 'priceAmount'])
/** PL03 固定最近 50 条（D4：本地截断兜底） */
const MAX_ROWS = 50

const moduleChips = [
  { value: '', label: '全部模块' },
  { value: 'merchant', label: MODULE_CN.merchant },
  { value: 'onboard', label: MODULE_CN.onboard },
  { value: 'plan', label: MODULE_CN.plan },
  { value: 'bill', label: MODULE_CN.bill },
]

/* ---------- 状态 ---------- */
const logs = ref([])
const loading = ref(true)
const loadError = ref(false)
const mod = ref('')
const onlyImp = ref(false)
const expandedId = ref('') // 当前展开行的日志 id（字符串雪花 id）
const merchantNames = ref(new Map()) // merchantId(string) → name（PM01 富化，可失败降级）

/* ---------- 归一化（雪花 id 一律 String） ---------- */
function normalizeLog(raw) {
  const r = raw || {}
  const uid = Number(r.userId)
  const imp = Number(r.impersonate)
  return {
    id: r.id != null ? String(r.id) : '',
    userId: Number.isFinite(uid) ? uid : 0, // 0 = 后端未取到操作人（doc/09：记 0 绝不漏记）
    module: typeof r.module === 'string' ? r.module : '',
    action: typeof r.action === 'string' ? r.action : '',
    targetType: typeof r.targetType === 'string' ? r.targetType : '',
    targetId: r.targetId != null ? String(r.targetId) : '',
    merchantId: r.merchantId != null ? String(r.merchantId) : '', // null = 平台级操作（套餐编辑/批量出账）
    impersonate: imp === 1,
    beforeJson: r.beforeJson ?? null,
    afterJson: r.afterJson ?? null,
    ip: typeof r.ip === 'string' && r.ip ? r.ip : '—',
    createdAt: typeof r.createdAt === 'string' ? r.createdAt : '',
  }
}

/* ---------- 本地过滤 + 截断（D4；后端已按 id 倒序返回，前端不做数值重排） ---------- */
const filtered = computed(() => {
  let rows = logs.value
  if (mod.value) rows = rows.filter((l) => l.module === mod.value)
  if (onlyImp.value) rows = rows.filter((l) => l.impersonate)
  return rows.slice(0, MAX_ROWS)
})

const emptyText = computed(() =>
  logs.value.length ? '当前筛选条件下没有匹配的日志记录' : '暂无操作日志记录',
)

const countText = computed(() =>
  logs.value.length === filtered.value.length
    ? `共 ${logs.value.length} 条`
    : `筛选 ${filtered.value.length} / ${logs.value.length} 条`,
)

/* ---------- 快照解析与对照（审计核心：按 key 排序、变化高亮、非法 JSON 容错） ---------- */
function isPlainObject(v) {
  return v !== null && typeof v === 'object' && !Array.isArray(v)
}

function parseSnapshot(json) {
  if (json == null || json === '') return { kind: 'none' }
  if (typeof json !== 'string') {
    // 防御：JSON 列经序列化直接给了对象/数组
    return isPlainObject(json) || Array.isArray(json) ? { kind: 'obj', obj: json } : { kind: 'bad', raw: String(json) }
  }
  try {
    return { kind: 'obj', obj: JSON.parse(json) }
  } catch (e) {
    return { kind: 'bad', raw: json } // F-07：非法 JSON 容错，按原文展示
  }
}

function prettyVal(v) {
  if (typeof v === 'string') return JSON.stringify(v) // 保留引号（审计原文口径）
  if (v !== null && typeof v === 'object') return JSON.stringify(v, null, 2)
  return String(v)
}

function sideLines(snap, changed) {
  if (snap.kind === 'none') return { kind: 'none' }
  if (snap.kind === 'bad') return { kind: 'bad', raw: snap.raw }
  if (!isPlainObject(snap.obj)) {
    return { kind: 'lines', lines: [{ key: '', text: prettyVal(snap.obj), moneyText: '', changed: false }] }
  }
  const lines = Object.keys(snap.obj)
    .sort((a, b) => (a < b ? -1 : a > b ? 1 : 0)) // 按 JSON key 排序对照（F-07 规则 4）
    .map((k) => {
      const v = snap.obj[k]
      return {
        key: k,
        text: prettyVal(v),
        moneyText: MONEY_KEYS.has(k) && Number.isFinite(v) ? money(v) : '',
        changed: changed.has(k),
      }
    })
  return { kind: 'lines', lines }
}

const snapCache = new Map()
function snapshotView(log) {
  const hit = snapCache.get(log.id)
  if (hit) return hit
  const before = parseSnapshot(log.beforeJson)
  const after = parseSnapshot(log.afterJson)
  // 变化 key：两侧都是对象时逐 key 对比（含「仅一侧存在」），编辑类操作据此对照「改了什么」
  const changed = new Set()
  if (isPlainObject(before.obj) && isPlainObject(after.obj)) {
    const keys = new Set([...Object.keys(before.obj), ...Object.keys(after.obj)])
    for (const k of keys) {
      const hasB = Object.prototype.hasOwnProperty.call(before.obj, k)
      const hasA = Object.prototype.hasOwnProperty.call(after.obj, k)
      if (!hasB || !hasA || JSON.stringify(before.obj[k]) !== JSON.stringify(after.obj[k])) changed.add(k)
    }
  }
  const view = {
    hasAny: before.kind !== 'none' || after.kind !== 'none',
    before: sideLines(before, changed),
    after: sideLines(after, changed),
  }
  snapCache.set(log.id, view)
  return view
}

const afterMemo = new Map()
function afterObj(log) {
  if (afterMemo.has(log.id)) return afterMemo.get(log.id)
  const snap = parseSnapshot(log.afterJson)
  const obj = snap.kind === 'obj' && isPlainObject(snap.obj) ? snap.obj : null
  afterMemo.set(log.id, obj)
  return obj
}

/* ---------- 行内展示辅助 ---------- */
function moduleCn(m) {
  return MODULE_CN[m] || m || '—'
}

function actionCn(a) {
  return ACTION_CN[a] || a || '—'
}

function actionTagClass(l) {
  if (l.impersonate) return 'tag--bad'
  if (WARN_ACTIONS.has(l.action)) return 'tag--warn'
  return '' // 默认 .tag 中性 info（平台层不拿蓝做 info）
}

function operatorText(l) {
  return l.userId ? `#${l.userId}` : '未记录'
}

function targetText(l) {
  const typeCn = TARGET_TYPE_CN[l.targetType] || l.targetType
  if (l.action === 'generate') {
    const o = afterObj(l)
    const month = o && typeof o.month === 'string' ? o.month : ''
    return month ? `账单 · 账期 ${month}` : '账单（批量出账）'
  }
  if (!typeCn) return '—'
  return l.targetId ? `${typeCn} #${l.targetId}` : typeCn
}

/** 出账摘要（F-07 验收：created/skipped/failed）：无可解析数据时返回 null 不显示 */
function billResult(l) {
  if (l.action !== 'generate') return null
  const o = afterObj(l)
  if (!o) return null
  const c = Number(o.created)
  const s = Number(o.skipped)
  const f = Number(o.failed)
  if (!Number.isFinite(c) && !Number.isFinite(s) && !Number.isFinite(f)) return null
  return {
    created: Number.isFinite(c) ? c : '—',
    skipped: Number.isFinite(s) ? s : '—',
    failed: Number.isFinite(f) ? f : '—',
  }
}

function merchantName(id) {
  return merchantNames.value.get(id) || ''
}

function toggle(log) {
  expandedId.value = expandedId.value === log.id ? '' : log.id
}

/* ---------- 加载 ---------- */
async function load() {
  if (loading.value) return
  loading.value = true
  loadError.value = false
  try {
    const data = await fetchLogs()
    logs.value = (Array.isArray(data) ? data : []).map(normalizeLog)
    snapCache.clear()
    afterMemo.clear()
    expandedId.value = ''
  } catch (e) {
    // 失败提示 client 已统一 toast（2003/网络异常等），这里只驱动内联重试 UI
    loadError.value = true
  } finally {
    loading.value = false
  }
}

/** PM01 名称富化：仅 merchant:view 持有者拉取（无权限不调，避免 2003 噪音）；失败降级 #id */
async function loadMerchantNames() {
  if (!auth.can('merchant:view')) return
  try {
    const list = await fetchMerchantNames()
    const map = new Map()
    if (Array.isArray(list)) {
      for (const m of list) {
        if (m && m.id != null) map.set(String(m.id), m.name || m.merchantNo || '')
      }
    }
    merchantNames.value = map
  } catch (e) {
    /* client 已 toast；富化失败仅影响名称展示，降级为 #id */
  }
}

async function refresh() {
  await load()
  loadMerchantNames()
  if (!loadError.value) toast.success('日志已刷新')
}

onMounted(() => {
  load()
  loadMerchantNames()
})
</script>

<template>
  <div class="page">
    <!-- 页头 -->
    <div class="page-head">
      <div>
        <h1>操作日志</h1>
        <p>平台侧每次写操作强制留痕 · 只读审计 · 模块与动作均显示中文标签</p>
      </div>
      <button
        type="button"
        class="btn btn--secondary btn--sm ui-focusable"
        :disabled="loading"
        @click="refresh"
      >
        <RefreshCw :size="14" aria-hidden="true" :class="{ spin: loading }" />
        刷新
      </button>
    </div>

    <!-- D4 过渡轻提示（PRD §8：数据量增长后需接口分页） -->
    <div class="gapnote" role="note">
      <Info :size="14" aria-hidden="true" />
      <span>
        仅查询最近 50 条操作记录，筛选范围限于这些记录。
      </span>
    </div>

    <!-- 日志卡片 -->
    <section class="card">
      <div class="card__head">
        <div class="chips" role="group" aria-label="模块与高危筛选">
          <button
            v-for="c in moduleChips"
            :key="c.value || 'all'"
            type="button"
            class="chip ui-focusable"
            :class="{ 'is-on': mod === c.value }"
            :aria-pressed="mod === c.value"
            @click="mod = c.value"
          >
            {{ c.label }}
          </button>
          <span class="chips__divider" aria-hidden="true"></span>
          <button
            type="button"
            class="chip chip--danger ui-focusable"
            :class="{ 'is-on': onlyImp }"
            :aria-pressed="onlyImp"
            @click="onlyImp = !onlyImp"
          >
            仅看代入（高危）
          </button>
        </div>
        <span v-if="!loading && !loadError" class="count num">{{ countText }}</span>
      </div>

      <div class="table-wrap">
        <table class="table">
          <colgroup>
            <col style="width: 40px" />
            <col style="width: 132px" />
            <col style="width: 92px" />
            <col style="width: 88px" />
            <col style="width: 104px" />
            <col />
            <col style="width: 150px" />
            <col style="width: 76px" />
            <col style="width: 128px" />
          </colgroup>
          <thead>
            <tr>
              <th scope="col"><span class="sr-only">展开快照</span></th>
              <th scope="col">时间</th>
              <th scope="col">操作人</th>
              <th scope="col">模块</th>
              <th scope="col">动作</th>
              <th scope="col">操作对象</th>
              <th scope="col">被操作商户</th>
              <th scope="col">高危</th>
              <th scope="col">来源 IP</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="loading">
              <td colspan="9" class="state-cell">
                <span class="state"><RefreshCw :size="14" class="spin" aria-hidden="true" /> 正在加载操作日志…</span>
              </td>
            </tr>
            <tr v-else-if="loadError">
              <td colspan="9" class="state-cell">
                <span class="state state--err">
                  <AlertTriangle :size="14" aria-hidden="true" /> 加载失败（失败原因见页面提示）
                </span>
                <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="refresh">重试</button>
              </td>
            </tr>
            <tr v-else-if="!filtered.length">
              <td colspan="9" class="state-cell">
                <span class="state"><Inbox :size="14" aria-hidden="true" /> {{ emptyText }}</span>
              </td>
            </tr>

            <template v-for="log in filtered" :key="log.id">
              <tr :class="{ 'is-open': expandedId === log.id }">
                <td class="cell-toggle">
                  <button
                    v-if="snapshotView(log).hasAny"
                    type="button"
                    class="expander ui-focusable"
                    :aria-expanded="expandedId === log.id"
                    :aria-label="expandedId === log.id ? '收起快照对照' : '展开快照对照'"
                    @click="toggle(log)"
                  >
                    <ChevronRight :size="14" class="expander__icon" :class="{ 'is-open': expandedId === log.id }" aria-hidden="true" />
                  </button>
                </td>
                <td class="cell-time num">{{ fmtDateTime(log.createdAt) }}</td>
                <td class="cell-sub" :title="log.userId ? '操作人平台账号 ID' : '后端未取到操作人（留痕记 0）'">
                  {{ operatorText(log) }}
                </td>
                <td>{{ moduleCn(log.module) }}</td>
                <td>
                  <span class="tag tag--sm" :class="actionTagClass(log)">{{ actionCn(log.action) }}</span>
                </td>
                <td class="cell-target">
                  <div>{{ targetText(log) }}</div>
                  <div
                    v-if="billResult(log)"
                    class="target-sub"
                    :class="{ 'has-fail': billResult(log).failed !== '—' && billResult(log).failed > 0 }"
                  >
                    生成 {{ billResult(log).created }} · 跳过 {{ billResult(log).skipped }} · 失败 {{ billResult(log).failed }}
                  </div>
                </td>
                <td>
                  <template v-if="log.merchantId">
                    <RouterLink
                      v-if="auth.can('merchant:view')"
                      class="mlink"
                      :to="`/merchants/${log.merchantId}`"
                      :title="`商户 #${log.merchantId}`"
                    >
                      {{ merchantName(log.merchantId) || `#${log.merchantId}` }}
                    </RouterLink>
                    <span v-else :title="`商户 #${log.merchantId}`">
                      {{ merchantName(log.merchantId) || `#${log.merchantId}` }}
                    </span>
                  </template>
                  <span v-else class="cell-sub" title="平台级操作（如套餐编辑、批量出账），不针对具体商户">平台级</span>
                </td>
                <td>
                  <span v-if="log.impersonate" class="tag tag--bad tag--sm">代入</span>
                  <span v-else class="cell-sub">—</span>
                </td>
                <td class="cell-ip num">{{ log.ip }}</td>
              </tr>

              <!-- 行展开：before/after 快照对照（审计核心） -->
              <tr v-if="expandedId === log.id && snapshotView(log).hasAny" class="expand-row">
                <td colspan="9" class="expand-cell">
                  <div class="logdiff">
                    <div class="snapcol">
                      <span class="snapcol__label">改前快照 before</span>
                      <LogSnapshot :side="snapshotView(log).before" />
                    </div>
                    <div class="snapcol">
                      <span class="snapcol__label">改后快照 after</span>
                      <LogSnapshot :side="snapshotView(log).after" />
                    </div>
                    <p class="logdiff__legend">
                      按 JSON key 排序对照；浅蓝底 = 值有变化或仅一侧存在；金额字段（amount / priceAmount）原文为分，
                      附「≈ ¥xx.xx」换算注释。代入操作的 after.reason 即代入原因（追责依据）。
                    </p>
                  </div>
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>
    </section>

    <!-- 保留策略脚注（F-07 规则 3：运营审计预期管理） -->
    <p class="footnote">
      审计口径：日志表只增不改、保留 180 天，更早的记录不在展示范围；本表不属任何租户（跨商户记录），是平台侧追责的唯一依据。
      操作人列显示平台账号 ID（PL03 不返回用户名）。
    </p>
  </div>
</template>

<style scoped>
/* ---------- 页面骨架 ---------- */
.page {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
}
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}
.page-head h1 {
  margin: 0;
  font-size: var(--fs-title-page);
  font-weight: 600;
  color: var(--n-900);
}
.page-head p {
  margin: 4px 0 0;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}

/* ---------- D4 过渡提示 ---------- */
.gapnote {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 14px;
  background: var(--info-bg);
  border: 1px solid var(--info-border);
  border-radius: var(--r-sm);
  font-size: var(--fs-body-sm);
  color: var(--n-700); /* 非纯白底（info-bg）用 700 */
  line-height: 1.6;
}
.gapnote svg {
  flex: none;
  margin-top: 4px;
  color: var(--n-700);
}
.gapnote b {
  color: var(--n-900);
  font-weight: 600;
}

/* ---------- 卡片 ---------- */
.card {
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
  box-shadow: var(--sh-xs);
}
.card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding: 14px var(--card-pad);
  border-bottom: 1px solid var(--divider);
}
.count {
  font-size: var(--fs-caption);
  color: var(--n-600); /* 纯白卡底 */
  white-space: nowrap;
}

/* ---------- 筛选 chips ---------- */
.chips {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.chips__divider {
  width: 1px;
  height: 18px;
  background: var(--border);
  margin: 0 4px;
}
.chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  padding: 0 14px;
  border-radius: var(--r-pill);
  border: 1px solid var(--border-strong);
  background: var(--card-bg);
  color: var(--n-700);
  font-size: var(--fs-body-sm);
  cursor: pointer;
  transition: background var(--dur-micro) var(--ease), border-color var(--dur-micro) var(--ease),
    color var(--dur-micro) var(--ease);
}
.chip:hover {
  background: var(--n-50);
  color: var(--n-900);
}
.chip.is-on {
  background: var(--brand-50);
  border-color: var(--brand-200);
  color: var(--brand-700); /* brand-50 底上用 700（灰阶降级铁律） */
  font-weight: 500;
}
.chip--danger {
  color: var(--danger-text);
}
.chip--danger:hover {
  background: var(--danger-bg);
  color: var(--danger-text);
}
.chip--danger.is-on {
  background: var(--danger-bg);
  border-color: var(--danger-border);
  color: var(--danger-text);
  font-weight: 500;
}

/* ---------- 表格 ---------- */
.table-wrap {
  overflow-x: auto;
  border-radius: 0 0 var(--r-lg) var(--r-lg);
}
.table {
  width: 100%;
  min-width: 1060px;
  table-layout: fixed;
  border-collapse: collapse;
}
.table th {
  padding: 10px 12px;
  background: var(--n-50);
  border-bottom: 1px solid var(--border);
  text-align: left;
  font-size: var(--fs-label);
  font-weight: 500;
  color: var(--n-700); /* --n-50 表头底用 700 */
  white-space: nowrap;
}
.table td {
  padding: 10px 12px;
  border-bottom: 1px solid var(--divider);
  font-size: var(--fs-body-sm);
  color: var(--n-800);
  vertical-align: top;
}
.table tbody tr:hover td,
.table tbody tr.is-open td {
  background: var(--n-50);
}
.expand-row td,
.expand-row:hover td {
  background: var(--n-50); /* 展开行与宿主行同底，视觉成组 */
}
.table tbody tr:last-child td {
  border-bottom: none;
}

.cell-sub {
  color: var(--n-700); /* hover 时切 --n-50 底，统一 700 */
}
.cell-time,
.cell-ip {
  font-size: var(--fs-caption);
  white-space: nowrap;
}
.cell-target > div:first-child {
  overflow-wrap: anywhere;
}
.target-sub {
  margin-top: 2px;
  font-size: var(--fs-micro);
  color: var(--n-700);
}
.target-sub.has-fail {
  color: var(--danger-text);
  font-weight: 500;
}
.mlink {
  color: var(--brand-700);
  text-decoration: none;
}
.mlink:hover {
  text-decoration: underline;
}

/* 小号 Tag（动作/高危列）：复用全局 .tag（圆点+文字双编码），仅缩尺寸 */
.tag--sm {
  height: 22px;
  padding: 0 8px;
  font-size: var(--fs-micro);
}

/* 展开按钮 */
.cell-toggle {
  padding-top: 8px;
}
.expander {
  display: inline-grid;
  place-items: center;
  width: 24px;
  height: 24px;
  border: none;
  border-radius: var(--r-xs);
  background: transparent;
  color: var(--n-700);
  cursor: pointer;
  transition: background var(--dur-micro) var(--ease);
}
.expander:hover {
  background: var(--n-100);
}
.expander__icon {
  transition: transform var(--dur-base) var(--ease);
}
.expander__icon.is-open {
  transform: rotate(90deg);
}

/* ---------- 行展开：before/after 对照面板 ---------- */
.expand-cell {
  padding: 0 12px 12px 52px;
}
.logdiff {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px 12px;
  padding: 12px 14px;
  background: var(--n-100);
  border-radius: var(--r-sm);
}
.snapcol {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.snapcol__label {
  font-size: var(--fs-micro);
  font-weight: 500;
  letter-spacing: 0.03em;
  color: var(--n-700); /* --n-100 底用 700 */
}
.logdiff__legend {
  grid-column: 1 / -1;
  margin: 2px 0 0;
  font-size: var(--fs-micro);
  color: var(--n-700);
  line-height: 1.6;
}

/* ---------- 加载 / 错误 / 空态 ---------- */
.state-cell {
  padding: 40px 16px !important;
  text-align: center;
  border-bottom: none !important;
}
.state {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.state--err {
  color: var(--danger-text);
  margin-right: 12px;
}

/* ---------- 脚注 ---------- */
.footnote {
  margin: 0;
  padding: 0 4px;
  font-size: var(--fs-caption);
  color: var(--n-700);
  line-height: 1.7;
}

/* ---------- 工具 ---------- */
.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
  border: 0;
}
.spin {
  animation: logs-rot 0.9s linear infinite;
}
@keyframes logs-rot {
  to {
    transform: rotate(360deg);
  }
}
@media (prefers-reduced-motion: reduce) {
  .spin {
    animation: none;
  }
  .expander__icon {
    transition: none;
  }
}
</style>
