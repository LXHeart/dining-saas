<template>
  <div class="login-page">
    <form class="card" @submit.prevent="submit">
      <div class="brand">点餐 SaaS 商户端</div>
      <div class="hint">使用商户后台账号登录（A01）</div>

      <label class="field">
        <span>商户号</span>
        <input v-model.trim="merchantNo" autocomplete="off" placeholder="如 M10001" required />
      </label>
      <label class="field">
        <span>账号</span>
        <input v-model.trim="username" autocomplete="username" placeholder="用户名" required />
      </label>
      <label class="field">
        <span>密码</span>
        <input
          v-model="password"
          type="password"
          autocomplete="current-password"
          placeholder="至少 8 位"
          required
        />
      </label>

      <button class="submit" type="submit" :disabled="submitting">
        {{ submitting ? '登录中…' : '登 录' }}
      </button>

      <!-- 3xxx 的 msg 直接展示（http 层只负责抛，这里负责给人看） -->
      <div v-if="error" class="error">{{ error }}</div>
    </form>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { api, ApiError, USE_MOCK, captureIdentity, isCurrentIdentity } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'

const router = useRouter()
const route = useRoute()
const perm = usePermissionStore()

const merchantNo = ref('')
const username = ref('')
const password = ref('')
const submitting = ref(false)
const error = ref('')

async function submit() {
  if (submitting.value) return
  submitting.value = true
  error.value = ''
  try {
    const data = await api.auth.login(merchantNo.value, username.value, password.value)
    if (!USE_MOCK) {
      const identity = captureIdentity()
      await perm.applyLogin(data, identity)
      if (!isCurrentIdentity(identity)) return
      // BUG-c7-06：无概览权限的账号固定跳 /dashboard 会被守卫打回，改按实际可见权限选首页；
      // 带跳回地址的深链仍优先（无权限时由守卫兜底并提示）
      const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : ''
      router.replace(redirect || perm.home)
    } else {
      router.replace(perm.home)
    }
  } catch (e) {
    // ApiError 带 3xxx 业务消息（密码错误 / 商户停用等）；其他异常给通用话术
    error.value = e instanceof ApiError ? e.message : '网络异常，请稍后再试'
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: #f5f5f7;
  padding: 24px;
}

.card {
  width: 100%;
  max-width: 360px;
  background: #fff;
  border-radius: 14px;
  padding: 32px 28px;
  box-shadow: 0 8px 30px rgb(0 0 0 / 6%);
}

.brand {
  font-size: 20px;
  font-weight: 700;
  text-align: center;
}

.hint {
  margin: 6px 0 24px;
  font-size: 12px;
  color: #888;
  text-align: center;
}

.field {
  display: block;
  margin-bottom: 16px;
}

.field span {
  display: block;
  font-size: 13px;
  color: #555;
  margin-bottom: 6px;
}

.field input {
  width: 100%;
  box-sizing: border-box;
  padding: 10px 12px;
  border: 1px solid #ddd;
  border-radius: 8px;
  font-size: 14px;
  outline: none;
}

.field input:focus {
  border-color: #ff6b00;
}

.submit {
  width: 100%;
  margin-top: 8px;
  padding: 12px;
  border: none;
  border-radius: 8px;
  background: #ff6b00;
  color: #fff;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
}

.submit:disabled {
  opacity: 0.6;
}

.error {
  margin-top: 14px;
  padding: 10px 12px;
  background: #fff2f0;
  border-radius: 8px;
  color: #cf1322;
  font-size: 13px;
  text-align: center;
}
</style>
