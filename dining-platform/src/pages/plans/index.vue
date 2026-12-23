<script setup>
import { onMounted, ref } from 'vue'
import { RefreshCw } from 'lucide-vue-next'
import { fmtDateTime, money } from '@/utils/format.js'
import { listPlans } from './api.js'
const plans=ref([]),loading=ref(false),loadError=ref(false)
const names={stored_card:'储值卡',paid_card:'付费会员卡',coupon_package:'券包营销',multi_shop:'多门店',advanced_report:'高级报表'}
const featureName=code=>names[code]||code
const fmtMoney=fen=>fen==null?'未配置':`¥${money(fen,{thousands:true})}`
function parseFeatures(value){try{const items=JSON.parse(value);return Array.isArray(items)?items.filter(x=>typeof x==='string'):[]}catch{return []}}
async function load(){loading.value=true;loadError.value=false;try{const rows=await listPlans();plans.value=Array.isArray(rows)?rows:[]}catch{loadError.value=true}finally{loading.value=false}}
onMounted(load)
</script>

<template>
  <div class="plans">
    <!-- 页头 -->
    <header class="page-head">
      <div>
        <h1>历史套餐模板</h1>
        <p>仅供核对历史记录；当前服务及有效能力以商户合同为准。</p>
      </div>
      <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="load">
        <RefreshCw :size="14" aria-hidden="true" />刷新
      </button>
    </header>

    <!-- 加载中 / 加载失败 -->
    <div v-if="loading" class="state-card"><span class="spin"></span>套餐加载中…</div>
    <div v-else-if="loadError" class="state-card is-error">
      <p>历史套餐列表加载失败，请重试。</p>
      <button type="button" class="btn btn--secondary btn--sm ui-focusable" @click="load">重试</button>
    </div>
    <div v-else-if="!plans.length" class="state-card">暂无历史套餐记录。</div>

    <div v-else class="plan-grid">
      <article
        v-for="plan in plans"
        :key="plan.packageCode"
        class="plan-card"
        :class="{ 'is-off': Number(plan.status) !== 1 }"
      >
        <div class="plan-card__head">
          <strong>{{ plan.name }}</strong>
          <code class="mono">{{ plan.packageCode }}</code>
          <span class="tag" :class="Number(plan.status) === 1 ? 'tag--ok' : ''" style="margin-left: auto">
            {{ Number(plan.status) === 1 ? '历史启用' : '历史停用' }}
          </span>
        </div>

        <div class="plan-card__price num">
          {{ fmtMoney(plan.priceAmount) }}<small>/ {{ plan.periodMonth }} 个月</small>
        </div>
        <p class="plan-card__monthly">历史标价；不据此计算当前月付或年付价格</p>

        <dl class="kv">
          <dt>历史门店上限</dt>
          <dd class="num">{{ plan.maxShop }} 家</dd>
          <dt>历史账号上限</dt>
          <dd class="num">{{ plan.maxStaff }} 个</dd>
          <dt>历史默认功能</dt>
          <dd class="plan-card__features">
            <span v-for="f in parseFeatures(plan.featuresJson)" :key="f" class="tag tag-feature">
              {{ featureName(f) }}
            </span>
            <template v-if="!parseFeatures(plan.featuresJson).length">—</template>
          </dd>
        </dl>

        <p class="plan-card__meta">更新于 {{ fmtDateTime(plan.updatedAt) }}</p>
        <p v-if="Number(plan.status) !== 1" class="plan-card__offnote">历史已下架记录</p>


      </article>
    </div>

    <!-- 范围说明（后端无新增/删除接口） -->
    <div class="gapnote">
      <b>范围说明</b>
      旧套餐修改、商户功能开关及自动出账已关闭。正式订阅、报价与授权须通过明确合同配置。
    </div>

  </div>
</template>

<style scoped>
/* ---------- 页头 ---------- */
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 20px;
}
.page-head h1 {
  margin: 0 0 4px;
  font-size: var(--fs-title-page);
  font-weight: 600;
  color: var(--n-900);
}
.page-head p {
  margin: 0;
  font-size: var(--fs-body-sm);
  color: var(--n-600);
}

/* ---------- 加载/错误/空态 ---------- */
.state-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 48px 24px;
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
  color: var(--n-600);
  font-size: var(--fs-body-sm);
}
.spin {
  width: 20px;
  height: 20px;
  border-radius: 50%;
  border: 2px solid var(--n-200);
  border-top-color: var(--brand-500);
  animation: spin 0.8s linear infinite;
}
@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

/* ---------- 套餐卡片 ---------- */
.plan-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 20px;
}
@media (max-width: 1280px) {
  .plan-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 1024px) {
  .plan-grid {
    grid-template-columns: 1fr;
  }
}
.plan-card {
  display: flex;
  flex-direction: column;
  padding: 20px;
  background: var(--card-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
}
.plan-card__head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.plan-card__head strong {
  font-size: var(--fs-title-card);
  color: var(--n-900);
}
.plan-card__head code {
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.plan-card__price {
  margin-top: 12px;
  font-size: var(--fs-display-sm);
  font-weight: 700;
  color: var(--n-900);
}
.plan-card__price small {
  margin-left: 6px;
  font-size: var(--fs-body-sm);
  font-weight: 400;
  color: var(--n-600);
}
.plan-card__monthly {
  margin: 2px 0 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.kv {
  display: grid;
  grid-template-columns: 76px 1fr;
  gap: 8px 12px;
  margin: 16px 0 0;
  font-size: var(--fs-body-sm);
}
.kv dt {
  color: var(--n-600);
}
.kv dd {
  margin: 0;
  color: var(--n-800);
}
.plan-card__features {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}
/* 功能码标签：品牌蓝系（.tag 基类来自 base.css，这里只补配色令牌） */
.tag-feature {
  background: var(--brand-50);
  border-color: var(--brand-200);
  color: var(--brand-700);
}
.tag-feature::before {
  background: var(--brand-500);
  opacity: 1;
}
/* 已下架：灰态标记（PD6 中性），价格与名称降灰但仍可读 */
.plan-card.is-off {
  background: var(--n-50);
}
.plan-card.is-off .plan-card__price,
.plan-card.is-off .plan-card__head strong {
  color: var(--n-600);
}
.plan-card__offnote {
  margin: 8px 0 0;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.plan-card__meta {
  margin: 12px 0 0;
  font-size: var(--fs-caption);
  color: var(--n-400);
}
.plan-card__ops {
  display: flex;
  justify-content: flex-end;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--divider);
}

/* ---------- 范围说明 ---------- */
.gapnote {
  margin-top: 20px;
  padding: 12px 16px;
  border: 1px solid var(--warning-border);
  border-radius: var(--r-md);
  background: var(--warning-bg);
  font-size: var(--fs-body-sm);
  color: var(--n-700);
}
.gapnote b {
  margin-right: 8px;
  color: var(--warning-text);
}

</style>
