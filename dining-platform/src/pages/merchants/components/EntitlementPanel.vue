<script setup>
import { ref, watch, onBeforeUnmount } from 'vue'
import { fetchEntitlements } from '../api.js'
import { getToken } from '@/api/client.js'
const props=defineProps({merchantId:{type:String,required:true}})
const view=ref(null),loading=ref(false),error=ref('')
let epoch=0
const states={ACTIVE:'服务中',TRIAL:'试用中',GRACE:'宽限期',RESTRICTED_NEW:'限制新增业务',NOT_STARTED:'服务尚未开始',UNCONFIGURED:'服务待配置',TERMINATED:'服务已终止'}
const capabilities={stored_card:'储值充值',paid_card:'付费会员卡',coupon_package:'券包营销',multi_shop:'多门店',advanced_report:'高级报表'}
const sourceNames={CONTRACT:'服务合同',CONTRACT_OVERRIDE:'合同补充授权',MIGRATION_OBSERVED:'迁移记录',BASE:'合同基础权益',SUBSCRIPTION:'订阅合同',GIFT:'赠送授权',PROMOTION:'活动授权',SUPPLEMENT:'补充授权'}
function scopeText(scope){return scope?.mode==='TENANT'?'全部门店':scope?.mode==='SHOP_SET'?`指定门店：${(scope.shopIds||[]).join('、')}`:'作用域未确认'}
const reasons={NO_CURRENT_CONTRACT:'尚未配置当前合同',SOURCE_CONFLICT:'权益来源冲突，需要核对',MERCHANT_UNAVAILABLE:'商户当前不可访问',UNCONFIGURED:'服务配置尚未完成',SNAPSHOT_HASH_MISMATCH:'合同快照校验未通过',INVALID_SNAPSHOT:'合同内容待核对',NOT_STARTED:'服务尚未开始',RESTRICTED_NEW:'服务已限制新增业务',CAPABILITY_DISABLED:'该功能当前未启用',SHOP_CONTEXT_REQUIRED:'需要确认具体门店'}
function reasonText(code){return reasons[code] || '服务配置待核对，请联系平台处理'}
function time(value){
  if(value==null)return '未配置'
  if(typeof value!=='number'||!Number.isFinite(value))return '时间待核对'
  const date=new Date(value)
  if(Number.isNaN(date.getTime()))return '时间待核对'
  return new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hourCycle:'h23'}).format(date)
}
async function load(){
  const own=++epoch,id=props.merchantId,token=getToken(),live=()=>own===epoch&&id===props.merchantId&&token===getToken()
  view.value=null;error.value='';loading.value=true
  try{const result=await fetchEntitlements(id);if(!live())return;if(!result?.serviceState)throw new Error('服务信息回执不完整');view.value=result}
  catch(e){if(live())error.value=e.code===2003?'当前账号无权查看服务合同':e.message||'服务信息读取失败'}
  finally{if(live())loading.value=false}
}
watch(()=>props.merchantId,load,{immediate:true});onBeforeUnmount(()=>{epoch++})
</script>
<template>
  <section class="entitlement-panel" aria-live="polite">
    <header><h3>当前服务与权益</h3><button class="btn btn--secondary btn--sm ui-focusable" :disabled="loading" @click="load">刷新</button></header>
    <p v-if="loading">正在读取当前合同…</p>
    <p v-else-if="error" class="error" role="alert">{{ error }}</p>
    <template v-else-if="view">
      <p class="state">{{ states[view.serviceState] || '服务状态待核对' }}</p>
      <p v-if="view.serviceState==='UNCONFIGURED'" class="hint">尚无可用的服务合同，不能据历史套餐或到期字段推定已开通。</p>
      <p v-else-if="['RESTRICTED_NEW','TERMINATED','NOT_STARTED'].includes(view.serviceState)" class="hint">新增业务受限；原交易查询与善后仍需符合当前身份、岗位和原单条件。</p>
      <dl>
        <dt>订阅编号</dt><dd>{{ view.subscriptionNo || '未配置' }}</dd>
        <dt>套餐版本</dt><dd>{{ view.packageVersion ?? '未知' }}</dd>
        <dt>配置状态</dt><dd>{{ view.configurationStatus==='READY'?'已配置':view.configurationStatus==='CONFLICT'?'来源冲突':'配置不完整' }}</dd>
        <dt>服务开始</dt><dd>{{ time(view.serviceStart) }}</dd>
        <dt>服务结束</dt><dd>{{ time(view.serviceEnd) }}</dd>
        <dt>宽限结束</dt><dd>{{ time(view.graceEnd) }}</dd>
      </dl>
      <ul v-if="view.capabilities?.length" class="capabilities">
        <li v-for="(cap,index) in view.capabilities" :key="`${cap.code}-${index}`">
          <strong>{{ capabilities[cap.code] || cap.code }}</strong> · {{ cap.allowed?'当前可用':'当前不可用' }}
          <p class="hint">{{ scopeText(cap.scope) }} · 有效至 {{ time(cap.validTo) }}</p>
          <details v-if="cap.sources?.length"><summary>查看授权来源</summary><p v-for="(source,n) in cap.sources" :key="n" class="hint">{{ sourceNames[source.type] || source.type }} · {{ source.reference || '无编号' }} · {{ source.enabled?'授权':'限制' }} · {{ scopeText(source.scope) }} · {{ time(source.validFrom) }} 至 {{ time(source.validTo) }}</p></details>
        </li>
      </ul>
      <ul v-if="view.quotas?.length" class="capabilities">
        <li v-for="quota in view.quotas" :key="quota.resource">{{ quota.resource==='SHOP'?'门店额度':quota.resource==='STAFF'?'账号额度':quota.resource }}：{{ quota.mode==='UNLIMITED'?'不限':quota.mode === 'LIMITED' && quota.limit!=null?quota.limit:'未配置' }}；已用 {{ quota.used==null?'未知':quota.used }}<span v-if="quota.countingStatus==='UNAVAILABLE'">（统计暂不可用）</span></li>
      </ul>
      <details v-if="view.reasonCodes?.length"><summary>查看状态原因</summary><p class="hint">{{ view.reasonCodes.map(reasonText).join('；') }}</p></details>
      <p class="hint">核对时间 {{ time(view.evaluatedAt) }}（北京时间） · 权益版本 {{ view.entitlementVersion }}。实际操作会重新核验当前资格。</p>
    </template>
  </section>
</template>
<style scoped>
.entitlement-panel{padding:20px;background:var(--card-bg);border:1px solid var(--border);border-radius:var(--r-lg);min-width:0}
header{display:flex;align-items:center;justify-content:space-between;gap:12px}h3{margin:0;font-size:16px;color:var(--n-900)}.state{font-size:20px;font-weight:600;color:var(--brand-700);margin:16px 0 8px}.hint{font-size:13px;line-height:1.6;color:var(--n-600);overflow-wrap:anywhere}.error{color:var(--danger-text)}dl{display:grid;grid-template-columns:88px minmax(0,1fr);gap:9px 12px;font-size:14px}dt{color:var(--n-600)}dd{margin:0;overflow-wrap:anywhere;font-variant-numeric:tabular-nums}.capabilities{padding:0;list-style:none}.capabilities>li{border-top:1px solid var(--border);padding:12px 0;font-size:14px}.capabilities p{margin:4px 0}summary{cursor:pointer;font-size:13px;color:var(--brand-700);min-height:32px;padding:7px 0}
</style>
