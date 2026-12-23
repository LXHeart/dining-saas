<script setup>
/**
 * QrSheet · 桌码物料弹窗（F-05 admin-qr · IF-SF-018-A/B，api-contract 1.30.0 已冻结）
 * - 单桌：GET /admin/table/{id}/qrcode/material → 平台侧小程序码预览 + 「下载图片」
 *         （桌号大字 + 门店名由**前端**合成进下载图，印刷后可直观识别是哪桌；
 *          STUB 态额外印一行「非生产物料」，因为图内自带标注、下载物必须自带警示）
 *         + 「重置桌码」（二次确认；旧物料作废，重置后本弹窗始终展示最新码）
 * - 批量：GET /admin/table/qrcode/batch → application/zip 打包下载
 *         （zip 内图片的桌号水印由**后端**合成；manifest.json 记成功/失败/跳过明细）
 *         ★ AD-02：T01 合成组「未分组」不是区域（DB 无此行），zones 只传真实区域名，
 *           合成组桌只随「全店打包」（不传 zones）进包，界面写明该语义。
 * - 授权态（AC-03）：两端点同属 account:manage 面。商户小程序未授权时后端回 **3020**，
 *   3020 的 msg 即契约授权引导文案 —— 前端据此置灰生成/下载按钮并展示引导（不吞错、不白屏）。
 * - 桌号展示与码图**解耦**：单桌原始码图（STUB）内不含桌号字样，桌号在弹窗内独立展示、
 *   下载图上由前端合成 —— 印刷物料始终带桌号，不依赖码图内字样。
 */
import { computed, ref, watch } from 'vue'
import { UiButton, UiChip, UiModal, ConfirmSheet } from '@/components/ui/index.js'
import { useToastStore } from '@/stores/toast.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { api } from '@/api/index.js'

const props = defineProps({
  modelValue: Boolean,
  /** 批量模式（工具栏「批量生成桌码」入口）；false = 单桌（桌台操作条「桌码」入口） */
  batch: Boolean,
  /** 单桌模式的桌台行（TablePage 看板对象：id/no/zone/capacity/qrReset…） */
  table: { type: Object, default: null },
  /** 全部桌台（批量模式按区域过滤） */
  tables: { type: Array, default: () => [] },
  /** 商户小程序授权状态：1 已授权 / 0 未授权 / null 未知（接口未就绪） */
  authStatus: { type: Number, default: null },
  /** 水印用门店名 */
  shopName: { type: String, default: '' },
})
const emit = defineEmits(['update:modelValue', 'reset'])

const toast = useToastStore()
const active = useContextLifetime()
let materialSequence = 0

/* ---------------- 授权 / 物料状态 ---------------- */
/** 3020 = 商户小程序未授权（IF-SF-018-A/B：授权探针，msg 即授权引导文案） */
const authRequired = ref(false)
const authMessage = ref('')
const unauthorized = computed(() => props.authStatus === 0 || authRequired.value)
const AUTH_HINT = '桌码物料由平台用商户已授权的小程序代生成，请先完成小程序授权后再生成下载'
const authHint = computed(() => authMessage.value || AUTH_HINT)

/** 单桌物料：{ loading, qrToken, image, source, tableNo, error } */
const material = ref({ loading: false, qrToken: '', image: '', source: '', tableNo: '', error: '' })
const downloading = ref(false)
const resetting = ref(false)
const confirmReset = ref(false)

/* 单桌打开（或重置后）拉物料；失败按 code 分流：3020 → 授权引导，其余 → 可观察错误 + 重试 */
async function loadMaterial() {
  const t = props.table
  const sequence = ++materialSequence
  if (!t || !active()) return
  material.value = { loading: true, qrToken: '', image: '', source: '', tableNo: t.no || '', error: '' }
  try {
    const d = await api.table.qrcode(t.id)
    if (!active() || sequence !== materialSequence) return
    authRequired.value = false
    authMessage.value = ''
    material.value = {
      loading: false,
      qrToken: d.qrToken || '',
      image: d.imageBase64 || '',
      source: d.source || '',
      tableNo: d.tableNo || t.no || '',
      error: '',
    }
  } catch (e) {
    if (!active() || sequence !== materialSequence) return
    if (Number(e?.code) === 3020) {
      // 未授权：置灰 + 授权引导（AC-03）。msg 由后端给出，前端原样展示，不另造文案
      authRequired.value = true
      authMessage.value = e?.message || AUTH_HINT
      material.value = { loading: false, qrToken: '', image: '', source: '', tableNo: t.no || '', error: '' }
      return
    }
    material.value = {
      loading: false, qrToken: '', image: '', source: '', tableNo: t.no || '',
      error: e?.message || '码图获取失败，请稍后重试',
    }
  }
}

watch(
  () => [props.modelValue, props.batch, props.table && props.table.id],
  () => {
    if (!props.modelValue) return
    authRequired.value = false
    authMessage.value = ''
    if (!props.batch && props.table) loadMaterial()
  },
  { immediate: true },
)

/* 微信 scene 32 字符上限（F-05 规则 1：生成前校验，超长直接报错不给码图） */
const sceneTooLong = computed(() => {
  const tk = material.value.qrToken
  return !!tk && tk.length > 32
})

/* STUB = 平台占位码（非生产物料）：图内自带标注，弹窗与下载图上再各留一道提示 */
const stubSource = computed(() => material.value.source === 'STUB')

/* ---------------- 占位伪 QR（确定性；仅演示/兜底路径用） ---------------- */
const QR_N = 25
function qrMatrix(seed) {
  // FNV-1a 播种 + xorshift：同一 seed 永远得到同一张图（预览=下载）
  let h = 2166136261
  const s = String(seed)
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i)
    h = Math.imul(h, 16777619)
  }
  const rand = () => {
    h ^= h << 13; h ^= h >>> 17; h ^= h << 5
    return (h >>> 0) / 4294967296
  }
  const n = QR_N
  const m = Array.from({ length: n }, () => Array(n).fill(0))
  const finder = (r, c) => {
    for (let i = 0; i < 7; i++)
      for (let j = 0; j < 7; j++) {
        const ring = i === 0 || i === 6 || j === 0 || j === 6
        const core = i >= 2 && i <= 4 && j >= 2 && j <= 4
        m[r + i][c + j] = ring || core ? 1 : 0
      }
  }
  finder(0, 0)
  finder(0, n - 7)
  finder(n - 7, 0)
  for (let i = 8; i < n - 8; i++) {
    m[6][i] = i % 2 === 0 ? 1 : 0
    m[i][6] = i % 2 === 0 ? 1 : 0
  }
  for (let r = 0; r < n; r++) {
    for (let c = 0; c < n; c++) {
      const inFinder = (r < 8 && c < 8) || (r < 8 && c >= n - 8) || (r >= n - 8 && c < 8)
      const timing = r === 6 || c === 6
      if (!inFinder && !timing) m[r][c] = rand() > 0.52 ? 1 : 0
    }
  }
  return m
}

const placeholderSeed = computed(() => material.value.qrToken || (props.table && props.table.id) || 'demo')
const previewSvg = computed(() => {
  const m = qrMatrix(placeholderSeed.value)
  let d = ''
  for (let i = 0; i < QR_N; i++)
    for (let j = 0; j < QR_N; j++) if (m[i][j]) d += `M${j} ${i}h1v1h-1z`
  return `<svg viewBox="0 0 ${QR_N} ${QR_N}" shape-rendering="crispEdges" aria-hidden="true"><path d="${d}" fill="currentColor"/></svg>`
})

/* ---------------- 物料图（canvas：码图 + 桌号水印 + 门店名） ---------------- */
function loadImage(src) {
  return new Promise((resolve, reject) => {
    const img = new Image()
    img.onload = () => resolve(img)
    img.onerror = reject
    img.src = src
  })
}

async function renderMaterial(t, mat) {
  const originalShopName = props.shopName
  const W = 640
  const QR = 440
  const PX = (W - QR) / 2
  const H = QR + 260
  const canvas = document.createElement('canvas')
  canvas.width = W
  canvas.height = H
  const ctx = canvas.getContext('2d')
  ctx.fillStyle = '#fff'
  ctx.fillRect(0, 0, W, H)
  if (mat.image) {
    ctx.drawImage(await loadImage(mat.image), PX, 40, QR, QR)
  } else {
    const m = qrMatrix(mat.qrToken || t.id)
    const cell = QR / QR_N
    ctx.fillStyle = '#111'
    for (let i = 0; i < QR_N; i++)
      for (let j = 0; j < QR_N; j++) if (m[i][j]) ctx.fillRect(PX + j * cell, 40 + i * cell, cell, cell)
  }
  // 桌号水印（大字）+ 门店名：印刷后一沓物料里能直观认出是哪桌（F-05 规则 5）
  // 桌号取服务端返回的 tableNo（缺省回退看板行），不依赖码图内字样
  ctx.textAlign = 'center'
  ctx.fillStyle = '#111'
  ctx.font = '700 64px system-ui, -apple-system, "PingFang SC", sans-serif'
  ctx.fillText(mat.tableNo || t.no, W / 2, 40 + QR + 92)
  // 门店名未经确认时为空串（materialShopName）：这一行不画，物料只保留桌号水印（复审 L8）
  if (originalShopName) {
    ctx.fillStyle = '#666'
    ctx.font = '400 28px system-ui, -apple-system, "PingFang SC", sans-serif'
    ctx.fillText(originalShopName, W / 2, 40 + QR + 136)
  }
  // 非生产物料警示：STUB 占位码（图内已自带标注，下载物仍必须自带一行）+ 无图的兜底占位
  if (!mat.image || mat.source === 'STUB') {
    ctx.fillStyle = '#B23909'
    ctx.font = '600 24px system-ui, -apple-system, "PingFang SC", sans-serif'
    ctx.fillText('非生产物料 · 占位码，禁止印刷张贴', W / 2, 40 + QR + 184)
  }
  return canvas
}

function saveCanvas(canvas, name) {
  const a = document.createElement('a')
  a.href = canvas.toDataURL('image/png')
  a.download = name
  a.click()
}

function saveBlob(blob, name) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  setTimeout(() => URL.revokeObjectURL(url), 3000)
}

/* ---------------- 单桌：下载 / 重置 ---------------- */
async function downloadOne() {
  const t = props.table
  if (!t || unauthorized.value || downloading.value) return
  // 码图还在拉取：此刻渲染只能得到占位矩阵，等物料落定再下载（复审 L5）
  if (material.value.loading) {
    toast.info('码图获取中，请稍候再下载')
    return
  }
  // 物料没拿到（业务拒绝/网络失败）：不下载半成品，让用户看到原因并重试
  if (material.value.error) {
    toast.error(material.value.error)
    return
  }
  // scene 超长（F-05 规则 1）：真码必失败、占位图不能印 —— 拦下并说明原因
  if (sceneTooLong.value) {
    active() && toast.error('桌码串超长（> 32 字符），无法生成小程序码，请联系平台处理')
    return
  }
  downloading.value = true
  try {
    const canvas = await renderMaterial(t, material.value)
    if (!active()) return
    saveCanvas(canvas, `桌码-${material.value.tableNo || t.no}.png`)
    // 占位标注以「服务端素材是不是 STUB」为准（WXA 真实码不标）
    toast.success(`${material.value.tableNo || t.no} 桌码图片已下载${!material.value.image || stubSource.value ? '（占位码 · 非生产物料）' : ''}`)
  } catch (e) {
    active() && toast.error('码图生成失败，请稍后重试')
  } finally {
    if (active()) downloading.value = false
  }
}

async function doReset() {
  const t = props.table
  if (!t || resetting.value) return
  resetting.value = true
  try {
    await api.table.resetQr(t.id)
    if (!active()) return
    confirmReset.value = false
    emit('reset', t.id) // 父页在列表标「旧物料作废」（AC-04）
    toast.success(`${t.no} 桌码已重置，旧物料作废`)
    await loadMaterial() // 弹窗始终展示最新 qrToken 对应的码（重置即刷新）
  } catch (e) {
    active() && toast.error(e?.msg || '重置桌码失败，请稍后重试')
  } finally {
    if (active()) resetting.value = false
  }
}

/* ---------------- 批量：按区域勾选打包 ---------------- */
/**
 * ★ AD-02（correct-01）：T01 会把 area_id IS NULL 的桌合成为一组「未分组」（TableService#list，
 *   DB 里没有这一行区域）。它**不是区域**：后端 zones 只接受真实区域名
 *   （IF-SF-018-B：未知区域 1000），把合成名当区域名传出去 → 部分勾选必被 1000 拒绝。
 *   故前端按 areaId 区分「真实区域 / 合成组」（不按名字判断 —— 真实区域也可能叫「未分组」），
 *   合成组名一律不进 zones 参数，其桌只随「全店打包」（不传 zones）进包。
 */
const zoneGroups = computed(() => {
  const byKey = new Map()
  for (const t of props.tables) {
    if (!t.zone) continue
    const synthetic = !t.areaId // areaId 空 = T01 合成组（DB 无此区域行）
    const key = synthetic ? 'ungrouped' : `area-${t.areaId}`
    if (!byKey.has(key)) byKey.set(key, { key, name: t.zone, synthetic, tables: [] })
    byKey.get(key).tables.push(t)
  }
  return [...byKey.values()]
})
/** 合成组（未配区域）：只有全店打包含这批桌，按区域打包寻址不到 */
const ungroupedGroup = computed(() => zoneGroups.value.find((g) => g.synthetic) || null)
/** 勾选中的分组（key 集合） */
const batchGroups = ref([])
const batchResult = ref(null) // { count, manifest }

watch(
  () => props.modelValue,
  (open) => {
    if (open && props.batch) {
      batchGroups.value = zoneGroups.value.map((g) => g.key) // 默认全店
      batchResult.value = null
    }
  },
)

function toggleGroup(key) {
  batchResult.value = null
  const i = batchGroups.value.indexOf(key)
  if (i >= 0) batchGroups.value.splice(i, 1)
  else batchGroups.value.push(key)
}

const selectedGroups = computed(() => zoneGroups.value.filter((g) => batchGroups.value.includes(g.key)))
const selectedRealGroups = computed(() => selectedGroups.value.filter((g) => !g.synthetic))
/** 全店：所有分组都选中 → 不传 zones（服务端缺省即「该店全部区域」，含未分组桌） */
const wholeShop = computed(
  () => zoneGroups.value.length > 0 && selectedGroups.value.length === zoneGroups.value.length,
)
/**
 * 只勾了合成组：过滤掉它之后 zones 为空。此时**不能**退化成「不传 zones」
 * （那等于全店 —— 用户没勾的区域也会被打进包，静默扩大范围）→ 拦下并说清。
 */
const ungroupedOnly = computed(
  () => !wholeShop.value && selectedGroups.value.length > 0 && selectedRealGroups.value.length === 0,
)
/** 打包范围参数：全店=[]（不传 zones）；按区域=真实区域名（合成组名绝不出现） */
const batchZoneNames = computed(() =>
  wholeShop.value ? [] : [...new Set(selectedRealGroups.value.map((g) => g.name))],
)
/**
 * 下载文件名用的范围名 = zip 里**实际会装进去**的分组：
 * 全店=全部分组（含合成组，它的桌在全店包里）；按区域=所选真实区域（合成组桌不在包内）。
 * 沿用既有命名 `桌码物料-{区域}.zip`（全店且无区域时落「全店」）。
 */
const batchScopeNames = computed(() =>
  (wholeShop.value ? zoneGroups.value : selectedRealGroups.value).map((g) => g.name),
)
// 停用桌不参与批量生成（T01 status=3；下方「已停用桌台不参与生成」文案由这里坐实——复审 L2）
// 计数口径 = 实际会进包的桌：全店=全部桌（含未分组）；按区域=所选真实区域的桌（合成组桌不参与）
const batchTables = computed(() => {
  const picked = wholeShop.value
    ? zoneGroups.value.flatMap((g) => g.tables)
    : selectedRealGroups.value.flatMap((g) => g.tables)
  return picked.filter((t) => t.status !== 'disabled')
})
const ungroupedCount = computed(() =>
  ungroupedGroup.value ? ungroupedGroup.value.tables.filter((t) => t.status !== 'disabled').length : 0,
)
const staleCount = computed(() => batchTables.value.filter((t) => t.qrReset).length)
const disabledCount = computed(() => props.tables.filter((t) => t.status === 'disabled').length)

async function downloadBatch() {
  if (unauthorized.value || downloading.value) return
  // 只勾了合成组：过滤后 zones 为空 —— 不传 zones 会静默变成全店，拦下并说明（AD-02）
  if (ungroupedOnly.value) {
    toast.error('「未分组」不是区域，无法单独打包：未分组桌台只能随全店打包，请勾选真实区域或全选区域')
    return
  }
  const list = batchTables.value
  if (!list.length) {
    toast.info('请先勾选要生成的区域')
    return
  }
  downloading.value = true
  try {
    // 全店勾选时不传 zones：服务端缺省即「该店全部区域」，也避开 20 区域上限；
    // 按区域勾选时只传真实区域名 —— 合成组名不是区域，传了必被 1000 拒绝（AD-02）
    const result = await api.table.qrcodeBatch(batchZoneNames.value)
    if (!active()) return
    if (!result?.blob) {
      // 演示模式无 zip 端点：明说不可用，不产出任何假物料
      toast.info('演示模式未接入批量打包接口，请连接真实服务后使用')
      return
    }
    const scopeName = batchScopeNames.value.length ? [...new Set(batchScopeNames.value)].join('+') : '全店'
    saveBlob(result.blob, `桌码物料-${scopeName}.zip`)
    batchResult.value = { count: list.length, manifest: result.manifest || null }
    const m = result.manifest
    toast.success(m
      ? `已打包下载：成功 ${m.okCount} 张${m.failCount ? `、失败 ${m.failCount} 张` : ''}${m.skipCount ? `、跳过 ${m.skipCount} 张` : ''}`
      : `已打包下载 ${list.length} 张桌码物料`)
  } catch (e) {
    if (!active()) return
    if (Number(e?.code) === 3020) {
      // 未授权：批量端点不回 zip，回 3020 信封 —— 与单桌同一套授权引导
      authRequired.value = true
      authMessage.value = e?.message || AUTH_HINT
      toast.warning(authMessage.value)
      return
    }
    toast.error(e?.message || '批量生成失败，请稍后重试')
  } finally {
    if (active()) downloading.value = false
  }
}
</script>

<template>
  <UiModal
    :model-value="modelValue"
    :title="batch ? '批量生成桌码' : `桌码 · ${table?.no || ''}`"
    size="lg"
    close-on-mask
    @update:model-value="emit('update:modelValue', $event)"
  >
    <!-- 未授权：先说清为什么不能生成（AC-03：置灰 + 引导，不出报错堆栈；文案取后端 3020 的 msg） -->
    <p v-if="unauthorized" class="qr__auth-tip">{{ authHint }}</p>

    <!-- ================= 单桌 ================= -->
    <div v-if="!batch && table" class="qr__single">
      <div class="qr__head">
        <span class="qr__no num">{{ table.no }}</span>
        <span class="qr__meta">{{ shopName ? `${table.zone} · ${shopName}` : table.zone }}</span>
      </div>

      <p v-if="table.qrReset" class="qr__stale">桌码已重置，旧物料作废，请重新生成下载</p>

      <div class="qr__preview">
        <img v-if="material.image" class="qr__img" :src="material.image" alt="小程序码" />
        <p v-else-if="material.loading" class="qr__loading">码图获取中…</p>
        <p v-else-if="material.error" class="qr__loading">码图未获取</p>
        <!-- 未授权（3020）：不出码图，更不出占位图 —— 只给授权引导 -->
        <p v-else-if="unauthorized" class="qr__loading">未授权，暂不生成码图</p>
        <template v-else>
          <!-- 占位伪 QR：只读 tokens 的 ink 色；不可扫描是刻意的（见组件头注释） -->
          <div class="qr__ph" v-html="previewSvg"></div>
          <span class="qr__ph-badge">非生产物料</span>
        </template>
        <!-- STUB 态：图内已自带标注，弹窗再留一道（占位物料不得伪装生产物料） -->
        <span v-if="material.image && stubSource" class="qr__ph-badge">非生产物料</span>
      </div>

      <!-- 桌号独立展示：不依赖码图内字样（单桌原始码图不含桌号） -->
      <p v-if="material.image" class="qr__no-cap">桌号 {{ material.tableNo || table.no }}</p>

      <!-- 失败：给出原因 + 重试入口（不白屏、不吞错） -->
      <div v-if="material.error" class="qr__failed">
        <p class="qr__error">{{ material.error }}</p>
        <UiButton variant="secondary" size="sm" :loading="material.loading" @click="loadMaterial">
          重新获取码图
        </UiButton>
      </div>

      <p v-if="material.image && stubSource" class="qr__ph-note">
        当前为平台占位码（非生产物料），不可扫码，请勿印刷张贴。
      </p>
      <p v-if="!material.image && !material.loading && !material.error && !unauthorized" class="qr__ph-note">
        调试占位码：小程序码生成接口未就绪 / 当前无微信环境，此图不可扫码，请勿印刷张贴。
      </p>
      <p v-if="sceneTooLong" class="qr__error">
        桌码串超长（{{ material.qrToken.length }} &gt; 32 字符，微信 scene 上限），无法生成小程序码，请联系平台缩短桌码生成规则。
      </p>
      <p class="qr__wm-note">
        下载图片自带桌号「{{ material.tableNo || table.no }}」水印{{ shopName ? '与门店名' : '' }}，印刷张贴后可直观识别是哪桌。
      </p>
    </div>

    <!-- ================= 批量 ================= -->
    <div v-else-if="batch" class="qr__batch">
      <p class="qr__label">选择区域（打包该区域全部桌台，默认全店）</p>
      <div class="qr__zones">
        <UiChip
          v-for="g in zoneGroups"
          :key="g.key"
          :selected="batchGroups.includes(g.key)"
          @click="toggleGroup(g.key)"
        >
          {{ g.name }}<template v-if="g.synthetic">（未配置区域）</template>
        </UiChip>
      </div>
      <!-- AD-02：合成组不是区域行，按区域打包寻址不到 —— 语义写明，不静默丢桌、不静默扩大为全店 -->
      <p v-if="ungroupedGroup" class="qr__note">
        「{{ ungroupedGroup.name }}」是未配置区域桌台的合成组，不是区域，不能按区域单独打包：<template v-if="wholeShop">当前为全店打包，已包含其中 {{ ungroupedCount }} 桌。</template><template v-else-if="ungroupedOnly">只勾选了这一组，无法打包 —— 请勾选真实区域，或全选区域按全店打包。</template><template v-else>按区域打包不含这 {{ ungroupedCount }} 桌（本次已排除）；如需包含请全选区域改为全店打包。</template>
      </p>
      <p class="qr__count">
        已选 {{ batchTables.length }} 桌 / 共 {{ tables.length }} 桌<template v-if="disabledCount">
          · 停用 {{ disabledCount }} 桌不生成</template><template v-if="staleCount">
          · 其中 {{ staleCount }} 桌已重置桌码（旧物料作废，以本次下载为准）</template>
      </p>
      <p v-if="batchResult" class="qr__ph-note">
        <template v-if="batchResult.manifest">
          已打包下载 zip：成功 {{ batchResult.manifest.okCount }} 张<template v-if="batchResult.manifest.failCount">
          · 失败 {{ batchResult.manifest.failCount }} 张</template><template v-if="batchResult.manifest.skipCount">
          · 跳过 {{ batchResult.manifest.skipCount }} 张</template>（失败/跳过明细见 zip 内 manifest.json）
        </template>
        <template v-else>
          已打包下载 {{ batchResult.count }} 张带桌号水印的码图（zip）
        </template>
      </p>
      <p class="qr__wm-note">每张码图自带桌号水印{{ shopName ? '与门店名' : '' }}；已停用桌台不参与生成。</p>
    </div>

    <template #footer>
      <template v-if="!batch && table">
        <!-- 重置桌码不依赖小程序授权（3020 只挡物料生成，且本弹窗入口本身受 account:manage 门禁），
             故不随授权态隐藏 —— 桌码泄露时仍可立即重置作废 -->
        <UiButton
          variant="secondary"
          size="md"
          :disabled="downloading"
          @click="confirmReset = true"
        >
          重置桌码
        </UiButton>
        <UiButton
          variant="primary"
          size="md"
          :aria-disabled="unauthorized || !!material.error"
          :loading="downloading"
          @click="downloadOne"
        >
          下载图片
        </UiButton>
      </template>
      <UiButton
        v-else
        variant="primary"
        size="md"
        :aria-disabled="unauthorized || ungroupedOnly"
        :loading="downloading"
        @click="downloadBatch"
      >
        打包下载 · {{ batchTables.length }} 桌
      </UiButton>
    </template>
  </UiModal>

  <!-- 重置桌码二次确认：不可逆 + 已印刷物料全部作废，必须写明后果 -->
  <ConfirmSheet
    v-model="confirmReset"
    :title="`确认重置 ${table?.no || ''} 的桌码？`"
    confirm-text="确认重置"
    consequence="重置后旧二维码扫码立即失效，已印刷张贴的物料全部作废，需重新生成下载。"
    :loading="resetting"
    @confirm="doReset"
    @cancel="confirmReset = false"
  >
    适用场景：桌码泄露（被拍照转发 / 复制贴他桌）或物料损毁需要换新码。
  </ConfirmSheet>
</template>

<style scoped>
/* 未授权引导：warning 四件套（与全局状态色约定一致，不写死色号之外的值） */
.qr__auth-tip {
  margin: 0 0 12px;
  padding: 8px 12px;
  border-left: 3px solid var(--warning);
  border-radius: var(--r-xs);
  background: var(--warning-bg);
  color: var(--warning-text);
  font-size: var(--fs-caption);
}

.qr__single,
.qr__batch {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.qr__head {
  display: flex;
  align-items: baseline;
  gap: 10px;
}
.qr__no {
  font-size: 32px;
  font-weight: 800;
  color: var(--n-900);
}
.qr__meta {
  font-size: var(--fs-caption);
  color: var(--n-600);
}

/* 已重置提示条（AC-04 弹窗内口径） */
.qr__stale {
  margin: 0;
  padding: 6px 10px;
  border-left: 3px solid var(--warning);
  border-radius: var(--r-xs);
  background: var(--warning-bg);
  color: var(--warning-text);
  font-size: var(--fs-caption);
}

.qr__preview {
  position: relative;
  align-self: center;
  width: 216px;
  height: 216px;
  margin: 4px 0;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--n-900); /* 占位 SVG 用 currentColor 画模块 */
}
.qr__img {
  width: 100%;
  height: 100%;
  object-fit: contain;
}
.qr__ph {
  width: 180px;
  height: 180px;
}
.qr__ph :deep(svg) {
  width: 100%;
  height: 100%;
  display: block;
}
.qr__ph-badge {
  position: absolute;
  right: -6px;
  top: -8px;
  padding: 2px 8px;
  border-radius: var(--r-pill);
  background: var(--warning);
  color: #fff;
  font-size: var(--fs-label);
  font-weight: 600;
}
.qr__loading {
  margin: 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}

/* 桌号独立展示（不依赖码图内字样） */
.qr__no-cap {
  margin: 0;
  text-align: center;
  font-size: var(--fs-caption);
  color: var(--n-600);
}

/* 失败态：错误原因 + 重试入口 */
.qr__failed {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
}

.qr__ph-note {
  margin: 0;
  font-size: var(--fs-caption);
  color: var(--warning-text);
}
.qr__error {
  margin: 0;
  padding: 6px 10px;
  border-left: 3px solid var(--danger);
  border-radius: var(--r-xs);
  background: var(--danger-bg);
  color: var(--danger-text);
  font-size: var(--fs-caption);
}
.qr__wm-note {
  margin: 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}

.qr__label {
  margin: 0 0 4px;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.qr__zones {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.qr__count {
  margin: 4px 0 0;
  font-size: var(--fs-body);
  color: var(--n-800);
}

/* AD-02：合成组（未分组）语义提示条 —— 说清「按区域打包不含未分组桌」，不静默丢桌 */
.qr__note {
  margin: 0;
  padding: 6px 10px;
  border-left: 3px solid var(--warning);
  border-radius: var(--r-xs);
  background: var(--warning-bg);
  color: var(--warning-text);
  font-size: var(--fs-caption);
}
</style>
