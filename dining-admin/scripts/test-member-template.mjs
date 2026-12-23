import fs from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
import { parse, compileTemplate } from '@vue/compiler-sfc'
import * as Vue from 'vue'
import { renderToString } from '@vue/server-renderer'
const filename=new URL('../src/pages/member/MemberPage.vue',import.meta.url)
const {descriptor}=parse(fs.readFileSync(filename,'utf8'))
const compiled=compileTemplate({source:descriptor.template.content,filename:filename.pathname,id:'member-refund-test'})
assert.deepEqual(compiled.errors,[])
const source=compiled.code.replace(/import \{([\s\S]*?)\} from "vue"/g,(_,names)=>`const {${names.replaceAll(' as ',': ')}}=Vue`).replace('export function render','function render')+'\nglobalThis.render=render'
const context=vm.createContext({Vue});vm.runInContext(source,context)
async function view(extra={}){
 const state={canViewAssets:false,canAdjust:false,canListAdjustments:false,page:1,pageSize:20,total:0,search(){},changePage(){},error:'',pending:null,outcome:null,refundError:'',canRefund:true,submitting:false,keyword:'',rows:[],loading:false,COLUMNS:[],resultText:'',refundTarget:{nickname:'Example',phone:'未绑定',storedFen:10000,gift:'¥0.00'},refundFen:1000,refundAmount:'10',refundReason:'',refundOverBalance:false,confirming:false,unresolved:false,load(){},queryRefund(){},submitRefund(){},openRefund(){},...extra}
 return renderToString(Vue.createSSRApp({components:{DataView:{render:()=>null},PageNavigation:{render:()=>null}},setup:()=>state,render:context.render}))
}
let html=await view();assert(html.includes('下一步'));assert(!html.includes('确认退款'));assert(!html.includes('返回修改'));console.log('PASS initial dialog renders input only and no final submit')
html=await view({confirming:true});assert(!html.includes('下一步'));assert(html.includes('确认退款'));assert(html.includes('返回修改'));console.log('PASS confirmation dialog renders final submit only')
html=await view({pending:{requestId:'original',memberId:'55',refundAmount:1000},unresolved:true,confirming:true,outcome:{state:'PROCESSING',refundNo:'SR-original'}});assert(html.includes('查询原请求'));assert(!html.includes('按原内容重试提交'));assert(!html.includes('确认退款'));console.log('PASS processing receipt renders query without resubmit or new refund')
html=await view({pending:{requestId:'original',memberId:'55',refundAmount:1000},unresolved:true});assert(html.includes('按原内容重试提交'));assert(html.includes('关闭窗口并核对原请求'));assert(!html.includes('确认退款'));console.log('PASS unknown receipt offers original-content retry without duplicate new submit')
console.log('4 compiled production-template rendering regressions passed')
