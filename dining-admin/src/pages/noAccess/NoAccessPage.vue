<script setup>
/**
 * /no-access 无可用权限空态页（BUG-c7-06）
 *
 * 真实登录后一个权限点都没有的账号（角色被清空、待开通受限登录被进一步收窄等）
 * 会以这里为首页 —— 之前 home 固定 /dashboard，无概览权限账号会被守卫打回 home
 * 形成循环重定向。本页不带 meta.code，守卫恒放行，循环在结构上不可能再发生。
 * 页面留在常规布局内：顶栏头像菜单可退出登录换号。
 */
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { UiButton, UiEmpty } from '@/components/ui/index.js'
import { useToastStore } from '@/stores/toast.js'
import { usePermissionStore } from '@/stores/permission.js'
import { api, USE_MOCK } from '@/api/index.js'

const router = useRouter()
const toast = useToastStore()
const perm = usePermissionStore()

const checking = ref(false)

/** 权限可能在别端刚被补授：重新拉一次 /admin/me，拿到的权限会立即反映到菜单与首页 */
async function recheck() {
  if (USE_MOCK) {
    toast.info('演示环境无权限概念')
    return
  }
  checking.value = true
  try {
    const me = await api.auth.me()
    perm.applyLogin({
      userId: me.userId,
      merchantId: me.merchantId,
      superAdmin: me.superAdmin,
      permissions: me.permissions || [],
      displayName: me.displayName,
      merchantName: me.merchantName,
      __fromMe: true, // 数据已来自 me，applyLogin 内不必再补拉一次
    })
    if (perm.home === '/no-access') {
      toast.info('仍未分配权限，请联系商户管理员')
    } else {
      router.replace(perm.home)
    }
  } catch {
    /* 401 由 api 层统一处理跳登录，这里保持静默 */
  } finally {
    checking.value = false
  }
}

async function logout() {
  if (USE_MOCK) {
    toast.info('已退出登录（演示环境）')
    return
  }
  try {
    await api.auth.logout(() => {
      perm.resetLogin()
      router.replace('/login')
    })
  } catch {
    /* API在finally内仅清理发起登出的原会话；新会话保持有效。 */
  }
}
</script>

<template>
  <div class="no-access">
    <UiEmpty
      title="当前账号暂无可用权限"
      description="请联系商户管理员在「账号与权限」中为该账号分配角色权限，然后重新登录或点击下方刷新。"
      illustration="none"
      kind="error"
    >
      <template #action>
        <UiButton variant="primary" size="md" :loading="checking" @click="recheck">
          刷新权限
        </UiButton>
        <UiButton variant="ghost" size="md" @click="logout">退出登录</UiButton>
      </template>
    </UiEmpty>
  </div>
</template>

<style scoped>
.no-access {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: calc(100vh - 160px);
  padding: 24px 16px;
}
</style>
