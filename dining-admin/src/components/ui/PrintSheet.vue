<script setup>
/**
 * PrintSheet · 打印介质 Sheet + 诚实结果 Sheet（05 §C.2 / §C.3 / §C.4）
 *
 * 三条铁律：
 *  1. 调用 window.print() 之前必须有介质 Sheet（@page 一旦注入不可撤销；80mm 打到 A4 = 一条窄带 + 大片空白）
 *  2. 打印期间禁止 loading / spinner —— window.print() 同步阻塞主线程，任何动画都会以
 *     最后一帧冻结在屏幕上 = 「转不死的圈」
 *  3. 结果 Sheet 标题「打印完成？」—— 浏览器拿不到打印机状态，afterprint 只代表对话框关闭，
 *     **全站禁止「打印成功 / 已打印」文案**，成功型 Toast 也禁止
 *
 * 重打（05 §C.4.2）：允许、必须标注、保持幂等。打印次数 printSeq 由**服务端**下发
 * （多终端会撞号，前端自增是错的）；打印不改变任何业务状态。
 *
 * 单据内容通过 #document 插槽提供，本组件把它渲染进与 #app 平级的 .print-root
 * （04 §C.3：不靠隐藏一堆元素，用独立打印文档根）。
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useScrollLock } from '@/composables/useScrollLock.js'
import { useFocusTrap } from '@/composables/useFocusTrap.js'
import {
  MEDIA,
  getLastMedium,
  printDoc,
  onAfterPrint,
  writePwaState,
} from '@/composables/usePrint.js'

const props = defineProps({
  /** 介质 Sheet 开关 */
  modelValue: Boolean,
  /** Sheet 标题，如「打印 · 桌号 A03」 */
  title: { type: String, default: '打印' },
  /** 按单据类型给默认介质（05 §C.1：小票/退款凭据 = thermal80；日结单 = a4） */
  defaultMedium: { type: String, default: 'thermal80' },
  /** 服务端下发的打印次数（第 N 次打印）；null = 未知 → 不显示次数标注，不臆造 */
  printSeq: { type: Number, default: null },
})

const emit = defineEmits(['update:modelValue', 'printed'])

/* --------------------------- 介质选择 --------------------------- */
const lastMedium = ref(getLastMedium())
const medium = ref(MEDIA[props.defaultMedium] ? props.defaultMedium : 'thermal80')
const step = ref('medium') // 'medium' | 'result'
const resultMedium = ref(null)

watch(
  () => props.modelValue,
  (v) => {
    if (v) {
      step.value = 'medium'
      lastMedium.value = getLastMedium() // 每次打开时重读，反映最近一次选择
      if (lastMedium.value) medium.value = lastMedium.value // 有历史记忆则默认上次用的
    }
  },
)

/** 选中即写入记忆（05 §C.2.1：用户手动改过后覆盖同类型默认值） */
function pick(m) {
  medium.value = m
  lastMedium.value = m
  writePwaState({ medium: m })
}

/* --------------------------- 打印触发 --------------------------- */
function doPrint(m) {
  if (!MEDIA[m]) return
  medium.value = m
  emit('update:modelValue', false) // 先关介质 Sheet（点「打印」→ 立即关闭）
  emit('printed', m)
  // requestAnimationFrame 等一帧再开打印对话框（04 §C.7）；期间不显示任何 loading
  requestAnimationFrame(() => printDoc(m))
}

/* --------------------------- 诚实结果 Sheet --------------------------- */
// afterprint 在对话框关闭（含取消）时触发 —— 所以标题只能是疑问句
const stopAfterPrint = onAfterPrint((m) => {
  resultMedium.value = m
  step.value = 'result'
})
onBeforeUnmount(stopAfterPrint)

const mediumOpen = computed(() => props.modelValue)
const resultOpen = computed(() => step.value === 'result')
const anyOpen = computed(() => mediumOpen.value || resultOpen.value)

const seqLine = computed(() =>
  Number(props.printSeq) >= 2 ? `这是第 ${props.printSeq} 次打印，单据上会标注打印次数。` : '',
)
const otherMedium = computed(() => {
  const cur = resultMedium.value || medium.value
  return cur === 'thermal80' ? 'a4' : 'thermal80'
})

function closeResult() {
  step.value = 'medium'
  resultMedium.value = null
}

/* --------------------------- 焦点与滚动锁 --------------------------- */
const panel = ref(null)
const primaryBtn = ref(null)
useScrollLock(anyOpen)
useFocusTrap(panel, anyOpen, { getInitial: () => primaryBtn.value })
</script>

<template>
  <!-- 打印文档根：与 #app 平级（Teleport 到 body），屏幕上 display:none，打印时唯一可见 -->
  <Teleport to="body">
    <div v-if="$slots.document" class="print-root" :data-medium="medium" aria-hidden="true">
      <slot name="document" />
    </div>
  </Teleport>

  <Teleport to="body">
    <Transition name="ui-print-sheet">
      <div v-if="anyOpen" class="ps-root">
        <div class="ps__mask" @click="mediumOpen ? emit('update:modelValue', false) : closeResult()" />

        <!-- ================= 介质 Sheet（允许点遮罩关闭） ================= -->
        <div v-if="mediumOpen" ref="panel" class="ps" role="dialog" aria-modal="true" aria-labelledby="ps-title">
          <div class="ps__grab"><span class="ps__handle" /></div>
          <div class="ps__body">
            <h2 id="ps-title" class="ps__title">{{ title }}</h2>

            <p class="ps__label">纸张类型</p>
            <div class="ps__chips" role="radiogroup" aria-label="纸张类型">
              <button
                v-for="(conf, key) in MEDIA"
                :key="key"
                type="button"
                role="radio"
                class="ps__chip ui-focusable"
                :class="{ 'is-on': medium === key }"
                :aria-checked="medium === key"
                @click="pick(key)"
              >
                <span class="ps__chip-check">{{ medium === key ? '✓' : '' }}</span>
                <span>{{ conf.label }}<i class="ps__chip-hint num">{{ conf.hint }}</i></span>
              </button>
            </div>
            <p v-if="lastMedium" class="ps__hint">上次用的是：{{ MEDIA[lastMedium].label }}</p>
            <!-- 12px 说明恒显示：打印失败是最常见的一类困惑，事前说明优于事后解释 -->
            <p class="ps__hint">没有连接打印机时，可在接下来的打印选项里选择「存储为 PDF」</p>
          </div>

          <div class="ps__foot">
            <button ref="primaryBtn" type="button" class="ps__primary ui-focusable" @click="doPrint(medium)">
              打&nbsp;印
            </button>
            <button
              type="button"
              class="ps__ghost ui-focusable"
              @click="emit('update:modelValue', false)"
            >
              取消
            </button>
          </div>
        </div>

        <!-- ================= 结果 Sheet（白底；标题必须带「？」） ================= -->
        <div
          v-else-if="resultOpen"
          ref="panel"
          class="ps"
          role="dialog"
          aria-modal="true"
          aria-labelledby="ps-result-title"
        >
          <div class="ps__grab"><span class="ps__handle" /></div>
          <div class="ps__body">
            <h2 id="ps-result-title" class="ps__title">打印完成？</h2>
            <p class="ps__ctx num">
              {{ title }} · {{ MEDIA[resultMedium || medium].label }} {{ MEDIA[resultMedium || medium].hint }}
            </p>
            <p class="ps__lead">
              如果纸张没有出来，可以再打一次；也可以换成 {{ MEDIA[otherMedium].label }}打印。
            </p>
            <p v-if="seqLine" class="ps__hint">{{ seqLine }}</p>
          </div>

          <div class="ps__foot">
            <button ref="primaryBtn" type="button" class="ps__primary ui-focusable" @click="closeResult">
              完成
            </button>
            <div class="ps__row">
              <!-- 重打：允许不限次数；printSeq 由服务端下发，前端不自增 -->
              <button type="button" class="ps__ghost ui-focusable" @click="doPrint(resultMedium || medium)">
                再打一次
              </button>
              <button type="button" class="ps__ghost ui-focusable" @click="doPrint(otherMedium)">
                换{{ MEDIA[otherMedium].label }}
              </button>
            </div>
          </div>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.ps-root {
  position: fixed;
  inset: 0;
  z-index: 60;
}
.ps__mask {
  position: absolute;
  inset: 0;
  background: var(--mask);
}
.ps {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  display: flex;
  flex-direction: column;
  max-height: 85vh;
  background: var(--card-bg); /* 两个 Sheet 都用白底：介质 Sheet 是普通选择，结果 Sheet 是中性提示（禁止绿底成功色） */
  border-radius: var(--r-xl) var(--r-xl) 0 0;
  box-shadow: var(--sh-lg);
  padding-bottom: env(safe-area-inset-bottom);
}
.ps__grab {
  flex: none;
  touch-action: none;
}
.ps__handle {
  display: block;
  width: 36px;
  height: 4px;
  margin: 8px auto 0;
  border-radius: var(--r-pill);
  background: var(--n-300);
}
.ps__body {
  flex: 1;
  overflow-y: auto;
  padding: 8px 20px 4px;
}
.ps__title {
  margin: 0;
  font-size: var(--fs-title-section);
  font-weight: 600;
  color: var(--n-900);
}
.ps__ctx {
  margin: 10px 0 0;
  font-size: var(--fs-body-sm);
  font-weight: 500;
  color: var(--n-700);
}
.ps__lead {
  margin: 6px 0 0;
  font-size: var(--fs-caption);
  line-height: 1.6;
  color: var(--n-600);
}
.ps__label {
  margin: 16px 0 8px;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.ps__hint {
  margin: 8px 0 0;
  font-size: var(--fs-label);
  line-height: 1.5;
  color: var(--n-600);
}

/* 纸张 chips：单选，各 ≥44 高（01 §5.3 触控下限） */
.ps__chips {
  display: flex;
  gap: 8px;
}
.ps__chip {
  flex: 1;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: var(--tap-min);
  padding: 8px 12px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  color: var(--n-800);
  font-size: var(--fs-body-sm);
  cursor: pointer;
  transition:
    border-color var(--dur-micro) var(--ease),
    background-color var(--dur-micro) var(--ease);
}
.ps__chip.is-on {
  border-color: var(--brand-600);
  background: var(--ui-active-bg);
  color: var(--brand-700);
  font-weight: 600;
}
.ps__chip-check {
  flex: none;
  width: 16px;
  font-weight: 700;
}
.ps__chip-hint {
  margin-left: 4px;
  font-style: normal;
  color: var(--n-600);
  font-size: var(--fs-label);
}
.ps__chip.is-on .ps__chip-hint {
  color: var(--brand-700);
}

.ps__foot {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 20px 20px;
  border-top: 1px solid var(--divider);
}
.ps__primary {
  height: var(--h-btn-md);
  border: 0;
  border-radius: var(--r-sm);
  background: var(--btn-primary-bg);
  color: var(--btn-primary-fg);
  font-size: var(--fs-btn-md);
  font-weight: 600;
  cursor: pointer;
}
.ps__ghost {
  min-height: var(--tap-min);
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--brand-700);
  font-size: var(--fs-btn-md);
  cursor: pointer;
}
/* 结果 Sheet 的两个 ghost：间距 ≥12px（05 §C.4.1） */
.ps__row {
  display: flex;
  gap: 12px;
}
.ps__row > * {
  flex: 1;
}

.ui-print-sheet-enter-active .ps,
.ui-print-sheet-leave-active .ps {
  transition: transform var(--dur-panel) var(--ease-in);
}
.ui-print-sheet-enter-from .ps,
.ui-print-sheet-leave-to .ps {
  transform: translateY(100%);
}
.ui-print-sheet-enter-active .ps__mask,
.ui-print-sheet-leave-active .ps__mask {
  transition: opacity var(--dur-panel) var(--ease);
}
.ui-print-sheet-enter-from .ps__mask,
.ui-print-sheet-leave-to .ps__mask {
  opacity: 0;
}
</style>
