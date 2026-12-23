import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'

// 顺序很重要（镜像 dining-admin）：tokens（变量） → tailwind（preflight+工具类） → base（全局元素样式，覆盖 preflight）
import './styles/tokens.css'
import './styles/tailwind.css'
import './styles/base.css'

createApp(App).use(createPinia()).use(router).mount('#app')
