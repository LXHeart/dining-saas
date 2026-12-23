<script setup>
/**
 * UiStat · 指标卡（01 §7 + 03-component-states.md §3.13 + 04 §F-3）
 * - 数字一律 tabular-nums，防实时数据左右抖动
 * - error：数字位显示「—」（warm-500）**绝不显示 0** —— 0 是有效值，店主会以为今天真没营业额
 * - loading：骨架高度 = 数字的 line-box（防加载完成整卡高度跳动）
 * - 环比必须双编码：↑/↓ 箭头 + 颜色（色弱 + 店主瞟一眼）
 *
 * ★ 自适应降级（04 §F-3 / 05 §D1-M2，**P0 现存缺陷**）
 *   `¥12,480.00` @40px ≈ 209px，而 1024 平板四卡内容宽只有 178px —— 今天就是溢出的。
 *   降级次序（视觉损失由小到大，不得调整）：
 *     ① 去小数 `¥12,480.00 → ¥12,480`（-3 字符 ≈ -30% 宽，性价比最高）
 *     ② 降字号 40 → 32 → 24（走既有 display token 阶梯）
 *     ③ `moneyShort()` → `¥1.2万`（万/千单位会让「营业额」与「客单价」混读，故排第 3）
 *     ④ 兜底：字号线性收缩到刚好装下
 *   **末级宁可缩字号也绝不省略** —— 金额出现 `¥12,4…` 不可接受，读错钱比看不清更严重。
 *
 * ★ 测法必须是「测文字节点自身」，不是测容器宽：
 *   文字会随系统字号放大 / 浏览器文本缩放 / 字体回退（PingFang 缺失落到 Noto Sans CJK）
 *   变宽，而**容器宽在 CSS px 里一点没变**。按容器宽驱动的方案在 200% 字号场景下
 *   恰恰失效，与预期相反。ResizeObserver 只用来「触发重算」，判定一律看
 *   `textEl.getBoundingClientRect().width > valueEl.clientWidth + 1`。
 *   → 因此本方案同时满足 §0.2 的 ②（系统字号 200%，CSS px 不变）与 ③（页面缩放 200%，CSS px 变化）。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowDown, ArrowUp, Minus } from '@/icons.js'
import { money, moneyShort, percent } from '@/utils/format.js'

const props = defineProps({
  label: { type: String, default: '' },
  value: { type: [Number, String], default: 0 },
  unit: { type: String, default: '' },
  /** 格式：money | percent | number | raw */
  format: { type: String, default: 'number' },
  /**
   * money / percent 的小数位（02 §2.1）。
   * 默认 2（`money()` 原精度）；副指标传 0 → `¥128`。
   * ★ **这是默认格式，不是降级**：降级阶梯的 ① 级「去小数」在 digits 已经为 0 时
   *   是空操作，会白占一级并让 `degraded` 误报为 true（进而给读屏塞一段全精度兜底）。
   *   所以 digits=0 时直接从阶梯里摘掉 ① 级，见下方 ladder。
   */
  digits: { type: Number, default: 2 },
  delta: { type: [Number, String], default: null },
  deltaText: { type: String, default: '' },
  size: {
    type: String,
    default: 'lg',
    validator: (v) => ['xl', 'lg', 'md'].includes(v),
  },
  /** 哪个方向算「好」 */
  goodDirection: { type: String, default: 'up' },
  loading: Boolean,
  /**
   * 骨架态是否预留环比行的高度（默认 false）。
   *
   * 为什么不能靠「传个 delta 占位」：概览页 skeleton 拿不到真实 delta，
   * 传 `:delta="0"` 会让骨架进入「持平」逻辑、并在终态被误当成真实值渲染。
   * 而不预留 → 数据到达时整卡长高一行，把下方所有内容整体下推 → CLS。
   * 这是**纯占位**语义，与 delta 数值无关，故单开一个 prop 而不是复用 delta。
   */
  skeletonDelta: Boolean,
  error: { type: String, default: '' },
  clickable: Boolean,
})

const emit = defineEmits(['click', 'retry'])

const hasError = computed(() => !!props.error)

/* ------------------------------------------------------------------ 降级阶梯 */
/**
 * 字号阶梯：走既有 display token，**不引入新值**（② 级，04 §F-3 表格原文）。
 * xl 的阶梯就是 §F-3 写的那三级：display-xl 48/40 → display-lg 36/32 → display-md 24。
 * ★ 下限锁在 display-md(24px)：再多加一级 display-sm(20px) 会让 hero 掉到 20px，
 *   **反而低于同屏其它卡的 32px**，把「营业额 > 其他」的视觉层级倒过来
 *   （§D1-M2c 也点了这个副作用：阶梯是安全网，不是首选解）。
 *   真到了 24px 还装不下，就交给第 ④ 级线性收缩，而不是继续踩 token 阶梯。
 */
const SIZE_LADDER = { xl: ['xl', 'lg', 'md'], lg: ['lg', 'md'], md: ['md'] }

/**
 * 降级阶梯（顺序即视觉损失，不得调整）：
 *   ① 去小数 → ② 降字号（display token 阶梯）→ ③ moneyShort → ④ 线性收缩字号
 *
 * `size` 取的是**阶梯档位名**，不是 props.size：阶梯内的 `md` 档必须落在
 * `--fs-display-md`(24px)，而 `size="md"` 组件的**初始**字号是 `--fs-display-sm`(20px)。
 * 两者语义不同，所以用独立类名 `ui-stat__value--step-md` 承载阶梯，
 * 不复用 `ui-stat__value--md`（那会把 size="md" 的初始 20px 变成 24px，静默改掉既有语义）。
 */

/**
 * 每级 = { fmt, stepSize }
 *   fmt      'full' 原样 / 'nodigits' 去小数 / 'short' moneyShort
 *   stepSize 阶梯档位（xl / lg / md）
 *   shrink   该级之后是否允许「字号线性收缩」兜底（仅末级）
 */
const ladder = computed(() => {
  const sizes = SIZE_LADDER[props.size] || ['lg']
  const floor = sizes[sizes.length - 1]
  const steps = [{ fmt: 'full', stepSize: sizes[0] }] // 初始：原样 + 组件自身字号
  // ① 去小数 —— digits 已经是 0 时这一步是空操作，摘掉，避免白占一级 + 误报 degraded
  if (props.digits > 0) steps.push({ fmt: 'nodigits', stepSize: sizes[0] })
  for (let i = 1; i < sizes.length; i += 1) steps.push({ fmt: 'nodigits', stepSize: sizes[i] }) // ② 降字号
  steps.push({ fmt: 'short', stepSize: floor }) // ③ moneyShort
  steps.push({ fmt: 'short', stepSize: floor, shrink: true }) // ④ 兜底缩字号
  return steps
})

const step = computed(() => ladder.value[Math.min(level.value, ladder.value.length - 1)])
const degraded = computed(() => level.value > 0)

const display = computed(() => {
  if (hasError.value) return '—'
  const v = props.value
  if (v === null || v === undefined || v === '') return '—'
  const f = step.value.fmt
  if (props.format === 'money') {
    if (f === 'short') return moneyShort(v)
    // 'full' 用 props.digits（hero 传默认 2 保留分位）；'nodigits' 是降级①，恒为 0 位
    return money(v, { digits: f === 'full' ? props.digits : 0 })
  }
  if (props.format === 'percent') return percent(v, f === 'full' ? props.digits : 0)
  if (props.format === 'number') return Number(v).toLocaleString('zh-CN')
  return String(v)
})

/** 降级后读屏仍播报**全精度**（视觉可以简写，辅助技术不能） */
const srDisplay = computed(() => {
  if (hasError.value || !degraded.value) return ''
  if (step.value.fmt !== 'short') return '' // 只有 moneyShort 真正丢了精度
  if (props.format === 'money') return money(props.value, { digits: 2 })
  return ''
})

const deltaNum = computed(() => (props.delta === null || props.delta === '' ? null : Number(props.delta)))
const deltaUp = computed(() => (deltaNum.value ?? 0) > 0)
const deltaFlat = computed(() => deltaNum.value === 0)
const deltaGood = computed(() =>
  deltaFlat.value ? null : deltaUp.value ? props.goodDirection === 'up' : props.goodDirection === 'down',
)
const deltaLabel = computed(() =>
  props.deltaText || (deltaNum.value === null ? '' : `${deltaNum.value > 0 ? '+' : ''}${deltaNum.value.toFixed(1)}%`),
)
/**
 * 骨架态是否要预留环比行的位置。
 * 只看「能不能确定会有」：调用方传了数字 delta，或直接给了 deltaText 文案。
 * 纯 `null` 且无 deltaText 的卡片不预留 —— 否则会给本来就没有环比的卡凭空加一行空白。
 */
const deltaExpected = computed(
  () => props.skeletonDelta || (props.delta !== null && props.delta !== '' && !props.loading) || !!props.deltaText,
)

/**
 * ★ 骨架高度必须与真实数值行的 line-box 逐像素一致，否则加载完成瞬间整卡长高 → CLS。
 *
 * 之前这里是硬编码 `'44px' / '38px' / '25px'`（mobile 档量出来的），
 * 但 `--fs-display-*` 在 ≥769 会跳到 48/36px，line-box 跟着变：
 *   xl 40px×1.1=44 → 48px×1.1=52.8（差 8.8px）
 *   lg 32px×1.15=36.8 → 36px×1.15=41.4（差 4.6px）
 * 实测（_qa：CPU 降速 20x 停在骨架态）hero 卡从 109.2px 长到 165.6px（+56.4px），
 * 其中约 8.8px 来自骨架高度不匹配，其余来自下面缺失的环比行。
 *
 * 改法：骨架块复用**同一套字号与 line-height**（.ui-stat__skel 挂 --skel-size/--skel-lh），
 * 高度由 CSS 算出来，而不是在 JS 里复述一遍 px —— 这样断点换档时两者天然同步。
 */
const skelSize = computed(() => `var(--fs-display-${props.size === 'xl' ? 'xl' : props.size === 'lg' ? 'lg' : 'sm'})`)

/* ------------------------------------------------------------- fit 自适应 */
const rootEl = ref(null)
const valueEl = ref(null)
const textEl = ref(null)
const level = ref(0)
const shrunkPx = ref('')
let ro = null
/** 末级下限：再小就认不出是金额了 */
const MIN_PX = 12

const nextFrame = () => new Promise((r) => requestAnimationFrame(() => r()))
/** 连等两帧：第一帧提交 DOM 变更，第二帧读到稳定布局 */
const settle = async () => {
  await nextFrame()
  await nextFrame()
}

/**
 * 文字节点自身是否溢出。
 * `textEl.scrollWidth` = 文字真实渲染宽度（inline-block 收缩包裹，不被 flex 压缩），
 * `valueEl.clientWidth` = 卡片给的可用宽度。
 * ★ 不用 getBoundingClientRect 量容器：系统字号放大时容器 CSS px 不变，
 *   只有文字变宽 —— 这正是要捕捉的信号。
 */
function measure() {
  const box = valueEl.value
  const text = textEl.value
  if (!box || !text) return null
  const need = text.scrollWidth
  const avail = box.clientWidth
  if (need <= 0 || avail <= 0) return null // 还没布局（首帧 / 隐藏），不判定
  return { need, avail }
}

/**
 * 应用第 n 级形态并测一次。返回 null = 还没布局好（调用方应继续等帧）。
 * `settle()` 连等两帧是必须的：首帧 Chrome 用上一帧的字体/尺寸算布局，
 * 只等一帧会读到**过时的** clientWidth，于是判定「不溢出」而停在第 0 级
 * —— 这正是实测里 1024 停在 `¥12,480.00@48px(231/176)` 的原因。
 */
async function applyAndMeasure(n) {
  const last = ladder.value.length - 1
  level.value = Math.max(0, Math.min(n, last))
  shrunkPx.value = level.value >= last ? shrunkPx.value : ''
  await settle()
  return measure()
}

let settled = ''

/**
 * ★ 单一「求解」入口（串行化）。
 * 之前把「降级」与「回升」拆成两个互相 `runId` 抢占的循环，实测暴露一个致命缺陷：
 * 任何一次新的 resize 触发都会 bump runId，把**正在进行的求解**在 await 之间
 * 静默掐断 —— 循环直接 return，降级停在半路（实测：320 停在 `¥12,480`@40px 仍溢出 35px）。
 * 现在改为：所有触发都只是给 `want` 赋值，由**唯一**的循环串行消费，
 * 不存在自我取消。`want` 只在「变窄」时单向推进，保证往复抖动不会来回跳级。
 */
const want = ref(0)
let solving = false
/** 求解期间又来了触发 → 记下来，跑完补一次（否则触发被静默吞掉） */
let pendingAgain = false

function signature() {
  const m = measure()
  return `${level.value}|${shrunkPx.value}|${m ? m.need : 0}|${m ? m.avail : 0}`
}

/** 只增不减的目标档位：变宽后逐级回落到实测最小可行档 */
function request(target) {
  if (target > want.value) want.value = target
  kick()
}

function schedule() {
  // 签名一致 = 尺寸已经稳定（可能是自身改动引起的回调），不重算，防自激循环
  if (signature() === settled) return
  kick()
}

function kick() {
  if (solving) {
    // ★ 不能直接丢弃。实测里「等布局」的循环还在跑时，loading 由 true 翻成 false
    //   触发的 kick 被吞掉 —— 值节点从不存在变成存在，却再也没人重算，
    //   整条降级阶梯从未执行（1024 卡在 ¥12,480.00@48px，231>176）。
    pendingAgain = true
    return
  }
  solving = true
  solve().finally(() => {
    solving = false
    settled = signature()
    if (pendingAgain) {
      pendingAgain = false
      kick()
    }
  })
}

async function solve() {
  // ⓪ 先等布局就绪。
  //   ★ 这一步是实测逼出来的：Vue 的 watch 默认 `flush:'pre'`，回调跑在 DOM 更新**之前**；
  //     值节点又是 `v-if="loading" … v-else` 的另一支 —— loading 由 true 翻成 false 时
  //     measure() 读到 null。只等一帧还会读到**上一帧的** clientWidth（首帧用旧字体
  //     算布局），所以必须连等两帧，且为 null 时**继续等**而不是放弃。
  let m = null
  for (let i = 0; i < 10 && !m; i += 1) {
    await settle()
    m = measure()
  }
  if (!m) return
  retarget()

  // ① 若当前档位高于目标 want，逐级回升，找出实测最小可行档
  if (level.value > want.value) {
    let cur = level.value
    for (let guard = 0; guard < 12 && cur > want.value; guard += 1) {
      const candidate = cur - 1
      const keepPx = shrunkPx.value
      const mm = await applyAndMeasure(candidate)
      if (!mm) {
        level.value = cur
        shrunkPx.value = keepPx
        return
      }
      if (mm.need <= mm.avail - 2) {
        cur = candidate // 升得上去且有 2px 余量 → 继续升
      } else {
        level.value = cur // 升不上去：落回本级
        shrunkPx.value = keepPx
        return
      }
    }
  }

  // ② 仍溢出 → 逐级降级；到末级后缩字号兜底（末级宁可缩字号也绝不省略）
  for (let guard = 0; guard < 16; guard += 1) {
    const mm = measure()
    if (!mm) return
    if (mm.need <= mm.avail + 1) break
    const last = ladder.value.length - 1
    if (level.value < last) {
      level.value += 1
      shrunkPx.value = ''
      want.value = Math.max(want.value, level.value)
      await settle()
      continue
    }
    if (!shrinkOnce()) break
    await settle()
  }
}

onMounted(() => {
  if (typeof ResizeObserver !== 'undefined') {
    ro = new ResizeObserver(schedule)
  }
  // ★ 值节点是 `v-if="loading" … v-else` 的另一支：挂载时可能只有骨架，valueEl 为 null，
  //   此刻 observe 谁都观察不到 —— 实测里「数据到达后」的容器变化因此完全收不到信号。
  //   所以挂载时先订阅**根节点**（它的盒子一直存在），solve() 内部再按需改 observe 目标。
  if (ro) ro.observe(rootEl.value)
  request(ladder.value.length - 1)
  // 字体回退 / web font 加载完成会改变字宽，字体就绪后再算一次
  document.fonts?.ready?.then(() => kick()).catch(() => {})
})
onBeforeUnmount(() => {
  ro?.disconnect()
  ro = null
})

/**
 * ④ 末级兜底：字号线性收缩一步。
 *
 * 走到这里 ladder 已到末级（display-md 24px），格式已退到 moneyShort，仍然装不下。
 * 按「末级宁可缩字号也绝不省略」的铁律，按实测比例缩一档：
 *   新字号 = 当前字号 × (avail - 2) / need
 * 减 2px 是留呼吸空间，避免刚好卡边在下一轮字体回退时又触发一轮抖动。
 *
 * 返回 true = 已缩，调用方需要 settle() 后重测；false = 不能再缩了（撞 MIN_PX）。
 */
function shrinkOnce() {
  const m = measure()
  if (!m) return false
  const curEl = textEl.value
  if (!curEl) return false
  const curPx = parseFloat(curEl.style.fontSize || getComputedStyle(curEl).fontSize) || 24
  if (curPx <= MIN_PX) return false
  const ratio = (m.avail - 2) / m.need
  // 收缩幅度至少 1px 才推进，否则会出现「永远缩不到刚好」的死循环
  const nextPx = Math.max(MIN_PX, Math.min(curPx - 1, Math.floor(curPx * ratio)))
  if (nextPx >= curPx) return false
  shrunkPx.value = `${nextPx}px`
  return true
}

/** 换观察目标：值节点出现后盯它（容器变 = ③ 缩放/重排，文字变 = ② 系统字号/字体回退） */
function retarget() {
  if (!ro) return
  if (textEl.value) {
    ro.disconnect()
    ro.observe(valueEl.value)
    ro.observe(textEl.value)
  }
}

watch([() => props.value, () => props.format, () => props.size, () => props.unit, () => props.digits], () => {
  level.value = 0
  shrunkPx.value = ''
  want.value = ladder.value.length - 1
  kick()
})
watch([hasError, () => props.loading], () => {
  if (!hasError.value && !props.loading) kick()
})
</script>

<template>
  <div
    ref="rootEl"
    class="ui-stat"
    :class="{ 'is-clickable': clickable, 'ui-focusable': clickable }"
    :role="clickable ? 'button' : undefined"
    :tabindex="clickable ? 0 : undefined"
    @click="clickable && emit('click', $event)"
    @keydown.enter="clickable && emit('click', $event)"
  >
    <div class="ui-stat__top">
      <p class="ui-stat__label">{{ label }}</p>
      <button
        v-if="error"
        type="button"
        class="ui-stat__retry ui-focusable"
        aria-label="重新加载"
        @click.stop="emit('retry')"
      >
        <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
          <path
            d="M20 12a8 8 0 1 1-2.34-5.66M20 4v4h-4"
            stroke="currentColor"
            stroke-width="1.75"
            stroke-linecap="round"
            stroke-linejoin="round"
          />
        </svg>
      </button>
    </div>

    <div
      v-if="loading"
      class="ui-stat__skel ui-shimmer"
      :style="{ '--skel-size': skelSize, '--skel-lh': props.size === 'xl' ? '1.1' : '1.15' }"
    />
    <p
      v-else
      ref="valueEl"
      class="ui-stat__value num"
      :class="[
        `ui-stat__value--${size}`,
        degraded ? `ui-stat__value--step-${step.stepSize}` : null,
        { 'is-error': hasError },
      ]"
      :style="shrunkPx ? { fontSize: shrunkPx } : undefined"
    >
      <span ref="textEl" class="ui-stat__fit">
        <span class="ui-stat__text">{{ display }}</span>
        <span v-if="unit && !hasError" class="ui-stat__unit">{{ unit }}</span>
      </span>
      <span v-if="srDisplay" class="ui-stat__sr">{{ srDisplay }}</span>
    </p>

    <p v-if="error" class="ui-stat__error">{{ error }}</p>

    <!--
      loading 且「预期会有环比」时保留一行占位：概览页四张卡都带 delta，
      骨架态若只出数值不预留环比行，数据到达时整卡会长高一行（实测 +28.6px/张），
      把下方所有内容整体下推 → CLS。占位与真实环比行同为 12px 行高，故高度吻合。
      仅在**确定会有** delta 时预留（delta 已是 number，或调用方传了 deltaText），
      真的没有 delta 的卡片不必多留一行空白。
    -->
    <p v-else-if="loading && deltaExpected" class="ui-stat__delta ui-stat__delta--skel" aria-hidden="true">
      <i class="ui-stat__delta-skel" />
    </p>

    <p
      v-else-if="deltaNum !== null && !loading"
      class="ui-stat__delta"
      :class="deltaGood === null ? 'is-flat' : deltaGood ? 'is-good' : 'is-bad'"
    >
      <!--
        持平态必须自己出字形，且必须是 **SVG**（01 §7.1 纪律 4：方向字形一律 SVG，
        不用 `↗`/`↘` 字符 —— PingFang 无此字形会掉字/掉框）。
        历史 bug：曾写 `<component :is="deltaFlat ? 'span' : ...>`，flat 走 span 渲染出
        **空元素**，环比行凭空多个行首空隙，且「持平」没有任何形状可依 ——
        ↑/↓ 靠形状可辨，`—` 靠形状辨不出来，色弱用户无法与「无数据」区分。
        故持平 = Minus SVG 12px，与涨跌同宽，右边缘对不齐的问题一并消失。
      -->
      <ArrowUp v-if="deltaUp" :size="12" />
      <ArrowDown v-else-if="!deltaFlat" :size="12" />
      <Minus v-else :size="12" />
      <span class="num">{{ deltaLabel }}</span>
      <span class="ui-stat__delta-text">环比</span>
    </p>
  </div>
</template>

<style scoped>
.ui-stat {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.ui-stat.is-clickable {
  cursor: pointer;
}
.ui-stat.is-clickable:active {
  background: var(--ui-active-bg);
  border-radius: var(--r-sm);
}

.ui-stat__top {
  display: flex;
  align-items: center;
  gap: 4px;
}
.ui-stat__label {
  flex: 1;
  margin: 0;
  font-size: var(--fs-label);
  font-weight: 500;
  letter-spacing: 0.02em;
  color: var(--n-600);
}
.ui-stat__retry {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  margin: -10px -10px -10px 0;
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--n-600);
  cursor: pointer;
}
/* 仅 hover 视觉反馈（§0.4 C 类），不参与任何尺寸 / 降档判定 */
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .ui-stat__retry:hover {
    background: var(--n-100);
  }
}
.ui-stat__retry svg {
  width: 20px;
  height: 20px;
}

.ui-stat__value {
  display: block;
  margin: 0;
  font-weight: 700;
  line-height: 1.15;
  letter-spacing: -0.015em;
  color: var(--n-900);
  font-variant-numeric: tabular-nums;
  /* 绝不省略：靠收缩字号装下，而不是 ellipsis（§F-3 末级铁律）。
     display:block + overflow:visible 让 .ui-stat__fit 的 scrollWidth 等于文字真实宽度 */
}
.ui-stat__value--xl {
  font-size: var(--fs-display-xl);
  line-height: 1.1;
  letter-spacing: -0.02em;
}
.ui-stat__value--lg {
  font-size: var(--fs-display-lg);
}
.ui-stat__value--md {
  font-size: var(--fs-display-sm);
}
/* ---- 降级阶梯档位（仅 degraded 时叠加，压过上面的组件默认字号）----
 * 走既有 display token，不引入新值（② 级，04 §F-3）。
 * 下限 display-md(24px) 是刻意的：再降到 display-sm(20px) 会让 hero 掉到 20px，
 * 反而低于同屏其它卡的 32px，把「营业额 > 其他」的层级倒过来。 */
.ui-stat__value--step-xl {
  font-size: var(--fs-display-xl);
}
.ui-stat__value--step-lg {
  font-size: var(--fs-display-lg);
}
.ui-stat__value--step-md {
  font-size: var(--fs-display-md);
}
/* error：显示 — 而不是 0（03 §3.13）。字号很大，但 2.25:1 仍不够，用 --n-600 */
.ui-stat__value.is-error {
  color: var(--n-600);
}
/*
 * fit 测量层：inline-block 让它收缩包裹到内容宽度，
 * 于是 scrollWidth == 文字真实渲染宽度（不是被 flex 压过的盒子宽）。
 */
.ui-stat__fit {
  display: inline-block;
  max-width: none;
  white-space: nowrap;
}
.ui-stat__text {
  white-space: nowrap;
}
/* 视觉简写后的全精度等价文本（仅 moneyShort 触发；视觉隐藏但读屏可读） */
.ui-stat__sr {
  position: absolute;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  overflow: hidden;
  clip: rect(0 0 0 0);
  clip-path: inset(50%);
  white-space: nowrap;
  border: 0;
}
.ui-stat__unit {
  margin-left: 2px;
  font-size: var(--fs-caption);
  font-weight: 500;
  letter-spacing: 0;
  color: var(--n-600);
}

.ui-stat__delta {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  margin: 2px 0 0;
  font-size: var(--fs-label);
  font-weight: 500;
  /* 200% 字号时环比允许换行，不裁切（§D1-M7） */
  flex-wrap: wrap;
}
.ui-stat__delta.is-good {
  color: var(--success-text);
}
.ui-stat__delta.is-bad {
  color: var(--danger-text);
}
.ui-stat__delta.is-flat {
  color: var(--n-600);
}
.ui-stat__delta-text {
  margin-left: 4px;
  color: var(--n-600);
  font-weight: 400;
}

.ui-stat__error {
  margin: 2px 0 0;
  font-size: var(--fs-label);
  color: var(--danger-text);
}

.ui-stat__skel {
  width: 96px;
  max-width: 70%;
  border-radius: var(--r-xs);
  /*
   * ★ 高度 = 数值行的 line-box，与 .ui-stat__value 用**同一套**字号/行高。
   *   --skel-size / --skel-lh 由模板按 size 档位注入，值直接取既有 display token，
   *   所以 ≥769 断点把 --fs-display-xl 从 40 跳到 48 时，骨架与数值同步变化，
   *   不需要在这里复述一遍 px（上一版硬编码 44/38px，实测在 md+ 差 4.6–8.8px）。
   */
  height: calc(var(--skel-size, 32px) * var(--skel-lh, 1.15));
}
/*
 * 环比行占位：高度必须与真实环比行**逐像素一致**，否则数据到达瞬间整卡长高 → CLS。
 *
 * ★ 为什么不能把占位条写成 `height: var(--fs-label)`（12px）：
 *   真实环比行是 `inline-flex` 容器，里面是 12px 文字 —— 它的 19.2px 高度来自
 *   **全局 `line-height: 1.6`**（12 × 1.6），不是来自字号。
 *   而占位 `<p>` 里若只有一个 `display:block; height:12px` 的 `<i>`，
 *   块容器的 auto 高度就等于子元素高度 = 12px，line-height 不产生额外行盒。
 *   实测差 7.2px（19.2 − 12）× 4 张卡 → 下方内容整体下推，CLS @1440 = 0.097。
 *
 * 改法：占位行自己撑一个行盒。用 `1lh`（= 1 × 该元素计算出的 line-height）
 * 直接引用**与真实行同一个行高来源**，断点换档 / 改全局行高都自动同步，
 * 不在这里复述一遍 1.6。`1lh` 需要 Chrome 109+；下面的 calc 是给旧内核的兜底。
 */
.ui-stat__delta--skel {
  display: inline-flex;
  align-items: center;
  margin: 2px 0 0;
  height: calc(var(--fs-label) * 1.6);
  height: 1lh;
}
.ui-stat__delta-skel {
  display: block;
  width: 62px;
  max-width: 70%;
  height: var(--fs-label);
  border-radius: var(--r-xs);
  background: var(--n-100);
}
</style>
