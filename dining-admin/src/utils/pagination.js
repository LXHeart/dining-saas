/** Preserve the server's count and reject malformed or truncated configuration reads. */
export function readPage(data, map = value => value) {
  if (!data || !Array.isArray(data.records) || !Number.isSafeInteger(data.total) || data.total < 0
    || !Number.isSafeInteger(data.page) || data.page < 1 || !Number.isSafeInteger(data.pageSize) || data.pageSize < 1
    || data.records.length > data.pageSize || data.records.length > data.total) {
    throw new Error('列表分页信息不完整，请重新加载')
  }
  return { page: data.page, pageSize: data.pageSize, total: data.total, records: data.records.map(map) }
}

// Bounds apply to each automatic batch, never to the total number of candidates.
export async function collectPages(fetchPage, { maxPages = 10, maxRecords = 1000, onContinue, onProgress, checkActive = () => {}, until } = {}) {
  if (!Number.isSafeInteger(maxPages) || maxPages < 1 || !Number.isSafeInteger(maxRecords) || maxRecords < 1) throw new Error('加载批次参数无效')
  const records = [], ids = new Set()
  let total = null, batchPages = 0, batchRecords = 0
  for (let page = 1; ; page++) {
    checkActive()
    const result = readPage(await fetchPage({ page, pageSize: 100 }))
    checkActive()
    if (result.page !== page || (total !== null && total !== result.total)) throw new Error('列表已变化，请重新加载完整列表')
    total = result.total
    for (const row of result.records) {
      const id = String(row.id)
      if (row.id == null || ids.has(id)) throw new Error('列表已变化，请重新加载完整列表')
      ids.add(id); records.push(row)
    }
    if (records.length > total) throw new Error('列表已变化，请重新加载完整列表')
    const progress = { loaded: records.length, total, nextPage: page + 1 }
    onProgress?.(progress)
    if (records.length === total || until?.(result.records)) return records
    if (!result.records.length) throw new Error('列表未完整返回，请重新加载')
    batchPages++; batchRecords += result.records.length
    if (batchPages >= maxPages || batchRecords >= maxRecords) {
      if (!onContinue) throw new Error('列表尚未完整加载，请使用继续加载入口')
      if (!await onContinue(progress)) throw new Error('已取消加载，列表尚未完整；可重新加载')
      checkActive()
      batchPages = 0; batchRecords = 0
    }
  }
}
