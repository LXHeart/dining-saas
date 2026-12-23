<script setup>
/**
 * /table/:id/order 点单（02 §5.1 S3–S5）
 *
 * 三条环境约束：单手持机、手可能湿、可能被打断 →
 *  - 主操作永远在屏幕下 1/3（吸底购物车栏）
 *  - 尽量不弹系统键盘：数量一律用 chips / 步进器
 *  - 任何一步中断回来不丢数据（购物车写 localStorage 草稿）
 *
 * ★ 售罄菜品与后厨 KDS 共用同一份实时数据：后厨一估清，这里必须立刻变售罄且不可加。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { useRoute, useRouter } from 'vue-router'
import { ShoppingCart } from '@/icons.js'
import { UiButton, UiChip, UiDrawer, UiStepper, UiTag, ActionBar, ConfirmSheet } from '@/components/ui/index.js'
import { useToastStore } from '@/stores/toast.js'
import { usePermissionStore } from '@/stores/permission.js'
import { api, ApiError, USE_MOCK, getToken, captureContext, isCurrentContext } from '@/api/index.js'
import { useContextLifetime } from '@/composables/useContextLifetime.js'
import { useCandidateLoad } from '@/composables/useCandidateLoad.js'
import CandidateLoadStatus from '@/components/ui/CandidateLoadStatus.vue'
import { useShopContextStore } from '@/stores/shopContext.js'
import { money } from '@/utils/format.js'

const route = useRoute()
const router = useRouter()
const toast = useToastStore()
const perm = usePermissionStore()
const active = useContextLifetime(), shops = useShopContextStore()
const candidates = useCandidateLoad(active)
const ownerContext = captureContext()

const tableId = computed(() => route.params.id)
const categories = ref([])
const dishes = ref([])
const activeCat = ref('')
/** 购物车：{ dishId → { name, price, qty, spec } } */
const cart = ref({})
const loading = ref(true)

const specSheet = ref(false)
const specDish = ref(null)
const specValue = ref('')
const specQty = ref(1)

const cartSheet = ref(false)
const submitting = ref(false)
const pendingOrder = ref(null)
const submitError = ref('')
const recoveryBlocked = ref(false)
const draftKey = ref('')
let ownerToken = ''
let scope = null
const currentToken = () => USE_MOCK ? 'mock' : getToken()
const currentMerchant = () => USE_MOCK ? 'mock' : String(perm.user.merchantId || '')
const ownsDraft = () => active() && isCurrentContext(ownerContext) && scope && ownerToken === currentToken()
  && scope.merchantId === currentMerchant() && scope.actorId === String(perm.user.id) && scope.shopId === shops.selection.shopId && scope.tableId === String(tableId.value)
const cartLocked = computed(() => loading.value || submitting.value || !!pendingOrder.value || recoveryBlocked.value)

const rows = computed(() => (activeCat.value ? dishes.value.filter((d) => d.categoryId === activeCat.value) : dishes.value))
/**
 * 售罄状态**每次渲染时现算**，不写回 cart ——
 * 在 deep watcher 里改 cart 会再次触发同一个 watcher（递归更新）。
 */
const isSoldOut = (dishId) => {
  const d = dishes.value.find((x) => x.id === dishId)
  return !d || d.status === 'sold_out' || d.status === 'off_sale'
}
const cartList = computed(() => Object.values(cart.value).map((l) => ({ ...l, soldOut: isSoldOut(l.dishId) })))
const cartCount = computed(() => cartList.value.reduce((s, l) => s + l.qty, 0))
/** 金额一律按「分」整数累加：元的浮点累加会漂（19.9×3 = 59.69999…） */
const toCents = (n) => Math.round(Number(n || 0) * 100)
const cartTotal = computed(
  () => cartList.value.reduce((s, l) => s + toCents(l.price) * (l.qty || 0), 0) / 100,
)
const lineSum = (l) => (toCents(l.price) * (l.qty || 0)) / 100
/** 购物车里有已售罄的菜 → 禁止下单（顾客点了没有的菜是本页最容易出事故的地方） */
const soldOutInCart = computed(() => cartList.value.filter((l) => l.soldOut))
const canSubmit = computed(() => !loading.value && !recoveryBlocked.value
  && (!!pendingOrder.value || (cartCount.value > 0 && !soldOutInCart.value.length)))

const qtyOf = (d) => cart.value[d.id]?.qty || 0

onMounted(() => candidates.run(async options => {
  loading.value = true
  try {
    ownerToken = currentToken()
    const merchantId = currentMerchant()
    const id = String(tableId.value)
    if (!ownerToken || !merchantId) throw new Error('登录身份未就绪，请重新进入点单页')
    const verified = await api.context.verifyTable(id)
    if (!active()) return
    const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(ownerToken))
    const tokenHash = Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0')).join('')
    const [cats, list, sessionNo] = await Promise.all([
      api.menu.categories(), api.menu.dishes(options), api.order.session(id),
    ])
    options.checkActive()
    scope = { merchantId, actorId: String(perm.user.id), shopId: verified.originalShopId, tableId: id, sessionNo }
    if (!ownsDraft()) throw new Error('登录身份或桌台已变更，请重新进入点单页')
    categories.value = cats
    dishes.value = list
    activeCat.value = cats[0]?.id || ''
    draftKey.value = `order-draft:v3:${merchantId}:${scope.actorId}:${scope.shopId}:${id}`
    const legacyKey = `order-draft:v2:${merchantId}:${tokenHash}:${id}`
    if (!localStorage.getItem(draftKey.value)) {
      const oldRaw = localStorage.getItem(legacyKey)
      if (oldRaw && !localStorage.getItem(`${legacyKey}:migrated-to`)) {
        const old = JSON.parse(oldRaw)
        if (old?.version !== 2 || old.scope?.merchantId !== merchantId || old.scope?.tokenHash !== tokenHash || old.scope?.tableId !== id
          || old.scope?.sessionNo !== sessionNo || !old.cart || Object.values(old.cart).some(line => !list.some(dish => String(dish.id) === String(line.dishId)))) {
          throw new Error('旧草稿归属或原开台会话待核对，原记录已保留，暂不能新建点单')
        }
        const operation = old.operation ? { ...old.operation, context: verified } : null
        const migrated = JSON.stringify({ version: 3, scope, cart: old.cart, operation })
        localStorage.setItem(draftKey.value, migrated)
        if (localStorage.getItem(draftKey.value) !== migrated) throw new Error('旧草稿迁移保存失败，尚未提交')
        localStorage.setItem(`${legacyKey}:migrated-to`, draftKey.value)
      } else {
        for (let index = 0; index < localStorage.length; index++) {
          const key = localStorage.key(index)
          if (key?.startsWith(`order-draft:v2:${merchantId}:`) && key.endsWith(`:${id}`) && !localStorage.getItem(`${key}:migrated-to`)) {
            throw new Error('该桌存在归属待核对的旧格式草稿，已保留。请联系管理员核对原申请，暂不能新建点单')
          }
        }
      }
    }
    restoreDraft()
    recoveryBlocked.value = false; submitError.value = ''
    if (pendingOrder.value) submitError.value = '已恢复待核对的下单申请，请核对原申请结果后继续加菜。'
  } catch (error) {
    if (!active()) return
    recoveryBlocked.value = true
    submitError.value = error.message || '点单信息未取回，请刷新后重试'
    throw error
  } finally { if (active()) loading.value = false }
}))

/* ------------------------------ 草稿：中断回来不丢数据 ------------------------------ */
function restoreDraft() {
  const raw = localStorage.getItem(draftKey.value)
  if (!raw) return
  const saved = JSON.parse(raw)
  if (saved?.version !== 3 || !saved.scope || !saved.cart || typeof saved.cart !== 'object' || Array.isArray(saved.cart)
    || Object.values(saved.cart).some((line) => !line?.dishId || !Number.isInteger(line.qty) || line.qty <= 0)
    || ['merchantId', 'actorId', 'shopId', 'tableId'].some((key) => saved.scope[key] !== scope[key])) {
    throw new Error('点单恢复记录无法识别，请联系管理员核对后继续')
  }
  cart.value = saved.cart
  pendingOrder.value = saved.operation || null
  const operation = pendingOrder.value
  if (operation && (operation.version !== 1 || typeof operation.key !== 'string' || !operation.key || operation.tableId !== scope.tableId
    || operation.body?.sessionNo !== saved.scope.sessionNo || !Array.isArray(operation.body?.items)
    || !operation.body.items.length || operation.body.items.some((item) => !item || !Number.isInteger(item.qty) || item.qty <= 0))) {
    throw new Error('原点单申请不完整，请联系管理员核对，暂不能新建点单')
  }
  if (saved.scope.sessionNo !== scope.sessionNo) {
    throw new Error('桌台开台会话已变更，原记录已保留，请先核对原会话订单')
  }
  if (operation) {
    submitError.value = '已恢复待核对的下单申请，请核对原申请结果后继续加菜。'
    cartSheet.value = true
  }
}

function persistDraft() {
  if (!ownsDraft() || !draftKey.value) throw new Error('登录身份或桌台已变更，请重新进入点单页')
  if (!cartCount.value && !pendingOrder.value) localStorage.removeItem(draftKey.value)
  else localStorage.setItem(draftKey.value, JSON.stringify({ version: 3, scope, cart: cart.value, operation: pendingOrder.value }))
}
/* 草稿持久化：只写 localStorage，不回写 cart（避免 deep watcher 递归触发） */
watch(
  cart,
  () => {
    if (!draftKey.value || !ownsDraft() || recoveryBlocked.value || pendingOrder.value) return
    try { persistDraft() }
    catch { submitError.value = '草稿无法保存，请检查浏览器存储后重试；保存成功前不会提交下单。' }
  },
  { deep: true },
)

function add(d, spec = null) {
  if (cartLocked.value) return
  if (d.status === 'sold_out' || d.status === 'off_sale') {
    toast.error(`${d.name} ${d.status === 'off_sale' ? '已下架' : '已售罄'}`)
    return
  }
  const key = d.id
  const cur = cart.value[key]
  cart.value = { ...cart.value, [key]: { dishId: d.id, name: d.name, price: d.price, spec, qty: (cur?.qty || 0) + 1 } }
}
function setQty(d, qty) {
  if (cartLocked.value) return
  const next = { ...cart.value }
  if (qty <= 0) delete next[d.id]
  else next[d.id] = { ...next[d.id], qty }
  cart.value = next
}
function openSpec(d) {
  if (cartLocked.value) return
  specDish.value = d
  specValue.value = (d.spec || '').split('|')[0]
  specQty.value = 1
  specSheet.value = true
}
function confirmSpec() {
  const d = specDish.value
  for (let i = 0; i < specQty.value; i += 1) add(d, specValue.value)
  specSheet.value = false
}

async function submit() {
  if (submitting.value || !canSubmit.value) return
  if (!ownsDraft()) {
    recoveryBlocked.value = true
    submitError.value = '登录身份或桌台已变更，请重新进入点单页'
    return
  }
  submitting.value = true
  submitError.value = ''
  let received = false
  try {
    if (!pendingOrder.value) {
      const operation = await api.order.prepareSubmit({ tableId: scope.tableId,
        lines: cartList.value.map(({ soldOut, ...line }) => line) })
      if (!ownsDraft()) throw new Error('登录身份或桌台已变更，请重新进入点单页')
      if (operation.body.sessionNo !== scope.sessionNo) {
        recoveryBlocked.value = true
        throw new Error('桌台开台会话已变更，请先核对桌台后重新点单')
      }
      pendingOrder.value = operation
    }
    // 写入失败绝不发POST，刷新/重试始终沿用原申请和原会话。
    persistDraft()
    const count = pendingOrder.value.body.items.reduce((sum, item) => sum + item.qty, 0)
    await api.order.submit(pendingOrder.value)
    received = true
    if (!ownsDraft()) throw new Error('登录身份或桌台已变更，原申请结果请在原账号核对')
    localStorage.removeItem(draftKey.value)
    pendingOrder.value = null
    cart.value = {}
    cartSheet.value = false
    toast.success(`已下单 ${count} 道 · 请先付款，付款后出餐`)
    router.replace('/table')
  } catch (error) {
    if (!active()) return
    if (!ownsDraft()) recoveryBlocked.value = true
    // T07仅这两码保证在建单前拒绝且事务/幂等占位回滚，结束被拒绝申请后才可编辑。
    if (!received && ownsDraft() && pendingOrder.value && error instanceof ApiError
      && (error.code === 3002 || error.code === 3003)) {
      const rejectedOrder = pendingOrder.value
      pendingOrder.value = null
      try { persistDraft() }
      catch {
        pendingOrder.value = rejectedOrder
        submitError.value = '本次下单未创建，但草稿未能保存。请恢复浏览器存储后核对原申请。'
        toast.error(submitError.value)
        return
      }
      submitError.value = `${error.message}。本次下单未创建，请移除不可售菜品或换菜后重新下单。`
      try {
        await candidates.run(async options => {
          const list = await api.menu.dishes(options)
          options.checkActive()
          if (!active()) return
          if (ownsDraft()) dishes.value = list
          else recoveryBlocked.value = true
        })
      } catch { if (!active()) return; submitError.value += '菜单刷新失败，请刷新页面后核对菜品。' }
      if (!active()) return
      toast.error(submitError.value)
      return
    }
    const rejected = error instanceof ApiError && error.code >= 1000 && error.code < 4000
    submitError.value = received ? '订单已创建，但本地记录未能清理。请核对原申请，暂勿再次加菜。'
      : `${error.message || '网络异常'}${pendingOrder.value ? (rejected
        ? '。原申请已保留，请核对后以原申请重试。' : '。下单结果待核对，请重试原申请；确认前暂不能修改菜品。') : ''}`
    toast.error(submitError.value)
  } finally { if (active()) submitting.value = false }
}

/* 返回时购物车非空 → 确认 Sheet（§5.1 异常分支） */
const leaveOpen = ref(false)
const leaveTo = ref('')
onBeforeRouteLeave((to) => {
  if (submitting.value && cartCount.value) return false
  // 待核对申请已持久化，离开不能把它当普通购物车丢弃。
  if (pendingOrder.value) return true
  if (!cartCount.value) return true
  leaveTo.value = to.fullPath
  leaveOpen.value = true
  return false
})
function discard() {
  if (pendingOrder.value || submitting.value) return
  cart.value = {}
  try { localStorage.removeItem(draftKey.value) } catch { /* 未发送的草稿仍可稍后恢复 */ }
  leaveOpen.value = false
  router.push(leaveTo.value)
}
</script>

<template>
  <div class="od">
    <CandidateLoadStatus :state="candidates.state.value" @continue="candidates.continueLoad" @cancel="candidates.cancel" />
    <p v-if="scope" class="od__block">原单门店：{{ shops.label }}</p>
    <p v-if="submitError && !cartSheet" class="od__block" role="alert">{{ submitError }}</p>
    <!-- 左分类竖栏 + 右菜品流 -->
    <div class="od__body">
      <aside class="od__cats">
        <button
          v-for="c in categories"
          :key="c.id"
          type="button"
          class="od__cat"
          :class="{ 'is-active': activeCat === c.id }"
          @click="activeCat = c.id"
        >
          {{ c.name }}
        </button>
      </aside>

      <div class="od__list">
        <div v-for="d in rows" :key="d.id" class="od__row" :class="{ 'is-soldout': d.status === 'sold_out' || d.status === 'off_sale' }">
          <div class="od__thumb" aria-hidden="true">{{ d.name.slice(0, 1) }}</div>
          <div class="od__info">
            <span class="od__name">{{ d.name }}</span>
            <UiTag v-if="d.status === 'sold_out' || d.status === 'off_sale'" tone="sold_out" size="sm">{{ d.status === 'off_sale' ? '已下架' : '售罄' }}</UiTag>
            <span class="od__price num">{{ money(d.price) }}</span>
          </div>

          <div class="od__ctrl">
            <UiStepper
              v-if="qtyOf(d)"
              :model-value="qtyOf(d)"
              :min="0"
              :max="99"
              :disabled="cartLocked"
              @update:model-value="setQty(d, $event)"
            />
            <UiButton
              v-else
              :variant="d.spec ? 'secondary' : 'primary'"
              size="sm"
              :aria-disabled="d.status === 'sold_out' || d.status === 'off_sale'"
              :disabled="cartLocked"
              @click="d.spec ? openSpec(d) : add(d)"
            >
              {{ d.spec ? '规格' : '+' }}
            </UiButton>
          </div>
        </div>
      </div>
    </div>

    <!-- 吸底购物车栏（主操作在拇指弧区） -->
    <ActionBar :above-tab="false" :show="true">
      <button type="button" class="od__cart" @click="cartSheet = true">
        <ShoppingCart />
        <span v-if="cartCount" class="od__cart-n num">{{ cartCount }}</span>
        <span class="od__cart-text">已选 {{ cartCount }} 道</span>
        <span class="od__cart-total num">{{ money(cartTotal) }}</span>
      </button>
      <UiButton variant="primary" size="md" :aria-disabled="!canSubmit" @click="cartSheet = true">去下单</UiButton>
    </ActionBar>

    <!-- 购物车 Sheet：逐行改数量 / 删 -->
    <UiDrawer v-model="cartSheet" title="已选菜品" placement="bottom">
      <ul class="od__cart-list">
        <li v-for="l in cartList" :key="l.dishId">
          <span class="od__cart-name">
            {{ l.name }}
            <span v-if="l.spec" class="od__cart-spec">{{ l.spec }}</span>
          </span>
          <UiStepper :model-value="l.qty" :min="0" :max="99" :disabled="cartLocked" @update:model-value="setQty({ id: l.dishId }, $event)" />
          <span class="od__cart-sum num">{{ money(lineSum(l)) }}</span>
        </li>
      </ul>
      <!-- 售罄拦截：原因默认可见，不点提交才知道 -->
      <p v-if="soldOutInCart.length && !pendingOrder" class="od__block">
        {{ soldOutInCart.length }} 道菜暂不可售，请移除后下单：{{ soldOutInCart.map((l) => l.name).join('、') }}
      </p>
      <p v-if="submitError" class="od__block" role="alert">{{ submitError }}</p>
      <template #footer>
        <UiButton block variant="primary" size="md" :loading="submitting" :aria-disabled="!canSubmit" @click="submit">
          {{ pendingOrder ? '核对并重试原申请' : canSubmit ? `确认下单 ${cartCount} 道 · ${money(cartTotal)}` : recoveryBlocked ? '请先核对点单记录' : '请先移除已售罄的菜' }}
        </UiButton>
      </template>
    </UiDrawer>

    <!-- 多规格 → 规格 Sheet -->
    <UiDrawer v-model="specSheet" :title="specDish?.name || ''" placement="bottom">
      <p class="od__label">规格</p>
      <div class="od__specs">
        <UiChip
          v-for="s in (specDish?.spec || '').split('|')"
          :key="s"
          :selected="specValue === s"
          @click="specValue = s"
        >
          {{ s }}
        </UiChip>
      </div>
      <p class="od__label">数量</p>
      <UiStepper v-model="specQty" :min="1" :max="20" />
      <template #footer>
        <UiButton block variant="primary" size="md" @click="confirmSpec">
          加入 · {{ money((specDish?.price || 0) * specQty) }}
        </UiButton>
      </template>
    </UiDrawer>

    <!-- 返回时购物车非空 -->
    <ConfirmSheet
      v-model="leaveOpen"
      title="离开将清空已选菜品"
      confirm-text="放弃"
      cancel-text="继续点单"
      consequence="离开后已选菜品不会保留。"
      @confirm="discard"
      @cancel="leaveOpen = false"
    >
      已选 {{ cartCount }} 道 · {{ money(cartTotal) }}
    </ConfirmSheet>
  </div>
</template>

<style scoped>
.od {
  display: flex;
  flex-direction: column;
  /* 吸底购物车栏 + ActionBar 的高度 */
  padding-bottom: calc(var(--actionbar-h) + 32px + var(--safe-b));
}
.od__body {
  display: flex;
  gap: 8px;
  align-items: flex-start;
}

/* 左侧分类栏 88px sticky */
.od__cats {
  width: 88px;
  flex: none;
  position: sticky;
  top: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
  max-height: calc(100vh - 160px);
  overflow-y: auto;
}
.od__cat {
  min-height: var(--tap-min);
  padding: 0 8px;
  border: 0;
  border-left: 3px solid transparent;
  border-radius: 0 var(--r-sm) var(--r-sm) 0;
  background: transparent;
  color: var(--n-700);
  font-size: var(--fs-body-sm);
  text-align: left;
  cursor: pointer;
}
.od__cat.is-active {
  background: var(--brand-50);
  border-left-color: var(--brand-500);
  color: var(--brand-700);
  font-weight: 600;
}

.od__list {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.od__row {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 72px;
  padding: 8px 0;
  border-bottom: 1px solid var(--divider);
}
/*
 * 售罄：**不整行 filter**（与 UiTable.is-muted 同口径）——
 *   整行 saturate() 会把红色「售罄」Tag 一起洗成灰，破坏「颜色 + 文字」的状态双编码，
 *   而这页是「顾客点了没有的菜」事故高发页，红 Tag 恰恰最该被看到。
 * 改成：文字降调 + 只对缩略图去饱和，Tag 保持原色。
 */
.od__row.is-soldout {
  color: var(--n-700);
}
.od__row.is-soldout .od__thumb {
  opacity: 0.6;
  filter: saturate(0.4);
}
.od__thumb {
  width: 56px;
  height: 56px;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--r-sm);
  background: var(--n-100);
  /* 底是 --n-100 #EFEAE5：--n-600 只有 3.97 ❌ → --n-700（6.28 ✅）。
     与 DishPage 缩略图占位字同口径（规则 E：--n-600 只有纯白底一个合法场景）。 */
  color: var(--n-700);
  font-size: 20px;
  font-weight: 700;
}
.od__info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.od__name {
  font-size: var(--fs-title-card);
  font-weight: 600;
  color: var(--n-900);
}
.od__price {
  font-size: var(--fs-body-sm);
  font-weight: 700;
  color: var(--brand-600);
}
.od__ctrl {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  min-width: 92px;
}

/* 吸底购物车 */
.od__cart {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1;
  min-height: var(--tap-min);
  padding: 0 4px;
  border: 0;
  background: transparent;
  color: var(--n-800);
  font-size: var(--fs-body-sm);
  cursor: pointer;
}
.od__cart :deep(svg) {
  width: 20px;
  height: 20px;
  color: var(--brand-600);
}
.od__cart-n {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 4px;
  border-radius: var(--r-pill);
  background: var(--brand-600);
  color: #fff;
  font-size: var(--fs-micro);
  font-weight: 700;
}
.od__cart-total {
  margin-left: auto;
  font-size: var(--fs-title-card);
  font-weight: 700;
  color: var(--brand-600);
}

/* Sheet 内 */
.od__cart-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.od__cart-list li {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 56px;
  border-bottom: 1px solid var(--divider);
}
.od__cart-name {
  flex: 1;
  min-width: 0;
  font-size: var(--fs-body);
  color: var(--n-900);
}
.od__cart-spec {
  font-size: var(--fs-label);
  color: var(--n-600);
}
.od__cart-sum {
  min-width: 72px;
  text-align: right;
  font-weight: 700;
}
.od__label {
  margin: 12px 0 8px;
  font-size: var(--fs-caption);
  color: var(--n-600);
}
.od__specs {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
/* 售罄拦截：默认可见，不点提交才知道 */
.od__block {
  margin: 12px 0 0;
  padding: 8px 10px;
  border-radius: var(--r-sm);
  background: var(--danger-bg);
  color: var(--danger-text);
  font-size: var(--fs-caption);
}
</style>
