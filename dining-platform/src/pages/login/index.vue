<script setup>
/**
 * F-01 登录页（PL01 POST /platform/login）
 * - 蓝渐变品牌区（平台标识「点餐 SaaS · 平台运营后台」）+ 用户名/密码 + 登录按钮；
 * - 错误码文案（F-01 规则 1，client 已映射）：
 *     2001 → 「账号或密码错误」（账号不存在与密码错误同一提示，不泄露账号存在性）
 *     2004 → 「账号已被禁用」
 *   其余 ApiError 展示 e.message；非 ApiError 给通用话术。
 * - 登录成功按 permissions 落地：优先 ?redirect= 来源路径（F-01 规则 4），否则 auth.home。
 */
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '@/api/client.js'
import { useAuthStore } from '@/stores/auth.js'

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()

const username = ref('')
const password = ref('')
const submitting = ref(false)
const error = ref('')

async function submit() {
  if (submitting.value) return
  submitting.value = true
  error.value = ''
  try {
    if (!await auth.login(username.value, password.value)) return
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : ''
    router.replace(redirect && redirect.startsWith('/') && !redirect.startsWith('//') && redirect !== '/login' ? redirect : auth.home)
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : '网络异常，请稍后再试'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="login">
    <!-- 蓝渐变品牌区：白字压 --brand-gradient-deep，全程 ≥6.72:1 -->
    <section class="brand">
      <div class="brand__mark">平</div>
      <h1 class="brand__title">点餐 SaaS · 平台运营后台</h1>
      <p class="brand__sub">商户管理 · 开通流程 · 套餐 · 账单计费 · 操作审计</p>
      <p class="brand__note">仅平台运营账号可登录；商户后台请从商户端入口进入。</p>
    </section>

    <section class="panel">
      <form class="card" novalidate @submit.prevent="submit">
        <h2 class="card__title">登录</h2>
        <p class="card__hint">使用平台运营账号</p>

        <label class="field">
          <span>用户名</span>
          <input
            v-model.trim="username"
            class="input ui-focusable"
            autocomplete="username"
            placeholder="登录名"
            required
            :disabled="submitting"
          />
        </label>
        <label class="field">
          <span>密码</span>
          <input
            v-model="password"
            class="input ui-focusable"
            type="password"
            autocomplete="current-password"
            placeholder="密码"
            required
            :disabled="submitting"
          />
        </label>

        <button
          class="btn btn--primary submit ui-focusable"
          type="submit"
          :disabled="submitting || !username || !password"
        >
          {{ submitting ? '登录中…' : '登 录' }}
        </button>

        <div v-if="error" class="error" role="alert">{{ error }}</div>
      </form>
    </section>
  </div>
</template>

<style scoped>
.login {
  min-height: 100vh;
  display: grid;
  grid-template-columns: minmax(320px, 5fr) minmax(360px, 6fr);
  padding-top: 3px; /* 让出全局品牌线 */
}

/* ---------- 品牌区 ---------- */
.brand {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 64px 56px;
  background: var(--brand-gradient-deep);
  color: #ffffff;
}
.brand__mark {
  width: 56px;
  height: 56px;
  display: grid;
  place-items: center;
  border-radius: var(--r-md);
  background: rgba(255, 255, 255, 0.16);
  border: 1px solid rgba(255, 255, 255, 0.35);
  font-size: 26px;
  font-weight: 700;
  margin-bottom: 28px;
}
.brand__title {
  margin: 0 0 12px;
  font-size: var(--fs-display-md);
  font-weight: 700;
  letter-spacing: -0.01em;
}
.brand__sub {
  margin: 0 0 32px;
  font-size: var(--fs-body);
  opacity: 0.92;
}
.brand__note {
  margin: 0;
  font-size: var(--fs-caption);
  opacity: 0.85;
}

/* ---------- 表单区 ---------- */
.panel {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 40px 24px;
  background: var(--page-bg);
}
.card {
  width: 100%;
  max-width: 380px;
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
  box-shadow: var(--sh-md);
  padding: 32px 28px;
}
.card__title {
  margin: 0;
  font-size: var(--fs-display-sm);
  font-weight: 700;
  color: var(--n-900);
}
.card__hint {
  margin: 4px 0 24px;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.field {
  display: block;
  margin-bottom: 16px;
}
.field span {
  display: block;
  margin-bottom: 6px;
  font-size: var(--fs-label);
  font-weight: 500;
  color: var(--n-700);
}
.input {
  width: 100%;
  height: var(--h-control);
  padding: 0 12px;
  border: 1px solid var(--n-300);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  font-size: var(--fs-body);
  transition: border-color var(--dur-micro) var(--ease);
}
.input::placeholder {
  color: var(--n-500);
}
.input:hover:not(:disabled) {
  border-color: var(--n-400);
}
.input:focus {
  border-color: var(--brand-500);
}
.input:disabled {
  background: var(--ui-disabled-surface);
  color: var(--ui-disabled-text);
}
.submit {
  width: 100%;
  margin-top: 8px;
  height: var(--h-btn-lg);
  font-size: var(--fs-body);
  font-weight: 600;
}
.error {
  margin-top: 14px;
  padding: 10px 12px;
  border-radius: var(--r-sm);
  background: var(--danger-bg);
  border: 1px solid var(--danger-border);
  color: var(--danger-text);
  font-size: var(--fs-caption);
  text-align: center;
}

@media (max-width: 768px) {
  .login {
    grid-template-columns: 1fr;
  }
  .brand {
    padding: 40px 28px;
  }
}
</style>
