<script setup>
import { onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { DataView } from '@/components/ui/index.js'
import { api, getToken } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
const perm = usePermissionStore()
const rows = ref([]), loading = ref(true), error = ref('')
const COLUMNS = [
  { key: 'operator', label: '操作人', p0: true, title: true }, { key: 'action', label: '动作类别', p0: true },
  { key: 'target', label: '对象', p0: true }, { key: 'time', label: '记录时间', p0: true },
]
let generation = 0, disposed = false
const identity = () => `${perm.user?.merchantId || ''}:${perm.user?.id || ''}`
async function load() {
  const g = ++generation, token = getToken(), who = identity()
  rows.value = []; loading.value = true; error.value = ''
  const current = () => !disposed && generation === g && token === getToken() && who === identity()
  try { const data = await api.account.logs(); if (current()) rows.value = data }
  catch (e) { if (current()) error.value = e.message || '操作记录暂不可用' }
  finally { if (current()) loading.value = false }
}
watch(identity, () => { ++generation; rows.value=[]; loading.value=false; error.value='账号已变化，请重新进入' })
onBeforeUnmount(() => { disposed=true; ++generation })
onMounted(load)
</script>
<template>
  <section>
    <p class="audit-note">全商户操作记录。此处仅展示记录类别与对象，不代表业务已完成。</p>
    <p v-if="error" role="alert">{{ error }} <button type="button" @click="load">重新加载</button></p>
    <DataView v-if="!error" :columns="COLUMNS" :rows="rows" :loading="loading" :error="error" empty-title="暂无可见操作记录" />
  </section>
</template>
<style scoped>
.audit-note { color:var(--n-600); font-size:var(--fs-body-sm); margin:0 0 16px; }
</style>
