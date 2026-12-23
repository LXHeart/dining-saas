import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { api, USE_MOCK, captureIdentity, isCurrentIdentity, configureShopContext, onIdentityChange } from '@/api/index.js'

/** One explicit selection, revalidated against fresh authorized options on each identity restore. */
export const useShopContextStore = defineStore('shopContext', () => {
  const tenantId = ref(''), actorId = ref(''), authorizationVersion = ref(0), scopeMode = ref('NONE')
  const options = ref([]), optionsState = ref('LOADING'), error = ref('')
  const selection = ref({ mode: 'UNSELECTED', shopId: null })
  const epoch = ref(0), identityVersion = ref(0)
  let switchGuard = null
  function registerSwitchGuard(guard) { switchGuard = guard; return () => { if (switchGuard === guard) switchGuard = null } }
  async function mayLeave(confirm) {
    const decision = switchGuard ? await switchGuard() : true
    return typeof decision === 'string' ? !!confirm && await confirm(decision) : !!decision
  }
  async function requestSelection(value, confirm) {
    const originalEpoch = epoch.value
    if (!(await mayLeave(confirm)) || epoch.value !== originalEpoch) return false
    return choose(value)
  }
  let loadSequence = 0, bootIdentity = null, bootKey = '', initialized = false
  const selectedShop = computed(() => selection.value.mode === 'SHOP' ? options.value.find(row => row.id === selection.value.shopId) : null)
  const label = computed(() => selectedShop.value?.label || (selection.value.mode === 'ALL_AUTHORIZED' ? '全部授权门店' : '请选择门店'))
  const preferenceKey = () => `shop-selection:v1:${tenantId.value}:${actorId.value}`
  function publish() {
    const current = configureShopContext({ tenantId: tenantId.value, actorId: actorId.value,
      authorizationVersion: authorizationVersion.value, scopeMode: scopeMode.value, optionsState: optionsState.value,
      mode: selection.value.mode, shopId: selection.value.shopId, shopName: selectedShop.value?.name || '' })
    epoch.value = current.epoch
    identityVersion.value = current.identityEpoch
  }
  function reset() {
    loadSequence++; bootKey = ''; bootIdentity = null; initialized = false
    tenantId.value = ''; actorId.value = ''; authorizationVersion.value = 0; scopeMode.value = 'NONE'
    options.value = []; optionsState.value = 'LOADING'; error.value = ''; selection.value = { mode: 'UNSELECTED', shopId: null }
    publish()
  }
  onIdentityChange(reset)
  const valid = (value) => optionsState.value === 'READY' && scopeMode.value !== 'NONE' && value
    && (value.mode === 'ALL_AUTHORIZED' || (value.mode === 'SHOP' && typeof value.shopId === 'string' && options.value.some(row => row.id === value.shopId)))
  function choose(value) {
    if (!isCurrentIdentity(bootIdentity) || !valid(value)) return false
    if (selection.value.mode === value.mode && selection.value.shopId === (value.shopId || null)) return true
    selection.value = { mode: value.mode, shopId: value.mode === 'SHOP' ? value.shopId : null }
    publish()
    try { sessionStorage.setItem(preferenceKey(), JSON.stringify({ version: 1, ...selection.value })) } catch { /* preference is optional */ }
    return true
  }
  async function requestReload(confirm) { const originalEpoch = epoch.value; if (!(await mayLeave(confirm)) || epoch.value !== originalEpoch) return; return loadOptions() }
  async function loadOptions() {
    const identity = bootIdentity, sequence = ++loadSequence
    if (!identity || !isCurrentIdentity(identity)) return
    const prior = selection.value, wasInitialized = initialized
    selection.value = { mode: 'UNSELECTED', shopId: null }; options.value = []; optionsState.value = 'LOADING'; error.value = ''; publish()
    try {
      const rows = await api.shop.options()
      if (sequence !== loadSequence || !isCurrentIdentity(identity)) return
      options.value = (Array.isArray(rows) ? rows : []).filter(row => /^\d+$/.test(String(row.id)) && row.name)
        .map(row => {
          const names = { OPENED: '已开通', ARCHIVED: '已归档', UNVERIFIED: '来源待核对' }
          const lifecycle = Object.hasOwn(names, row.lifecycle) ? row.lifecycle : 'UNKNOWN'
          return { id: String(row.id), name: String(row.name), lifecycle, label: `${row.name} · ${names[lifecycle] || '状态待核对'}` }
        })
      if (scopeMode.value === 'NONE') options.value = []
      optionsState.value = options.value.length ? 'READY' : 'EMPTY'
      let preference = wasInitialized ? prior : null
      if (!wasInitialized) {
        try { const saved = JSON.parse(sessionStorage.getItem(preferenceKey()) || 'null'); if (saved?.version === 1) preference = saved } catch { /* invalid preference stays unselected */ }
      }
      if (valid(preference)) selection.value = { mode: preference.mode, shopId: preference.mode === 'SHOP' ? preference.shopId : null }
      else { try { sessionStorage.removeItem(preferenceKey()) } catch {} }
      initialized = true; publish()
    } catch (failure) {
      if (sequence !== loadSequence || !isCurrentIdentity(identity)) return
      optionsState.value = 'ERROR'; error.value = failure.message || '门店列表未加载'; publish()
    }
  }
  async function initialize(data) {
    const identity = captureIdentity()
    const scope = data.shopScope || { mode: 'NONE', authorizationVersion: 0 }
    const key = JSON.stringify([String(data.merchantId || ''), String(data.userId || ''), scope])
    if (bootKey === key && isCurrentIdentity(bootIdentity)) return
    const sameActor = bootKey && tenantId.value === String(data.merchantId) && actorId.value === String(data.userId)
    // Revoked selection is never replaced by another shop or an aggregate fallback.
    if (!sameActor) initialized = false
    bootKey = key; bootIdentity = identity
    tenantId.value = String(data.merchantId || ''); actorId.value = String(data.userId || '')
    authorizationVersion.value = scope.authorizationVersion ?? 0; scopeMode.value = scope.mode || 'NONE'
    await loadOptions()
  }
  if (USE_MOCK) initialize({ merchantId: 'demo', userId: 1, shopScope: { mode: 'ALL' } })
  const canReadShop = computed(() => optionsState.value === 'READY' && selection.value.mode === 'SHOP')
  const canReadAggregate = computed(() => optionsState.value === 'READY' && scopeMode.value !== 'NONE' && selection.value.mode !== 'UNSELECTED')
  const gateMessage = computed(() => optionsState.value === 'LOADING' ? '正在加载可访问门店…' : optionsState.value === 'ERROR' ? '门店列表未加载，请重试'
    : optionsState.value === 'EMPTY' ? (scopeMode.value === 'NONE' ? '未分配可访问门店' : '当前没有可选门店') : '请先选择具体门店')
  return { tenantId, actorId, authorizationVersion, scopeMode, options, optionsState, error, selection, epoch,
    identityVersion, label, selectedShop, canReadShop, canReadAggregate, gateMessage, initialize, loadOptions, requestReload, choose, requestSelection, registerSwitchGuard, reset }
})
