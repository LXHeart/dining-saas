import { currentEntry } from '../common/shop-entry.mjs'
import { defineStore } from 'pinia'
import * as api from '../api/mini.js'
import { DEFAULT_SHOP_ID } from '../api/config.js'
import {captureMiniIdentity,isCurrentMiniIdentity,onMiniIdentityChange} from '../api/http.js'
import { shopSales, shopSalesMessage, shopSalesRefreshDelay } from '../common/shop-sales.mjs'
import { useCartStore } from './cart.js'

/**
 * 绑桌态持久化（M-OBS-11）：sessionNo/tableNo 原本只在 pinia 内存里，
 * refresh/重编译/进程被回收后重进，桌签、确认页、payok 桌号栏全部空白。
 * 落 uni storage 后冷启动可恢复；带 12h 时效——真实用餐会话撑不过这个量级，
 * 过期绑定直接丢弃（失效会话下单会被服务端 R15 拒，宁可让用户重扫）。
 *
 * <p>shopId 必须和会话<b>成对</b>保存/恢复/清除（CR23-008）：只存会话不存门店，
 * 非 1001 门店顾客重进后会拿默认门店的菜单去配旧会话——轻则菜单错店，
 * 重则被服务端归属校验拒单。旧格式（无 shopId）的绑定一律作废，让用户重扫。
 */
const BINDING_KEY = 'shop.tableBinding'
const BINDING_TTL = 12 * 60 * 60 * 1000

function readBinding() {
  try {
    const raw = uni.getStorageSync(BINDING_KEY)
    if (!raw) return null
    const b = typeof raw === 'string' ? JSON.parse(raw) : raw
    if (!b || !b.sessionNo || !b.shopId || !b.ts || Date.now() - b.ts > BINDING_TTL) {
      uni.removeStorageSync(BINDING_KEY)
      return null
    }
    return b
  } catch (e) {
    return null
  }
}

/**
 * @param {Object} b 绑桌态：sessionNo/tableNo/shopId 必有；
 *   F-01 追加 qrToken（扫码来源）、peopleCount/peopleSynced/seats/areaName（桌台信息栏）。
 */
function writeBinding(b) {
  try {
    // shopId 一律存字符串：后端 Long ID 按 R14 序列化为字符串，
    // 雪花 ID 走 Number 会丢精度，回传后按错误 id 定位资源
    uni.setStorageSync(BINDING_KEY, {
      sessionNo: b.sessionNo,
      tableNo: b.tableNo,
      shopId: String(b.shopId),
      qrToken: b.qrToken || '',
      peopleCount: b.peopleCount == null ? null : Number(b.peopleCount),
      peopleSynced: b.peopleSynced !== false,
      peopleVersion: Number(b.peopleVersion || 0),
      peopleIntent: b.peopleIntent || null,
      seats: Number(b.seats) || 0,
      areaName: b.areaName || '',
      ts: Date.now()
    })
  } catch (e) {
    // storage 写失败（满/权限）不拖垮绑桌主流程，仅失去跨启动恢复
  }
}

/** 门店与菜单（M07–M11） */
export const useShopStore = defineStore('shop', {
  state: () => {
    const binding = currentEntry() ? readBinding() : null
    return {
      /** 门店 ID（字符串，见 writeBinding 说明）；无恢复绑定时用默认店 */
      shopId: binding ? String(binding.shopId) : DEFAULT_SHOP_ID,
      shopData: null,
      blocks: [],
      design: null,
      blocksContext: '',
      menu: null,
      /** 当前桌台会话（M-OBS-11：冷启动从 storage 恢复，与 shopId 成对） */
      sessionNo: binding ? binding.sessionNo : '',
      /** 绑桌桌号（M12）：真实模式的桌号来自绑桌返回，不在门店接口里 */
      tableNo: binding ? binding.tableNo : '',
      /** 本次扫码的桌码（F-01）：保存失败不能用它自动重开会话 */
      qrToken: binding ? binding.qrToken || '' : '',
      /** 用餐人数（F-01 D2）：null = 尚未设置（开台未选 / 后端未回） */
      peopleCount: binding && binding.peopleCount != null ? Number(binding.peopleCount) : null,
      /** 人数是否已被服务端确认；false = 保存结果仍待确认，保留原请求供查询/重试 */
      peopleSynced: binding ? binding.peopleSynced !== false : true,
      peopleVersion: Number(binding?.peopleVersion || 0),
      peopleIntent: binding?.peopleIntent || null,
      /** 桌台座位数 / 区域名（人数选择页与信息栏展示，来自 M12 BindVO） */
      seats: binding ? Number(binding.seats) || 0 : 0,
      areaName: binding ? binding.areaName || '' : '',
      loaded: false,
      loadedAt: 0,
      loadError: '',
      pending: null, shopEpoch: 0, loadSequence: 0, shopSequence: 0, shopPending: null, shopWho: null, shopError: '', shopSalesTimer: null, identityUnsubscribe: null, appVisible: true
    }
  },

  getters: {
    // 页面统一读 shop.tableNo：Mock 时代它长在门店对象上；真实模式门店接口（M09）没有桌号，
    // 由 M12 绑桌写入 tableNo 后在这里合并 —— 四个引用页（home/cart/confirm/payok）零改动
    shop: (s) => (s.shopData ? { ...s.shopData, tableNo: s.tableNo || s.shopData.tableNo } : null),
    categories: (s) => (s.menu ? s.menu.categories : []),
    dishes: (s) => (s.menu ? s.menu.dishes : []),
    loading: (s) => !!s.pending,
    open: (s) => s.appVisible && !!s.shopData && !s.shopPending && !s.shopError && isCurrentMiniIdentity(s.shopWho)
      && String(s.shopData.shopId) === String(s.shopId) && shopSales(s.shopData).canAcceptNewOrder,
    salesMessage: (s) => s.shopPending ? '正在核对本店接单状态…' : s.shopError
      || (!isCurrentMiniIdentity(s.shopWho) ? '本店接单状态待核对，请重新读取' : shopSalesMessage(s.shopData)),
    /** 是否处于扫码会话中（F-01/F-03：桌台信息栏、我的订单桌头只在此时出现） */
    inSession: (s) => !!s.sessionNo,
    /** 人数文案：「3 人」/ 未设置为空串，由页面决定兜底文案 */
    peopleText: (s) => (s.peopleCount ? `${s.peopleCount} 人` : ''),
    /** 「A01 · 3 人」（F-01-AC-02 信息栏口径），无人数时只给桌号 */
    tableLabel: (s) => {
      if (!s.tableNo) return ''
      return s.peopleCount ? `${s.tableNo} · ${s.peopleCount} 人` : s.tableNo
    }
  },

  actions: {
    /**
     * @param {boolean} force 强制拉取（下拉刷新用）
     *
     * <p>菜单缓存 60 秒。菜单本身不常变，但<b>售罄状态会变</b>，
     * 所以不能缓存太久 —— 顾客点了一份已售罄的菜，体验很差。
     */
    TTL: 60 * 1000,

    ensureShopIdentity() {
      if (!this.identityUnsubscribe) this.identityUnsubscribe = onMiniIdentityChange(() => this.invalidateShopRead())
    },

    clearShopSalesTimer() { if (this.shopSalesTimer != null) clearTimeout(this.shopSalesTimer); this.shopSalesTimer = null },

    hideApp() { this.appVisible = false; this.invalidateShopRead() },
    showApp() {
      const wasHidden = !this.appVisible
      this.appVisible = true
      if (wasHidden) this.refreshShop(true).catch(() => {})
    },

    invalidateShopRead() {
      this.clearShopSalesTimer()
      this.shopEpoch++; this.loadSequence++; this.shopSequence++
      this.shopData = null; this.blocks = []; this.design = null; this.blocksContext = ''; this.menu = null
      this.loaded = false; this.loadedAt = 0; this.loadError = ''; this.pending = null; this.shopPending = null
      this.shopWho = null; this.shopError = ''
    },

    async refreshShop(force = true) {
      this.ensureShopIdentity()
      if (!this.appVisible || !this.shopId) return null
      if (this.shopPending && !force) return this.shopPending
      const who = captureMiniIdentity(), id = String(this.shopId), seq = ++this.shopSequence
      const live = () => this.appVisible && seq === this.shopSequence && id === String(this.shopId) && isCurrentMiniIdentity(who)
      this.clearShopSalesTimer()
      this.shopWho = who; this.shopData = null; this.shopError = ''
      const request = Promise.resolve().then(() => live() ? api.getShop(id) : null).then(shop => {
        if (!live()) return null
        if (String(shop?.shopId || '') !== id) throw { code: 5000, msg: '门店信息不匹配' }
        this.shopData = shop
        this.shopSalesTimer = setTimeout(() => {
          this.shopSalesTimer = null
          if (!live()) return
          this.shopData = null
          this.refreshShop(true).catch(() => {})
        }, shopSalesRefreshDelay(shop))
        return shop
      }).catch(e => {
        if (live()) this.shopError = '暂未读取本店接单状态，请重试；原订单仍可查询'
        throw e
      }).finally(() => { if (live()) this.shopPending = null })
      this.shopPending = request
      return request
    },

    async load(force = false) {
      this.ensureShopIdentity()
      if (!this.appVisible || !this.shopId) return
      if (this.loaded && isCurrentMiniIdentity(this.shopWho) && !force && (Date.now() - this.loadedAt) < this.TTL) return
      if (this.pending && !force) return this.pending
      const who = captureMiniIdentity(), id = String(this.shopId), epoch = this.shopEpoch, seq = ++this.loadSequence
      const live = () => this.appVisible && epoch === this.shopEpoch && seq === this.loadSequence && String(this.shopId) === id && isCurrentMiniIdentity(who)
      const blocksContext = JSON.stringify([id, epoch, who.token, who.epoch])
      const previousBlocks = this.blocksContext === blocksContext ? this.blocks : []
      this.loaded = false; this.loadedAt = 0; this.loadError = ''
      const request = Promise.all([
        this.refreshShop(force), api.getHomeBlocks(id), api.getMenu(id), api.getShopDesign(id)
      ]).then(([, blocks, menu, design]) => {
        if (!live()) return
        // M07 is authoritative about which blocks still exist. Only a failed M08
        // in the same scope/type may reuse its previous display, never an absent block.
        this.blocks = blocks.map(block => {
          if (block.itemsStatus !== 'ERROR' || !block.itemsRetainable) return block
          const previous = previousBlocks.find(old => String(old.blockId) === String(block.blockId) && old.type === block.type)
          return previous?.items.length ? { ...block, items: previous.items } : block
        })
        this.blocksContext = blocksContext; this.menu = menu; this.design = design
        this.loaded = true; this.loadedAt = Date.now()
      }).catch(error => {
        if (live()) {
          this.blocks = []; this.design = null; this.blocksContext = ''; this.menu = null
          this.loadError = '菜单暂未读取成功，请重试'
        }
        throw error
      }).finally(() => { if (live()) this.pending = null })
      this.pending = request
      return request
    },

    /**
     * M12 扫码绑桌：建/取开台会话。同一桌码重复扫码返回同一会话（后端业务幂等），
     * sessionNo/tableNo 落 store（并持久化，M-OBS-11）—— 下单（R15 服务端按
     * sessionNo 解析）和桌号展示都从这里取。绑桌返回的 shopId 与当前门店
     * 不一致时视为换店：旧店缓存全部作废（CR23-008）。
     *
     * <p>F-01：peopleCount 可选（开台时带人数）；返回 VO 含 isNew/peopleCount/seats/areaName，
     * 首页据此分流到人数选择页或直进点餐页。
     */
    async bindTable(qrToken, peopleCount, { isCurrent = () => true } = {}) {
      const who=captureMiniIdentity(),epoch=this.shopEpoch,seq=(this.bindSequence||0)+1;this.bindSequence=seq
      const vo = await api.bindTable(qrToken, peopleCount)
      if(!isCurrentMiniIdentity(who)||seq!==this.bindSequence||epoch!==this.shopEpoch||!isCurrent())throw {code:4090,msg:'扫码上下文已变化，请重新核对原桌台'}
      const boundShopId = String(vo.shopId || this.shopId)
      if (boundShopId !== String(this.shopId)) {
        this.switchShop(boundShopId)
      }
      if (this.sessionNo !== vo.sessionNo) this.peopleIntent = null
      this.peopleVersion = Number(vo.peopleVersion || 0)
      this.sessionNo = vo.sessionNo || ''
      this.tableNo = vo.tableNo || ''
      this.qrToken = qrToken || ''
      this.seats = vo.seats || 0
      this.areaName = vo.areaName || ''
      this.peopleCount = vo.peopleCount == null ? null : Number(vo.peopleCount)
      this.peopleSynced = !this.peopleIntent
      this.persistBinding()
      return vo
    },

    /** Persist an intent until the server confirms it; never rebind to recover a failed save. */
    async savePeople(n) {
      const who=captureMiniIdentity()
      const count = Number(n)
      if (!Number.isInteger(count) || count < 1 || count > 99) throw { code: 1000, msg: '请输入 1–99 的整数人数' }
      if (!this.sessionNo) throw { code: 3015, msg: '请重新扫码进入当前用餐会话' }
      const sessionNo = this.sessionNo
      if (this.peopleIntent && this.peopleIntent.peopleCount !== count) {
        throw { code: -1, msg: '上次保存结果待确认，请先重试原人数或刷新核对' }
      }
      if (!this.peopleIntent) this.peopleIntent = { sessionNo, peopleCount: count,
        expectedVersion: this.peopleVersion,
        requestId: `people_${Date.now()}_${Math.random().toString(36).slice(2)}` }
      const intent = { ...this.peopleIntent }
      this.peopleSynced = false
      this.persistBinding()
      try {
        const saved = await api.updateSessionPeople(sessionNo, intent.peopleCount, intent.expectedVersion, intent.requestId)
        if (!isCurrentMiniIdentity(who)||this.sessionNo !== sessionNo) return 'stale'
        if (saved.sessionActive === false) { this.clearTableBinding(); return 'stale' }
        if (Number(saved.peopleVersion) >= this.peopleVersion) {
          this.peopleCount = Number(saved.peopleCount)
          this.peopleVersion = Number(saved.peopleVersion)
        }
        this.peopleSynced = true
        this.peopleIntent = null
        this.persistBinding()
        await this.refreshSession()
        return isCurrentMiniIdentity(who)&&this.sessionNo === sessionNo ? 'ok' : 'stale'
      } catch (e) {
        if (!isCurrentMiniIdentity(who)||this.sessionNo !== sessionNo) throw e
        if (e?.code === 3014) {
          this.peopleIntent = null
          await this.refreshSession()
          if(!isCurrentMiniIdentity(who)||this.sessionNo!==sessionNo)throw e
          throw { ...e, msg: `人数已变化，当前 ${this.peopleCount ?? '未设置'} 人，请重新确认` }
        }
        if (e?.code === 3015) this.clearTableBinding()
        else if (![3011,3013,3019].includes(e?.code) && e?.code > 0 && e?.code < 5000) { this.peopleIntent = null; this.peopleSynced = true }
        this.persistBinding()
        throw e
      }
    },

    /**
     * 回拉会话（M13）：店员端改了人数 / 清台后，点餐页 onShow 静默同步。
     * 失败不抛（只读回显，不影响点餐）；会话已结账/取消时清绑桌态让用户重扫。
     */
    async refreshSession() {
      if (!this.sessionNo) return null
      const sessionNo = this.sessionNo
      const who=captureMiniIdentity(),seq=(this.sessionSequence||0)+1;this.sessionSequence=seq
      const live=()=>isCurrentMiniIdentity(who)&&this.sessionNo===sessionNo&&this.sessionSequence===seq
      try {
        const intent = this.peopleIntent
        if (intent) {
          try {
            await api.getPeopleRequest(sessionNo, intent.requestId)
            if (!live()) return null
            if (this.peopleIntent?.requestId === intent.requestId) this.peopleIntent = null
          } catch (e) {
            // No committed receipt yet is not proof of failure; keep the original intent for replay.
          }
        }
        if(!live())return null
        const s = await api.getSession(sessionNo)
        if (!live()) return null
        this.peopleVersion = Number(s.peopleVersion || 0)
        if (s.status && s.status !== 1) {
          this.clearTableBinding()
          return s
        }
        if (s.tableNo) this.tableNo = s.tableNo
        this.peopleCount = s.peopleCount == null ? null : Number(s.peopleCount)
        this.peopleSynced = !this.peopleIntent
        this.persistBinding()
        return s
      } catch (e) {
        return null
      }
    },

    /** 把当前绑桌态整体落 storage（字段见 writeBinding） */
    persistBinding() {
      if (!this.sessionNo) return
      writeBinding({
        sessionNo: this.sessionNo, tableNo: this.tableNo, shopId: this.shopId,
        qrToken: this.qrToken, peopleCount: this.peopleCount, peopleSynced: this.peopleSynced,
        peopleVersion: this.peopleVersion, peopleIntent: this.peopleIntent,
        seats: this.seats, areaName: this.areaName
      })
    },

    /**
     * 换店（CR23-008）：门店 ID 变更必须作废菜单/首页区块缓存，隔离原购物车草稿 ——
     * 拿 A 店的购物车与价格快照去 B 店下单，轻则菜单错店，重则下单被拒。
     */
    switchShop(shopId) {
      useCartStore().detachSubject()
      this.clearTableBinding()
      this.shopId = String(shopId)
      this.invalidateShopRead()
    },

    /** 清绑桌态（会话被清台/换桌时用）：内存与持久化一起清 */
    clearTableBinding() {
      this.bindSequence = (this.bindSequence || 0) + 1
      this.sessionNo = ''
      this.tableNo = ''
      this.qrToken = ''
      this.peopleCount = null
      this.peopleSynced = true
      this.peopleVersion = 0
      this.peopleIntent = null
      this.seats = 0
      this.areaName = ''
      try {
        uni.removeStorageSync(BINDING_KEY)
      } catch (e) {
        // 同上：storage 异常不阻塞
      }
    },

    dishById(id) {
      return this.dishes.find((d) => d.dishId === id)
    }
  }
})
