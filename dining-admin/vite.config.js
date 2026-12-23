import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    host: true,
    port: 5173,
    // dev 联调（真实模式）：后端无 CORS，浏览器必须同源 —— 后端路由在这里反代到 8080，
    // .env.local 只需 VITE_USE_MOCK=false（VITE_API_BASE 留空走同源）
    proxy: {
      '/ws': { target: process.env.DINING_DEV_PROXY || 'http://127.0.0.1:8080', ws: true },
      '/admin': process.env.DINING_DEV_PROXY || 'http://127.0.0.1:8080',
      '/mini': process.env.DINING_DEV_PROXY || 'http://127.0.0.1:8080',
      '/platform': process.env.DINING_DEV_PROXY || 'http://127.0.0.1:8080',
    },
  },
  build: {
    // 便于后续做包体积分析
    chunkSizeWarningLimit: 800,
  },
})
