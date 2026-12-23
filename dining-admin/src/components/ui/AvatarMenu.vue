<script setup>
/**
 * AvatarMenu · 头像 popup（02 §0.4）
 * 统一承载：当前账号名 + 角色 Tag + 角色切换（**仅 mock 演示环境**，OBS-c10fix-01）+ 退出登录
 * 因此任何角色都不需要一个「我的」Tab。
 */
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { LogOut } from '@/icons.js'
import UiTag from './UiTag.vue'
import { api, USE_MOCK } from '@/api'
import { usePermissionStore } from '@/stores/permission.js'
import { useToastStore } from '@/stores/toast.js'
import { ROLES, ROLE_LABEL } from '@/constants/menu.js'

const perm = usePermissionStore()
const toast = useToastStore()
const router = useRouter()

const open = ref(false)
const root = ref(null)
const confirmLogout = ref(false)

function onDocClick(e) {
  if (!root.value?.contains(e.target)) open.value = false
}
onMounted(() => document.addEventListener('mousedown', onDocClick))
onBeforeUnmount(() => document.removeEventListener('mousedown', onDocClick))

async function switchRole(role) {
  perm.setRole(role)
  open.value = false
  toast.success(`已切换为${ROLE_LABEL[role]}`)
  router.replace(perm.home)
}

async function logout() {
  confirmLogout.value = false
  open.value = false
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
  <div ref="root" class="am">
    <button
      type="button"
      class="am__btn ui-focusable"
      aria-haspopup="menu"
      :aria-expanded="open"
      aria-label="账号菜单"
      @click="open = !open"
    >
      {{ perm.user.name.slice(0, 1) }}
    </button>

    <Transition name="am">
      <div v-if="open" class="am__panel" role="menu">
        <div class="am__head">
          <span class="am__name">{{ perm.user.name }}</span>
          <UiTag v-if="perm.roleLabel" tone="purple" size="sm">{{ perm.roleLabel }}</UiTag>
        </div>

        <!-- OBS-c10fix-01：角色切换是 mock 演示专用——真实模式权限来自后端
             （realPermissions），本地切 role 既无效又误导，不渲染 -->
        <template v-if="USE_MOCK">
          <p class="am__group-title">切换角色（验收用）</p>
          <button
            v-for="r in ROLES"
            :key="r"
            type="button"
            class="am__item"
            :class="{ 'is-active': perm.role === r }"
            role="menuitemradio"
            :aria-checked="perm.role === r"
            @click="switchRole(r)"
          >
            {{ ROLE_LABEL[r] }}
          </button>
        </template>

        <button type="button" class="am__item am__item--danger" @click="confirmLogout = true">
          <LogOut :size="16" /> 退出登录
        </button>
      </div>
    </Transition>

    <!-- 退出登录二次确认（禁止点遮罩关闭） -->
    <Transition name="am">
      <div v-if="confirmLogout" class="am__confirm">
        <p class="am__confirm-title">确认退出登录？</p>
        <p class="am__confirm-desc">退出后需要重新扫码或输入账号密码。</p>
        <div class="am__confirm-foot">
          <button type="button" class="am__cf-btn" @click="confirmLogout = false">取消</button>
          <button type="button" class="am__cf-btn is-danger" @click="logout">退出登录</button>
        </div>
      </div>
    </Transition>
  </div>
</template>

<style scoped>
.am {
  position: relative;
  flex: none;
}
.am__btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--tap-min);
  height: var(--tap-min);
  border: 0;
  border-radius: 50%;
  background: var(--brand-100);
  color: var(--brand-700);
  font-size: var(--fs-body);
  font-weight: 600;
  cursor: pointer;
}
/* hover 只在真指针设备上生效：触屏点完会「粘住」，是误触源 */
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .am__btn:hover {
    background: var(--brand-200);
  }
}

.am__panel {
  position: absolute;
  top: calc(100% + 6px);
  right: 0;
  z-index: var(--z-overlay);
  min-width: 200px;
  padding: 8px;
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--sh-md);
}
.am__head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 8px 8px;
  border-bottom: 1px solid var(--divider);
}
.am__name {
  flex: 1;
  font-size: var(--fs-body-sm);
  font-weight: 600;
  color: var(--n-900);
}
.am__group-title {
  margin: 8px 8px 4px;
  font-size: var(--fs-micro);
  /* 11px 分组标题：--n-500 只有 2.25:1 */
  color: var(--n-600);
}
.am__item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  min-height: var(--tap-min);
  padding: 0 12px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--n-800);
  font-size: var(--fs-body-sm);
  text-align: left;
  cursor: pointer;
}
@media (hover: hover) and (pointer: fine) {
  html:not(.theme-kds) .am__item:hover {
    background: var(--n-50);
  }
}
.am__item.is-active {
  background: var(--brand-50);
  color: var(--brand-700);
  font-weight: 600;
}
.am__item--danger {
  margin-top: 8px;
  border-top: 1px solid var(--divider);
  border-radius: 0 0 var(--r-sm) var(--r-sm);
  color: var(--danger-text);
}

.am__confirm {
  position: absolute;
  top: calc(100% + 6px);
  right: 0;
  z-index: var(--z-overlay);
  width: 240px;
  padding: 12px;
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--sh-lg);
}
.am__confirm-title {
  margin: 0;
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.am__confirm-desc {
  margin: 4px 0 12px;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.am__confirm-foot {
  display: flex;
  gap: 8px;
}
.am__cf-btn {
  flex: 1;
  height: 40px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-pill);
  background: var(--card-bg);
  color: var(--n-800);
  font-size: var(--fs-body-sm);
  cursor: pointer;
}
.am__cf-btn.is-danger {
  border-color: transparent;
  background: var(--danger);
  color: #fff;
}

.am-enter-active,
.am-leave-active {
  transition: opacity var(--dur-base) var(--ease), transform var(--dur-base) var(--ease);
}
.am-enter-from,
.am-leave-to {
  opacity: 0;
  transform: translateY(-6px);
}
</style>
