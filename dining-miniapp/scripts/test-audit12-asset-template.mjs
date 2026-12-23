import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import * as Vue from 'vue'
import { compile } from '@vue/compiler-dom'
import { parse } from '@vue/compiler-sfc'
import { renderToString } from '@vue/server-renderer'
const read = file => fs.readFileSync(new URL('../src/' + file, import.meta.url), 'utf8')
function renderTemplate(file, components = false) {
  const {descriptor, errors} = parse(read(file)); assert.deepEqual(errors, [])
  return new Function('Vue', compile(descriptor.template.content, { mode:'function', prefixIdentifiers:true,
    isCustomElement: tag => !(components && tag === 'asset-resource') }).code)(Vue)
}
const componentFile='components/asset-resource.vue'
const source=read(componentFile).match(/<script>([\s\S]*?)<\/script>/)[1].replace('export default','return')
const component={...new Function(source)(), render:renderTemplate(componentFile)}
for (const [status, value, expected] of [['IDLE',null,'尚未读取'],['LOADING',null,'读取中'],['ERROR',null,'读取失败'],['ERROR',100,'上次读取'],['SUCCESS',0,'余额 0']]) {
  test(`P04 real resource template ${status}/${value} distinguishes unknown, previous and true zero`, async () => {
    const html=await renderToString(Vue.createSSRApp({render:()=>Vue.h(component,{label:'积分',state:{status,value,error:status==='ERROR'?'网络失败':''}},()=>Vue.h('text',`余额 ${value}`))}))
    assert.ok(html.includes(expected),html)
    if(value===null)assert.ok(!html.includes('余额 null'),html)
    assert.equal(html.includes('重新读取'),status!=='SUCCESS'&&status!=='LOADING')
  })
}
function flatten(node){if(!node||typeof node!=='object')return[];return [node,...(Array.isArray(node.children)?node.children.flatMap(flatten):[])]}
test('P04 actual retry button emits retry and stops parent asset navigation', () => {
  const events=[];const tree=component.render({label:'积分',state:{status:'ERROR',value:null,error:'失败'},$emit:e=>events.push(e)},[])
  const button=flatten(tree).find(n=>n.type==='button');let stopped=false
  button.props.onClick({stopPropagation(){stopped=true}})
  assert.equal(stopped,true);assert.deepEqual(events,['retry'])
})
test('P04 member actual asset retry bindings target only their resource and verified member failure never becomes guest',async()=>{
  const calls=[],resources=Object.fromEntries(['profile','storedAccount','pointAccount'].map(n=>[n,{status:'ERROR',value:null,error:'失败'}]))
  const store={identity:{identityType:'MEMBER'},hasMemberIdentity:true,resourceState:n=>resources[n],retryResource:n=>calls.push(n)}
  const render=renderTemplate('pages/member/index.vue',true)
  const app=Vue.createSSRApp({components:{AssetResource:component},render,data:()=>({memberStore:store,profileError:true,isGuest:false,entries:[],couponCount:'—'})})
  const html=await renderToString(app)
  assert.ok(html.includes('重新读取本金'));assert.ok(html.includes('重新读取赠送金'));assert.ok(html.includes('重新读取积分'))
  assert.ok(!html.includes('自愿加入会员'));assert.ok(!html.includes('¥0.00'))
  // Rendered component props are the real compiled page handlers.
  const tree=render({memberStore:store,profileError:true,isGuest:false,entries:[],couponCount:'—',profile:{},stored:{},fen:()=>'',growthToNext:null,growthPercent:null,nick:''},[])
  const assets=flatten(tree).filter(n=>n.props?.onRetry)
  for(const asset of assets)asset.props.onRetry()
  assert.deepEqual(calls,['profile','storedAccount','storedAccount','pointAccount'])
})
