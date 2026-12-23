<script setup>
/**
 * /account 账号与权限（02 §2.7）
 *
 * 三个视图：账号 / 角色权限 / 操作日志
 *  - 手机：顶部 Segmented Control（3 段）；账号走卡片流 → 二级页；「角色权限」→ 全屏只读矩阵页
 *  - 平板 / 桌面：页头 Tabs；左栏列表（平板 240 / 桌面 320）+ 右栏详情表单 + 权限树
 *
 * ★ 权限矩阵是**全系统唯一允许在手机上横向滚动的表格**（01 §6 规则 7 的豁免），
 *   首列 sticky、列宽 ≥64、行高 ≥48。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ChevronRight } from '@/icons.js'
import { UiTag, DataView } from '@/components/ui/index.js'
import PageNavigation from '@/components/ui/PageNavigation.vue'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import AccountDetailPanel from './AccountDetailPanel.vue'
import AccountAccessPanel from './AccountAccessPanel.vue'
import MatrixView from './MatrixView.vue'
import AuditPage from './AuditPage.vue'
import { usePermissionStore } from '@/stores/permission.js'
import { useUiStore } from '@/stores/ui.js'
import { api, USE_MOCK } from '@/api/index.js'
import { ACCOUNT_COLUMNS, AUDIT_COLUMNS } from '@/constants/fields.js'
import { ROLES, ROLE_LABEL } from '@/constants/menu.js'

const router = useRouter()
const route = useRoute()
const perm = usePermissionStore()
const ui = useUiStore()

const view = ref('account')
const accounts = ref([])
const logs = ref([])
const groups = ref([])
const roles = ref([]), error = ref(''), logsError = ref('')
const loading = ref(true)
const active = useContextLifetime()
const retryPage = ref(1)
const page = ref(1), pageSize = ref(20), total = ref(0)
let listRequest = 0
const selectedId = ref(null)
const expandedLog = ref(null)

const VIEWS = computed(() => [
  { key: 'account', label: '账号' },
  { key: 'matrix', label: '角色权限' },
  ...(perm.can('audit:tenant:view') && perm.shopScope?.mode === 'ALL' ? [{ key: 'audit', label: '操作记录' }] : []),
])

const isMobile = computed(() => ui.form === 'mobile')
const selected = computed(() => accounts.value.find((a) => a.id === selectedId.value) || null)

async function loadPage(targetPage = retryPage.value) {
  retryPage.value = targetPage
  const request = ++listRequest
  loading.value = true; error.value = ''; accounts.value = []; selectedId.value = null
  try {
    const result = await api.account.list({ page: targetPage, pageSize: pageSize.value })
    if (!active() || request !== listRequest) return
    accounts.value = result.records; page.value = result.page; pageSize.value = result.pageSize; total.value = result.total
    selectedId.value = route.query.openingShop ? null : result.records[0]?.id ?? null
  } catch (e) { if (active() && request === listRequest) error.value = e.message }
  finally { if (active() && request === listRequest) loading.value = false }
}
onMounted(async () => {
  try {
    const [, gs, rs] = await Promise.all([loadPage(1), api.account.groups(), api.account.roles()])
    if (active()) { groups.value = gs; roles.value = rs }
  } catch (e) { if (active()) error.value = e.message }
})

function roleLabel(account) {
  if (USE_MOCK) return ROLE_LABEL[account.role]
  if (account.isSuper) return '超级管理员'
  return roles.value.filter(r => (account.roleIds || []).map(String).includes(String(r.id))).map(r => r.name).join('、') || '未分配角色'
}


/**
 * 「角色权限」是**顶级 Segment，点它必须在原地渲染矩阵**（§2.7 定稿）：
 * 顶级 Tab 做成跳转会让用户以为离开了 /account，安卓返回键行为也不可预测。
 * URL 同步到 /account/matrix（该路径是本路由的 alias）→ 既是原地渲染，也是可分享的深链。
 */
function switchView(key) {
  view.value = key
  const target = key === 'matrix' ? '/account/matrix' : '/account'
  if (route.path !== target) router.replace({ path: target, query: route.query.openingShop ? { openingShop: route.query.openingShop } : {} })
}

/** 深链直达 /account/matrix 时激活「角色权限」Segment（同一个视图，不是第二套实现） */
watch(
  () => route.path,
  (p) => {
    if (p === '/account/matrix') view.value = 'matrix'
  },
  { immediate: true },
)

/** 矩阵渲染已抽到 MatrixView（三个 Segment + 深链共用），这里不再自己画表 */
</script>

<template>
  <div class="ac">
    <p v-if="error" role="alert">{{ error }} <button type="button" @click="loadPage()">重试</button></p>
    <!-- A 视图切换 -->
    <div class="ac__views">
      <button
        v-for="v in VIEWS"
        :key="v.key"
        type="button"
        class="ac__view"
        :class="{ 'is-active': view === v.key }"
        @click="switchView(v.key)"
      >
        {{ v.label }}
      </button>
    </div>

    <!-- B/C 账号视图 -->
    <div v-if="view === 'account'" class="ac__body" :class="{ 'is-split': !isMobile }">
      <!-- 手机：卡片流 → 二级页 -->
      <template v-if="isMobile">
        <DataView
          mode="card"
          :columns="ACCOUNT_COLUMNS"
          :rows="accounts"
          :loading="loading"
          empty-title="暂无账号"
          @row-click="$router.push({ path: `/account/${$event.id}`, query: route.query.openingShop ? { openingShop: route.query.openingShop } : {} })"
        >
          <template #cell-actions>
            <span class="ac__more"><ChevronRight /></span>
          </template>
        </DataView>
      </template>

      <!-- 平板 / 桌面：左列表 + 右详情 -->
      <template v-else>
        <aside class="ac__list">
          <button
            v-for="a in accounts"
            :key="a.id"
            type="button"
            class="ac__item"
            :class="{ 'is-active': selectedId === a.id }"
            @click="selectedId = a.id"
          >
            <span class="ac__item-name">{{ a.avatarName }}</span>
            <UiTag :tone="a.status === 'active' ? 'success' : 'danger'" size="sm">
              {{ a.status === 'active' ? '启用' : '停用' }}
            </UiTag>
            <span class="ac__item-role">{{ roleLabel(a) }}</span>
          </button>
        </aside>
        <section class="ac__detail">
          <component :is="USE_MOCK ? AccountDetailPanel : AccountAccessPanel"
            :account="selected" :roles="roles"
            :groups="groups"
            @save="(p) => Object.assign(accounts.find((a) => a.id === p.id) || {}, p)"
          />
        </section>
      </template>
    </div>

    <PageNavigation v-if="view === 'account'" :page="page" :page-size="pageSize" :total="total" :loading="loading" @change="loadPage" />

    <!-- D 角色权限矩阵：原地渲染，三个 Segment 与深链共用同一个 MatrixView -->
    <MatrixView v-else-if="view === 'matrix'" :groups="groups" :roles="roles" :loading="loading" @go-accounts="switchView('account')" />

    <AuditPage v-else-if="view === 'audit' && perm.can('audit:tenant:view')" />
  </div>
</template>

<style scoped>
.ac {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
}

/* ---------- A 视图切换 ---------- */
.ac__views {
  display: flex;
  gap: 4px;
  padding: 4px;
  border-radius: var(--r-pill);
  background: var(--n-100);
}
/* 平板 / 桌面：页头 Tabs（下划线式） */
@media (min-width: 769px) {
  .ac__views {
    gap: 24px;
    padding: 0;
    background: transparent;
    border-bottom: 1px solid var(--border);
  }
}
.ac__view {
  flex: 1;
  height: 36px;
  border: 0;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--n-700);
  font-size: var(--fs-body-sm);
  font-weight: 600;
  cursor: pointer;
}
.ac__view.is-active {
  background: var(--card-bg);
  color: var(--brand-700);
  box-shadow: var(--sh-xs);
}
@media (min-width: 769px) {
  .ac__view {
    flex: none;
    height: 44px;
    border-radius: 0;
    box-shadow: none;
    border-bottom: 2px solid transparent;
  }
  .ac__view.is-active {
    background: transparent;
    color: var(--brand-700);
    box-shadow: none;
    border-bottom-color: var(--brand-600);
  }
}

/* ---------- B/C 账号 ---------- */
.ac__body.is-split {
  display: flex;
  gap: var(--gap-card);
  align-items: flex-start;
}
.ac__list {
  width: 240px;
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
@media (min-width: 1025px) {
  .ac__list {
    width: 320px;
  }
}
.ac__item {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: var(--tap-min);
  padding: 8px 12px;
  border: 1px solid transparent;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--n-800);
  text-align: left;
  cursor: pointer;
}
.ac__item:active {
  background: var(--ui-active-bg);
}
.ac__item.is-active {
  border-color: var(--brand-200);
  background: var(--brand-50);
}
.ac__item-name {
  font-weight: 600;
}
.ac__item-role {
  margin-left: auto;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.ac__detail {
  flex: 1;
  min-width: 0;
  padding: var(--card-pad);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--card-bg);
}
.ac__more {
  display: inline-flex;
  /* 「进详情」的箭头是操作暗示，不是装饰 */
  color: var(--n-600);
}
.ac__more :deep(svg) {
  width: 18px;
  height: 18px;
}

.ac__note {
  margin: 8px 0 0;
  font-size: var(--fs-label);
  color: var(--n-600);
}

/* ---------- E 日志 ---------- */
.ac__diff {
  margin-top: 8px;
  padding: 12px;
  border-radius: var(--r-sm);
  background: var(--n-50);
  font-size: var(--fs-caption);
  color: var(--n-800);
}
.ac__diff p {
  margin: 0 0 4px;
}
</style>
