<script setup>
import UiButton from './UiButton.vue'
defineProps({ state: { type: Object, required: true } })
defineEmits(['continue', 'cancel'])
</script>

<template>
  <section v-if="!['idle', 'done'].includes(state.phase)" class="candidate-load" role="status" aria-live="polite">
    <p v-if="state.phase === 'loading'">正在加载候选项，已读取 {{ state.loaded }}<template v-if="state.total != null"> / {{ state.total }}</template> 项，尚未完整。</p>
    <p v-else-if="state.phase === 'waiting'">已读取 {{ state.loaded }} / {{ state.total }} 项，请继续加载剩余候选项。</p>
    <p v-else-if="state.phase === 'cancelled'">已取消加载，列表尚未完整。重新加载后可继续选择。</p>
    <p v-else role="alert">{{ state.error }}。列表尚未完整，请重新加载。</p>
    <UiButton v-if="state.phase !== 'loading'" variant="secondary" size="sm" @click="$emit('continue')">{{ state.phase === 'waiting' ? '继续加载' : '重新加载' }}</UiButton>
    <UiButton v-if="['loading', 'waiting'].includes(state.phase)" variant="ghost" size="sm" @click="$emit('cancel')">取消加载</UiButton>
  </section>
</template>

<style scoped>
.candidate-load { padding: 12px; border: 1px solid var(--border); border-radius: var(--r-sm); background: var(--card-bg); }
.candidate-load p { margin: 0 0 8px; overflow-wrap: anywhere; }
</style>
