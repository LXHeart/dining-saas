<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import QRCode from 'qrcode'
import { api, captureIdentity, isCurrentIdentity } from '@/api/index.js'
import { UiButton, UiCard } from '@/components/ui/index.js'
const record=ref(null), form=ref({}), busy=ref(false), error=ref(''), notice=ref(''), qr=ref(''), dirty=ref(false)
const identity=captureIdentity(); let disposed=false
const current=()=>!disposed && isCurrentIdentity(identity)
onBeforeUnmount(()=>{disposed=true;form.value={};qr.value=''})
const editable=computed(()=>record.value && ['DRAFT','APPLYMENT_STATE_REJECTED','APPLYMENT_STATE_EDITTING'].includes(record.value.state))
const labels={DRAFT:'填写开通资料',SUBMITTING:'提交结果待查询',QUERY_REQUIRED:'提交结果待查询',APPLYMENT_STATE_EDITTING:'待补充资料',APPLYMENT_STATE_AUDITING:'微信审核中',APPLYMENT_STATE_REJECTED:'请修改申请资料',APPLYMENT_STATE_TO_BE_CONFIRMED:'待验证结算账户',APPLYMENT_STATE_TO_BE_SIGNED:'待管理员签约',APPLYMENT_STATE_SIGNING:'签约处理中',APPLYMENT_STATE_FINISHED:'签约完成',APPLYMENT_STATE_CANCELED:'申请已取消'}
const groups=[
 {title:'经营主体',fields:[['merchantName','营业执照商户名称'],['merchantShortname','对外展示简称'],['licenseNumber','统一社会信用代码'],['legalPerson','法定代表人姓名'],['licenseAddress','注册地址'],['licenseBegin','营业期限开始','date'],['licenseEnd','营业期限结束（或长期）'],['servicePhone','客服电话']]},
 {title:'管理员与法人',fields:[['contactName','管理员姓名（法人）'],['contactPhone','管理员手机号','tel'],['contactEmail','管理员邮箱','email'],['idCardName','身份证姓名'],['idCardNumber','身份证号码'],['idCardAddress','身份证住址'],['idBegin','证件有效期开始','date'],['idEnd','证件有效期结束（或长期）']]},
 {title:'结算账户',fields:[['accountName','账户名称'],['accountBank','开户银行'],['bankAddressCode','开户银行省市区编码'],['bankBranchId','开户行联行号'],['bankName','开户支行全称'],['accountNumber','银行账号']]}
]
const materials=[['licenseCopy','营业执照'],['idCardCopy','身份证人像面'],['idCardNational','身份证国徽面'],['qualifications','餐饮经营资质'],['miniProgramPics','小程序经营页面']]
async function apply(value,reset=true){
 if(!current())return;record.value=value
 if(reset){form.value=structuredClone(value.form||{});dirty.value=false}
 qr.value=''
 if(value.signUrl){const url=await QRCode.toDataURL(value.signUrl,{width:248,margin:2});if(current()&&record.value.signUrl===value.signUrl)qr.value=url}
}
async function run(action, message=''){
 if(busy.value)return;busy.value=true;error.value='';notice.value=''
 try{await apply(await action());if(current())notice.value=message}
 catch(e){if(current())error.value=e.message||'操作未完成，请重新读取进度'}finally{if(current())busy.value=false}
}
onMounted(()=>run(()=>api.payOnboarding.read()))
function save(){run(()=>api.payOnboarding.save({expectedVersion:Number(record.value.version),form:JSON.parse(JSON.stringify(form.value))}),'开通资料已保存，可继续编辑或提交审核')}
function submit(){run(()=>api.payOnboarding.submit(Number(record.value.version)),'申请已提交，请查询审核进度')}
async function upload(event,key){
 const file=event.target.files?.[0];if(!file)return
 if(file.size>5*1024*1024||!['image/jpeg','image/png'].includes(file.type)){error.value='请选择5MB以内的JPG或PNG图片';return}
 busy.value=true;error.value=''
 try{const data=await new Promise((resolve,reject)=>{const reader=new FileReader();reader.onload=()=>resolve(String(reader.result).split(',')[1]);reader.onerror=reject;reader.readAsDataURL(file)})
 const uploaded=await api.payOnboarding.upload({filename:file.name,content:data});if(!current())return
 if(['qualifications','miniProgramPics'].includes(key)){const list=form.value[key]||[];form.value[key]=[...list,uploaded.mediaId].slice(-5)}else form.value[key]=uploaded.mediaId
 dirty.value=true;notice.value='材料已上传，请保存资料'
 }catch(e){if(current())error.value=e.message||'上传失败，请重试'}finally{if(current())busy.value=false;event.target.value=''}
}
function addBeneficiary(){form.value.beneficiaries=[...(form.value.beneficiaries||[]),{}];dirty.value=true}
async function uploadBeneficiary(event,index,key){
 const file=event.target.files?.[0];if(!file)return;if(file.size>5*1024*1024){error.value='图片不能超过5MB';return}
 busy.value=true;try{const content=await new Promise((resolve,reject)=>{const r=new FileReader();r.onload=()=>resolve(String(r.result).split(',')[1]);r.onerror=reject;r.readAsDataURL(file)})
 const result=await api.payOnboarding.upload({filename:file.name,content});if(current()){form.value.beneficiaries[index][key]=result.mediaId;dirty.value=true}}
 catch(e){if(current())error.value=e.message}finally{if(current())busy.value=false;event.target.value=''}
}
</script>
<template>
 <main class="opening">
  <header><div><p class="eyebrow">门店经营 · 微信收款</p><h1>开通商户收款</h1><p>完成经营资料与签约，顾客付款归属你的商户账户。</p></div><span class="state">{{record?.productReady?'已开通收款':labels[record?.state]||'正在读取'}}</span></header>
  <p v-if="error" role="alert" class="message error">{{error}}</p><p v-if="notice" role="status" class="message">{{notice}}</p>
  <p v-if="record && !record.configured" class="message">平台服务商接入正在准备中。你可以先保存开通资料，待平台配置完成后上传材料与提交审核。</p>
  <div class="opening-grid" v-if="record">
   <div>
    <UiCard class="status-card"><template #header>开通进度</template>
      <div class="steps"><span>填写资料</span><span>微信审核</span><span>账户验证与签约</span><span>开通收款</span></div>
      <p>当前：{{labels[record.state]||record.state}}</p><p v-if="record.businessCode" class="muted">申请编号 {{record.businessCode}}</p>
      <p v-if="record.state==='APPLYMENT_STATE_FINISHED'&&!record.productReady">签约已完成，等待平台核验小程序绑定与支付权限。</p>
      <p v-for="(message,index) in record.feedback" :key="index" class="error">{{message}}</p>
      <UiButton :disabled="busy||!record.businessCode" variant="secondary" @click="run(()=>api.payOnboarding.refresh())">查询审核进度</UiButton>
      <UiButton :disabled="busy" variant="ghost" @click="run(()=>api.payOnboarding.read())">重新读取已保存资料</UiButton>
    </UiCard>
    <form @submit.prevent="save" @input="dirty=true">
     <fieldset :disabled="busy||!editable">
      <UiCard><template #header>主体类型</template><label>经营主体<select v-model="form.subjectType"><option value="">请选择</option><option value="SUBJECT_TYPE_ENTERPRISE">企业</option><option value="SUBJECT_TYPE_INDIVIDUAL">个体工商户</option></select></label></UiCard>
      <UiCard v-for="group in groups" :key="group.title"><template #header>{{group.title}}</template><div class="fields"><label v-for="[key,title,type] in group.fields" :key="key">{{title}}<input v-model="form[key]" :type="type||'text'" maxlength="512" autocomplete="off" /></label>
       <label v-if="group.title==='结算账户'">账户类型<select v-model="form.bankAccountType"><option value="">请选择</option><option value="BANK_ACCOUNT_TYPE_CORPORATE">对公账户</option><option v-if="form.subjectType==='SUBJECT_TYPE_INDIVIDUAL'" value="BANK_ACCOUNT_TYPE_PERSONAL">经营者个人账户</option></select></label>
      </div></UiCard>
      <UiCard><template #header>申请材料</template><div class="materials"><label v-for="[key,title] in materials" :key="key">{{title}}<span class="muted">{{Array.isArray(form[key])?`已上传 ${form[key].length} 份（最多5份）`:form[key]?'已上传':'尚未上传'}}</span><input type="file" accept="image/png,image/jpeg" :disabled="!record.configured" @change="upload($event,key)" /></label></div></UiCard>
      <UiCard v-if="form.subjectType==='SUBJECT_TYPE_ENTERPRISE'"><template #header>受益所有人</template><label class="check"><input type="checkbox" v-model="form.owner" /> 法定代表人是唯一受益所有人</label>
       <template v-if="!form.owner"><div v-for="(beneficiary,index) in (form.beneficiaries||[])" :key="index" class="beneficiary"><div class="fields"><label v-for="[key,title] in [['name','姓名'],['number','身份证号'],['address','住址'],['begin','有效期开始'],['end','有效期结束（或长期）']]" :key="key">{{title}}<input v-model="beneficiary[key]" maxlength="512" /></label><label v-for="[key,title] in [['copy','身份证人像面'],['national','身份证国徽面']]" :key="key">{{title}} {{beneficiary[key]?'已上传':''}}<input type="file" accept="image/png,image/jpeg" :disabled="!record.configured" @change="uploadBeneficiary($event,index,key)" /></label></div><button type="button" @click="form.beneficiaries.splice(index,1);dirty=true">移除此人</button></div><UiButton type="button" variant="secondary" :disabled="(form.beneficiaries||[]).length>=4" @click="addBeneficiary">添加受益所有人</UiButton></template>
      </UiCard>
     </fieldset>
     <div class="actions" v-if="editable"><UiButton type="submit" :disabled="busy">保存资料</UiButton><UiButton type="button" :disabled="busy||dirty||!record.configured||!record.businessCode" variant="secondary" @click="submit">提交微信审核</UiButton><span class="muted">{{dirty?'有未保存修改，请先保存':'提交前请核对资料与材料'}}</span></div>
    </form>
   </div>
   <aside><UiCard><template #header>验证与签约</template><template v-if="qr"><img :src="qr" alt="微信支付验证与签约二维码" width="248" height="248" /><p>请商户管理员使用微信扫码，完成微信页面要求的验证和签约。</p><a :href="record.signUrl" target="_blank" rel="noopener noreferrer">打开微信官方签约页</a></template><p v-else>提交申请后，根据微信审核进度显示验证和签约入口。</p></UiCard><UiCard><template #header>收款去向</template><p>顾客付款 → 你的微信支付商户账户 → 你的结算账户</p><p class="muted">银行到账时间以微信支付的结算规则为准。</p></UiCard></aside>
  </div>
 </main>
</template>
<style scoped>
.opening{color:var(--n-900);max-width:1250px;margin:auto}.opening header{display:flex;justify-content:space-between;align-items:center;gap:20px;margin-bottom:24px}.eyebrow{font-size:12px;color:var(--n-600)}h1{font-size:26px;margin:5px 0;font-weight:650}header p{margin:8px 0}.state{background:var(--brand-50);color:var(--brand-700);border-radius:99px;padding:9px 16px;white-space:nowrap}.opening-grid{display:grid;grid-template-columns:minmax(0,1fr) 300px;gap:24px}.opening-grid :deep(.ui-card),fieldset>*,aside>*{margin-bottom:18px}fieldset{border:0;padding:0;margin:0;min-width:0}.fields{display:grid;grid-template-columns:1fr 1fr;gap:18px}.fields label,label{display:flex;flex-direction:column;gap:7px;font-size:13px}input,select{border:1px solid var(--n-300);background:var(--n-0);color:inherit;border-radius:6px;min-height:42px;padding:8px;width:100%;box-sizing:border-box}input:focus-visible,select:focus-visible{outline:2px solid var(--brand-500);outline-offset:2px}.steps{display:flex;flex-wrap:wrap;gap:8px;font-size:12px}.steps span{background:var(--n-100);padding:8px;border-radius:5px}.message{background:var(--n-100);padding:14px;border-radius:8px}.error{color:#b42318}.muted{color:var(--n-600);font-size:12px}.materials{display:grid;gap:18px}.actions{display:flex;gap:12px;align-items:center;flex-wrap:wrap;margin-top:20px}.check{flex-direction:row;align-items:center}.check input{width:18px}.beneficiary{margin:18px 0;padding:16px;border:1px solid var(--n-200);border-radius:8px}aside img{max-width:100%;height:auto}aside p{font-size:13px;line-height:1.8}@media(max-width:1000px){.opening-grid{grid-template-columns:1fr}aside{display:grid;grid-template-columns:1fr 1fr;gap:18px}}@media(max-width:600px){.fields,aside{grid-template-columns:1fr}.opening header{display:block}.state{display:inline-block;margin-top:8px}}
</style>
