<script setup>
/**
 * 无权限空态（F-01「无权限空态」：说明 + 当前账号已有权限列表 + 返回看板）
 * 触发：守卫发现 route.meta.code 不在 permissions 内 → 转到这里（?from= 记录原目标）。
 * 后端 2003 兜底：即便前端放行，接口层也会被拒绝并 toast。
 */
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth.js'
import { PERMISSION_LABEL } from '@/constants/menu.js'

const route = useRoute()
const router = useRouter()
const retrying = ref(false)
const unavailable = computed(() => route.name === 'session-unavailable')
async function retry() {
  if (retrying.value) return
  retrying.value = true
  try {
    if (await auth.ensureRestored()) {
      const target = from.value.startsWith('/') && !from.value.startsWith('//') && !['/session-unavailable','/login'].includes(from.value.split('?')[0]) ? from.value : auth.home
      await router.replace(target)
    } else if (!auth.loggedIn) await router.replace('/login')
    else if (auth.restoreState === 'forbidden') await router.replace('/no-permission')
  } finally { retrying.value = false }
}
const auth = useAuthStore()

const from = computed(() => (typeof route.query.from === 'string' ? route.query.from : ''))
const owned = computed(() =>
  auth.isSuper
    ? [{ code: '*', label: '超级管理员 · 全部权限' }]
    : auth.permissions.map((code) => ({ code, label: PERMISSION_LABEL[code] || code })),
)
</script>

<template>
  <div class="empty">
    <template v-if="unavailable">
      <h2 class="empty__title">账号信息暂不可用</h2>
      <p class="empty__desc">{{ auth.restoreError || '连接暂时中断，请重试加载账号信息。' }}</p>
      <button class="btn btn--primary ui-focusable" :disabled="retrying" @click="retry">{{ retrying ? '正在重试…' : '重新加载' }}</button>
    </template>
    <template v-else>
    <h2 class="empty__title">没有访问权限</h2>
    <p class="empty__desc">
      当前账号无权访问
      <code v-if="from" class="empty__path">{{ from }}</code>
      <template v-else>该页面</template>
      。请联系平台管理员核对授权；授权更新后重新登录。
    </p>

    <div class="owned">
      <div class="owned__head">当前账号已有权限</div>
      <ul v-if="owned.length" class="owned__list">
        <li v-for="p in owned" :key="p.code">
          <span class="tag tag--ok">{{ p.label }}</span>

        </li>
      </ul>
      <p v-else class="owned__none">该账号暂无任何权限点，请联系平台管理员。</p>
    </div>

    <RouterLink v-if="auth.home !== '/no-permission'" :to="auth.home" class="btn btn--primary ui-focusable">
      返回{{ auth.menu[0] ? auth.menu[0].title : '首页' }}
    </RouterLink>
    </template>
  </div>
</template>

<style scoped>
.empty {
  max-width: 560px;
  margin: 48px auto;
  padding: 32px;
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
  text-align: center;
}
.empty__title {
  margin: 0 0 8px;
  font-size: var(--fs-display-sm);
  color: var(--n-900);
}
.empty__desc {
  margin: 0 0 24px;
  color: var(--n-700);
  line-height: 1.7;
}
.empty__path {
  font-family: var(--font-mono);
  font-size: var(--fs-caption);
  color: var(--brand-700);
  background: var(--brand-50);
  padding: 2px 6px;
  border-radius: var(--r-xs);
}
.owned {
  text-align: left;
  margin: 0 0 24px;
  padding: 16px;
  background: var(--n-50);
  border-radius: var(--r-md);
}
.owned__head {
  font-size: var(--fs-label);
  font-weight: 500;
  color: var(--n-700);
  margin-bottom: 10px;
}
.owned__list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.owned__list li {
  display: flex;
  align-items: center;
  gap: 10px;
}
.owned__code {
  font-family: var(--font-mono);
  font-size: var(--fs-micro);
  color: var(--n-700); /* 非白底（--n-50）用 700 */
}
.owned__none {
  margin: 0;
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
</style>
