<script setup>
/**
 * /home-block/:id/edit —— 手机下的钻二级页（02 §2.4）
 * 为什么手机走二级页而不是抽屉：表单字段多，抽屉 85vh 装不下且会被软键盘挤压。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { UiButton, UiCard, UiInput, UiSwitch, ActionBar } from '@/components/ui/index.js'
import { useToastStore } from '@/stores/toast.js'
import { useShopContextStore } from '@/stores/shopContext.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { api } from '@/api/index.js'
import { createHomeBlockRevision, homeBlockSubmissionMatches } from '@/utils/homeBlockRevision.js'
import HomeBlockContentEditor from './HomeBlockContentEditor.vue'

const route = useRoute()
const router = useRouter()
const toast = useToastStore()

const block = ref(null), error = ref(''), saving = ref(false)
const dirty = ref(false), loading = ref(true), checking = ref(false), unresolved = ref(false)
const savedSubmission = ref(false)
const saveStatus = computed(() => checking.value ? '正在核对提交版本的保存结果…'
  : saving.value ? '正在保存提交版本…'
  : unresolved.value ? '保存结果待核对，当前修改仍保留，请先核对保存结果。'
  : dirty.value ? savedSubmission.value ? '已保存提交版本，当前仍有未保存修改。请再次保存。' : '当前有未保存修改，请保存后再离开。'
  : savedSubmission.value ? '当前修改已保存。' : '当前显示服务器已保存的配置。')
const contentEditor = ref(null)
const contentMode = computed(() => route.name === 'home-block-new' || block.value?.type === '菜品推荐')
const shops = useShopContextStore(), active = useContextLifetime()
const revisions = createHomeBlockRevision(() => `${route.params.id}:${block.value?.id}`, active)
let lastSubmission = null
const draftKey = `home-block-edit:v1:${shops.tenantId}:${shops.actorId}:${shops.selection.shopId}:${route.params.id}`
function persistDraft() { if (dirty.value && block.value) localStorage.setItem(draftKey, JSON.stringify(block.value)) }
function markEdited() { revisions.edited(); dirty.value = true }
watch([block, dirty], () => { if (active() && !loading.value) { try { persistDraft() } catch { error.value = '草稿保存失败，请勿离开' } } }, { deep: true, flush: 'sync' })
function canLeave() {
  if (contentMode.value) return contentEditor.value?.canLeave() ?? true
  if (saving.value || checking.value) return false
  try { persistDraft(); return true } catch { error.value = '草稿保存失败，请勿离开'; return false }
}
const releaseSwitch = shops.registerSwitchGuard(() => {
  if (!canLeave()) return false
  if (contentMode.value) return '推荐草稿与原请求保存在当前门店，确认切换门店？'
  return dirty.value ? '未提交的区块草稿已保存在原门店。确认切换门店？' : true
})
onBeforeUnmount(releaseSwitch)
onBeforeRouteLeave(canLeave)

onMounted(async () => {
  if (route.name === 'home-block-new') { loading.value = false; return }
  try {
    const list = await api.homeBlock.list()
    if (!active()) return
    const row = list.find(b => String(b.id) === String(route.params.id))
    if (!row) throw new Error('当前门店没有该区块，请返回列表核对')
    block.value = row
    if (row.type === '菜品推荐') return
    try {
      const saved = JSON.parse(localStorage.getItem(draftKey) || 'null')
      if (saved && String(saved.id) === String(row.id)) { block.value = saved; dirty.value = true }
    } catch { error.value = '本地草稿读取失败，当前显示服务器配置；请勿覆盖未恢复的草稿' }
  } catch (failure) { if (active()) error.value = failure.message || '区块加载失败' }
  finally { if (active()) loading.value = false }
})

function applySaved(submission) {
  const state = revisions.state(submission)
  if (state === 'stale') return
  unresolved.value = false
  savedSubmission.value = true
  if (state === 'newer') {
    try { persistDraft() } catch { error.value = '草稿保存失败，请勿离开' }
    toast.success('已保存提交版本，仍有新修改待保存')
    return
  }
  try { localStorage.removeItem(draftKey) } catch { error.value = '服务器已保存，本地草稿清理失败，请留在本页核对'; return }
  dirty.value = false
  toast.success('已保存')
  // Release the leave guard only after the matching draft was cleared.
  saving.value = false; checking.value = false
  router.back()
}
async function save() {
  if (contentMode.value || !block.value || saving.value || checking.value || loading.value || !active()) return
  const submission = revisions.capture({ blocks: [block.value] })
  lastSubmission = submission
  saving.value = true
  error.value = ''
  try {
    await api.homeBlock.save(submission.payload)
    applySaved(submission)
  } catch (failure) { if (revisions.state(submission) !== 'stale') { unresolved.value = true; error.value = `${failure.message || '保存未完成'}；保存结果待核对，草稿仍保留。` } }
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
</script>

<template>
  <div class="hbe">
    <p v-if="error" role="alert">{{ error }}</p>
    <HomeBlockContentEditor v-if="contentMode" ref="contentEditor" :block-id="route.params.id ? String(route.params.id) : null" />
    <p v-else-if="loading" role="status">正在读取区块…</p>
    <p v-if="block && !contentMode && !loading" class="hbe__save-status" role="status" aria-live="polite">{{ saveStatus }}</p>
    <UiButton v-if="unresolved" variant="secondary" :disabled="saving || checking" @click="checkSaved">{{ checking ? '正在核对…' : '核对保存结果' }}</UiButton>
    <UiCard v-if="block && !contentMode">
      <template #header>{{ block.name }}</template>
      <div class="hbe__form">
        <UiInput v-model="block.name" label="区块标题" @update:model-value="markEdited" />
        <UiInput :model-value="block.type" label="区块类型" disabled />
        <UiInput :model-value="String(block.items)" label="包含内容数" disabled />
        <div class="hbe__switch">
          <span>启用该区块</span>
          <UiSwitch v-model="block.enabled" :label="`${block.name} 启用`" @update:model-value="markEdited" />
        </div>
      </div>
    </UiCard>

    <ActionBar v-if="!contentMode" :show="true">
      <UiButton variant="secondary" size="md" :disabled="saving || checking" @click="router.back()">取消</UiButton>
      <UiButton variant="primary" size="md" :disabled="!block || saving || checking" @click="save">{{ saving ? '保存中…' : '保存并返回' }}</UiButton>
    </ActionBar>
  </div>
</template>

<style scoped>
.hbe {
  display: flex;
  flex-direction: column;
  gap: 16px;
  overflow-wrap: anywhere;
  padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b));
}
.hbe__form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.hbe__save-status {
  margin: 0;
  padding: 12px 16px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  color: var(--n-800);
  font-size: var(--fs-body-sm);
  line-height: 1.6;
}
.hbe__switch {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: var(--fs-body);
  color: var(--n-800);
}
</style>
