/** One current dish mutation per page; unknown writes are read back before a new intent. */
export function createDishSaleOperation({ pending, rows, active, canEdit, api, toast, generation = () => 0 }) {
  const current = intent => active() && pending.value === intent && intent.generation === generation() && rows.value.includes(intent.row)
  async function verifySoldOut() {
    const intent = pending.value
    if (!intent || intent.state !== 'unknown' || !current(intent)) return
    intent.state = 'checking'
    try {
      const result = await api.dish.state(intent.id)
      if (!current(intent)) return
      intent.row.status = result.status
      pending.value = null
      toast.info(`「${intent.row.name}」状态已核对`)
    } catch {
      if (current(intent)) intent.state = 'unknown'
    }
  }
  async function toggleSoldOut(row, next) {
    if (!active() || !canEdit() || pending.value || !rows.value.includes(row)) return
    pending.value = { id: String(row.id), row, generation: generation(), state: 'saving' }
    const intent = pending.value
    try {
      const result = await api.dish.update(intent.id, { status: next ? 'sold_out' : 'on_sale' })
      if (!current(intent)) return
      row.status = result.status
      pending.value = null
      toast.success(`「${row.name}」已${result.status === 'sold_out' ? '售罄' : result.status === 'on_sale' ? '恢复在售' : '恢复未售罄（当前已下架）'}`)
    } catch (error) {
      if (!current(intent)) return
      if (error.code > 0 && error.code !== 5000) {
        pending.value = null; toast.error(error.message || '保存失败'); return
      }
      intent.state = 'unknown'
      await verifySoldOut()
    }
  }
  return { toggleSoldOut, verifySoldOut }
}
