<script setup>
/**
 * /account/:id 账号详情（手机二级页，02 §2.7 区块 C）
 * 基本信息表单 + 权限区块（分组权限树）+ ghost「查看权限矩阵」
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { UiButton, ActionBar } from '@/components/ui/index.js'
import AccountDetailPanel from './AccountDetailPanel.vue'
import AccountAccessPanel from './AccountAccessPanel.vue'
import { useUiStore } from '@/stores/ui.js'
import { useToastStore } from '@/stores/toast.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { useCandidateLoad } from '@/composables/useCandidateLoad.js'
import CandidateLoadStatus from '@/components/ui/CandidateLoadStatus.vue'
import { api, USE_MOCK } from '@/api/index.js'

const route = useRoute()
const router = useRouter()
const ui = useUiStore()
const toast = useToastStore()

const active = useContextLifetime()
const candidates = useCandidateLoad(active)
const accounts = ref([])
const groups = ref([])
const roles = ref([]), error = ref('')
const panelRef = ref(null)

const account = computed(() => accounts.value.find((a) => String(a.id) === String(route.params.id)) || null)

onMounted(() => candidates.run(async options => {
  error.value = ''
  try {
    const [list, gs, rs] = await Promise.all([api.account.find(String(route.params.id), options), api.account.groups(), api.account.roles()])
    options.checkActive()
    if (!active()) return
    accounts.value = list ? [list] : []; groups.value = gs; roles.value = rs
    if (!list) error.value = '账号不存在或不可访问'
  } catch (e) { if (active()) error.value = e.message; throw e }
}))

function onSave(p) {
  const target = accounts.value.find((a) => a.id === p.id)
  if (target) Object.assign(target, p)
  if (USE_MOCK) toast.success('已保存账号与权限')
}

/** 未改动时按保存，不给沉默失败 —— 明确告诉用户「没有要保存的」 */
function saveOrExplain() {
  if (!panelRef.value?.dirty) {
    toast.info('没有需要保存的改动')
    return
  }
  panelRef.value.save()
}
</script>

<template>
  <div class="ad">
    <CandidateLoadStatus :state="candidates.state.value" @continue="candidates.continueLoad" @cancel="candidates.cancel" />
    <p v-if="error" role="alert">{{ error }}</p>
    <div class="ad__card">
      <component :is="USE_MOCK ? AccountDetailPanel : AccountAccessPanel" ref="panelRef" :account="account" :groups="groups" :roles="roles" @save="onSave" />
    </div>

    <UiButton class="ad__matrix" variant="ghost" size="md" block @click="router.push({ path: '/account/matrix', query: route.query.openingShop ? { openingShop: route.query.openingShop } : {} })">
      查看权限矩阵
    </UiButton>

    <!-- 手机：保存吸底（主操作在拇指弧区） -->
    <ActionBar v-if="USE_MOCK && ui.form === 'mobile'" :above-tab="false" :show="!!account">
      <UiButton variant="secondary" size="md" @click="router.back()">返回</UiButton>
      <UiButton variant="primary" size="md" :loading="panelRef?.saving" @click="saveOrExplain">保存</UiButton>
    </ActionBar>
  </div>
</template>

<style scoped>
.ad {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
  padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b));
}
.ad__card {
  padding: var(--card-pad);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
}
.ad__matrix {
  justify-content: center;
}
</style>
