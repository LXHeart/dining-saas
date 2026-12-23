import { getServiceStatus, getShop } from '../api/mini.js'
import { captureMiniIdentity, isCurrentMiniIdentity, onMiniIdentityChange } from '../api/http.js'
import { shopSales, shopSalesMessage, shopSalesRefreshDelay } from './shop-sales.mjs'
const reasons={RESTRICTED_NEW:'门店当前服务已限制新下单',NOT_STARTED:'门店点餐服务尚未开始',UNCONFIGURED:'门店点餐服务尚未配置完成',MERCHANT_UNAVAILABLE:'门店当前不可访问',SOURCE_CONFLICT:'门店服务配置待核对',CAPABILITY_DISABLED:'门店当前未开放新下单'}
export const serviceErrorText=e=>({3011:'当前不能新增业务，原单请查询或联系店员',3013:'服务配置待完善，原单请查询或联系店员',3019:'服务配置待核对，原单请查询或联系店员'}[Number(e?.code)] || '')
export default {
  data(){return {serviceView:null,serviceLoading:false,serviceError:'',serviceActionError:'',serviceSequence:0,serviceLifecycle:0,serviceVisible:true,serviceUnsubscribe:null,shopSalesView:null,shopSalesLoading:false,shopSalesError:'',shopSalesSequence:0,shopSalesEpoch:null,shopSalesTimer:null}},
  computed:{
    salesTargetId(){return String(this.orderNo !== undefined ? this.order?.shopId || '' : this.shopStore?.shopId || '')},
    salesAllowed(){return !!this.salesTargetId && !this.shopSalesLoading && !this.serviceLoading && !this.serviceError
      && this.shopSalesEpoch === (this.shopStore?.shopEpoch ?? null) && this.serviceView?.canCreateOrder === true && String(this.shopSalesView?.shopId || '') === this.salesTargetId
      && shopSales(this.shopSalesView).canAcceptNewOrder},
    businessLoading(){return this.serviceLoading || this.shopSalesLoading},
    serviceMessage(){
      if(this.salesTargetId){
        if(this.shopSalesLoading)return '正在核对本店接单状态…'
        if(this.shopSalesError)return this.shopSalesError
        const message=shopSalesMessage(this.shopSalesEpoch === (this.shopStore?.shopEpoch ?? null) ? this.shopSalesView : null)
        if(message)return message
      }
      if(this.serviceActionError)return this.serviceActionError
      if(this.serviceError)return this.serviceError
      if(this.serviceLoading)return '正在核对点餐服务…'
      if(this.serviceView?.canCreateOrder===false)return reasons[this.serviceView.reason] || '门店当前暂不能新增点餐业务'
      return ''
    }
  },
  onShow(){
    this.serviceVisible=true
    if(!this.serviceUnsubscribe)this.serviceUnsubscribe=onMiniIdentityChange(()=>{this.clearShopSalesTimer();this.serviceSequence++;this.shopSalesSequence++;this.shopSalesView=null;this.shopSalesLoading=false;this.shopSalesError='';this.serviceView=null;this.serviceLoading=false;this.serviceActionError='';this.serviceError='身份已变化，请重新核对服务';this.resetServiceSubject?.()})
    // 首页入口会先核验登录，再主动刷新服务与门店，避免抢跑旧凭证。
    if(this.homeEntryPending || this.homeLoginPending)return
    this.refreshService()
    this.refreshShopStatus()
  },
  onHide(){this.clearShopSalesTimer();this.shopSalesView=null;this.serviceLifecycle++;this.serviceVisible=false;this.serviceSequence++;this.shopSalesSequence++;this.shopSalesLoading=false},
  onUnload(){this.clearShopSalesTimer();this.shopSalesView=null;this.serviceLifecycle++;this.serviceVisible=false;this.serviceSequence++;this.shopSalesSequence++;this.shopSalesLoading=false;this.serviceUnsubscribe?.();this.serviceUnsubscribe=null},
  watch:{salesTargetId(){this.clearShopSalesTimer();this.shopSalesSequence++;this.shopSalesView=null;if(this.serviceVisible)this.refreshShopStatus()},'shopStore.shopEpoch'(){this.clearShopSalesTimer();this.shopSalesSequence++;this.shopSalesView=null;this.shopSalesLoading=false;if(this.serviceVisible)this.refreshShopStatus()}},
  methods:{
    clearShopSalesTimer(){if(this.shopSalesTimer!=null)clearTimeout(this.shopSalesTimer);this.shopSalesTimer=null},
    async refreshShopStatus(target=this.salesTargetId){
      const id=String(target||''), currentTarget=this.salesTargetId, epoch=this.shopStore?.shopEpoch
      if(!id){this.shopSalesSequence++;this.shopSalesView=null;this.shopSalesLoading=false;return false}
      const seq=++this.shopSalesSequence,pageLive=this.captureServiceAction()
      const live=()=>pageLive()&&seq===this.shopSalesSequence&&currentTarget===this.salesTargetId&&epoch===this.shopStore?.shopEpoch
      const display=id===currentTarget
      if(display){this.clearShopSalesTimer();this.shopSalesView=null;this.shopSalesLoading=true;this.shopSalesError=''}
      try{
        const view=await getShop(id)
        if(!live())return false
        if(String(view?.shopId||'')!==id)throw new Error('门店不匹配')
        if(display){this.shopSalesView=view;this.shopSalesEpoch=epoch??null;this.shopSalesTimer=setTimeout(()=>{this.shopSalesTimer=null;if(!live())return;this.shopSalesView=null;this.refreshShopStatus().catch(()=>{})},shopSalesRefreshDelay(view))}
        if(!shopSales(view).canAcceptNewOrder&&!display)uni.showToast({title:shopSalesMessage(view),icon:'none'})
        return shopSales(view).canAcceptNewOrder
      }catch(e){if(live()){if(display)this.shopSalesError='暂未读取本店接单状态，请重试；原订单仍可查询';else uni.showToast({title:'原订单门店状态待核对，请重试',icon:'none'})}return false}
      finally{if(live()&&display)this.shopSalesLoading=false}
    },
    async refreshBusiness(){await Promise.all([this.refreshService(),this.refreshShopStatus()])},
    async requireShopSales(target=this.salesTargetId){
      const live=this.captureServiceAction(),ok=await this.refreshShopStatus(target)
      if(!live())return false
      if(!ok&&String(target||'')===this.salesTargetId)uni.showToast({title:this.serviceMessage||'本店接单状态待核对',icon:'none'})
      return ok
    },
    captureServiceAction(){const who=captureMiniIdentity(),generation=this.serviceLifecycle;return ()=>this.serviceVisible&&generation===this.serviceLifecycle&&isCurrentMiniIdentity(who)},
    async refreshService(){
      const seq=++this.serviceSequence,who=captureMiniIdentity(),live=()=>this.serviceVisible&&seq===this.serviceSequence&&isCurrentMiniIdentity(who)
      this.serviceView=null;this.serviceLoading=true;this.serviceError='';this.serviceActionError=''
      if(!who.token){this.serviceLoading=false;this.serviceError='请先确认登录身份，再核对服务';return false}
      try{const view=await getServiceStatus();if(!live())return false;this.serviceView=view;return view.canCreateOrder===true}
      catch(e){if(live())this.serviceError=[2001,2002,2003,2004].includes(e?.code)?'当前身份不可读取服务，请返回首页重新确认':'暂未读取点餐服务，请重试；原单可前往查询';return false}
      finally{if(live())this.serviceLoading=false}
    },
    async requireNewOrderService(){const pageLive=this.captureServiceAction(),id=this.salesTargetId,epoch=this.shopStore?.shopEpoch,live=()=>pageLive()&&id===this.salesTargetId&&epoch===this.shopStore?.shopEpoch;if(!await this.requireShopSales()||!live())return false;const ok=await this.refreshService();if(!live())return false;if(!ok)uni.showToast({title:this.serviceMessage||'暂不能新增业务，请先核对服务',icon:'none'});return ok},
    showServiceError(e){const text=serviceErrorText(e);if(text)this.serviceActionError=text;return !!text},
    goOwnOrders(){uni.switchTab({url:'/pages/order/list'})}
  }
}
