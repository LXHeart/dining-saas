/** Only home-block editors use this: a save receipt belongs to one edit revision. */
export function createHomeBlockRevision(identity, active) {
  let revision = 0
  function edited() { revision++ }
  function capture(payload) {
    // Vue proxies must not travel with an in-flight save. The API payload is JSON data.
    const copy = JSON.parse(JSON.stringify(payload))
    const freeze = value => {
      if (value && typeof value === 'object') { Object.values(value).forEach(freeze); Object.freeze(value) }
      return value
    }
    return Object.freeze({ revision, identity: identity(), payload: freeze(copy) })
  }
  function state(submission) {
    if (!active() || identity() !== submission.identity) return 'stale'
    return revision === submission.revision ? 'current' : 'newer'
  }
  return { edited, capture, state }
}

/** H03 can save multiple blocks separately: require every submitted field to match. */
export function homeBlockSubmissionMatches(submission, rows) {
  return submission.payload.blocks.every(block => {
    const saved = rows.find(row => String(row.id) === String(block.id))
    return saved && ['name', 'type', 'enabled', 'seq'].every(key => saved[key] === block[key])
  })
}
