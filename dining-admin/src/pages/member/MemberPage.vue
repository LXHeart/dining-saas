<script setup>
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import PageNavigation from '@/components/ui/PageNavigation.vue'
import { DataView } from '@/components/ui/index.js'
import { api, getToken } from '@/api/index.js'
import { usePermissionStore } from '@/stores/permission.js'
import { operationKey, moneyToFen } from '@/utils/fundsOperation.js'
import { storedRefundState, storedRefundSegmentText } from '@/utils/refundState.js'

const perm = usePermissionStore()
const route = useRoute(), router = useRouter()
const canViewAssets = computed(() => !blocked.value && perm.can('member:asset:view'))
const canAdjust = computed(() => canViewAssets.value && perm.can('member:asset:adjust') && perm.shopScope?.mode === 'ALL')
const canListAdjustments = computed(() => canViewAssets.value && perm.shopScope?.mode === 'ALL' && (perm.can('member:asset:adjust') || perm.can('member:asset:review')))
const retryPage = ref(1), retryKeyword = ref('')
const page = ref(1), pageSize = ref(20), total = ref(0), appliedKeyword = ref('')
const rows = ref([]), loading = ref(true), keyword = ref(''), error = ref('')
const refundTarget = ref(null), refundAmount = ref(''), refundReason = ref(''), confirming = ref(false), submitting = ref(false)
const pending = ref(null), outcome = ref(null), refundError = ref(''), blocked = ref(false)
const canRefund = computed(() => !blocked.value && perm.can('stored:refund') && perm.can('member:asset:view') && perm.shopScope?.mode === 'ALL')
const COLUMNS = [
  { key: 'nickname', label: '会员', p0: true, title: true }, { key: 'phone', label: '手机号', p1: true },
  { key: 'levelName', label: '等级', p1: true }, { key: 'point', label: '积分', p1: true },
  { key: 'stored', label: '储值本金', p1: true }, { key: 'gift', label: '赠送金', p1: true },
  { key: 'status', label: '状态', p0: true, labelMap: { active: '正常', frozen: '已冻结' }, toneMap: { active: 'success', frozen: 'danger' } },
  { key: 'createdAt', label: '注册时间' }, { key: 'actions', label: '操作', align: 'right', width: '110px' },
]
let generation = 0, listRequest = 0, refundRequest = 0, disposed = false
const identity = () => `${perm.user?.merchantId || ''}:${perm.user?.id || ''}`
const recoveryKey = () => `dining_member_refund:${identity()}`
const current = (g,t,i) => !disposed && generation === g && getToken() === t && identity() === i
const terminalRefund = value => storedRefundState(value).terminal
const unresolved = computed(() => !!pending.value && !terminalRefund(outcome.value))
const refundFen = computed(() => { try { return moneyToFen(refundAmount.value) } catch { return 0 } })
const refundOverBalance = computed(() => refundTarget.value && (refundTarget.value.storedFen == null || refundFen.value > refundTarget.value.storedFen))
const resultText = computed(() => storedRefundState(outcome.value).title)
const segmentText = storedRefundSegmentText

function persist(value) { if(value) sessionStorage.setItem(recoveryKey(),JSON.stringify(value)); else sessionStorage.removeItem(recoveryKey()); pending.value=value }
function loseAccess() { blocked.value=true; rows.value=[]; refundTarget.value=null; pending.value=null; outcome.value=null }
function failure(e) {
  if(e.code===4090)return
  if([2001,2002,2003,2004].includes(e.code)){loseAccess();error.value='当前账号不能继续查看或受理该退款';return}
  refundError.value = e.code===404 ? '暂未查到原请求，不能据此判断未受理；请保留原请求核对' : e.code>0 ? e.message : '连接中断，结果待确认，请查询原请求'
}
function applyResult(result) {
  outcome.value=result
  if(terminalRefund(result)) persist(null)
  else if(result && pending.value) persist({ ...pending.value, queryOnly: true, refundNo: result.refundNo || pending.value.refundNo })
}
function openRefund(row) {
  if(!canRefund.value||unresolved.value||row.storedFen==null||row.storedFen<=0)return
  refundTarget.value=row;refundAmount.value='';refundReason.value='';confirming.value=false;refundError.value=''
}
async function submitRefund(resume=false) {
  if(!canRefund.value||submitting.value)return
  // Once the original request is known, only query it; legacy records cannot be replayed.
  if(resume && (outcome.value || pending.value?.queryOnly))return
  if(!resume && (!confirming.value||unresolved.value||!refundTarget.value||!refundFen.value||refundOverBalance.value))return
  const g=generation,t=getToken(),i=identity(),r=++refundRequest
  submitting.value=true;refundError.value=''
  try {
    if(!resume) persist({requestId:operationKey('sr'),memberId:String(refundTarget.value.id),refundAmount:refundFen.value,reason:refundReason.value.trim()||'会员申请储值退款'})
    const intent=pending.value;if(!intent)return
    const res=await api.account.memberStoredRefund(intent.memberId,intent.refundAmount,intent.reason,intent.requestId)
    if(!current(g,t,i)||r!==refundRequest)return
    applyResult(res.data);refundTarget.value=null
    await load()
  } catch(e){if(current(g,t,i)&&r===refundRequest)failure(e)}
  finally{if(current(g,t,i)&&r===refundRequest)submitting.value=false}
}
async function queryRefund() {
  if(!canRefund.value||!pending.value||submitting.value)return
  const g=generation,t=getToken(),i=identity(),r=++refundRequest,intent=pending.value
  submitting.value=true;refundError.value=''
  try{const result=await api.account.memberStoredRefundResult(intent.memberId,intent.requestId);if(current(g,t,i)&&r===refundRequest){applyResult(result);await load()}}
  catch(e){if(current(g,t,i)&&r===refundRequest)failure(e)}finally{if(current(g,t,i)&&r===refundRequest)submitting.value=false}
}
async function load(targetPage = page.value, searchTerm = keyword.value.trim()) {
  retryPage.value = targetPage; retryKeyword.value = searchTerm
  const g=generation,t=getToken(),i=identity(),r=++listRequest;loading.value=true;error.value=''
  try{const result=await api.account.memberList(searchTerm, {page:targetPage,pageSize:pageSize.value});if(current(g,t,i)&&r===listRequest){rows.value=result.records;page.value=result.page;pageSize.value=result.pageSize;total.value=result.total;appliedKeyword.value=searchTerm}}
  catch(e){if(current(g,t,i)&&r===listRequest){rows.value=[];error.value=e.message?.replace(/^PHONE_SEARCH_UNAVAILABLE[：:]\s*/, '')||'会员资料暂不可用';if([2001,2003].includes(e.code)&&!e.message?.startsWith('PHONE_SEARCH_UNAVAILABLE'))loseAccess()}}
  finally{if(current(g,t,i)&&r===listRequest)loading.value=false}
}
function search() { return load(1) }
function changePage(targetPage) { return load(targetPage, appliedKeyword.value) }
async function openAssets(row) {
  if (!canViewAssets.value || row.assetAccess !== 'ALLOWED') return
  const query = { page: String(page.value), keyword: appliedKeyword.value }
  await router.replace({ path: '/member', query })
  return router.push({ path: `/member/${encodeURIComponent(row.id)}/assets`, query: { listPage: query.page, listKeyword: query.keyword } })
}
async function restore() {
  try {const value=JSON.parse(sessionStorage.getItem(recoveryKey())||'null');if(value?.requestId&&value?.memberId&&Number.isSafeInteger(value.refundAmount)&&value.refundAmount>0)pending.value=value}
  catch{refundError.value='原退款恢复记录不可读，请先核对原请求，勿重复受理';blocked.value=true}
  const target = Number(route.query.page)
  keyword.value = typeof route.query.keyword === 'string' ? route.query.keyword : ''
  await load(Number.isSafeInteger(target) && target > 0 ? target : 1);if(pending.value)await queryRefund()
}
watch(identity,()=>{++generation;loseAccess();loading.value=false;submitting.value=false})
onBeforeUnmount(()=>{disposed=true;++generation})
onMounted(restore)
</script>

<template>
  <div class="mp">
    <p class="mp__rule">本主体共享会员资料；资产按独立授权展示。退款渠道限制在受理时核验。</p>
    <div class="mp__bar"><button v-if="canListAdjustments" type="button" class="mp__btn" @click="router.push('/member/asset-adjustments')">资产调整申请与复核</button><button v-if="canViewAssets" type="button" class="mp__btn" @click="router.push('/member/asset-adjustment-policy')">资产调整政策</button></div>
    <p v-if="error" role="alert">{{ error }} <button type="button" class="mp__btn" :disabled="loading" @click="load(retryPage, retryKeyword)">重试加载</button></p>
    <section v-if="pending || outcome || refundError" class="mp__meta" aria-label="原退款请求">
      <p>{{ resultText }}</p>
      <p v-if="pending">原请求：{{ pending.requestId }} · 会员编号 {{ pending.memberId }} · 本金 ¥{{ (pending.refundAmount / 100).toFixed(2) }}</p>
      <p v-if="outcome">退款单：{{ outcome.refundNo }}</p>
      <ul v-if="outcome?.segments?.length" aria-label="储值退款分段结果">
        <li v-for="segment in outcome.segments" :key="segment.seq">第 {{ segment.seq }} 段 · ¥{{ (segment.amount / 100).toFixed(2) }} · {{ segmentText(segment) }}</li>
      </ul>
      <p v-if="refundError" role="alert">{{ refundError }}</p>
      <button v-if="pending && canRefund" class="mp__btn" :disabled="submitting" @click="queryRefund">查询原请求</button>
      <button v-if="pending && canRefund && !outcome && !pending.queryOnly" class="mp__btn" :disabled="submitting" @click="submitRefund(true)">按原内容重试提交</button>
    </section>
    <!-- 工具条：搜索 -->
    <div class="mp__bar">
      <input
        v-model="keyword"
        class="mp__search"
        type="search"
        placeholder="搜索会员昵称"
        @keyup.enter="search"
      />
      <button type="button" class="mp__btn" @click="search">查询</button>
    </div>

    <DataView
      v-if="!error"
      :columns="COLUMNS"
      :rows="rows"
      :loading="loading"
      :error="error"
      empty-title="暂无会员"
    >
      <template #actions="{ row }">
        <button v-if="canViewAssets && row.assetAccess === 'ALLOWED'" type="button" class="mp__btn" @click="openAssets(row)">资产流水</button>
        <button v-if="canAdjust && row.assetAccess === 'ALLOWED'" type="button" class="mp__btn" @click="router.push('/member/' + encodeURIComponent(row.id) + '/asset-adjustments/new')">申请资产调整</button>
        <button
          v-if="canRefund"
          type="button"
          class="mp__refund"
          :disabled="unresolved || row.storedFen == null || row.storedFen <= 0"
          @click="openRefund(row)"
        >
          储值退款
        </button>
        <span v-else class="mp__norefund">—</span>
      </template>
    </DataView>
    <PageNavigation :page="page" :page-size="pageSize" :total="total" :loading="loading" @change="changePage" />

    <!-- 受理弹窗 -->
    <div v-if="refundTarget" class="mp__mask" @click.self="!submitting && !unresolved && (refundTarget = null)">
      <div class="mp__dialog" role="dialog" aria-label="储值退款受理">
        <h2 class="mp__dialog-title">储值退款受理</h2>

        <dl class="mp__meta">
          <div><dt>会员</dt><dd>{{ refundTarget.nickname }}</dd></div>
          <div><dt>手机号</dt><dd>{{ refundTarget.phone }}</dd></div>
          <div><dt>当前可用本金</dt><dd class="mp__amount">¥{{ (refundTarget.storedFen / 100).toFixed(2) }}</dd></div>
          <div><dt>赠送金</dt><dd>{{ refundTarget.gift }}（不退不折现）</dd></div>
        </dl>

        <template v-if="!confirming && !unresolved">
          <label class="mp__field">
            <span>退款金额（元）</span>
            <input
              v-model="refundAmount"
              type="number"
              min="0.01"
              :max="(refundTarget.storedFen / 100)"
              step="0.01"
              placeholder="最多退本金部分"
            />
            <em v-if="refundOverBalance" class="mp__err">超出当前可用本金，赠送金不可退</em>
          </label>
          <label class="mp__field">
            <span>原因（选填）</span>
            <input v-model="refundReason" type="text" maxlength="50" placeholder="如：会员申请不再到店" />
          </label>
          <p class="mp__rule">
            仅退本金、按充值单原路退回（支付满 1 年的部分需线下处理）；退款后赠送金保留在账户内继续消费。
          </p>
          <div class="mp__ops">
            <button type="button" class="mp__btn"  :disabled="submitting || unresolved" @click="refundTarget = null">取消</button>
            <button
              type="button"
              class="mp__btn mp__btn--primary"
              :disabled="!refundFen || refundOverBalance"
              @click="confirming = true"
            >
              下一步
            </button>
          </div>
        </template>

        <p v-if="refundError" role="alert">{{ refundError }}</p>
        <button v-if="unresolved" class="mp__btn" @click="refundTarget = null">关闭窗口并核对原请求</button>
        <!-- 二次确认：资金操作必须让操作人看清金额再落键 -->
        <template v-if="confirming && !unresolved">
          <p class="mp__confirm">
            确认给 <b>{{ refundTarget.nickname }}</b> 退本金
            <b class="mp__amount">¥{{ (refundFen / 100).toFixed(2) }}</b>？
            将按原充值渠道提交受理；受理结果不代表到账。
          </p>
          <div class="mp__ops">
            <button type="button" class="mp__btn" :disabled="submitting || unresolved" @click="confirming = false">返回修改</button>
            <button
              type="button"
              class="mp__btn mp__btn--primary"
              :disabled="submitting || unresolved"
              @click="submitRefund(false)"
            >
              {{ submitting ? '受理中…' : '确认退款' }}
            </button>
          </div>
        </template>
      </div>
    </div>
  </div>
</template>

<style scoped>
.mp {
  display: flex;
  flex-direction: column;
  gap: var(--gap-card);
}

.mp__bar {
  display: flex;
  gap: 8px;
}
.mp__search {
  flex: 1;
  min-width: 0;
  max-width: 320px;
  height: 38px;
  padding: 0 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  font-size: var(--fs-body-sm);
}
.mp__btn {
  height: 38px;
  padding: 0 16px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  color: var(--n-800);
  font-weight: 600;
  cursor: pointer;
}
.mp__btn--primary {
  border-color: var(--brand-600);
  background: var(--brand-600);
  color: #fff;
}
.mp__btn,
.mp__refund {
  flex-shrink: 0;
  white-space: nowrap;
}
.mp__btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.mp__refund {
  height: 30px;
  padding: 0 10px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--card-bg);
  font-size: var(--fs-caption);
  cursor: pointer;
}
.mp__refund:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
.mp__norefund {
  color: var(--n-500);
}

.mp__mask {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgb(0 0 0 / 40%);
}
.mp__dialog {
  width: min(420px, calc(100vw - 32px));
  max-height: calc(100dvh - 32px);
  overflow-y: auto;
  padding: 20px;
  border-radius: var(--r-md);
  background: var(--card-bg);
}
.mp__dialog-title {
  margin: 0 0 14px;
  font-size: var(--fs-title-section);
}
.mp__meta {
  margin: 0 0 14px;
  padding: 10px 12px;
  border-radius: var(--r-sm);
  background: var(--n-50);
}
.mp__meta > div {
  display: flex;
  justify-content: space-between;
  padding: 3px 0;
  font-size: var(--fs-caption);
}
.mp__meta dt {
  color: var(--n-600);
}
.mp__amount {
  color: var(--brand-700, var(--brand-600));
  font-weight: 700;
}
.mp__field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 12px;
  font-size: var(--fs-caption);
  color: var(--n-700);
}
.mp__field input {
  height: 38px;
  padding: 0 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  font-size: var(--fs-body-sm);
}
.mp__err {
  color: var(--danger-text, #c0392b);
  font-style: normal;
}
.mp__rule {
  margin: 0 0 14px;
  font-size: var(--fs-label);
  color: var(--n-600);
  line-height: 1.6;
}
.mp__confirm {
  margin: 4px 0 16px;
  font-size: var(--fs-body-sm);
  line-height: 1.7;
}
.mp__ops {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
@media (max-width: 768px) {
  .mp__btn, .mp__refund { min-height: 44px; }
  .mp__meta { overflow-wrap: anywhere; }
}
</style>
