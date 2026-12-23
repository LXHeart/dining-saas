import fs from 'node:fs'
import vm from 'node:vm'
// Existing lifecycle suites begin after a verified shop entry. Run the production
// entry module in a private context; launch-without-entry is covered separately.
export function entryFixture() {
  const context=vm.createContext({})
  const source=fs.readFileSync(new URL('../../src/common/shop-entry.mjs',import.meta.url),'utf8').replace(/export /g,'')
  vm.runInContext(source+';selectEntry("s_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");globalThis.entry={currentEntry,selectEntry,parseEntry,shareEntryPath,isDirectLaunch,entrySnapshot,isCurrentEntry}',context)
  return {...context.entry,ShopDesign:{}}
}
