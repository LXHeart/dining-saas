import { moneyToFen } from './fundsOperation.js'

export const catalogCopy = value => JSON.parse(JSON.stringify(value))
export const catalogKey = (shops, kind, object) => `catalog:v1:${[shops.tenantId, shops.actorId, shops.selection.shopId, kind, object].map(value => encodeURIComponent(String(value))).join(':')}`
export function readCatalogDraft(key) {
  const raw = localStorage.getItem(key)
  if (!raw) return null
  const saved = JSON.parse(raw)
  if (saved?.version !== 1 || !saved.form || !Number.isSafeInteger(saved.editRevision)) throw new Error('本地草稿格式待核对，未覆盖原记录')
  return saved
}
export function writeCatalogDraft(key, value) { localStorage.setItem(key, JSON.stringify({ ...value, version: 1 })) }
export function catalogReceipt(result, pending, shopId, objectField) {
  if (!result || result.operation !== pending.operation || result.requestId !== pending.body.requestId || String(result.shopId) !== String(shopId)
    || !result[objectField] || (pending.body[objectField] != null && String(result[objectField]) !== String(pending.body[objectField]))) throw new Error('操作回执与原请求不符，请查询原请求')
  return result
}
export const catalogRejected = error => [1000, 1001, 2001, 2002, 2003, 2004, 3000, 3013, 3014].includes(error?.code)
export function dishPublishFields(form, type = 1) {
  const name = String(form.name || '').trim(), unit = String(form.unit || '').trim()
  if (!name || name.length > 128) throw new Error('菜品名称需为 1–128 字')
  if (!form.categoryId) throw new Error('请选择本店分类')
  if (!unit || unit.length > 16) throw new Error('单位需为 1–16 字')
  const description = String(form.description || '').trim(), imageUrl = String(form.imageUrl || '').trim()
  if (description.length > 500) throw new Error('介绍最多 500 字')
  if (imageUrl.length > 500 || (imageUrl && !/^https:\/\/[^\s]+$/i.test(imageUrl))) throw new Error('图片请填写现有 HTTPS 素材地址，或留空')
  const price = moneyToFen(form.price), vipPrice = Number(type) === 2 || form.vipPrice === '' ? null : moneyToFen(form.vipPrice)
  const originPrice = form.originPrice === '' ? null : moneyToFen(form.originPrice)
  if (vipPrice !== null && vipPrice >= price) throw new Error('会员价需低于售价')
  const sort = Number(form.sort), status = Number(form.status)
  if (!Number.isSafeInteger(sort) || ![0, 1].includes(status)) throw new Error('排序需为整数，状态需为上架或下架')
  return { categoryId: String(form.categoryId), name, unit, description: description || null, imageUrl: imageUrl || null, price, vipPrice, originPrice, sort, status }
}
export function dishEditFields(dish) {
  const amount = value => value == null ? '' : (Number(value) / 100).toFixed(2)
  return { categoryId: String(dish.categoryId ?? ''), name: dish.name || '', unit: dish.unit || '份', description: dish.description || '', imageUrl: dish.imageUrl || '',
    price: amount(dish.price), vipPrice: amount(dish.vipPrice), originPrice: amount(dish.originPrice), sort: dish.sort ?? 0, status: dish.status ?? 0 }
}

export function homePublishFields(form) {
  const title = String(form.title || '').trim(), sort = Number(form.sort), status = Number(form.status)
  if (!title || title.length > 64) throw new Error('区块标题需为 1–64 字')
  if (!Number.isSafeInteger(sort) || ![0, 1].includes(status)) throw new Error('排序或启用状态不合法')
  if (!Array.isArray(form.items) || form.items.length < 1 || form.items.length > 50) throw new Error('请选择 1–50 个本店菜品')
  const ids = form.items.map(item => String(item.refId))
  if (ids.some(id => !/^\d+$/.test(id)) || new Set(ids).size !== ids.length) throw new Error('菜品引用无效或重复，请重新选择')
  const machine = value => {
    if (!value) return null
    const text = String(value)
    if (!/^\d{4}-\d\d-\d\dT\d\d:\d\d(?::\d\d(?:\.\d{1,3})?)?$/.test(text)) throw new Error('请填写有效的上海日期时间')
    const normalized = text.length === 16 ? text + ':00' : text, epoch = Date.parse(`${normalized}+08:00`)
    if (!Number.isFinite(epoch) || new Date(epoch + 8 * 3600000).toISOString().slice(0, 19) !== normalized.slice(0, 19)) throw new Error('生效日期时间不合法')
    return `${normalized}+08:00`
  }
  const startAt = machine(form.startAt), endAt = machine(form.endAt)
  if (startAt && endAt && Date.parse(startAt) >= Date.parse(endAt)) throw new Error('结束时间需晚于开始时间')
  return { title, sort, status, startAt, endAt, items: ids.map(dishId => ({ dishId })) }
}
export function shanghaiInput(value) {
  if (value == null || value === '') return ''
  const text = String(value), withOffset = /(?:Z|[+-]\d\d:\d\d)$/.test(text) ? text : `${text}+08:00`
  const epoch = Date.parse(withOffset)
  if (!Number.isFinite(epoch)) throw new Error('服务器生效时间待核对')
  return new Date(epoch + 8 * 3600000).toISOString().slice(0, 23)
}
