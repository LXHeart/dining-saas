<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useAuthStore } from '@/stores/auth.js'
import { httpGet, httpPost } from '@/api/client.js'
const route = useRoute(), auth = useAuthStore()
const record = ref(null), busy = ref(false), error = ref(''), notice = ref('')
let generation = 0, disposed = false
onBeforeUnmount(() => { disposed = true; generation++; record.value = null })
const writable = computed(() => auth.can('merchant:edit') && record.value?.editable)
function context() {
  const id = String(route.params.id), session = auth.sessionVersion, request = generation
  return { base: `/merchant/${encodeURIComponent(id)}/pay-materials`, current: () => !disposed && request === generation && session === auth.sessionVersion && id === String(route.params.id) }
}
async function load() {
  generation++; record.value = null; busy.value = true; error.value = ''; notice.value = ''
  const ctx = context()
  try { const value = await httpGet(ctx.base); if (ctx.current()) record.value = value }
  catch (e) { if (ctx.current()) error.value = e.message || '材料读取失败，请重试' }
  finally { if (ctx.current()) busy.value = false }
}
watch(() => [route.params.id, auth.sessionVersion], load, { immediate: true })
async function upload(event) {
  const file = event.target.files?.[0]
  if (!file || busy.value || !writable.value) return
  if (file.size > 5 * 1024 * 1024 || !['image/png', 'image/jpeg'].includes(file.type)) { error.value = '请选择5MB以内的JPG或PNG图片'; event.target.value = ''; return }
  if (record.value.pictures.length >= 5) { error.value = '最多5张截图，请先移除不需要的图片'; event.target.value = ''; return }
  const ctx = context(), expectedVersion = Number(record.value.version)
  busy.value = true; error.value = ''; notice.value = ''
  try {
    const content = await new Promise((resolve, reject) => { const reader = new FileReader(); reader.onload = () => resolve(String(reader.result).split(',')[1]); reader.onerror = reject; reader.readAsDataURL(file) })
    if (!ctx.current()) return
    const value = await httpPost(`${ctx.base}/upload`, { expectedVersion, content })
    if (ctx.current()) { record.value = value; notice.value = '截图已保存到该商户申请，商户重新读取资料后可查看' }
  } catch (e) { if (ctx.current()) error.value = `${e.message || '上传失败'}。可重新读取材料确认结果后再操作。` }
  finally { if (ctx.current()) busy.value = false; event.target.value = '' }
}
async function remove(mediaId) {
  if (busy.value || !writable.value) return
  const ctx = context(); busy.value = true; error.value = ''; notice.value = ''
  try {
    const value = await httpPost(`${ctx.base}/remove`, { expectedVersion: Number(record.value.version), mediaId })
    if (ctx.current()) { record.value = value; notice.value = '截图已从申请材料中移除' }
  } catch (e) { if (ctx.current()) error.value = e.message || '移除失败，请重新读取后重试' }
  finally { if (ctx.current()) busy.value = false }
}
</script>

<template>
  <section class="materials-page">
    <RouterLink :to="`/merchants/${route.params.id}`" class="back">← 返回商户详情</RouterLink>
    <h2>微信审核用店铺页面截图</h2>
    <p>由平台准备该商户在统一小程序中的商品或服务页面截图；商户也可补充。无需商户另行申请小程序。</p>
    <p>应清楚展示这家店的名称、实际菜品或服务。未上线时可按微信要求提供对应页面设计稿，不能用其他商户的页面代替。</p>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <p v-if="notice" role="status" class="notice">{{ notice }}</p>
    <button class="btn btn--secondary" :disabled="busy" @click="load">{{ busy ? '正在处理…' : '重新读取材料' }}</button>
    <div v-if="record" class="card">
      <p><strong>{{ record.required ? '本店需要审核截图' : '本店经营页面已核验上线，截图按需补充' }}</strong></p>
      <p v-if="record.required">尚无完整上线经营页面的核验记录，请在提交微信审核前准备截图。</p>
      <p v-if="!record.configured" class="notice">平台服务商接入尚未配置完成，暂时无法上传，请先完成平台配置。</p>
      <p v-if="!record.editable">申请已提交，待微信允许修改资料后再补充或移除截图。</p>
      <p v-if="!auth.can('merchant:edit')">你只有查看权限，上传与移除需商户编辑权限。</p>
      <p role="status">已准备 {{ record.pictures.length }} / 5 张</p>
      <ol v-if="record.pictures.length"><li v-for="(picture, index) in record.pictures" :key="picture">店铺页面截图 {{ index + 1 }}<button v-if="writable" class="btn btn--secondary btn--sm" :disabled="busy" @click="remove(picture)">移除第 {{ index + 1 }} 张</button></li></ol>
      <p v-else>尚未准备截图。</p>
      <label v-if="writable" class="upload">上传并保存截图（JPG / PNG，每张不超过5MB，最多5张）<input type="file" accept="image/png,image/jpeg" :disabled="busy || !record.configured || record.pictures.length >= 5" @change="upload" /></label>
      <p class="muted">此入口仅处理店铺页面截图，不展示商户身份证或银行账户资料。</p>
    </div>
  </section>
</template>

<style scoped>
.materials-page{max-width:900px;margin:auto;line-height:1.7}.materials-page h2{font-size:24px;margin:20px 0 10px}.back{color:var(--brand-700)}.card{margin-top:24px;border:1px solid var(--border);border-radius:16px;background:var(--card-bg);padding:24px}.error{color:#b42318}.notice{background:var(--n-100);padding:12px;border-radius:8px}.muted{color:var(--n-600);font-size:13px}.upload{display:flex;gap:12px;flex-direction:column;margin:20px 0}.upload input{max-width:100%}li{padding:8px 0}li button{margin-left:16px}@media(max-width:600px){.card{padding:16px}.materials-page h2{font-size:21px}li button{margin-left:8px}}
</style>
