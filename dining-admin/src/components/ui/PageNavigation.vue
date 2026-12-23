<script setup>
import { computed } from 'vue'
const props = defineProps({ page: { type: Number, default: 1 }, pageSize: { type: Number, default: 20 }, total: { type: Number, default: 0 }, loading: Boolean })
defineEmits(['change'])
const pages = computed(() => Math.max(1, Math.ceil(props.total / props.pageSize)))
</script>
<template>
  <nav class="page-navigation" aria-label="列表分页">
    <span>共 {{ total }} 条 · 第 {{ page }} / {{ pages }} 页</span>
    <button type="button" class="ui-focusable" :disabled="loading || page <= 1" @click="$emit('change', page - 1)">上一页</button>
    <button type="button" class="ui-focusable" :disabled="loading || page >= pages" @click="$emit('change', page + 1)">下一页</button>
  </nav>
</template>
<style scoped>
.page-navigation { display:flex; flex-wrap:wrap; align-items:center; justify-content:flex-end; gap:12px; margin-top:16px; color:var(--n-700); font-size:var(--fs-body-sm); }
button { min-height:44px; padding:8px 16px; border:1px solid var(--border); border-radius:var(--r-pill); background:var(--card-bg, #fff); color:var(--n-900); cursor:pointer; }
button:disabled { color:var(--n-600); cursor:default; }
</style>
