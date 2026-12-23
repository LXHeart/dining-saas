<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { api, USE_MOCK } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { UiButton, DataView, UiEmpty, UiInput, UiModal, UiSelect, UiSkeleton } from '@/components/ui/index.js'
import { buildCouponEditorPayload, canEditCouponBenefits, classifyCouponCreateFailure, clearCouponIntent, couponBenefitsChanged, couponTemplateDraftIssues, couponTemplateReadinessIssues, epochToShanghaiLocalDateTime, normalizeCouponTemplateForEditor, normalizeLocalDateTime, readCouponIntent, saveCouponIntent } from '@/api/coupon.js'
import { operationKey } from '@/utils/fundsOperation.js'

const permission = usePermissionStore()
const canView = computed(() => permission.can('report:view'))
const canManage = computed(() => !USE_MOCK && permission.can('account:manage'))
const rows = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = 20
const loading = ref(false)
const loaded = ref(false)
const error = ref('')
const query = reactive({ name: '', type: '', status: '' })
const editorOpen = ref(false)
const saving = ref(false)
const formError = ref('')
const editing = ref(null)
const pendingIntent = ref(null)
const pendingStorageError = ref('')
const pendingAbandonConfirm = ref(false)
const pendingStatus = ref('')
const draft = reactive(blankForm())

function currentIdentity() {
  const merchantId = String(permission.user?.merchantId || '')
  const userId = String(permission.user?.id || '')
  return merchantId && userId ? `${merchantId}:${userId}` : ''
}

function pendingStorageKey() {
  const identity = currentIdentity()
  return identity ? `dining_coupon_template_create:${encodeURIComponent(identity)}` : ''
}

function readPendingIntent() {
  const key = pendingStorageKey()
  if (!key) { pendingIntent.value = null; pendingStorageError.value = ''; return }
  try {
    const entry = readCouponIntent(localStorage, key)
    if (!entry) { pendingIntent.value = null; pendingStorageError.value = ''; return }
    pendingIntent.value = { ...entry, storageKey: key, identity: currentIdentity() }
    pendingStorageError.value = ''
  } catch (cause) {
    pendingIntent.value = null
    pendingStorageError.value = `本机保存的券模板请求记录无法读取，已停止新建以避免更换幂等键：${cause?.message || '存储不可用'}`
  }
}

function savePendingIntent(intent) {
  const key = intent.storageKey || pendingStorageKey()
  if (!key) throw new Error('当前账号身份未确认，不能创建券模板请求')
  if (intent.identity && intent.identity !== currentIdentity()) throw new Error('当前账号与原请求创建账号不同，已拒绝重放')
  saveCouponIntent(localStorage, key, intent)
  pendingIntent.value = intent
  pendingStatus.value = '原创建请求已保存；重试将使用同一请求内容和幂等键。'
}

function clearPendingIntent(intent = pendingIntent.value) {
  const key = intent?.storageKey || pendingStorageKey()
  try { if (key) clearCouponIntent(localStorage, key) }
  catch (cause) {
    pendingStorageError.value = `本机原请求保护未能解除，请检查浏览器会话存储：${cause?.message || '存储不可用'}`
    pendingStatus.value = '原请求记录仍保留，尚不能安全创建新模板。'
    return false
  }
  pendingIntent.value = null
  pendingAbandonConfirm.value = false
  pendingStatus.value = ''
  pendingStorageError.value = ''
  return true
}

function resumePendingIntent() {
  if (!pendingIntent.value || !canManage.value) return
  editing.value = null
  formError.value = ''
  pendingStatus.value = '原请求尚未核实。仅可按原内容和原幂等键重试，不能编辑后另建。'
  Object.assign(draft, blankForm(), pendingIntent.value.payload)
  editorOpen.value = true
}

function requestAbandonPending() {
  if (!pendingIntent.value && !pendingStorageError.value) return
  pendingAbandonConfirm.value = true
}

function confirmAbandonPending() {
  if (!clearPendingIntent()) return
  editorOpen.value = false
  editing.value = null
}

const typeOptions = [
  { value: '', label: '全部类型' },
  { value: 1, label: '折扣券' },
  { value: 2, label: '代金券' },
  { value: 3, label: '兑换券' },
]
const statusOptions = [
  { value: '', label: '全部状态' },
  { value: 1, label: '启用' },
  { value: 0, label: '草稿 / 停用' },
]
const formTypeOptions = typeOptions.slice(1)
const scopeOptions = [
  { value: 1, label: '全部商品' },
  { value: 2, label: '指定菜品' },
  { value: 3, label: '指定分类' },
  { value: 4, label: '指定菜品除外' },
]
const validOptions = [
  { value: 1, label: '固定有效区间' },
  { value: 2, label: '领取后 N 天' },
]
const columns = [
  { key: 'name', label: '券模板', width: '21%', p0: true, title: true },
  { key: 'typeLabel', label: '类型', width: '10%', p0: true },
  { key: 'benefit', label: '优惠规则', width: '19%', p1: true },
  { key: 'validity', label: '有效期', width: '21%', p1: true },
  { key: 'issuedQuantity', label: '已发放', width: '9%', align: 'right', numeric: true, p0: true },
  { key: 'quantity', label: '发放总量', width: '10%', align: 'right', numeric: true },
  { key: 'statusLabel', label: '状态', width: '10%', p0: true, tone: row => Number(row.status) === 1 ? 'success' : 'neutral' },
  { key: 'actions', label: '操作', width: '9%', align: 'right' },
]
function isMissingChoice(value, field = '') {
  if (value == null || value === '') return true
  const number = Number(value)
  return ['type', 'scopeType', 'validType'].includes(field) ? number === 0 || number === -1 : number === -1
}
function isMissingAmount(value, field = '') { return value == null || value === '' || Number(value) === -1 }
function displayedScope(row) { return [2, 3, 4].includes(Number(row.scopeType)) ? ({ 2: '指定菜品', 3: '指定分类', 4: '指定菜品除外' }[Number(row.scopeType)]) : Number(row.scopeType) === 1 ? '全部商品' : '范围待配置' }
function displayedValidity(row) { return Number(row.validType) === 2 && Number(row.validDays) > 0 ? `领取后 ${row.validDays} 天` : Number(row.validType) === 1 && row.startAt != null && row.endAt != null ? validityText(row) : '有效期待配置' }
const pages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const formIssued = computed(() => Number(editing.value?.issuedQuantity || 0))
const benefitLocked = computed(() => !!editing.value && !canEditCouponBenefits(editing.value))
const readiness = computed(() => readinessIssues(draft))
const draftIssues = computed(() => couponTemplateDraftIssues(draft))
const readyToEnable = computed(() => readiness.value.length === 0)

function blankForm() {
  return {
    name: '', type: '', faceValue: '', thresholdAmount: '', maxDiscount: '',
    scopeType: '', scopeIdsJson: '', excludeCombo: '', validType: '', validDays: '',
    startAt: '', endAt: '', receiveLimit: '', totalQuantity: '', stackable: '', status: 0,
  }
}

function readinessIssues(value) {
  return couponTemplateReadinessIssues(value, formIssued.value)
}

function validLocalDateTime(value) {
  try { normalizeLocalDateTime(value); return true } catch { return false }
}

function toLocalDateTime(value) {
  if (!value) return ''
  const raw = String(value)
  if (validLocalDateTime(raw)) return raw.slice(0, 19)
  if (/^\d+$/.test(raw)) return epochToShanghaiLocalDateTime(raw)
  return ''
}

function centsText(value) {
  if (value == null || value === '') return '—'
  const number = Number(value)
  return Number.isFinite(number) ? `¥${(number / 100).toFixed(2)}` : '—'
}

function benefitText(row) {
  if (isMissingChoice(row.type, 'type') || isMissingAmount(row.faceValue, 'faceValue')) return '优惠待配置'
  if (Number(row.type) === 1) return `${row.faceValue} 折${row.maxDiscount == null ? '' : ` · 封顶 ${centsText(row.maxDiscount)}`}`
  if (Number(row.type) === 2) return `减 ${centsText(row.faceValue)}`
  if (Number(row.type) === 3) return `兑换 · 价值 ${centsText(row.faceValue)}`
  return '权益待配置'
}

function validityText(row) {
  if (Number(row.validType) === 2) return Number(row.validDays) > 0 ? `领取后 ${row.validDays} 天` : '领取后天数待配置'
  const start = toLocalDateTime(row.startAt)
  const end = toLocalDateTime(row.endAt)
  return start && end ? `${start.replace('T', ' ')} 至 ${end.replace('T', ' ')}` : '固定区间待配置'
}

function tableRows() {
  return rows.value.map(row => ({
    ...row,
    id: String(row.id),
    benefit: `${benefitText(row)} · 门槛 ${isMissingAmount(row.thresholdAmount, 'thresholdAmount') ? '待配置' : centsText(row.thresholdAmount)}`,
    validity: displayedValidity(row),
    typeLabel: ({ 1: '折扣券', 2: '代金券', 3: '兑换券' }[Number(row.type)] || '类型待配置'),
    statusLabel: Number(row.status) === 1 ? '启用' : '草稿 / 停用',
    quantity: Number(row.totalQuantity) === 0 ? '不限' : (isMissingAmount(row.totalQuantity, 'totalQuantity') ? '待配置' : row.totalQuantity),
  }))
}

const visibleRows = computed(tableRows)

async function load(nextPage = page.value) {
  if (!canView.value) return
  loading.value = true
  error.value = ''
  try {
    const result = await api.coupon.list({
      page: nextPage,
      pageSize,
      name: query.name.trim() || undefined,
      type: query.type === '' ? undefined : query.type,
      status: query.status === '' ? undefined : query.status,
    })
    rows.value = Array.isArray(result?.records) ? result.records : []
    total.value = Number(result.total || 0)
    page.value = Number(result.page || nextPage)
    loaded.value = true
  } catch (cause) {
    error.value = cause?.message || '券模板读取失败，请重试。'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  load(1)
}

function changePage(nextPage) {
  if (nextPage < 1 || nextPage > pages.value || loading.value) return
  load(nextPage)
}

function resetDraft() {
  Object.assign(draft, blankForm())
}

function openCreate() {
  if (!canManage.value) return
  if (pendingIntent.value || pendingStorageError.value) {
    pendingStatus.value = '存在待核对的新建请求；请先继续原请求，或核实并明确放弃原请求后再创建。'
    return
  }
  editing.value = null
  formError.value = ''
  resetDraft()
  editorOpen.value = true
}

function openEdit(row) {
  if (!canManage.value) return
  editing.value = { ...row }
  formError.value = ''
  const normalized = normalizeCouponTemplateForEditor(row)
  Object.assign(draft, {
    ...blankForm(),
    name: row.name ?? '', type: normalized.type, faceValue: normalized.faceValue,
    thresholdAmount: normalized.thresholdAmount, maxDiscount: normalized.maxDiscount,
    scopeType: normalized.scopeType,
    scopeIdsJson: row.scopeIdsJson ?? '', excludeCombo: normalized.excludeCombo,
    validType: normalized.validType, validDays: normalized.validDays,
    startAt: toLocalDateTime(row.startAt), endAt: toLocalDateTime(row.endAt),
    receiveLimit: normalized.receiveLimit, totalQuantity: normalized.totalQuantity,
    stackable: normalized.stackable, status: row.status ?? 0,
  })
  editorOpen.value = true
}

async function save() {
  if (!canManage.value || saving.value) return
  formError.value = ''
  const outgoing = buildCouponEditorPayload(draft)
  const issues = readinessIssues(draft)
  if (Number(outgoing.status) === 1 && issues.length) {
    formError.value = `启用前请补齐：${issues.join('；')}`
    return
  }
  if (Number(outgoing.status) === 0 && draftIssues.value.length) {
    formError.value = `请修正已填写的草稿字段：${draftIssues.value.join('；')}`
    return
  }
  if (!String(outgoing.name || '').trim()) {
    formError.value = '请填写券模板名称，便于后续识别。'
    return
  }
  if (benefitLocked.value && couponBenefitsChanged(editing.value, outgoing)) {
    formError.value = '该模板已发放，优惠权益、范围和有效期不能修改。可调整名称、状态和发放总量。'
    return
  }
  if (Number(outgoing.totalQuantity) < formIssued.value) {
    formError.value = `发放总量不能低于已发放的 ${formIssued.value} 张。`
    return
  }

  saving.value = true
  const created = !editing.value
  let createdIntentThisAttempt = false
  try {
    if (editing.value && benefitLocked.value) {
      // Only server-allowed non-benefit fields are sent for an issued template.
      const update = { name: outgoing.name, status: outgoing.status }
      if (outgoing.totalQuantity !== undefined) update.totalQuantity = outgoing.totalQuantity
      await api.coupon.update(editing.value.id, update)
    } else if (editing.value) await api.coupon.update(editing.value.id, outgoing)
    else {
      let intent = pendingIntent.value
      if (intent) {
        if (JSON.stringify(canonicalizeCouponPayload(outgoing)) !== JSON.stringify(canonicalizeCouponPayload(intent.payload))) {
          throw new Error('待核对请求内容与原请求不同，已拒绝提交。请恢复原请求，或先明确放弃原请求。')
        }
      } else {
        if (pendingStorageError.value) throw new Error(pendingStorageError.value)
        intent = { requestId: operationKey('coupon-template'), payload: outgoing, storageKey: pendingStorageKey(), identity: currentIdentity() }
        savePendingIntent(intent)
        createdIntentThisAttempt = true
      }
      // Persist idempotency key and immutable body before crossing the network boundary.
      savePendingIntent(intent)
      await api.coupon.create(intent.payload, intent.requestId)
      if (!clearPendingIntent(intent)) throw new Error('服务端已回成功，但本机原请求记录无法清除；请刷新列表核对，不要创建新模板。')
    }
    editorOpen.value = false
    await load(created ? 1 : page.value)
  } catch (cause) {
    formError.value = cause?.message || '保存失败，请检查后重试。'
    if (created && pendingIntent.value) {
      if (classifyCouponCreateFailure(cause, { firstAttempt: createdIntentThisAttempt }) === 'REJECTED') {
        pendingStatus.value = '服务端已明确拒绝本次请求；可以修正内容后重新提交。'
        clearPendingIntent(pendingIntent.value)
      } else pendingStatus.value = '服务端尚未确认结果；原内容和幂等键已保留。请按原请求重试，或核实原记录后明确放弃。'
    }
  } finally {
    saving.value = false
  }
}

function canonicalizeCouponPayload(value) {
  if (Array.isArray(value)) return value.map(canonicalizeCouponPayload)
  if (!value || typeof value !== 'object') return value
  return Object.fromEntries(Object.keys(value).sort().map(key => [key, canonicalizeCouponPayload(value[key])]))
}

watch(() => permission.codes, () => { if (canView.value && !loaded.value) load(1) }, { deep: true })
watch(currentIdentity, () => readPendingIntent())
onMounted(() => { readPendingIntent(); if (canView.value) load(1) })
</script>

<template>
  <main class="coupon-page">
    <header class="coupon-head">
      <div class="coupon-heading">
        <p class="coupon-eyebrow">会员与营销 · 券模板</p>
        <h1>优惠券</h1>
        <p class="coupon-intro">维护券的优惠规则、适用范围与有效期。发放预览与批次处理暂未接入本页。</p>
      </div>
      <UiButton v-if="canManage" variant="primary" :disabled="loading" @click="openCreate">新建券模板</UiButton>
    </header>

    <section v-if="pendingIntent || pendingStorageError || pendingStatus" class="coupon-pending" role="status">
      <div>
        <strong>{{ pendingStorageError ? '本机请求记录需要处理' : '有一条券模板请求待核对' }}</strong>
        <p>{{ pendingStorageError || pendingStatus || '请求结果未知。为避免重复创建，系统保留原内容和幂等键。' }}</p>
        <small v-if="pendingIntent">模板：{{ pendingIntent.payload.name }} · 原请求号 {{ pendingIntent.requestId }}</small>
      </div>
      <div class="coupon-pending__actions">
        <UiButton v-if="pendingIntent && canManage" variant="secondary" @click="resumePendingIntent">继续原请求</UiButton>
        <UiButton v-if="pendingIntent || pendingStorageError" variant="ghost" @click="requestAbandonPending">明确放弃</UiButton>
      </div>
    </section>
    <UiModal v-model="pendingAbandonConfirm" title="放弃待核对的创建请求" size="md" :destructive="true">
      <p>原请求结果可能未知。放弃后，本页才允许创建新请求；如果原请求已成功，继续创建可能形成另一张模板。请先在后端或审计记录核实原模板，确认要解除本机保护。</p>
      <template #footer>
        <UiButton variant="secondary" @click="pendingAbandonConfirm = false">继续保留</UiButton>
        <UiButton variant="danger" @click="confirmAbandonPending">我已核实并放弃原请求</UiButton>
      </template>
    </UiModal>

    <section v-if="!canView" class="coupon-blocked" role="alert">
      <UiEmpty kind="error" title="没有查看券模板的权限" description="请联系拥有报表查看或账号管理权限的人员。" illustration="none" />
    </section>
    <template v-else>
      <section class="coupon-filters" aria-label="券模板筛选">
        <UiInput v-model="query.name" label="关键词" placeholder="搜索券名称" search @keydown.enter="applyFilters" />
        <UiSelect v-model="query.type" label="券类型" :options="typeOptions" />
        <UiSelect v-model="query.status" label="状态" :options="statusOptions" />
        <div class="coupon-filter-actions">
          <UiButton variant="secondary" :disabled="loading" @click="applyFilters">查询</UiButton>
          <UiButton variant="ghost" :disabled="loading" @click="query.name = ''; query.type = ''; query.status = ''; applyFilters()">清除</UiButton>
        </div>
      </section>

      <section class="coupon-list" aria-label="券模板列表" :aria-busy="loading">
        <div class="coupon-list__topline">
          <div>
            <h2>券模板</h2>
            <p>共 {{ total }} 个模板 · 第 {{ page }} / {{ pages }} 页</p>
          </div>
          <UiButton variant="secondary" :disabled="loading" @click="load()">{{ loading ? '读取中…' : '刷新' }}</UiButton>
        </div>

        <div v-if="loading && !loaded" class="coupon-skeleton" aria-label="正在读取券模板">
          <UiSkeleton variant="table" :count="6" />
        </div>
        <UiEmpty v-else-if="error" kind="error" :title="error" description="保留当前筛选条件，重试读取此页。" illustration="none">
          <template #action><UiButton variant="secondary" @click="load()">重试读取</UiButton></template>
        </UiEmpty>
        <UiEmpty v-else-if="!visibleRows.length" title="没有符合条件的券模板" description="可以调整筛选条件；商业规则尚未完整时，可保存已确认字段并稍后补齐。" illustration="none">
          <template #action><UiButton v-if="canManage" variant="secondary" @click="openCreate">新建草稿</UiButton></template>
        </UiEmpty>
        <DataView v-else :columns="columns" :rows="visibleRows" row-key="id" :loading="loading" empty-title="当前页没有模板" empty-desc="调整筛选条件或查看其他页。">
          <template #title="{ row }">
            <div class="coupon-name-cell"><strong>{{ row.name || '未命名模板' }}</strong><small>编号 {{ row.id }}</small></div>
          </template>
          <template #cell-benefit="{ row }">
            <span>{{ row.benefit }}</span><small class="coupon-subline">{{ displayedScope(row) }}</small>
          </template>
          <template #cell-validity="{ row }">
            <span>{{ row.validity }}</span><small v-if="row.validType === 2" class="coupon-subline">每人限领 {{ row.receiveLimit ?? '待配置' }} 张</small>
          </template>
          <template #cell-issuedQuantity="{ row }"><span class="coupon-count">{{ row.issuedQuantity ?? 0 }}</span></template>
          <template #cell-quantity="{ row }"><span class="coupon-count">{{ row.quantity }}</span></template>
          <template #actions="{ row }">
            <UiButton v-if="canManage" variant="ghost" size="sm" @click="openEdit(row)">编辑</UiButton>
            <span v-else class="coupon-readonly">只读</span>
          </template>
        </DataView>

        <footer class="coupon-pager" aria-label="券模板分页">
          <span>第 {{ page }} 页 · {{ total }} 个模板</span>
          <div>
            <UiButton variant="secondary" size="sm" :disabled="loading || page <= 1" @click="changePage(page - 1)">上一页</UiButton>
            <UiButton variant="secondary" size="sm" :disabled="loading || page >= pages" @click="changePage(page + 1)">下一页</UiButton>
          </div>
        </footer>
      </section>

      <aside class="coupon-scope-note" role="note">
        <strong>当前页面只维护券模板</strong>
        <span>保存不等于发放。模板发放范围预览、预算确认和批次结果将在接口契约齐备后接入。</span>
      </aside>
    </template>

    <UiModal v-model="editorOpen" :title="editing ? '编辑券模板' : (pendingIntent?.payload?.status === 1 ? '继续原启用请求' : '新建券模板')" size="lg" :loading="saving" :error="formError">
      <form class="coupon-form" @submit.prevent="save">
        <section class="coupon-form-section">
          <div class="coupon-form-section__head"><h3>基础信息</h3><p>未完整配置的模板保持停用；只有补齐必要规则后才能启用。</p></div>
          <UiInput v-model="draft.name" label="券名称" placeholder="例如：周末到店礼" :maxlength="128" :disabled="!!pendingIntent" />
          <div class="coupon-form-grid">
            <UiSelect v-model="draft.type" label="券类型" placeholder="请选择券类型" :options="formTypeOptions" :disabled="benefitLocked || !!pendingIntent" />
            <UiSelect v-model="draft.status" label="当前状态" :options="[{ value: 0, label: '草稿 / 停用' }, { value: 1, label: '启用' } ]" :disabled="!!pendingIntent" />
          </div>
        </section>

        <section class="coupon-form-section">
          <div class="coupon-form-section__head"><h3>优惠规则</h3><p>草稿可先记录已确认字段；金额按人民币分填写，折扣券填写实付百分比，例如 85 表示八五折。</p></div>
          <div class="coupon-form-grid">
            <UiInput v-model="draft.faceValue" :label="Number(draft.type) === 1 ? '实付折扣百分比' : Number(draft.type) === 3 ? '兑换价值（分）' : '优惠金额（分）'" inputmode="numeric" placeholder="请填写，不预设金额" :disabled="benefitLocked || !!pendingIntent" />
            <UiInput v-model="draft.thresholdAmount" label="使用门槛（分）" inputmode="numeric" placeholder="0 表示无门槛" :disabled="benefitLocked || !!pendingIntent" />
            <UiInput v-if="Number(draft.type) === 1" v-model="draft.maxDiscount" label="折扣封顶（分，可留空）" inputmode="numeric" placeholder="不设封顶" :disabled="benefitLocked || !!pendingIntent" />
            <UiInput v-model="draft.totalQuantity" label="发放总量（0 表示不限）" inputmode="numeric" placeholder="配置总量" :disabled="!!pendingIntent" />
            <UiInput v-model="draft.receiveLimit" label="每人限领" inputmode="numeric" placeholder="配置每人数量" :disabled="benefitLocked || !!pendingIntent" />
          </div>
          <div class="coupon-form-grid">
            <UiSelect v-model="draft.scopeType" label="适用范围" :options="scopeOptions" :disabled="benefitLocked || !!pendingIntent" />
            <UiInput v-if="Number(draft.scopeType) !== 1" v-model="draft.scopeIdsJson" label="菜品 / 分类 ID（JSON 数组）" placeholder='例如：["1001","1002"]' :disabled="benefitLocked || !!pendingIntent" />
            <UiSelect v-model="draft.excludeCombo" label="套餐规则" :options="[{ value: 1, label: '套餐不可用券' }, { value: 0, label: '允许适用套餐' }]" :disabled="benefitLocked || !!pendingIntent" />
            <UiSelect v-model="draft.stackable" label="叠加规则" :options="[{ value: 0, label: '每单最多使用一张' }, { value: 1, label: '按已确认规则可叠加' }]" :disabled="benefitLocked || !!pendingIntent" />
          </div>
        </section>

        <section class="coupon-form-section">
          <div class="coupon-form-section__head"><h3>有效期</h3><p>时间按门店业务本地时间输入，提交为 LocalDateTime。</p></div>
          <UiSelect v-model="draft.validType" label="有效期方式" placeholder="请选择有效期方式" :options="validOptions" :disabled="benefitLocked || !!pendingIntent" />
          <div v-if="Number(draft.validType) === 1" class="coupon-form-grid">
            <UiInput v-model="draft.startAt" type="datetime-local" label="开始时间" :disabled="benefitLocked || !!pendingIntent" />
            <UiInput v-model="draft.endAt" type="datetime-local" label="结束时间" :disabled="benefitLocked || !!pendingIntent" />
          </div>
          <UiInput v-else-if="Number(draft.validType) === 2" v-model="draft.validDays" label="领取后有效天数" inputmode="numeric" placeholder="填写天数" :disabled="benefitLocked || !!pendingIntent" />
        </section>

        <div v-if="benefitLocked" class="coupon-locked-note" role="note">
          已发放 {{ formIssued }} 张。为保护已领取优惠，优惠内容、适用范围和有效期已锁定；只能调整名称、状态与发放总量，总量不能低于已发放量。
        </div>
        <div v-if="draft.status === 0 && draftIssues.length" class="coupon-ready-note" role="alert">
          已填草稿字段需要修正：{{ draftIssues.join('；') }}。
        </div>
        <div v-if="Number(draft.status) === 1 && !readyToEnable" class="coupon-ready-note" role="status">
          参数尚未齐备，暂不能启用：{{ readiness.join('；') }}。可先切回草稿保存。
        </div>
      </form>
      <template #footer>
        <UiButton variant="secondary" :disabled="saving" @click="editorOpen = false">关闭</UiButton>
        <UiButton variant="primary" :loading="saving" :disabled="!canManage" @click="save">{{ saving ? '保存中…' : (pendingIntent ? '按原请求重试' : (editing ? '保存修改' : '保存券模板')) }}</UiButton>
      </template>
    </UiModal>
  </main>
</template>

<style scoped>
.coupon-page { min-height:100%; padding:24px 32px 40px; color:var(--n-800); }
.coupon-head { display:flex; align-items:flex-end; justify-content:space-between; gap:20px; margin-bottom:24px; }
.coupon-heading { min-width:0; }
.coupon-eyebrow { margin:0 0 6px; color:var(--brand-700); font-size:var(--fs-caption); font-weight:600; letter-spacing:.04em; }
.coupon-head h1 { margin:0; color:var(--n-900); font-size:var(--fs-title-page); line-height:1.35; font-weight:700; }
.coupon-intro { max-width:680px; margin:8px 0 0; color:var(--n-600); font-size:var(--fs-body-sm); line-height:1.55; }
.coupon-filters,.coupon-list { padding:20px; background:var(--card-bg); border:1px solid var(--border); border-radius:var(--r-md); box-shadow:var(--sh-xs); }
.coupon-filters { display:grid; grid-template-columns:minmax(220px,1.5fr) minmax(160px,.8fr) minmax(170px,.8fr) auto; align-items:end; gap:16px; margin-bottom:20px; }
.coupon-filter-actions { display:flex; align-items:center; gap:8px; }
.coupon-list__topline { display:flex; justify-content:space-between; align-items:center; gap:16px; margin-bottom:16px; }
.coupon-list__topline h2 { margin:0; color:var(--n-900); font-size:var(--fs-title-section); }
.coupon-list__topline p { margin:4px 0 0; color:var(--n-600); font-size:var(--fs-caption); }
.coupon-name-cell { display:flex; flex-direction:column; gap:4px; min-width:0; }
.coupon-name-cell strong { color:var(--n-900); font-size:var(--fs-body); font-weight:600; overflow-wrap:anywhere; }
.coupon-name-cell small,.coupon-subline { display:block; margin-top:4px; color:var(--n-600); font-size:var(--fs-micro); line-height:1.5; overflow-wrap:anywhere; }
.coupon-count { font-variant-numeric:tabular-nums; color:var(--n-800); }
.coupon-readonly { color:var(--n-600); font-size:var(--fs-caption); }
.coupon-pager { display:flex; justify-content:space-between; align-items:center; gap:16px; padding-top:16px; color:var(--n-600); font-size:var(--fs-caption); }
.coupon-pager>div { display:flex; gap:8px; }
.coupon-scope-note { display:flex; flex-wrap:wrap; gap:8px 14px; padding:14px 16px; margin-top:16px; border:1px dashed var(--brand-500); border-radius:var(--r-sm); background:var(--card-bg); color:var(--n-700); font-size:var(--fs-caption); line-height:1.55; position:relative; }
.coupon-scope-note::before,.coupon-scope-note::after { content:""; position:absolute; top:50%; width:14px; height:14px; margin-top:-7px; border-radius:50%; background:var(--page-bg); border:1px solid var(--border); }
.coupon-scope-note::before { left:-8px; border-left:0; }
.coupon-scope-note::after { right:-8px; border-right:0; }
.coupon-scope-note strong { color:var(--n-900); }
.coupon-blocked { padding:24px; border:1px solid var(--border); border-radius:var(--r-md); background:var(--card-bg); }
.coupon-pending { display:flex; align-items:center; justify-content:space-between; gap:20px; padding:16px 18px; margin:-8px 0 20px; border:1px solid var(--warning-border); border-left:4px solid var(--warning); border-radius:var(--r-sm); background:var(--warning-bg); color:var(--warning-text); }
.coupon-pending strong { color:var(--n-900); }
.coupon-pending p { margin:5px 0; line-height:1.5; }
.coupon-pending small { color:var(--n-700); overflow-wrap:anywhere; }
.coupon-pending__actions { display:flex; flex:none; gap:8px; }
.coupon-form { display:flex; flex-direction:column; gap:22px; overflow:auto; }
.coupon-form-section { display:grid; grid-template-columns:1fr; gap:14px; }
.coupon-form-section__head { border-bottom:1px solid var(--divider); padding-bottom:10px; }
.coupon-form-section__head h3 { margin:0; color:var(--n-900); font-size:var(--fs-title-card); }
.coupon-form-section__head p { margin:4px 0 0; color:var(--n-600); font-size:var(--fs-caption); line-height:1.5; }
.coupon-form-grid { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:14px; align-items:start; }
.coupon-locked-note,.coupon-ready-note { padding:12px 14px; border-radius:var(--r-sm); font-size:var(--fs-caption); line-height:1.55; }
.coupon-locked-note { background:var(--warning-bg); border:1px solid var(--warning-border); color:var(--warning-text); }
.coupon-ready-note { background:var(--warning-bg); border:1px solid var(--warning-border); color:var(--warning-text); }
.coupon-skeleton { min-height:260px; }

@media (max-width:1024px) {
  .coupon-page { padding:20px 24px 32px; }
  .coupon-filters { grid-template-columns:repeat(2,minmax(0,1fr)); }
  .coupon-filter-actions { justify-content:flex-end; }
}
@media (max-width:640px) {
  .coupon-page { padding:16px 16px 28px; }
  .coupon-head { align-items:flex-start; flex-direction:column; margin-bottom:18px; }
  .coupon-head> :deep(.ui-btn) { width:100%; }
  .coupon-pending { align-items:stretch; flex-direction:column; }
  .coupon-pending__actions { flex-wrap:wrap; }
  .coupon-filters { grid-template-columns:1fr; gap:12px; padding:16px; }
  .coupon-filter-actions { justify-content:stretch; }
  .coupon-filter-actions :deep(.ui-btn) { flex:1; }
  .coupon-list { padding:16px 12px; }
  .coupon-list__topline { align-items:flex-start; }
  .coupon-pager { align-items:flex-start; flex-direction:column; }
  .coupon-pager>div { width:100%; }
  .coupon-pager :deep(.ui-btn) { flex:1; }
  .coupon-form-grid { grid-template-columns:1fr; }
}
</style>
