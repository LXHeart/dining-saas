<script setup>
/**
 * /home-block 首页区块配置（02 §2.4 + R5）
 * - 桌面 ≥1025：**三栏**（列表 240 + 编辑 flex-1 + 预览 320 sticky）
 * - 平板 769–1024：两栏（列表 + 编辑），预览走 Modal
 * - 手机：列表卡片（↑↓ 40×40 排序），编辑**下钻二级页** `/home-block/:id/edit`
 * - ★ 拖拽永远配 ↑↓ 按钮；↑↓ 常驻（触屏拿不到 focus）；手机端禁用拖拽
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRouter } from 'vue-router'
import { UiButton, UiCard, UiSwitch, UiTag, UiModal, ActionBar } from '@/components/ui/index.js'
import { ChevronDown, ChevronUp } from '@/icons.js'
import { useUiStore } from '@/stores/ui.js'
import { useToastStore } from '@/stores/toast.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { api } from '@/api/index.js'
import { createHomeBlockRevision, homeBlockSubmissionMatches } from '@/utils/homeBlockRevision.js'

const ui = useUiStore()
const router = useRouter()
const toast = useToastStore()
const shops = useShopContextStore(), active = useContextLifetime()
const error = ref(''), saving = ref(false)
const draftKey = `home-block-draft:v1:${shops.tenantId}:${shops.actorId}:${shops.selection.shopId}`

const blocks = ref([])
const loading = ref(true)
const dirty = ref(false)
const checking = ref(false), unresolved = ref(false)
const savedSubmission = ref(false)
const saveStatus = computed(() => {
  if (checking.value) return '正在核对提交版本的保存结果…'
  if (saving.value) return '正在保存提交版本…'
  if (unresolved.value) return '保存结果待核对，当前修改仍保留，请先核对保存结果。'
  if (dirty.value) return savedSubmission.value ? '已保存提交版本，当前仍有未保存修改。请再次保存。' : '当前有未保存修改。'
  return savedSubmission.value ? '当前修改已保存。' : '当前显示服务器已保存的配置。'
})
const revisions = createHomeBlockRevision(() => blocks.value.map(block => String(block.id)).sort().join(','), active)
let lastSubmission = null
const selectedId = ref(null)
const previewOpen = ref(false)
const showLeaveGuard = ref(false)

const isMobile = computed(() => ui.form === 'mobile')
/**
 * ★ R3 三栏密度开关（05 §D4-T2）
 * 1025 视口下三栏 = 240 + 16 + flex + 16 + 320，内容宽只有 803 → flex = **211px**，
 * 长表单在 211px 里不可用。三栏需要 `flex ≥ 320` → 视口 ≥ 1134 → **≥1140 才启用**。
 *
 * 这是**同一「桌面」档内的密度开关，不是新增第 4 个断点**：三档体系（≤768 /
 * 769–1024 / ≥1025）完全不变，1140px 只决定「桌面档内是三栏还是两栏」。
 * 因此这里用 `window.matchMedia` 在 JS 侧判定，CSS 侧用 `@media (min-width:1140px)`
 * 表达同一条件，两边保持一致。
 * ⚠ 判定依据是**视口宽度**（静态能力），不是 `@media (hover)` —— §0.4 A 类铁律。
 */
const THREE_COL_MIN = 1140
const threeCol = ref(false)
let mq = null
function syncThreeCol() {
  if (typeof window === 'undefined' || !window.matchMedia) return
  threeCol.value = window.matchMedia(`(min-width: ${THREE_COL_MIN}px)`).matches
}
onMounted(() => {
  syncThreeCol()
  if (typeof window !== 'undefined' && window.matchMedia) {
    mq = window.matchMedia(`(min-width: ${THREE_COL_MIN}px)`)
    mq.addEventListener('change', syncThreeCol)
  }
})
/** 常驻三栏预览（vs 平板/1025–1139 的 Modal 预览） */
const hasInlinePreview = computed(() => !isMobile.value && threeCol.value)
const selected = computed(() => blocks.value.find((b) => b.id === selectedId.value) || null)

onMounted(async () => {
  try {
    const rows = await api.homeBlock.list()
    if (!active()) return
    blocks.value = rows
    try {
      const saved = JSON.parse(localStorage.getItem(draftKey) || 'null')
      if (saved?.version === 1 && Array.isArray(saved.blocks) && saved.blocks.every(block => rows.some(row => String(row.id) === String(block.id)))) {
        blocks.value = saved.blocks; dirty.value = true
      }
    } catch { error.value = '本地草稿读取失败，当前显示服务器配置；请勿覆盖未恢复的草稿' }
    selectedId.value = blocks.value[0]?.id ?? null
  } catch (failure) { if (active()) error.value = failure.message || '区块加载失败' }
  finally { if (active()) loading.value = false }
})

function move(index, delta) {
  const list = [...blocks.value]
  const target = index + delta
  if (target < 0 || target >= list.length) return
  ;[list[index], list[target]] = [list[target], list[index]]
  list.forEach((b, i) => (b.seq = i + 1))
  blocks.value = list
  markEdited()
  toast.success(`${list[target].name} 已${delta < 0 ? '上移' : '下移'}到第 ${target + 1} 位`)
}

function persistDraft() { if (dirty.value) localStorage.setItem(draftKey, JSON.stringify({ version: 1, blocks: blocks.value })) }
function markEdited() { revisions.edited(); dirty.value = true }
watch([blocks, dirty], () => { if (active() && !loading.value) { try { persistDraft() } catch { error.value = '区块草稿保存失败，请勿离开' } } }, { deep: true, flush: 'sync' })
function canLeave() {
  if (saving.value || checking.value) return false
  if (!dirty.value) return true
  try { persistDraft(); return true } catch { error.value = '区块草稿保存失败，请勿离开'; return false }
}
const releaseSwitch = shops.registerSwitchGuard(() => {
  if (!canLeave()) return false
  return dirty.value ? '未提交的区块草稿已保存在原门店。确认切换门店？' : true
})
onBeforeUnmount(releaseSwitch)
onBeforeRouteLeave(canLeave)
function applySaved(submission) {
  const state = revisions.state(submission)
  if (state === 'stale') return
  unresolved.value = false
  savedSubmission.value = true
  if (state === 'newer') {
    try { persistDraft() } catch { error.value = '区块草稿保存失败，请勿离开' }
    toast.success('已保存提交版本，仍有新修改待保存')
    return
  }
  try { localStorage.removeItem(draftKey) } catch { error.value = '服务器已保存，本地草稿清理失败，请留在本页核对'; return }
  dirty.value = false
  toast.success('区块配置已保存')
}
async function saveOrder() {
  if (saving.value || checking.value || loading.value || !active()) return
  const submission = revisions.capture({ blocks: blocks.value })
  lastSubmission = submission
  saving.value = true
  error.value = ''
  try {
    await api.homeBlock.save(submission.payload)
    applySaved(submission)
  } catch (failure) { if (revisions.state(submission) !== 'stale') { unresolved.value = true; error.value = `${failure.message || '保存未完成'}；部分区块可能已保存，请核对结果。草稿仍保留。` } }
  finally { if (active()) saving.value = false }
}
async function checkSaved() {
  const submission = lastSubmission
  if (!submission || saving.value || checking.value || revisions.state(submission) === 'stale') return
  checking.value = true; error.value = ''
  try {
    const rows = await api.homeBlock.list()
    if (revisions.state(submission) === 'stale') return
    if (homeBlockSubmissionMatches(submission, rows)) applySaved(submission)
    else error.value = '服务器配置与本次提交不一致，草稿仍保留，请核对后重新保存'
  } catch (failure) { if (revisions.state(submission) !== 'stale') error.value = failure.message || '保存结果暂时无法核对，草稿仍保留' }
  finally { if (active()) checking.value = false }
}

function edit(block) {
  if (block.type === '菜品推荐' || isMobile.value) {
    if (dirty.value || saving.value || checking.value) { error.value = '请先保存当前列表配置，再进入区块内容编辑'; return }
    router.push(`/home-block/${encodeURIComponent(block.id)}/edit`)
    return
  }
  selectedId.value = block.id
}
function createRecommendation() {
  if (dirty.value || saving.value || checking.value) { error.value = '请先保存当前列表配置，再新建商品推荐'; return }
  router.push('/home-block/new')
}

onBeforeUnmount(() => {
  mq?.removeEventListener('change', syncThreeCol)
  mq = null
})

function toggleEnabled(block, next) {
  block.enabled = next
  markEdited()
}
</script>

<template>
  <div class="hb" :class="{ 'is-desktop': ui.form === 'desktop', 'is-3col': hasInlinePreview }">
    <p v-if="error" role="alert">{{ error }}</p>
    <UiButton v-if="unresolved" variant="secondary" :disabled="saving || checking" @click="checkSaved">{{ checking ? '正在核对…' : '核对保存结果' }}</UiButton>
    <!-- A 区块列表 -->
    <section class="hb__list">
      <p class="hb__count">共 {{ blocks.length }} 个区块</p>
      <UiButton variant="secondary" :disabled="loading || saving || checking" @click="createRecommendation">新建商品推荐</UiButton>
      <div v-for="(b, i) in blocks" :key="b.id" class="hb__item" :class="{ 'is-active': selectedId === b.id }">
        <div class="hb__sort">
          <button type="button" class="hb__arrow" :disabled="i === 0" aria-label="上移" @click="move(i, -1)">
            <ChevronUp :size="16" />
          </button>
          <span class="hb__no num">{{ i + 1 }}</span>
          <button
            type="button"
            class="hb__arrow"
            :disabled="i === blocks.length - 1"
            aria-label="下移"
            @click="move(i, 1)"
          >
            <ChevronDown :size="16" />
          </button>
        </div>

        <button type="button" class="hb__main" @click="edit(b)">
          <span class="hb__name">{{ b.name }}</span>
          <UiTag tone="neutral" size="sm">{{ b.type }}</UiTag>
          <span class="hb__items num">{{ b.items }} 项</span>
        </button>

        <UiSwitch
          v-if="b.type !== '菜品推荐'"
          :model-value="b.enabled"
          :label="`${b.name} 启用`"
          @update:model-value="toggleEnabled(b, $event)"
        />
        <UiTag v-else :tone="b.enabled ? 'success' : 'neutral'">{{ b.enabled ? '已启用' : '已停用' }}</UiTag>
        <UiButton v-if="!isMobile" variant="ghost" size="sm" @click="edit(b)">编辑</UiButton>
      </div>
    </section>

    <!-- B 编辑表单（平板 / 桌面内联；手机走二级页） -->
    <section v-if="!isMobile" class="hb__edit">
      <p v-if="selected && !loading" class="hb__save-status" role="status">{{ saveStatus }}</p>
      <UiCard v-if="selected?.type === '菜品推荐'">
        <template #header>{{ selected.name }}</template>
        <p class="hb__hint">商品推荐的标题、启用时间和具体菜品统一在内容编辑中预览、发布。</p>
        <UiButton variant="secondary" @click="edit(selected)">编辑推荐内容</UiButton>
      </UiCard>
      <UiCard v-else-if="selected">
        <template #header>{{ selected.name }}</template>
        <div class="hb__form">
          <label class="hb__field">
            <span>区块标题</span>
            <input class="hb__input" v-model="selected.name" @input="markEdited" />
          </label>
          <label class="hb__field">
            <span>区块类型</span>
            <input class="hb__input" :value="selected.type" readonly />
          </label>
        </div>
      </UiCard>
      <p v-else class="hb__hint">请选择左侧区块进行编辑</p>
    </section>

    <!-- C 预览：≥1140 常驻三栏 / 平板与 1025–1139 走 Modal / 手机二级页 -->
    <section v-if="hasInlinePreview" class="hb__preview">
      <div class="hb__phone">
        <div class="hb__phone-screen">
          <p class="hb__phone-title">区块顺序示意</p>
          <p class="hb__hint">商品图片与价格请进入推荐内容预览。</p>
          <div v-for="b in blocks.filter((x) => x.enabled)" :key="b.id" class="hb__phone-block">
            {{ b.name }}
          </div>
        </div>
      </div>
    </section>

    <div v-if="!hasInlinePreview" class="hb__preview-btn">
      <UiButton variant="secondary" size="md" @click="previewOpen = true">查看区块顺序</UiButton>
    </div>
    <UiModal v-model="previewOpen" title="区块顺序示意" size="md">
      <div class="hb__modal-preview">
        <div v-for="b in blocks.filter((x) => x.enabled)" :key="b.id" class="hb__phone-block">{{ b.name }}</div>
      </div>
    </UiModal>

    <!-- D 保存配置（手机吸底） -->
    <ActionBar v-if="isMobile" :show="dirty">
      <UiButton variant="primary" size="md" :disabled="saving || checking" @click="saveOrder">{{ saving ? '保存中…' : '保存配置' }}</UiButton>
    </ActionBar>
    <div v-else-if="dirty" class="hb__save">
      <UiButton variant="primary" size="md" :disabled="saving || checking" @click="saveOrder">{{ saving ? '保存中…' : '保存配置' }}</UiButton>
    </div>
  </div>
</template>

<style scoped>
.hb {
  display: flex;
  flex-direction: column;
  gap: 16px;
  overflow-wrap: anywhere;
}
/* 平板：列表 300 + 编辑 flex-1 */
@media (min-width: 769px) {
  .hb {
    display: grid;
    grid-template-columns: 300px minmax(0, 1fr);
    align-items: start;
    gap: 16px;
  }
  .hb__preview-btn {
    grid-column: 1 / -1;
  }
}
/* 桌面（≥1025）：默认两栏 240 / flex-1 —— 1025 视口下 flex 只有 211px，
   三栏不可用，所以**两栏是桌面的默认形态**，预览走 Modal */
/*
 * ★ R3 三栏密度开关（05 §D4-T2）：**同一桌面档内的密度开关，不是第 4 个断点**。
 *   三栏需要 flex ≥ 320 → 视口 ≥1134 → 取整 ≥1140。
 *   1025–1139 保持两栏（不退回手机二级页：平板宽度下二级页浪费太多横向空间）。
 *   与脚本侧的 matchMedia('(min-width: 1140px)') 是同一条件。
 */
@media (min-width: 1025px) {
  .hb {
    grid-template-columns: 240px minmax(0, 1fr);
  }
}
@media (min-width: 1140px) {
  .hb.is-3col {
    grid-template-columns: 240px minmax(0, 1fr) 320px;
  }
}

.hb__count {
  margin: 0 0 8px;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.hb__save-status {
  margin: 0 0 8px;
  color: var(--n-800);
  font-size: var(--fs-body-sm);
  line-height: 1.6;
}
.hb > [role="alert"] {
  grid-column: 1 / -1;
}
.hb > [role="alert"] + button {
  grid-column: 1 / -1;
  justify-self: start;
}

.hb__item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px;
  margin-bottom: 8px;
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
}
.hb__item.is-active {
  border-color: var(--brand-500);
  background: var(--brand-50);
}
.hb__sort {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  flex: none;
}
/*
 * ↑↓ 常驻可点（不只在 focus 时出现 —— 触屏拿不到 focus，§D4-M5）。
 * 尺寸按**设备形态**判定（§0.4 A 类）：手机 + 平板 44×44（触控下限），
 * 桌面 40×40。**不用 `@media (hover)` / `(pointer)`** —— iPad 外接鼠标后
 * 手指并不会变细，行高与触控尺寸不得跟着鼠标变（§D4-M2 裁定）。
 */
.hb__arrow {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--hb-arrow, 40px);
  height: var(--hb-arrow, 40px);
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  color: var(--n-700);
  cursor: pointer;
}
:global(.app-shell--mobile) .hb__arrow,
:global(.app-shell--tablet) .hb__arrow {
  --hb-arrow: 44px;
}
.hb__arrow:disabled {
  background: var(--ui-disabled-bg);
  border-color: var(--ui-disabled-border);
  color: var(--ui-disabled-text);
  cursor: not-allowed;
}
.hb__no {
  font-size: var(--fs-label);
  color: var(--n-600);
}
.hb__main {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 0;
  border: 0;
  background: transparent;
  text-align: left;
  cursor: pointer;
}
.hb__name {
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.hb__items {
  font-size: var(--fs-micro);
  color: var(--n-600);
}

/* In the sidebar, give the block details a row above the action controls. */
@media (min-width: 769px) {
  .hb__item {
    display: grid;
    grid-template-columns: auto auto minmax(0, 1fr);
    justify-items: start;
  }
  .hb__sort {
    grid-column: 1;
    grid-row: 1 / 3;
  }
  .hb__main {
    grid-column: 2 / -1;
    width: 100%;
    flex-wrap: wrap;
  }
  .hb__name {
    flex-basis: 100%;
  }
}

.hb__form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.hb__field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.hb__input {
  height: var(--h-control);
  padding: 0 12px;
  border: 1px solid var(--n-300);
  border-radius: var(--r-sm);
  background: var(--n-0);
  color: var(--n-800);
  font-size: var(--fs-body);
}
.hb__hint {
  margin: 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}

.hb__preview {
  position: sticky;
  top: calc(var(--topbar-h) + 16px);
}
.hb__phone {
  width: 100%;
  max-width: 320px;
  padding: 8px;
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
  background: var(--card-bg);
}
.hb__phone-screen {
  min-height: 420px;
  padding: 8px;
  border-radius: var(--r-md);
  background: var(--n-50);
}
.hb__phone-title {
  margin: 0 0 8px;
  font-size: var(--fs-caption);
  color: var(--n-600);
  text-align: center;
}
.hb__phone-block {
  margin-bottom: 6px;
  padding: 10px;
  /* The preview dialog is teleported outside .hb. */
  overflow-wrap: anywhere;
  border-radius: var(--r-sm);
  background: var(--n-0);
  font-size: var(--fs-body-sm);
  color: var(--n-800);
}
.hb__modal-preview {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.hb__save {
  grid-column: 1 / -1;
  display: flex;
  justify-content: flex-end;
}
</style>
