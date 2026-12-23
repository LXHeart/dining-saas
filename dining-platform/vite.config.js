import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 技术栈与工程惯例镜像 dining-admin/vite.config.js（Vue3 + Vite5 + @ 别名）。
// 差异只有两点：
//  1. 端口 5174（5173 是 dining-admin；两个前端可同机并存，仍遵守单后端栈约束）；
//  2. 代理只挂 /platform —— 平台工程只消费 /platform/**（PL01–PL03、PM、PO、PP、PB 组），
//     目标照抄 dining-admin 的代理目标（http://127.0.0.1:8080，dining-saas 同一套服务）。
export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    host: true,
    port: 5174,
    // dev 联调：后端无 CORS，浏览器必须同源 —— /platform 在这里反代到 dining-saas 的 8080。
    // PM10 代入凭证（ADMIN_IMPERSONATE）打开的是商户后台 dining-admin，不在本工程代理。
    proxy: {
      '/platform': process.env.DINING_DEV_PROXY || 'http://127.0.0.1:8080',
    },
  },
  build: {
    chunkSizeWarningLimit: 800,
  },
})
