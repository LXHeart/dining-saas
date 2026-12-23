<script setup>
/**
 * TrendChart · 概览页趋势图（内联 SVG，零图表库）
 * 规范：docs/04-visual-addendum.md §A（视觉）+ docs/05-ux-addendum.md §A（交互）
 *
 * 三条实现红线（04 §A.8.2 code review checklist）：
 *  1. 禁止 preserveAspectRatio="none" —— 会把 2px 描边拉成 4px/0.5px。
 *     必须 ResizeObserver 量宽后 1:1 出坐标（下面的 useGeom）。
 *  2. 禁止曲线平滑 —— d 里只有 M / L（面积多一个 Z），营业额峰值失真 = 店主误判生意好坏。
 *  3. 承载数据语义的线/柱/点一律 --chart-series-1（#D6430B，白底 4.50 / 选中底 4.19 / 渐变上 3.64），
 *     #FF6B35 白底只有 2.84（+选中底 2.64），在本组件只允许出现在面积填充的装饰性 stop 里。
 *
 * 交互要点（05 §A）：
 *  - ★ 滚动防误触：容器 touch-action:pan-y + 全程无 preventDefault（除键盘空格）
 *    + pointerdown 只记候选，位移 >10px 作废、80ms 无位移才提交
 *  - 选中态绑定 bucketKey（不是数组下标），跨 60s 轮询刷新保留
 *  - ★ 打印/旋转屏时 ResizeObserver 会回调宽度 0 → 所有几何 computed 首行 guard（05 §C.3.1）
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import UiButton from './UiButton.vue'
import { money, moneySpeech } from '@/utils/format.js'

const props = defineProps({
  /** [{ key(稳定桶键), label(轴标签), short(≤3 字，手机), full(气泡/读屏), value(number|null) }] */
  points: { type: Array, default: () => [] },
  metric: { type: String, default: '营业额' },
  rangeText: { type: String, default: '' },
  unitName: { type: String, default: '时段' },
  /** hour 连续→面积图；day/week/month 且点数 ≤7 → 柱模式（04 §A.3） */
  granularity: { type: String, default: 'hour' },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  allZeroText: { type: String, default: '今日暂无营业数据，开台后自动更新' },
  emptyTitle: { type: String, default: '暂无趋势数据' },
  emptyDesc: { type: String, default: '开台并完成结账后，这里会自动生成营业额趋势' },
})
const emit = defineEmits(['retry'])

const gid = `tc${Math.random().toString(36).slice(2, 8)}`
const helpId = `chart-help-${gid}`
const tableId = `chart-tbl-${gid}`

/* ------------------------------------------------------------------ 尺寸档
 * 几何一律先读 tokens.css 的 --chart-*（由 tokens 的 @media 负责三档），
 * 读不到时按 window.matchMedia 落到下表的兜底值 —— 两份真相不会打架。
 */
const TIER_FB = {
  mobile: { plotH: 84, axisH: 24, yW: 0, stroke: 1.75, padTop: 12 },
  tablet: { plotH: 196, axisH: 32, yW: 44, stroke: 2, padTop: 12 },
  desktop: { plotH: 232, axisH: 36, yW: 44, stroke: 2, padTop: 12 },
}
function readNum(name, fb) {
  if (typeof window === 'undefined') return fb
  const raw = getComputedStyle(document.documentElement).getPropertyValue(name)
  const n = Number.parseFloat(raw)
  return Number.isFinite(n) ? n : fb
}
const mqTablet = typeof window !== 'undefined' ? window.matchMedia('(min-width:769px)') : null
const mqDesktop = typeof window !== 'undefined' ? window.matchMedia('(min-width:1025px)') : null
function tierOf() {
  if (mqDesktop?.matches) return 'desktop'
  if (mqTablet?.matches) return 'tablet'
  return 'mobile'
}
const tierVal = ref(tierOf())
const sizeTick = ref(0)

const plotW = ref(0) // canvas 宽（含 Y 轴列）
const canvasEl = ref(null)
const tipEl = ref(null)

const geom = computed(() => {
  sizeTick.value // 依赖：resize / 断点变化后重读 token
  const fb = TIER_FB[tierVal.value]
  return {
    padTop: readNum('--chart-pad-top', fb.padTop),
    plotH: readNum('--chart-plot-h', fb.plotH),
    axisH: readNum('--chart-axis-h', fb.axisH),
    yW: readNum('--chart-y-w', fb.yW),
    stroke: readNum('--chart-stroke', fb.stroke),
  }
})

/** ★ 05 §C.3.1：打印预览/旋转屏会回调宽度 0，取不到有效宽度一律返回空几何，杜绝 NaN */
const W = computed(() => {
  const cw = Number.isFinite(plotW.value) ? Math.round(plotW.value) : 0
  if (cw < 2) return 0
  return Math.max(0, cw - geom.value.yW)
})

const rows = computed(() =>
  (props.points || []).map((p, i) => {
    const v = p == null ? null : p.value
    const num = v === null || v === '' || v === undefined ? null : Number(v)
    return {
      key: p?.key != null ? String(p.key) : `${p?.label ?? i}#${i}`,
      label: String(p?.label ?? ''),
      short: String(p?.short ?? p?.label ?? ''),
      full: String(p?.full ?? p?.label ?? ''),
      value: Number.isFinite(num) ? num : null,
    }
  })
)

const nums = computed(() => rows.value.map((r) => r.value).filter((v) => v !== null))
const state = computed(() => {
  if (props.loading || props.error) return 'EMPTY'
  if (!rows.value.length || nums.value.length === 0) return 'EMPTY'
  return 'DATA'
})
const isEmpty = computed(() => state.value === 'EMPTY')
const allZero = computed(() => state.value === 'DATA' && nums.value.every((v) => v === 0))
const rawMax = computed(() => (nums.value.length ? Math.max(...nums.value) : 0))

/** 04 §A.5：n>12 关闭逐点选中（密集 tooltip 无意义且遮挡），改为常驻末值 */
const selectable = computed(() => state.value === 'DATA' && rows.value.length <= 12)
const barMode = computed(
  () => ['day', 'week', 'month'].includes(props.granularity) && rows.value.length > 0 && rows.value.length <= 7
)

/* ---------------------------------------------------------------- Y 轴刻度 */
const divisions = computed(() => (tierVal.value === 'mobile' ? 1 : tierVal.value === 'tablet' ? 3 : 4))
const niceMax = computed(() => {
  const m = rawMax.value
  const d = divisions.value
  if (!(m > 0)) return 1
  const rough = m / d
  const mag = Math.pow(10, Math.floor(Math.log10(rough)))
  const step = [1, 2, 2.5, 5, 10].map((k) => k * mag).find((s) => s >= rough) || mag * 10
  return step * d
})
const yOf = (v) => {
  const { plotH, stroke } = geom.value
  const max = niceMax.value || 1
  const y = plotH - (v / max) * plotH
  // 贴顶/贴底时把线压进 plot 半个描边，保证全 0 时折线仍然可见（04 §A.6 ③）
  return Math.min(Math.max(y, stroke / 2), plotH - stroke / 2)
}
const ticks = computed(() =>
  Array.from({ length: divisions.value + 1 }, (_, i) => {
    const v = (niceMax.value * i) / divisions.value
    return { v, y: yOf(v), top: i === divisions.value }
  })
)
const fmt = (n) => (Number.isFinite(n) ? Math.round(n * 100) / 100 : 0)

/* ------------------------------------------------------------------ 几何 */
const xs = computed(() => {
  const n = rows.value.length
  const total = W.value
  if (!n || total < 2) return []
  if (n === 1) return [total / 2]
  return barMode.value
    ? rows.value.map((_, i) => ((i + 0.5) * total) / n)
    : rows.value.map((_, i) => (i * total) / (n - 1))
})
const colW = computed(() => {
  const n = rows.value.length
  if (!n) return 0
  return n > 1 ? W.value / (n - 1) : W.value
})

/** 缺失点断线不补 0：拆多段 path（04 §A.6 ③），补 0 会画出「营业额暴跌」的假象 */
const segs = computed(() => {
  const out = []
  let cur = []
  rows.value.forEach((r, i) => {
    if (r.value === null) {
      if (cur.length > 1) out.push(cur)
      cur = []
    } else cur.push(i)
  })
  if (cur.length) out.push(cur)
  return out
})
const linePaths = computed(() =>
  segs.value.map((ids) =>
    ids
      .map((i, k) => `${k ? 'L' : 'M'}${fmt(xs.value[i])},${fmt(yOf(rows.value[i].value))}`)
      .join(' ') + (ids.length === 1 ? ' l0.01,0' : '') // 孤立单点：靠 round linecap 画成一个点
  )
)
const areaPaths = computed(() => {
  const base = geom.value.plotH
  return linePaths.value.map((d, k) => {
    const ids = segs.value[k]
    if (ids.length < 2) return ''
    return `${d} L${fmt(xs.value[ids[ids.length - 1]])},${base} L${fmt(xs.value[ids[0]])},${base} Z`
  }).filter(Boolean)
})
const missingIdx = computed(() => rows.value.map((r, i) => (r.value === null ? i : -1)).filter((i) => i >= 0))

/** 离群值：>3×中位数 → tooltip 注明「含单笔大额」，Y 轴不截断（04 §A.6） */
const outlierKeys = computed(() => {
  const vs = [...nums.value].sort((a, b) => a - b)
  if (vs.length < 3) return new Set()
  const mid = Math.floor(vs.length / 2)
  const median = vs.length % 2 ? vs[mid] : (vs[mid - 1] + vs[mid]) / 2
  if (!(median > 0)) return new Set()
  const s = new Set()
  rows.value.forEach((r) => {
    if (r.value !== null && r.value > 3 * median) s.add(r.key)
  })
  return s
})

/* -------------------------------------------------------------- 柱模式参数 */
const bar = computed(() => {
  const n = rows.value.length
  const gap = tierVal.value === 'mobile' ? 8 : 12
  const max = tierVal.value === 'mobile' ? 28 : tierVal.value === 'tablet' ? 32 : 36
  if (!n || W.value < 2) return { gap, max, w: 0 }
  return { gap, max, w: Math.max(4, Math.min(max, (W.value - gap * (n - 1)) / n)) }
})

/* ------------------------------------------------------------- X 轴标签 */
const pickLabel = (r) => (tierVal.value === 'mobile' ? r.short || r.label : r.full || r.label)
const xLabels = computed(() => {
  const n = rows.value.length
  if (!n || W.value < 2) return []
  let idx = []
  if (tierVal.value === 'mobile') {
    idx = n <= 8 ? rows.value.map((_, i) => i) : [...new Set([0, Math.floor(n / 3), Math.floor((n * 2) / 3), n - 1])]
  } else {
    const step = Math.ceil(n / 12)
    idx = rows.value.map((_, i) => (i % step === 0 ? i : -1)).filter((i) => i >= 0)
    if (idx[idx.length - 1] !== n - 1) idx.push(n - 1) // 首尾必留
  }
  return idx
    .filter((i) => i >= 0 && i < n)
    .map((i) => ({ i, x: xs.value[i], text: pickLabel(rows.value[i]), edge: i === 0 ? 'start' : i === n - 1 ? 'end' : 'mid' }))
})

/* --------------------------------------------------------------- 选中状态机 */
const selKey = ref(null)
const selFromTouch = ref(false)
const hoverIdx = ref(null)
const selIndex = computed(() => {
  if (selKey.value == null) return null
  const i = rows.value.findIndex((r) => r.key === selKey.value)
  return i >= 0 ? i : null // 桶已过期（今日 10:00 桶滚走）→ 静默回 IDLE（05 §A.1.4）
})
const shown = computed(() => (selectable.value ? selIndex.value ?? hoverIdx.value : null))

function clearSel(silent) {
  selKey.value = null
  selFromTouch.value = false
  if (!silent) setAnnounce('') // 取消选中：静默，不念「已取消」
}
watch(isEmpty, (v) => v && clearSel(true))
watch(() => props.rangeText, () => clearSel(true)) // 切 range 强制回 IDLE

/* 卡片外 tap 取消（05 §A.1.2）：只在有选中时挂 document 监听，避免长驻 */
function onDocDown(e) {
  if (canvasEl.value && !canvasEl.value.contains(e.target)) clearSel(true)
}
watch(selKey, (v) => {
  if (v != null) document.addEventListener('pointerdown', onDocDown, { passive: true })
  else document.removeEventListener('pointerdown', onDocDown)
})

/* ★ 05 §A.1.3 滚动防误触：三条同时成立 */
let pending = null
let lastPointerType = 'mouse'
let suppressClick = false

function nearestX(clientX) {
  if (!W.value || !xs.value.length || !canvasEl.value) return null
  const r = canvasEl.value.getBoundingClientRect()
  const x = clientX - r.left - geom.value.yW
  let best = null
  let bd = Infinity
  xs.value.forEach((px, i) => {
    const d = Math.abs(px - x)
    if (d < bd) {
      bd = d
      best = i
    }
  })
  return best
}
function cancelPending() {
  if (pending?.timer) clearTimeout(pending.timer)
  pending = null
}
function commit(i) {
  cancelPending()
  if (i == null || !selectable.value || !rows.value[i]) return
  const r = rows.value[i]
  if (selKey.value === r.key) return clearSel() // 再 tap 同一点 = 取消
  selFromTouch.value = lastPointerType !== 'mouse'
  selKey.value = r.key
  setAnnounce(speech(i))
}
function onPointerDown(e) {
  lastPointerType = e.pointerType || 'mouse'
  // 鼠标 / 手写笔交给 click 锁定；只有触摸走下面的 tap 状态机（05 §A.3.1）
  if (lastPointerType === 'mouse' || lastPointerType === 'pen') return
  if (!selectable.value) return
  const i = nearestX(e.clientX)
  if (i == null) return
  pending = { i, x: e.clientX, y: e.clientY, timer: setTimeout(() => commit(pending?.i), 80) }
}
function onPointerMove(e) {
  // ② 位移 >10px 立即作废候选：本机帧内不展示任何选中反馈
  if (pending && Math.hypot(e.clientX - pending.x, e.clientY - pending.y) > 10) cancelPending()
  if (e.pointerType !== 'touch') hoverIdx.value = selectable.value ? nearestX(e.clientX) : null
}
function onPointerUp(e) {
  // 触摸抬手且全程位移 ≤10px = 确定的 tap（滚动已被 pointermove 的 10px 判定排除，或已被 pointercancel 取消）
  if (pending && e.pointerType === 'touch') {
    suppressClick = true
    commit(pending.i)
  } else cancelPending()
}
function onPointerLeave() {
  cancelPending()
  hoverIdx.value = null // 桌面 pointerleave：hover 预览消失，锁定态不受影响
}
function onClick(e) {
  if (suppressClick) {
    suppressClick = false
    return
  }
  if (lastPointerType === 'touch') return // 触屏已由 pointerup 提交，别再走一遍
  if (!selectable.value) return
  const i = nearestX(e.clientX)
  if (i == null) return
  const r = rows.value[i]
  if (selKey.value === r.key) return clearSel()
  selFromTouch.value = false
  selKey.value = r.key
  setAnnounce(speech(i))
}

/* ------------------------------------------------------- 键盘（05 §A.4） */
function onKeydown(e) {
  const k = e.key
  if (k === 'Escape') {
    e.stopPropagation() // Esc 优先属于上层 Sheet/Modal，禁止连带把它们关掉
    return clearSel()
  }
  if (k === 'Enter' || k === ' ' || k === 'Spacebar') {
    return e.preventDefault() // 图区在首屏，必须拦住空格滚动
  }
  const valid = rows.value.map((r, i) => (r.value === null ? -1 : i)).filter((i) => i >= 0)
  if (!selectable.value || !valid.length) return
  let i = null
  if (k === 'ArrowRight') {
    e.preventDefault()
    const next = valid.find((v) => v > selIndex.value)
    i = selIndex.value == null ? valid[0] : next === undefined ? selIndex.value : next
  } else if (k === 'ArrowLeft') {
    e.preventDefault()
    const prev = [...valid].reverse().find((v) => v < selIndex.value)
    i = selIndex.value == null ? valid[valid.length - 1] : prev === undefined ? selIndex.value : prev
  } else if (k === 'Home') {
    e.preventDefault()
    i = valid[0]
  } else if (k === 'End') {
    e.preventDefault()
    i = valid[valid.length - 1]
  }
  if (i != null) {
    selFromTouch.value = false
    selKey.value = rows.value[i].key
    setAnnounce(speech(i))
  }
}

/* ------------------------------------------- 播报（第 2 层）+ 摘要（第 1 层） */
const announce = ref('')
let annTimer = null
function setAnnounce(text) {
  if (annTimer) clearTimeout(annTimer)
  annTimer = setTimeout(() => {
    announce.value = text || ''
  }, 200) // 200ms trailing：长按方向键只播报最后落点
}
function speech(i) {
  const r = rows.value[i]
  if (!r || r.value === null) return `${r?.full || ''} 无数据`
  return `${r.full} ${props.metric} ${moneySpeech(r.value)}` // 读「3,280.00 元」而非「¥…」
}
/** 静态五要素摘要；只依赖数据与 range → 选中变化时绝不重念（05 §A.5） */
const srSummary = computed(() => {
  const rs = rows.value.filter((r) => r.value !== null)
  const head = `${props.metric}趋势`
  if (!rs.length) return isEmpty.value ? `${head}，${props.error ? props.error : '暂无数据'}` : `${head}，暂无数据`
  const total = rs.reduce((s, r) => s + r.value, 0)
  const max = rs.reduce((a, b) => (b.value > a.value ? b : a))
  const min = rs.reduce((a, b) => (b.value < a.value ? b : a))
  const range = props.rangeText ? `，${props.rangeText}` : ''
  return `${head}${range}，共 ${rs.length} 个${props.unitName}，合计 ${money(total)}，最高 ${money(max.value)}（${pickLabel(max)}），最低 ${money(min.value)}（${pickLabel(min)}）`
})

/* --------------------------------------------------------- 气泡（05 §A.2） */
const tipPos = ref({ left: 0, top: 0, caret: 0, wrap: false, below: false })
let placing = false
const tipText = computed(() => {
  const i = shown.value
  if (i == null || !rows.value[i]) return ''
  const r = rows.value[i]
  if (r.value === null) return `${r.full} · 该时段无数据`
  return `${r.full} · ${money(r.value)}${outlierKeys.value.has(r.key) ? ' · 含单笔大额' : ''}`
})
const lastLabel = computed(() => {
  const rs = rows.value.filter((r) => r.value !== null)
  if (!selectable.value && rs.length) {
    const last = rs[rs.length - 1]
    return `${last.full} · ${money(last.value)}`
  }
  return ''
})

async function placeTip() {
  if (placing) return
  placing = true
  await nextTick()
  const el = tipEl.value
  const i = shown.value
  const CW = Number.isFinite(plotW.value) ? plotW.value : 0
  if (!el || i == null || CW < 2 || W.value < 2) {
    placing = false
    return
  }
  const x = geom.value.yW + xs.value[i]
  const y = geom.value.padTop + yOf(rows.value[i].value ?? 0)

  let wrap = tipPos.value.wrap
  let tw = el.offsetWidth
  let th = el.offsetHeight
  if (tw > CW - 16 && !wrap) {
    tipPos.value = { ...tipPos.value, wrap: true }
    await nextTick()
    wrap = true
    tw = el.offsetWidth
    th = el.offsetHeight
  } else if (wrap && tw <= CW - 16) {
    tipPos.value = { ...tipPos.value, wrap: false }
    await nextTick()
    wrap = false
    tw = el.offsetWidth
    th = el.offsetHeight
  }
  // ③ 200% 字号下允许换行（t > W-16）：caret 隐藏、left 退化为 8
  const left = wrap ? 8 : Math.min(Math.max(x - tw / 2, 8), Math.max(8, CW - tw - 8))
  let top = 0
  let below = false
  if (y - th - 8 >= 4) top = y - th - 8
  else if (y + 8 + th <= geom.value.padTop + geom.value.plotH) {
    top = y + 8
    below = true
  } else top = Math.max(4, geom.value.padTop + geom.value.plotH - th - 4)
  const caret = wrap ? -999 : Math.min(Math.max(x - left - 4, 10), Math.max(10, tw - 14))
  tipPos.value = { left, top, caret, wrap, below }
  placing = false
}
watch([shown, () => plotW.value, () => sizeTick.value], placeTip)

/* --------------------------------------------------------------- 数据表 */
const tableOpen = ref(false)

/* ------------------------------------------------------------ 生命周期 */
let ro = null
const onMq = () => {
  tierVal.value = tierOf()
  sizeTick.value++
}
let skelTimer = null
const showSkeleton = ref(false) // 请求 >300ms 才显示骨架（01 §5.11，避免闪烁）

watch(
  () => props.loading,
  (v) => {
    if (skelTimer) clearTimeout(skelTimer)
    if (v) skelTimer = setTimeout(() => (showSkeleton.value = true), 300)
    else showSkeleton.value = false
  },
  { immediate: true }
)

onMounted(() => {
  ro = new ResizeObserver((entries) => {
    const cr = entries[0]?.contentRect
    const nw = cr && Number.isFinite(cr.width) ? Math.round(cr.width) : 0
    plotW.value = Math.max(0, nw)
    sizeTick.value++
  })
  if (canvasEl.value) ro.observe(canvasEl.value)
  mqTablet?.addEventListener('change', onMq)
  mqDesktop?.addEventListener('change', onMq)
})
onBeforeUnmount(() => {
  ro?.disconnect()
  document.removeEventListener('pointerdown', onDocDown)
  mqTablet?.removeEventListener('change', onMq)
  mqDesktop?.removeEventListener('change', onMq)
  if (annTimer) clearTimeout(annTimer)
  if (skelTimer) clearTimeout(skelTimer)
})
</script>

<template>
  <div class="chart" :class="`is-${tierVal}`">
    <!-- 全 0：有效数据不是空态，必须给出说明（04 §A.6 ③） -->
    <p v-if="allZero" class="chart__note">{{ allZeroText }}</p>

    <figure
      class="chart__figure p-chart"
      :tabindex="isEmpty ? null : 0"
      role="img"
      :aria-label="srSummary"
      :aria-describedby="helpId"
      :aria-busy="loading || undefined"
      @keydown="onKeydown"
    >
      <figcaption class="sr-only">{{ metric }}趋势</figcaption>

      <div class="chart__stage">
        <!-- 有数据时的图画一体（v-show 保 RO 挂载，宽度 0 由 guard 兜住） -->
        <div
          v-show="state === 'DATA'"
          ref="canvasEl"
          class="chart__canvas"
          @pointerdown="onPointerDown"
          @pointermove="onPointerMove"
          @pointerup="onPointerUp"
          @pointercancel="cancelPending"
          @pointerleave="onPointerLeave"
          @click="onClick"
        >
          <div
            class="chart__body"
            :style="{ height: `${geom.plotH}px`, paddingTop: `${geom.padTop}px`, paddingLeft: `${geom.yW}px` }"
          >
            <!-- Y 轴刻度：桌面/平板整列，手机只留峰值一个（04 §A.2） -->
            <span
              v-for="t in ticks"
              v-show="tierVal === 'mobile' ? t.top : true"
              :key="`k${t.v}`"
              class="chart__tick num"
              :style="
                tierVal === 'mobile'
                  ? { left: '4px', top: `${geom.padTop + t.y - 14}px` }
                  : { left: '0px', top: `${geom.padTop + t.y - 8}px`, width: `${Math.max(0, geom.yW - 8)}px` }
              "
              >{{ money(t.v, { digits: 0 }) }}</span
            >

            <svg
              class="chart__svg"
              :width="W"
              :height="geom.plotH"
              :viewBox="`0 0 ${Math.max(0, W)} ${geom.plotH}`"
              aria-hidden="true"
              focusable="false"
            >
              <defs>
                <linearGradient :id="`grad-${gid}`" x1="0" y1="0" x2="0" y2="1">
                  <stop class="chart__stop-top" offset="0" />
                  <stop class="chart__stop-bottom" offset="1" />
                </linearGradient>
              </defs>

              <!-- 网格线：手机 2 条实线 / 平板桌面 4·5 条虚线 -->
              <g class="chart__grid">
                <line
                  v-for="t in ticks"
                  :key="`g${t.v}`"
                  x1="0"
                  :x2="W"
                  :y1="fmt(t.y)"
                  :y2="fmt(t.y)"
                  stroke-width="1"
                  :stroke-dasharray="tierVal === 'mobile' ? undefined : '2 3'"
                />
              </g>

              <!-- 选中列底（含 X 轴标签带，所以画在 canvas 层而不是 svg 内） -->

              <!-- 缺失点：1px 虚线竖标记，禁止补 0 -->
              <g class="chart__missing">
                <line
                  v-for="i in missingIdx"
                  :key="`m${rows[i].key}`"
                  :x1="fmt(xs[i])"
                  :x2="fmt(xs[i])"
                  y1="0"
                  :y2="geom.plotH"
                  stroke-width="1"
                  stroke-dasharray="3 3"
                />
              </g>

              <!-- 柱模式（离散区间 + 点数 ≤7） -->
              <template v-if="barMode">
                <g class="chart__bars">
                  <rect
                    v-for="(r, i) in rows"
                    :key="`b${r.key}`"
                    :x="fmt(xs[i] - bar.w / 2)"
                    :y="r.value === null ? geom.plotH : fmt(yOf(r.value))"
                    :width="fmt(bar.w)"
                    :height="r.value === null ? 0 : Math.max(2, fmt(geom.plotH - yOf(r.value)))"
                    rx="4"
                    class="chart__bar"
                    :class="{ 'is-zero': r.value === 0 }"
                  />
                </g>
                <line class="chart__baseline" x1="0" :x2="W" :y1="geom.plotH" :y2="geom.plotH" stroke-width="1" />
              </template>

              <!-- 面积 + 折线（直线段，多段断开） -->
              <template v-else>
                <path v-for="(d, i) in areaPaths" :key="`a${i}`" :d="d" class="chart__area" :fill="`url(#grad-${gid})`" />
                <path
                  v-for="(d, i) in linePaths"
                  :key="`l${i}`"
                  :d="d"
                  class="chart__line"
                  fill="none"
                  stroke-linejoin="round"
                  stroke-linecap="round"
                />
              </template>

              <!-- 选中点：手机 tap r=5（指腹宽 40–44px 会盖住 r=4）／桌面 hover r=4→5（05 §A.1.5） -->
              <circle
                v-if="shown != null && rows[shown] && rows[shown].value !== null"
                class="chart__dot"
                :cx="fmt(xs[shown])"
                :cy="fmt(yOf(rows[shown].value))"
                :r="selFromTouch ? 5 : 4"
                stroke="#ffffff"
                stroke-width="2"
              />

              <!-- 离群值标记 -->
              <text
                v-for="r in rows.filter((x) => x.value !== null && outlierKeys.has(x.key))"
                :key="`o${r.key}`"
                class="chart__out"
                :x="fmt(xs[rows.indexOf(r)])"
                :y="Math.max(10, fmt(yOf(r.value) - 4))"
                text-anchor="middle"
              >
                ↑
              </text>
            </svg>

            <!-- 选中列底 + 竖参考线：命中区含 X 轴标签带（整图高，04 §A.5） -->
            <div
              v-if="shown != null && W > 1"
              class="chart__selcol"
              :style="{
                left: `${geom.yW + Math.max(0, Math.min(xs[shown] - colW / 2, W - colW))}px`,
                width: `${colW}px`,
                height: `${geom.plotH + geom.axisH}px`,
                top: `${geom.padTop}px`,
              }"
            />
            <div
              v-if="shown != null && rows[shown] && rows[shown].value !== null && W > 1"
              class="chart__auxline"
              :style="{
                left: `${geom.yW + xs[shown]}px`,
                top: `${geom.padTop + yOf(rows[shown].value)}px`,
                height: `${Math.max(0, geom.plotH - yOf(rows[shown].value))}px`,
              }"
            />
          </div>

          <!-- X 轴标签（DOM 渲染：好做省略与首尾吸附） -->
          <div class="chart__axis" :style="{ height: `${geom.axisH}px` }" aria-hidden="true">
            <span
              v-for="l in xLabels"
              :key="`x${l.i}`"
              class="chart__axis-label num"
              :class="`is-${l.edge}`"
              :style="l.edge === 'end' ? { right: '0' } : { left: `${geom.yW + l.x}px` }"
              >{{ l.text }}</span
            >
          </div>

          <!-- 气泡（05 §A.2.2 三档定位 + caret 跟随） -->
          <div
            v-if="shown != null"
            ref="tipEl"
            class="chart__tip num"
            :class="{ 'is-wrap': tipPos.wrap, 'is-below': tipPos.below }"
            :style="{ left: `${tipPos.left}px`, top: `${tipPos.top}px` }"
            aria-hidden="true"
          >
            <i class="chart__tip-caret" :style="{ left: `${tipPos.caret}px` }" />
            {{ tipText }}
          </div>

          <!-- n>12 关闭逐点选中 → 常驻末值标签 -->
          <div v-if="lastLabel" class="chart__last num" :style="{ top: '0px', right: '0px' }">{{ lastLabel }}</div>
        </div>

        <!-- ② 加载骨架：形状跟随形态，不画假的折线 -->
        <div v-if="loading && showSkeleton" class="chart__skel" aria-hidden="true">
          <template v-if="tierVal === 'mobile'">
            <div class="ui-shimmer chart__skel-plot" />
            <div class="chart__skel-axis">
              <i v-for="i in 5" :key="i" class="ui-shimmer" />
            </div>
          </template>
          <template v-else>
            <div class="chart__skel-row">
              <div class="chart__skel-y">
                <i v-for="i in 4" :key="i" class="ui-shimmer" />
              </div>
              <div class="ui-shimmer chart__skel-plot" />
            </div>
            <div class="chart__skel-axis is-wide">
              <i v-for="i in 8" :key="i" class="ui-shimmer" />
            </div>
          </template>
        </div>

        <!-- ③ 数据异常：请求失败（错误 ≠ 空态） -->
        <div v-else-if="error" class="chart__err">
          <svg viewBox="0 0 32 32" fill="none" aria-hidden="true">
            <circle cx="16" cy="16" r="14" stroke="var(--danger-border)" stroke-width="1.75" />
            <path d="M16 10v9M16 22v1.5" stroke="var(--danger)" stroke-width="1.75" stroke-linecap="round" />
          </svg>
          <p class="chart__err-text">{{ error }}</p>
          <UiButton variant="secondary" size="sm" @click="emit('retry')">重试</UiButton>
        </div>

        <!-- ① 空态：白底 + 锁定高度 + 不给按钮（04 §A.6 ①） -->
        <div v-else-if="isEmpty && !loading" class="chart__empty">
          <div class="chart__empty-bars" aria-hidden="true">
            <i /><i /><i />
          </div>
          <svg class="chart__empty-art" viewBox="0 0 64 64" fill="none" aria-hidden="true">
            <path d="M10 44l11-11 8 6 10-15 9 8" class="chart__empty-line" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" />
            <path d="M8 52h48" class="chart__empty-base" stroke-width="1.75" stroke-dasharray="4 3" />
          </svg>
          <p class="chart__empty-title">{{ emptyTitle }}</p>
          <p class="chart__empty-desc">{{ emptyDesc }}</p>
        </div>
      </div>

      <p :id="helpId" class="sr-only">按左右方向键逐个查看数据，按 Esc 取消；也可展开下方的数据表查看全部数值。</p>
      <div role="status" aria-live="polite" class="sr-only">{{ announce }}</div>
    </figure>

    <!-- 第 3 层：可见的等价数据表（同时复用给打印态的 .p-chart-table） -->
    <!--
      ★ 骨架态也要占住这一行的位置。
      按钮行是 `v-if="state === 'DATA'"`：数据到达才出现，高度 = 按钮 32px + margin-top 8px = 40px。
      不预留的话，数据到达瞬间整个 .chart 从 120px 长到 160px（手机）/
      280px → 320px（桌面），把下方所有卡片整体下推 —— 实测 CLS @390 = 0.007。

      判据用 `props.loading` 而不是 `showSkeleton`：
        showSkeleton 是「请求 >300ms 才显示骨架」的防闪烁开关（01 §5.11），
        它与「数据表按钮会不会出现」是**两件事**。用 showSkeleton 判会导致
        快请求（<300ms）时两个分支都不渲染 → 仍然长高 40px。
        按钮行只依赖「有没有数据」，所以这里跟 loading 走。
    -->
    <div v-if="loading" class="chart-table-wrap" aria-hidden="true">
      <div class="chart-table-wrap__skel" />
    </div>
    <div v-else-if="state === 'DATA'" class="chart-table-wrap">
      <UiButton variant="ghost" size="sm" :aria-expanded="tableOpen" :aria-controls="tableId" @click="tableOpen = !tableOpen">
        {{ tableOpen ? '收起数据表' : '查看数据表' }}
      </UiButton>
      <table v-show="tableOpen" :id="tableId" class="chart-table p-chart-table">
        <caption class="sr-only">
          {{ metric }}趋势数据表，{{ rangeText }}共 {{ rows.length }} 个{{ unitName }}
        </caption>
        <thead>
          <tr>
            <th scope="col">{{ unitName }}</th>
            <th scope="col" class="num">{{ metric }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="r in rows" :key="`t${r.key}`">
            <th scope="row">{{ r.full }}</th>
            <td class="num">{{ r.value === null ? '无数据' : money(r.value) }}</td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
.chart {
  position: relative;
}
.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

/* 全 0 说明条：--info-bg #F1EDE9 上 --n-700 = 6.45 ✅ */
.chart__note {
  margin: 0 0 8px;
  padding: 8px 10px;
  background: var(--info-bg);
  border-left: 3px solid var(--n-400);
  border-radius: var(--r-xs);
  font-size: var(--fs-caption);
  color: var(--n-700);
  line-height: 1.5;
}

.chart__figure {
  margin: 0;
  height: var(--chart-h, 120px);
}
.chart__figure:focus-visible {
  border-radius: var(--r-md);
}
@media (min-width: 769px) {
  .chart__figure {
    height: var(--chart-h, 240px);
  }
}
@media (min-width: 1025px) {
  .chart__figure {
    height: var(--chart-h, 280px);
  }
}

.chart__stage {
  position: relative;
  height: 100%;
}
/* ★ 05 §A.1.3：容器可纵向滚动，组件内禁止 preventDefault */
.chart__canvas {
  position: relative;
  touch-action: pan-y;
  height: 100%;
}
.chart__body {
  position: relative;
  /* padding-top / padding-left 由内联 style 按 token 精确给出；
     绝对定位子元素的包含块是 padding box → selcol / auxline / tick 的坐标无需再补 padTop/yW 之外的偏移 */
}
.chart__svg {
  display: block;
  overflow: visible;
}
.chart__axis {
  position: relative;
}
.chart__axis-label {
  position: absolute;
  top: 8px;
  transform: translateX(-50%);
  font-size: var(--fs-micro);
  font-weight: 500;
  line-height: 1;
  /* 规则 E-2：选中列底 #FFF5F0 上只有 4.42 → 一律 --n-700（7.00） */
  color: var(--chart-axis-text, var(--n-700));
  white-space: nowrap;
}
.chart__axis-label.is-start {
  transform: none;
}
.chart__axis-label.is-end {
  transform: none;
}
.chart__tick {
  position: absolute;
  font-size: var(--fs-micro);
  font-weight: 500;
  line-height: 1.35;
  color: var(--chart-axis-text, var(--n-700));
  white-space: nowrap;
}
/* 平板/桌面：刻度右对齐于 Y 轴列内，距轴线 8px（列宽由内联 style 给出 yW-8） */
.chart.is-tablet .chart__tick,
.chart.is-desktop .chart__tick {
  text-align: right;
}

/* ---------- 图形：承载数据语义的一律 --chart-series-1 #D6430B ---------- */
.chart__grid line {
  stroke: var(--chart-grid, var(--divider));
}
.chart__missing line {
  stroke: var(--chart-aux, var(--brand-200));
}
.chart__line {
  stroke: var(--chart-series-1, var(--brand-600));
  stroke-width: var(--chart-stroke, 1.75px);
}
/* .chart__area 不写 CSS fill —— 会盖掉模板里的 url(#grad)（CSS 优先级高于 presentation attribute） */
.chart__stop-top {
  stop-color: var(--chart-fill-top, rgba(255, 107, 53, 0.2));
}
.chart__stop-bottom {
  stop-color: var(--chart-fill-bottom, rgba(255, 107, 53, 0.02));
}
.chart__bar {
  fill: var(--chart-series-1, var(--brand-600));
}
.chart__bar.is-zero {
  fill: var(--chart-zero, var(--n-300));
}
.chart__baseline {
  stroke: var(--chart-zero, var(--n-300));
}
.chart__dot {
  fill: var(--chart-series-1, var(--brand-600));
  transition: r var(--dur-micro) var(--ease);
}
.chart__out {
  font-size: var(--fs-micro);
  fill: var(--chart-axis-text, var(--n-700));
}

/* 选中列 + 竖参考线 */
.chart__selcol {
  position: absolute;
  background: var(--chart-sel-bg, var(--brand-50));
  border-radius: var(--r-xs);
  pointer-events: none;
}
.chart__auxline {
  position: absolute;
  width: 1px;
  background: var(--chart-aux, var(--brand-200));
  pointer-events: none;
}

/* ---------- 气泡（05 §A.2） ---------- */
/* 禁止 .chart{overflow:hidden}：会裁掉 --sh-md 与模式①溢出到顶部留白区的气泡 */
.chart__tip {
  position: absolute;
  z-index: 2; /* 不得超过 --z-sticky-sub 30 */
  max-width: calc(100% - 16px);
  padding: 4px 8px;
  border-radius: var(--r-sm);
  background: var(--chart-tip-bg, var(--n-900));
  color: var(--chart-tip-fg, #ffffff);
  font-size: var(--fs-label);
  font-weight: 600;
  line-height: 1.35;
  white-space: nowrap;
  box-shadow: var(--sh-md);
  pointer-events: none;
  transition: left var(--dur-micro) var(--ease), top var(--dur-micro) var(--ease);
  animation: chart-tip-in var(--dur-micro) var(--ease);
}
.chart__tip.is-wrap {
  white-space: normal;
  left: 8px;
}
.chart__tip-caret {
  position: absolute;
  top: -3px;
  width: 8px;
  height: 8px;
  background: var(--chart-tip-bg, var(--n-900));
  transform: rotate(45deg);
  border-radius: 1px;
}
.chart__tip.is-below .chart__tip-caret {
  top: auto;
  bottom: -3px;
}
.chart__tip.is-wrap .chart__tip-caret {
  display: none; /* 换行后指示方向失去意义 */
}
@keyframes chart-tip-in {
  from {
    opacity: 0;
    transform: translateY(3px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}
.chart__last {
  position: absolute;
  font-size: var(--fs-label);
  font-weight: 600;
  color: var(--chart-value-text, var(--n-900));
}

/* ---------- 骨架（形状跟随形态） ---------- */
.chart__skel {
  height: 100%;
  display: flex;
  flex-direction: column;
  justify-content: flex-end;
  gap: 8px;
}
.chart__skel-plot {
  height: var(--chart-plot-h, 84px);
  border-radius: var(--r-sm);
  flex: none;
}
.chart__skel-row {
  display: flex;
  gap: 8px;
  align-items: stretch;
  flex: none;
}
.chart__skel-y {
  width: 44px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  flex: none;
}
.chart__skel-y i {
  display: block;
  width: 32px;
  height: 8px;
  border-radius: var(--r-xs);
}
.chart__skel-axis {
  display: flex;
  gap: 8px;
  height: 8px;
  flex: none;
}
.chart__skel-axis i {
  display: block;
  width: 24px;
  height: 8px;
  border-radius: var(--r-xs);
}
.chart__skel-axis.is-wide i {
  width: 32px;
}
@media (min-width: 769px) {
  .chart__skel-plot {
    height: var(--chart-plot-h, 196px);
  }
}
@media (min-width: 1025px) {
  .chart__skel-plot {
    height: var(--chart-plot-h, 232px);
  }
}

/* ---------- 错误态 ---------- */
.chart__err {
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 16px;
  text-align: center;
}
.chart__err svg {
  width: 32px;
  height: 32px;
}
.chart__err-text {
  margin: 0;
  font-size: var(--fs-caption);
  color: var(--danger-text);
}

/* ---------- 空态（白底、锁定高度、无按钮） ---------- */
.chart__empty {
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  background: var(--card-bg); /* 铁律 3：只读/空态 ≠ 禁用，不得铺 #F7F4F1 */
  padding: 8px 16px;
  text-align: center;
}
.chart__empty-bars {
  display: flex;
  align-items: flex-end;
  gap: 8px;
}
.chart__empty-bars i {
  width: 24px;
  height: 12px;
  background: var(--n-100);
  border-radius: var(--r-xs) var(--r-xs) 0 0;
}
.chart__empty-art {
  width: 64px;
  height: 64px;
}
.chart__empty-line {
  stroke: var(--brand-400);
}
.chart__empty-base {
  stroke: var(--n-400);
}
.chart__empty-title {
  margin: 0;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.chart__empty-desc {
  margin: 0;
  max-width: 32em;
  font-size: var(--fs-caption);
  /* 04 §A.6 ①：13px --n-600 on #FFFFFF = 4.75 ✅（空态强制白底，故此处合法） */
  color: var(--n-600);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

/* ---------- 等价数据表（同时是打印态的 .p-chart-table） ---------- */
.chart-table-wrap {
  margin-top: 8px;
}
/*
 * 骨架态的数据表按钮占位。
 * 高度必须 = 真实 UiButton(size="sm") 的行高，否则图表卡加载完成时长高 → CLS。
 * ghost/sm 按钮实测高 32px，这里锁 32px；margin-top 由父 .chart-table-wrap 提供（与真实一致）。
 */
.chart-table-wrap__skel {
  height: 32px;
  border-radius: var(--r-xs);
  background: var(--n-100);
}
.chart-table {
  width: 100%;
  margin-top: 8px;
  border-collapse: collapse;
  background: var(--card-bg); /* 铁律 3：只读数据表走白底 */
  font-size: var(--fs-caption);
}
.chart-table th,
.chart-table td {
  padding: 6px 0;
  text-align: left;
  border-bottom: 1px solid var(--divider);
}
.chart-table thead th {
  font-weight: 600;
  color: var(--n-700);
}
.chart-table tbody th {
  font-weight: 400;
  color: var(--n-800);
}
.chart-table td.num,
.chart-table th.num {
  text-align: right;
}
.chart-table td {
  color: var(--n-900);
  font-weight: 600;
}
@media (max-width: 768px) {
  /* 铁律 4：手机禁止横向滚动表格 → 两列 + 纵向滚动区 */
  .chart-table-wrap {
    max-height: 320px;
    overflow-y: auto;
  }
}

/* 打印：图表降级为数据表（04 §C.7 / §D.C C11） */
@media print {
  .chart__figure > .chart__stage > .chart__canvas {
    display: none !important;
  }
  .chart-table-wrap > button,
  .chart__note {
    display: none;
  }
  .chart-table {
    display: table !important;
  }
}
</style>
