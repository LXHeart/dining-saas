import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
let source=fs.readFileSync(new URL('../src/constants/menu.js',import.meta.url),'utf8')
const imports=source.match(/import \{([\s\S]*?)\} from '[^']+'/)[1].split(',').map(x=>x.trim()).filter(Boolean)
source=source.replace(/import \{[\s\S]*?\} from '[^']+'/,'').replaceAll('export ','')+'\nglobalThis.menu={NAV_ITEMS,pickTabs,pickMore};'
const context=vm.createContext(Object.fromEntries(imports.map(n=>[n,{}])));vm.runInContext(source,context)
const {NAV_ITEMS,pickTabs,pickMore}=context.menu
const codes=[...new Set(NAV_ITEMS.flatMap(item=>item.anyOf||item.allOf||[item.code]))]
for(let mask=0;mask<(1<<codes.length);mask++){
 const allowed=new Set(codes.filter((_,i)=>mask&(1<<i))),can=code=>allowed.has(code)
 const expected=NAV_ITEMS.filter(item=>item.allOf?item.allOf.every(can):item.anyOf?item.anyOf.some(can):can(item.code))
 const tabs=pickTabs(can),more=pickMore(can).flatMap(x=>x.items);assert(tabs.length<=4)
 const reachable=[...tabs.filter(x=>x.key!=='more'),...more];assert.equal(new Set(reachable.map(x=>x.key)).size,expected.length)
 assert.equal(reachable.map(x=>x.key).sort().join(","),expected.map(x=>x.key).sort().join(","))
 assert.equal(tabs.some(x=>x.key==='more'),expected.length>3)
}
for(const code of ['member:view','audit:tenant:view','pay:config'])assert.equal(pickTabs(p=>p===code)[0].code,code)
console.log(`PASS all ${1<<codes.length} menu permission subsets remain reachable without unauthorized entries; member/audit/pay single-action routes visible on mobile`)

for (const codes of [['account:manage'], ['exception:assign'], ['account:manage','exception:assign']]) { const can = code => codes.includes(code); const items = [...pickTabs(can), ...pickMore(can).flatMap(g => g.items)]; assert.equal(items.some(item => item.key === 'exception-policy'), codes.length === 2) }
