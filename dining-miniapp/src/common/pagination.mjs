/** PageResult metadata comes from the server, never from the length of one page. */
export function mapPageResult(result, map = value => value) {
  const { records } = result || {}
  const total = Number(result?.total), page = Number(result?.page), pageSize = Number(result?.pageSize)
  if (!Array.isArray(records) || result?.total == null || !Number.isSafeInteger(total) || total < 0
    || !Number.isSafeInteger(page) || page < 1 || !Number.isSafeInteger(pageSize) || pageSize < 1 || pageSize > 100
    || records.length > pageSize || records.length > total) throw new Error('列表数据不完整，请重新加载')
  const list = records.map(map)
  return { records: list, list, total, page, pageSize }
}

export function resetPagination(state) {
  state.listSequence++
  state.list = []; state.page = 0; state.total = 0; state.loading = false; state.loadError = false
}

/** One append at a time; only a successful current response advances the page. */
export function beginPage(state, append, contextIsCurrent) {
  if (append && (state.loading || (state.page > 0 && state.list.length >= state.total))) return null
  if (!append) resetPagination(state)
  const sequence = ++state.listSequence, page = state.page + 1
  state.loading = true; state.loadError = false
  const isCurrent = () => sequence === state.listSequence && contextIsCurrent()
  return {
    page, isCurrent,
    commit(result) {
      if (!isCurrent()) return false
      if (result.page !== page || result.pageSize !== 20 || (result.list.length === 0 && state.list.length < result.total)) throw new Error('列表已变化，请刷新')
      state.list = append ? state.list.concat(result.list) : result.list
      state.total = result.total; state.page = page
      return true
    },
    fail() { if (isCurrent()) state.loadError = true },
    finish() { if (sequence === state.listSequence) state.loading = false }
  }
}

/** Complete candidate reads have a finite bound fixed by the first trusted total.
 * A changing/truncated response fails visibly instead of returning a partial collection. */
export async function collectPages(readPage, { isCurrent = () => true, onProgress = () => {}, key } = {}) {
  const rows = [], seen = new Set(), pageSize = 20
  let total = null, pages = 1
  for (let page = 1; page <= pages; page++) {
    if (!isCurrent()) throw new Error('列表读取上下文已变化')
    const result = await readPage({ page, pageSize })
    if (!isCurrent()) throw new Error('列表读取上下文已变化')
    if (total === null) { total = result.total; pages = Math.max(1, Math.ceil(total / pageSize)) }
    const expected = Math.min(pageSize, Math.max(0, total - (page - 1) * pageSize))
    if (result.page !== page || result.pageSize !== pageSize || result.total !== total || result.list.length !== expected) {
      throw new Error('列表已变化或未完整读取，请重试')
    }
    for (const row of result.list) {
      if (key) {
        const id = row[key]
        if (!id || seen.has(id)) throw new Error('列表已变化，请重试')
        seen.add(id)
      }
      rows.push(row)
    }
    onProgress({ loaded: rows.length, total })
  }
  return rows
}
