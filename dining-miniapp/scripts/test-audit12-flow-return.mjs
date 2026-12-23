import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import path from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import * as Vue from 'vue'
import { parse } from '@vue/compiler-sfc'
import { compile } from '@vue/compiler-dom'
const sourceRoot=process.env.AD022_SOURCE_ROOT||fileURLToPath(new URL('../src/',import.meta.url))
const flows=await import(pathToFileURL(path.join(sourceRoot,'common/asset-flow.mjs')))
const read=name=>fs.readFileSync(path.join(sourceRoot,name),'utf8')
const strip=source=>source.replace(/^import .*$/gm,'').replace(/export (?=(?:async )?(?:const|let|function|class)\b)/g,'')
const clone=value=>JSON.parse(JSON.stringify(value))
const flush=async()=>{await new Promise(resolve=>setImmediate(resolve));await Vue.nextTick()}
const descriptor=parse(read('components/asset-flow-list.vue')).descriptor
const compileTemplate=template=>new Function('Vue',compile(template,{mode:'function',prefixIdentifiers:true,isCustomElement:tag=>tag!=='asset-flow-list'}).code)(Vue)
const renderer = Vue.createRenderer({
  createElement: type => ({ type, props: {}, children: [], parent: null }),
  createText: text => ({ type: '#text', text, children: [], parent: null }),
  createComment: text => ({ type: '#comment', text, children: [], parent: null }),
  setText: (node, text) => { node.text = text },
  setElementText: (node, text) => { node.children = [{ type: '#text', text, children: [], parent: node }] },
  patchProp: (node, key, previous, value) => { node.props[key] = value },
  insert(node, parent, anchor = null) {
    if (node.parent) { const index = node.parent.children.indexOf(node); if (index >= 0) node.parent.children.splice(index, 1) }
    const index = anchor ? parent.children.indexOf(anchor) : -1
    parent.children.splice(index < 0 ? parent.children.length : index, 0, node); node.parent = parent
  },
  remove(node) { const index = node.parent?.children.indexOf(node); if (index >= 0) node.parent.children.splice(index, 1); node.parent = null },
  parentNode: node => node.parent,
  nextSibling: node => node.parent?.children[node.parent.children.indexOf(node) + 1] || null
})
const nodes = node => [node, ...node.children.flatMap(nodes)]
const text = node => node.type === '#comment' ? '' : (node.text || '') + node.children.map(text).join('')
function harness(t,{page='point',type='ORDER'}={}){
 let who={token:'A',epoch:1},verified={version:1},navigationMode='success',holdSource=false,releaseSource,holdPage=0,releasePage
 const listeners=[],memberListeners=[],requests=[],navigation=[],scrolls=[]
 const shop=Vue.reactive({shopId:'1001',shopEpoch:0}),root={type:'root',children:[]}
 let snapshot='99202',parent,child,navOptions,failSource=false
 const source=()=>({type,businessNo:'QA-NAV-'+type,canOpen:true,reason:null,orderNo:type==='RECHARGE'?null:'QA-NAV-'+type,detail:null})
 const ctx=vm.createContext({...flows,USE_MOCK:false,FEATURES:{},markRaw:Vue.markRaw,AssetResource:{},AssetFlowList:{},fmtFen:v=>v,
  useMemberStore(){},useShopStore(){},mapStores:()=>({shopStore(){return shop}}),captureMiniIdentity:()=>who,currentCustomerIdentity:()=>verified,
  onMiniIdentityChange:fn=>{listeners.push(fn);return()=>listeners.splice(listeners.indexOf(fn),1)},
  onCustomerIdentityChange:fn=>{memberListeners.push(fn);return()=>memberListeners.splice(memberListeners.indexOf(fn),1)},
  uni:{navigateTo(options){navigation.push(options.url);navOptions=options;if(navigationMode==='throw')throw new Error('跳转暂不可用');if(navigationMode==='fail')options.fail?.({errMsg:'navigateTo:fail'});else if(navigationMode==='success')options.success?.({})},
   pageScrollTo(options){scrolls.push({scrollTop:options.scrollTop,duration:options.duration})}},
  get:async(url,params,options)=>{
   requests.push({url,params:clone(params),options:clone(options)})
   if(url.endsWith('/source')){if(holdSource)return await new Promise(r=>releaseSource=r);if(failSource)throw {code:5000,msg:'来源读取暂不可用'};return source()}
   if(holdPage===params.page)await new Promise(r=>releasePage=r)
   const n=Number(params.page),id=String(Number(params.snapshotMaxId||snapshot)-(n-1)),kind=params.kind
   return {page:n,pageSize:20,total:3,snapshotMaxId:params.snapshotMaxId||snapshot,nextCursor:id,hasMore:n<3,records:[{flowId:id,kind,unit:['PRINCIPAL','GIFT'].includes(kind)?'FEN':kind,bizType:1,bizNo:'QA-NAV-'+type,occurredAt:'2026-12-01T17:00:00+08:00',amount:1,beforeBalance:0,afterBalance:1,remark:'来源返回验证 '+n,source:source()}]}
  }
 })
 vm.runInContext(strip(read('api/mini.js'))+';globalThis.api={getAssetFlows,getAssetFlowSource}',ctx)
 vm.runInContext(strip(descriptor.script.content).replace('export default','globalThis.component='),ctx)
 const pageDescriptor=parse(read(`pages/${page}/index.vue`)).descriptor
 vm.runInContext(strip(pageDescriptor.script.content).replace('export default','globalThis.page='),ctx)
 const pageDefinition=ctx.page
 const component={...ctx.component,render:compileTemplate(descriptor.template.content)}
 // Mount the real page's asset-flow-list tag and data; invoke its real lifecycle hooks.
 // Account/financial initialization remains outside this read-only test boundary.
 const pageApp={data:pageDefinition.data,components:{AssetFlowList:component},
  methods:{initialize(){},},computed:{memberStore(){return {load(){}}}},
  render:compileTemplate(pageDescriptor.template.content.match(/<asset-flow-list\b[^>]*\/>/)[0])}
 const app=renderer.createApp(pageApp);parent=app.mount(root);child=parent.$refs.assetFlows;t.after(()=>app.unmount())
 const hook=name=>pageDefinition[name]?.call(parent)
 hook('onShow')
 return {get parent(){return parent},get p(){return child},root,requests,navigation,scrolls,shop,source,
  ready:flush,captions:()=>text(root),button:label=>nodes(root).find(node=>node.type==='button'&&text(node)===label),
  async hide(){hook('onHide');await flush()},async show(){hook('onShow');await flush()},
  async scroll(top){pageDefinition.onPageScroll?.call(parent,{scrollTop:top});await flush()},
  async dates(){const pickers=nodes(root).filter(node=>node.type==='picker');pickers[0].props.onChange({detail:{value:'2026-11-30'}});pickers[1].props.onChange({detail:{value:'2026-12-01'}});await flush();await this.button('筛选').props.onClick();await flush()},
  async page2(){await this.ready();await this.dates();await this.button('加载更多明细').props.onClick();await flush()},
  async open(){await nodes(root).filter(node=>node.type==='button'&&text(node)==='查看来源')[1].props.onClick();await flush()},
  identity(){who={token:'B',epoch:who.epoch+1};listeners.forEach(fn=>fn())},
  aba(){who={token:'B',epoch:who.epoch+1};listeners.forEach(fn=>fn());who={token:'A',epoch:who.epoch+1};listeners.forEach(fn=>fn())},
  member(){verified={version:verified.version+1};memberListeners.forEach(fn=>fn())},
  newSnapshot(){snapshot='99300'},setNavigation(mode){navigationMode=mode},navSuccess(){navOptions.success?.({})},
  failSource(){failSource=true},holdSource(){holdSource=true},releaseSource(){holdSource=false;releaseSource(source())},
  hold(n){holdPage=n},release(){holdPage=0;releasePage()},unmount(){app.unmount()}
 }
}
const listCalls=h=>h.requests.filter(r=>!r.url.endsWith('/source'))
for(const type of ['ORDER','REFUND','RECHARGE'])test(`AD022 native counterexample ${type}: real page hide/show preserves page2 dates cursor and scroll`,async t=>{
 const h=harness(t,{type});await h.page2();await h.scroll(860)
 const before=clone(h.p.flow),calls=listCalls(h).length,original=h.p
 await h.open();assert.equal(h.navigation.at(-1),type==='RECHARGE'?'/pages/stored/index?rechargeNo=QA-NAV-RECHARGE':'/pages/order/index?orderNo=QA-NAV-'+type)
 await h.hide();await h.show()
 assert.equal(h.p,original);assert.equal(h.p.flow.page,2);assert.deepEqual(h.p.flow.records.map(r=>r.flowId),before.records.map(r=>r.flowId))
 assert.equal(h.p.flow.snapshotMaxId,before.snapshotMaxId);assert.equal(h.p.flow.nextCursor,before.nextCursor);assert.equal(listCalls(h).length,calls)
 assert.deepEqual(clone(h.p.filters),{dateStart:'2026-11-30',dateEnd:'2026-12-01'});assert.equal(h.p.dateStart,'2026-11-30');assert.equal(h.p.dateEnd,'2026-12-01')
 assert.deepEqual(h.scrolls,[{scrollTop:860,duration:0}])
 await h.button('加载更多明细').props.onClick();await flush();assert.equal(h.p.flow.page,3)
 assert.deepEqual(clone(listCalls(h).at(-1).params),{kind:'POINT',page:3,pageSize:20,dateStart:'2026-11-30',dateEnd:'2026-12-01',snapshotMaxId:'99202',cursorBeforeId:'99201'})
})

for(const page of ['growth','stored'])test(`AD022 ${page} page lifecycle and actual scroll event wire the same component return`,async t=>{
 const h=harness(t,{page,type:page==='stored'?'RECHARGE':'ORDER'});await h.page2();await h.scroll(1300);await h.open();await h.hide();await h.show()
 assert.equal(h.p.flow.page,2);assert.equal(h.p.kind,page==='stored'?'PRINCIPAL':'GROWTH');assert.deepEqual(h.scrolls,[{scrollTop:1300,duration:0}])
})

test('AD022 explicit refresh after return discards old snapshot, preserves dates and consumes return ticket',async t=>{
 const h=harness(t);await h.page2();await h.open();await h.hide();await h.show();h.newSnapshot()
 await h.button('刷新明细').props.onClick();await flush()
 assert.equal(h.p.flow.page,1);assert.equal(h.p.flow.snapshotMaxId,'99300');assert.equal(h.p.flow.records[0].flowId,'99300')
 assert.deepEqual(clone(listCalls(h).at(-1).params),{kind:'POINT',page:1,pageSize:20,dateStart:'2026-11-30',dateEnd:'2026-12-01'})
 assert.equal(h.p.sourceReturn,null)
})

test('AD022 ordinary page hide/show still refreshes and source return permission is one-shot',async t=>{
 const h=harness(t);await h.page2();await h.hide();await h.show();assert.equal(h.p.flow.page,1)
 await h.button('加载更多明细').props.onClick();await flush();await h.open();await h.hide();await h.show();assert.equal(h.p.flow.page,2)
 const scrollCount=h.scrolls.length;await h.hide();await h.show();assert.equal(h.p.flow.page,1);assert.equal(h.scrolls.length,scrollCount)
})

for(const failure of ['source','navigation fail','navigation throw'])test(`AD022 ${failure} preserves current page but cannot authorize a later ordinary return`,async t=>{
 const h=harness(t);await h.page2()
 if(failure==='source')h.failSource();else h.setNavigation(failure==='navigation fail'?'fail':'throw')
 await h.open();assert.equal(h.p.flow.page,2);assert.ok(h.p.sourceError);assert.equal(h.p.sourceReturn,null)
 assert.ok(h.button('重试来源读取'));await h.hide();await h.show();assert.equal(h.p.flow.page,1);assert.equal(h.scrolls.length,0)
})

test('AD022 navigate success after onHide still confirms the same pending round trip',async t=>{
 const h=harness(t);await h.page2();h.setNavigation('pending');await h.scroll(720);await h.open();await h.hide();h.navSuccess();await h.show()
 assert.equal(h.p.flow.page,2);assert.deepEqual(h.scrolls,[{scrollTop:720,duration:0}])
})

for(const change of ['identity','aba','member','shop','kind'])test(`AD022 ${change} while source is open invalidates pagination and suppresses scroll restore`,async t=>{
 const h=harness(t,{page:'stored',type:'RECHARGE'});await h.page2();await h.scroll(720);await h.open();await h.hide()
 if(change==='identity')h.identity();if(change==='aba')h.aba();if(change==='member')h.member();if(change==='shop')h.shop.shopEpoch++;if(change==='kind')h.parent.flowKind='GIFT'
 await flush();assert.equal(h.p.flow.records.length,0);h.newSnapshot();await h.show()
 assert.equal(h.p.flow.page,1);assert.equal(h.p.flow.snapshotMaxId,'99300');assert.equal(h.scrolls.length,0);assert.equal(h.p.sourceReturn,null)
 if(change==='kind')assert.equal(h.p.kind,'GIFT')
})

test('AD022 in-flight next page cannot overwrite returned list; retry uses original snapshot and cursor',async t=>{
 const h=harness(t);await h.page2();h.hold(3);const pending=h.button('加载更多明细').props.onClick();await flush()
 const request=clone(listCalls(h).at(-1).params);await h.open();await h.hide();await h.show();assert.equal(h.p.flow.page,2)
 h.release();await pending;await flush();assert.equal(h.p.flow.page,2);assert.equal(h.p.flow.records.length,2)
 await h.button('加载更多明细').props.onClick();await flush();assert.equal(h.p.flow.page,3);assert.deepEqual(clone(listCalls(h).at(-1).params),request)
})

test('AD022 source response arriving after ordinary hide does not navigate or preserve stale list',async t=>{
 const h=harness(t);await h.page2();h.holdSource();const pending=h.open();await flush();await h.hide();h.releaseSource();await pending;await h.show()
 assert.equal(h.navigation.length,0);assert.equal(h.p.flow.page,1);assert.equal(h.p.sourceReturn,null);assert.equal(h.scrolls.length,0)
})

test('AD022 unmount clears return context and ignores delayed navigation confirmation',async t=>{
 const h=harness(t);await h.page2();h.setNavigation('pending');await h.open();await h.hide();h.unmount();h.navSuccess();await flush()
 assert.equal(h.p.ready,false);assert.equal(h.p.sourceReturn,null);assert.equal(h.p.flow.records.length,0);assert.equal(h.scrolls.length,0)
})
