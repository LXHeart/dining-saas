package com.dining.saas.module.merchant.service;

import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.*;

/** One statement snapshot for preview. No money/resource writes and no external calls. */
@Component @RequiredArgsConstructor
public class ShopArchiveInspector {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private static final int MAX_FACTS=20000;
    public record Blocker(String kind,Long count,String status,String routeKey){}
    private record Fact(String kind,JsonNode value){}
    private static final List<String> KINDS=List.of("ACTIVE_SESSION","UNSETTLED_ORDER","UNCONFIRMED_PAYMENT","UNFINISHED_FULFILLMENT","PENDING_REFUND","PENDING_COMPENSATION","UNKNOWN_BUSINESS_STATE");

    public List<Blocker> inspect(long tenant,long shop){
        // Every relation is scoped to this tenant; mismatched shop children of the real parent are included for diagnosis.
        String orders="SELECT o.id FROM `order` o WHERE o.merchant_id=? AND o.shop_id=?";
        String orderNos="SELECT o.order_no FROM `order` o WHERE o.merchant_id=? AND o.shop_id=?";
        String kitchens="SELECT k.id FROM kitchen_order k WHERE k.merchant_id=? AND (k.shop_id=? OR k.order_id IN ("+orders+"))";
        String refunds="SELECT r.refund_no FROM refund_order r WHERE r.merchant_id=? AND r.order_no IN ("+orderNos+")";
        List<String> sql=new ArrayList<>();List<Object> args=new ArrayList<>();
        add(sql,args,"TABLE","dining_table","merchant_id=? AND shop_id=?","id,shop_id,status,session_id",tenant,shop);
        add(sql,args,"SESSION","dining_session","merchant_id=? AND shop_id=?","id,shop_id,table_id,status,merged_to,closed_at,total_amount",tenant,shop);
        add(sql,args,"ORDER","`order`","merchant_id=? AND (shop_id=? OR session_id IN (SELECT id FROM dining_session WHERE merchant_id=? AND shop_id=?))","id,shop_id,session_id,table_id,order_no,status,pay_amount,origin_amount,discount_amount,point_amount,stored_principal_amount,stored_gift_amount,wxpay_amount,cash_amount,paid_at,canceled_at,member_id",tenant,shop,tenant,shop);
        add(sql,args,"ITEM","order_item","merchant_id=? AND order_id IN ("+orders+")","id,order_id,parent_item_id,is_combo,dish_id,qty,refund_qty,payable_amount,refunded_amount,status",tenant,tenant,shop);
        add(sql,args,"CHANNEL","order_payment","merchant_id=? AND order_id IN ("+orders+")","id,order_id,pay_channel,amount,refunded_amount,status,trade_no,paid_at",tenant,tenant,shop);
        add(sql,args,"PAYMENT","payment_order","merchant_id=? AND order_no IN ("+orderNos+")","id,order_no,payment_no,amount,status,wx_transaction_id,notify_at,mch_id,appid",tenant,tenant,shop);
        add(sql,args,"REFUND","refund_order","merchant_id=? AND order_no IN ("+orderNos+")","id,order_no,refund_no,payment_no,status,execution_phase,refund_amount,wxpay_amount,cash_amount,stored_principal_amount,stored_gift_amount,point_amount,wx_refund_id,refunded_at,confirmed_cash_amount,confirmed_by,confirmed_at,plan_version,request_hash,request_snapshot,actor_id,actor_type,operation_namespace,idempotency_key_hash,completion_result,started_at,point_back,point_earn_back,growth_back",tenant,tenant,shop);
        add(sql,args,"REFUND_ITEM","refund_order_item","merchant_id=? AND (refund_no IN (SELECT refund_no FROM refund_order WHERE merchant_id=? AND order_no IN ("+orderNos+")) OR order_item_id IN (SELECT id FROM order_item WHERE merchant_id=? AND order_id IN ("+orders+")))","id,refund_no,order_item_id,qty,amount",tenant,tenant,tenant,shop,tenant,tenant,shop);
        add(sql,args,"KITCHEN","kitchen_order","merchant_id=? AND (shop_id=? OR order_id IN ("+orders+"))","id,shop_id,order_id,session_id,status,cancel_source,cancel_reason,cancelled_by,cancelled_at,finished_at",tenant,shop,tenant,shop);
        add(sql,args,"KITCHEN_ITEM","kitchen_order_item","merchant_id=? AND (kitchen_order_id IN ("+kitchens+") OR order_item_id IN (SELECT id FROM order_item WHERE merchant_id=? AND order_id IN ("+orders+")))","id,kitchen_order_id,order_item_id,dish_id,qty,refunded_qty,from_combo,status,finished_at",tenant,tenant,shop,tenant,shop,tenant,tenant,shop);
        add(sql,args,"NOTICE","wxpay_notify_log","merchant_id=? AND notify_type=1 AND (biz_order_no IN ("+orderNos+") OR payment_no IN (SELECT payment_no FROM payment_order WHERE merchant_id=? AND order_no IN ("+orderNos+")))","id,biz_order_no,payment_no,decrypt_status,process_status,verified_amount,wx_transaction_id,exception_code,event_type",tenant,tenant,shop,tenant,tenant,shop);
        add(sql,args,"AUDIT","admin_operation_log","merchant_id=? AND module='refund' AND target_type='refund_order' AND target_id IN (SELECT id FROM refund_order WHERE merchant_id=? AND order_no IN ("+orderNos+"))","id,user_id,target_id,action,after_json",tenant,tenant,tenant,shop);
        add(sql,args,"STORED","stored_flow","merchant_id=? AND biz_no IN ("+refunds+")","id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key",tenant,tenant,tenant,shop);
        add(sql,args,"POINT","point_flow","merchant_id=? AND (biz_no IN ("+refunds+") OR idempotent_key IN (SELECT CONCAT('POINT:EARN_BACK:',r.refund_no) FROM refund_order r WHERE r.merchant_id=? AND r.order_no IN ("+orderNos+")))","id,member_id,biz_no,biz_type,amount,before_balance,after_balance,idempotent_key",tenant,tenant,tenant,shop,tenant,tenant,shop);
        add(sql,args,"GROWTH","growth_flow","merchant_id=? AND biz_no IN ("+refunds+")","id,member_id,biz_no,biz_type,growth,before_value,after_value,idempotent_key",tenant,tenant,tenant,shop);
        // Only report the local parent ID. A foreign child with an explicit numeric parent
        // is corruption; same textual business numbers in other tenants are not a relation.
        add(sql,args,"RELATION","`order` o","o.merchant_id=? AND o.shop_id=? AND (EXISTS (SELECT 1 FROM order_item x WHERE x.order_id=o.id AND x.merchant_id<>o.merchant_id) OR EXISTS (SELECT 1 FROM order_payment x WHERE x.order_id=o.id AND x.merchant_id<>o.merchant_id) OR EXISTS (SELECT 1 FROM kitchen_order x WHERE x.order_id=o.id AND x.merchant_id<>o.merchant_id) OR EXISTS (SELECT 1 FROM kitchen_order_item x JOIN order_item oi ON oi.id=x.order_item_id WHERE oi.order_id=o.id AND x.merchant_id<>o.merchant_id) OR EXISTS (SELECT 1 FROM refund_order_item x JOIN order_item oi ON oi.id=x.order_item_id WHERE oi.order_id=o.id AND x.merchant_id<>o.merchant_id))","id",tenant,shop);
        List<Fact> facts=jdbc.query(String.join(" UNION ALL ",sql)+" LIMIT "+(MAX_FACTS+1),(r,n)->{
            try{return new Fact(r.getString(1),json.readTree(r.getString(2)));}catch(java.io.IOException e){throw new IllegalStateException("Invalid archive fact",e);}
        },args.toArray());
        if(facts.size()>MAX_FACTS)return List.of(new Blocker("UNKNOWN_BUSINESS_STATE",null,"UNKNOWN",null));
        return new Check(shop,facts,json).run();
    }
    private static void add(List<String> sql,List<Object> args,String kind,String table,String where,String fields,Object... parameters){
        List<String> pairs=new ArrayList<>();for(String f:fields.split(","))pairs.add("'"+f+"',"+f);
        sql.add("SELECT '"+kind+"' kind,JSON_OBJECT("+String.join(",",pairs)+") fact FROM "+table+" WHERE "+where);Collections.addAll(args,parameters);
    }
    private static final class Check {
        final long shop;final ObjectMapper json;final Map<String,Map<Long,JsonNode>> rows=new HashMap<>();final Map<String,Set<String>> blocked=new LinkedHashMap<>();
        private record NoticeKey(String order,String payment,String transaction,long amount){}
        final Map<NoticeKey,Set<Long>> successfulNotices=new HashMap<>();
        Check(long shop,List<Fact> facts,ObjectMapper json){
            this.shop=shop;this.json=json;
            for(var fact:facts)rows.computeIfAbsent(fact.kind(),k->new LinkedHashMap<>()).put(n(fact.value(),"id"),fact.value());
            for(var notice:all("NOTICE")){
                var key=noticeKey(notice);
                if(key!=null&&isNull(notice,"exception_code")&&oneOf(notice,"process_status",1,3))
                    successfulNotices.computeIfAbsent(key,k->new HashSet<>()).add(n(notice,"id"));
            }
        }
        Collection<JsonNode> all(String kind){return rows.getOrDefault(kind,Map.of()).values();}
        JsonNode by(String kind,long id){return rows.getOrDefault(kind,Map.of()).get(id);}
        List<JsonNode> children(String kind,String field,long id){return all(kind).stream().filter(x->n(x,field)==id).toList();}
        List<JsonNode> named(String kind,String field,String value){return all(kind).stream().filter(x->Objects.equals(text(x,field),value)).toList();}
        void block(String kind,String type,JsonNode row){blocked.computeIfAbsent(kind,k->new HashSet<>()).add(type+":"+n(row,"id"));}
        void unknown(String type,JsonNode row){block("UNKNOWN_BUSINESS_STATE",type,row);}
        List<Blocker> run(){
            for(var r:all("RELATION"))unknown("RELATION",r);
            for(var t:all("TABLE")){
                if(!oneOf(t,"status",0,1,2,3)){unknown("TABLE",t);continue;}
                long sid=n(t,"session_id");int status=i(t,"status");
                if(sid>0){var s=by("SESSION",sid);if(s==null || n(s,"table_id")!=n(t,"id") || status==1&&i(s,"status")!=1 || status==2&&i(s,"status")!=2 || status==0||status==3)unknown("TABLE",t);}
                else if(status==1||status==2)unknown("TABLE",t);
                if(status==2)unknown("TABLE",t);
            }
            for(var s:all("SESSION")){
                int status=i(s,"status");if(!oneOf(s,"status",1,2,3,4)||n(s,"total_amount")<0){unknown("SESSION",s);continue;}
                if(status==1){block("ACTIVE_SESSION","SESSION",s);var t=by("TABLE",n(s,"table_id"));if(t==null||i(t,"status")!=1||n(t,"session_id")!=n(s,"id")||!isNull(s,"closed_at"))unknown("SESSION",s);}
                else if(isNull(s,"closed_at"))unknown("SESSION",s);
                if(status==4){if(!validMerge(s))unknown("SESSION",s);}else if(!isNull(s,"merged_to"))unknown("SESSION",s);
            }
            for(var o:all("ORDER"))checkOrder(o);
            for(var p:all("PAYMENT"))checkPayment(p);
            for(var r:all("REFUND"))checkRefund(r);
            for(var k:all("KITCHEN"))checkKitchen(k);
            for(var item:all("KITCHEN_ITEM")){var k=by("KITCHEN",n(item,"kitchen_order_id"));var oi=by("ITEM",n(item,"order_item_id"));if(k==null||oi==null||n(oi,"order_id")!=n(k,"order_id"))unknown("KITCHEN_ITEM",item);}
            for(var ri:all("REFUND_ITEM")){var oi=by("ITEM",n(ri,"order_item_id"));var rs=named("REFUND","refund_no",text(ri,"refund_no"));if(oi==null||rs.size()!=1||n(ri,"qty")<=0||n(ri,"amount")<0)unknown("REFUND_ITEM",ri);else {var o=by("ORDER",n(oi,"order_id"));if(o==null||!Objects.equals(text(o,"order_no"),text(rs.get(0),"order_no")))unknown("REFUND_ITEM",ri);}}
            for(var notice:all("NOTICE")){
                var os=named("ORDER","order_no",text(notice,"biz_order_no"));var ps=named("PAYMENT","payment_no",text(notice,"payment_no"));
                if(os.size()!=1||ps.size()!=1||i(notice,"decrypt_status")!=1||n(notice,"verified_amount")<=0||!present(notice,"wx_transaction_id")||!Objects.equals(text(ps.get(0),"order_no"),text(notice,"biz_order_no")))unknown("NOTICE",notice);
                if(!isNull(notice,"exception_code")||i(notice,"process_status")==2&&!recoveredPaymentNotice(notice))block("PENDING_COMPENSATION","NOTICE",notice);
                else if(!oneOf(notice,"process_status",1,2,3))unknown("NOTICE",notice);
            }
            return KINDS.stream().filter(blocked::containsKey).map(k->new Blocker(k,(long)blocked.get(k).size(),k.equals("UNKNOWN_BUSINESS_STATE")?"UNKNOWN":"BLOCKING",null)).toList();
        }
        NoticeKey noticeKey(JsonNode notice){
            if(i(notice,"decrypt_status")!=1||!"TRANSACTION.SUCCESS".equals(text(notice,"event_type"))||n(notice,"verified_amount")<=0
                    ||!present(notice,"biz_order_no")||!present(notice,"payment_no")||!present(notice,"wx_transaction_id"))return null;
            return new NoticeKey(text(notice,"biz_order_no"),text(notice,"payment_no"),text(notice,"wx_transaction_id"),n(notice,"verified_amount"));
        }
        boolean recoveredPaymentNotice(JsonNode failed){
            var key=noticeKey(failed);
            if(key==null||!isNull(failed,"exception_code")||i(failed,"process_status")!=2
                    ||successfulNotices.getOrDefault(key,Set.of()).stream().noneMatch(id->id!=n(failed,"id")))return false;
            var os=named("ORDER","order_no",text(failed,"biz_order_no"));var ps=named("PAYMENT","payment_no",text(failed,"payment_no"));
            if(os.size()!=1||ps.size()!=1)return false;var o=os.get(0);var p=ps.get(0);long amount=n(failed,"verified_amount");String transaction=text(failed,"wx_transaction_id");
            if(amount<=0||transaction==null||transaction.isBlank()||!oneOf(o,"status",1,2,3)||i(p,"status")!=1||isNull(o,"paid_at")||isNull(p,"notify_at")
                    ||n(o,"shop_id")!=shop||n(o,"cash_amount")!=0||!present(p,"mch_id")||!present(p,"appid")
                    ||!Objects.equals(text(p,"order_no"),text(o,"order_no"))||!Objects.equals(transaction,text(p,"wx_transaction_id"))||n(p,"amount")!=amount||n(o,"wxpay_amount")!=amount
                    ||!confirmedChannels(o))return false;
            var channel=children("CHANNEL","order_id",n(o,"id")).stream().filter(c->i(c,"pay_channel")==1).toList();
            if(channel.size()!=1)return false;var c=channel.get(0);
            if(!oneOf(c,"status",1,2,3)||isNull(c,"paid_at")||n(c,"amount")!=amount||!Objects.equals(transaction,text(c,"trade_no")))return false;
            return true;
        }
        boolean confirmedChannels(JsonNode order){
            String[] fields={"wxpay_amount","stored_principal_amount","stored_gift_amount","point_amount","cash_amount"};
            if(!amounts(order,"pay_amount",fields))return false;
            var refunded=named("REFUND","order_no",text(order,"order_no")).stream().filter(r->i(r,"status")==1).toList();
            // A malformed refund cannot provide a trusted cumulative refund amount.
            for(var r:refunded)if(blocked.getOrDefault("UNKNOWN_BUSINESS_STATE",Set.of()).contains("REFUND:"+n(r,"id")))return false;
            var channels=children("CHANNEL","order_id",n(order,"id"));Set<Integer> codes=new HashSet<>();
            for(var c:channels){
                int code=i(c,"pay_channel");long amount=n(c,"amount"),back=n(c,"refunded_amount");
                if(code<1||code>5||!codes.add(code)||amount<0||back<0||back>amount||isNull(c,"paid_at")
                        ||i(c,"status")!=(back==0?1:back==amount?3:2)||back!=sum(refunded,fields[code-1])||amount!=n(order,fields[code-1]))return false;
            }
            for(int code=1;code<=5;code++)if(!codes.contains(code)&&n(order,fields[code-1])!=0)return false;
            return sum(channels,"amount")==n(order,"pay_amount");
        }
        boolean validMerge(JsonNode start){Set<Long> seen=new HashSet<>();JsonNode s=start;while(i(s,"status")==4){if(!seen.add(n(s,"id")))return false;s=by("SESSION",n(s,"merged_to"));if(s==null)return false;}return oneOf(s,"status",1,2,3);}
        boolean reaches(long from,long to){Set<Long> seen=new HashSet<>();while(from!=to){if(!seen.add(from))return false;var s=by("SESSION",from);if(s==null||i(s,"status")!=4)return false;from=n(s,"merged_to");}return by("SESSION",to)!=null;}
        void checkOrder(JsonNode o){
            int status=i(o,"status");long id=n(o,"id");var s=by("SESSION",n(o,"session_id"));
            if(n(o,"shop_id")!=shop||(!isNull(o,"session_id")&&s==null)||!oneOf(o,"status",0,1,2,3,4,5,6))unknown("ORDER",o);
            if(status==4 && isNull(o,"canceled_at"))unknown("ORDER",o);
            if(status==0)block("UNSETTLED_ORDER","ORDER",o);
            if(!amounts(o,"pay_amount","point_amount","stored_principal_amount","stored_gift_amount","wxpay_amount","cash_amount")||n(o,"origin_amount")<0||n(o,"discount_amount")<0)unknown("ORDER",o);
            var items=children("ITEM","order_id",id);if(items.isEmpty())unknown("ORDER",o);
            for(var item:items){long qty=n(item,"qty"),ref=n(item,"refund_qty"),paid=n(item,"payable_amount"),back=n(item,"refunded_amount");if(qty<=0||ref<0||ref>qty||paid<0||back<0||back>paid||!oneOf(item,"status",1,2)||!oneOf(item,"is_combo",0,1))unknown("ITEM",item);if(n(item,"parent_item_id")>0){var parent=by("ITEM",n(item,"parent_item_id"));if(parent==null||n(parent,"order_id")!=id||i(parent,"is_combo")!=1)unknown("ITEM",item);}}
            var successful=named("REFUND","order_no",text(o,"order_no")).stream().filter(r->i(r,"status")==1).toList();
            long refunded=sum(successful,"refund_amount");if(refunded<0||refunded>n(o,"pay_amount")||(status==6&&refunded!=n(o,"pay_amount")))unknown("ORDER",o);
            for(var item:items){var done=children("REFUND_ITEM","order_item_id",n(item,"id")).stream().filter(ri->successful.stream().anyMatch(r->Objects.equals(text(r,"refund_no"),text(ri,"refund_no")))).toList();
                if(sum(done,"qty")!=n(item,"refund_qty")||sum(done,"amount")!=n(item,"refunded_amount"))unknown("ITEM",item);}
            if(oneOf(o,"status",1,2,3,5,6)){
                if(isNull(o,"paid_at"))unknown("ORDER",o);
                var channels=children("CHANNEL","order_id",id);Map<Integer,Long> sums=new HashMap<>();long total=0;try{for(var c:channels){long amount=n(c,"amount"),back=n(c,"refunded_amount");int code=i(c,"pay_channel");if(!oneOf(c,"pay_channel",1,2,3,4,5)||!oneOf(c,"status",1,2,3)||amount<0||back<0||back>amount||sums.put(code,amount)!=null)unknown("CHANNEL",c);total=Math.addExact(total,amount);}if(total!=n(o,"pay_amount"))unknown("ORDER",o);}catch(ArithmeticException e){unknown("ORDER",o);}
                String[] fields={"wxpay_amount","stored_principal_amount","stored_gift_amount","point_amount","cash_amount"};
                for(int x=0;x<fields.length;x++){
                    if(sums.getOrDefault(x+1,0L)!=n(o,fields[x]))unknown("ORDER",o);
                    for(var c:channels)if(i(c,"pay_channel")==x+1){long back=n(c,"refunded_amount"),amount=n(c,"amount");
                        if(back!=sum(successful,fields[x])||i(c,"status")!=(back==0?1:back==amount?3:2)||isNull(c,"paid_at"))unknown("CHANNEL",c);
                        if(x==0&&(!present(c,"trade_no")||named("PAYMENT","order_no",text(o,"order_no")).stream().noneMatch(p->Objects.equals(text(c,"trade_no"),text(p,"wx_transaction_id")))))unknown("CHANNEL",c);
                    }
                }
                var tickets=children("KITCHEN","order_id",id);if(tickets.size()!=1)unknown("ORDER",o);
                if(status==5&&named("REFUND","order_no",text(o,"order_no")).stream().noneMatch(r->i(r,"status")==0))unknown("ORDER",o);
            }
        }
        void checkPayment(JsonNode p){
            var orders=named("ORDER","order_no",text(p,"order_no"));if(orders.size()!=1){unknown("PAYMENT",p);return;}var o=orders.get(0);
            if(!oneOf(p,"status",0,1,2,3,4)||n(p,"amount")<=0||!present(p,"mch_id")||!present(p,"appid"))unknown("PAYMENT",p);
            int status=i(p,"status");if(status==0||status==3)block("UNCONFIRMED_PAYMENT","PAYMENT",p);
            if(status==2||status==4)unknown("PAYMENT",p); // Current model has no trustworthy close/refund terminal receipt.
            if(status==1 && (!present(p,"wx_transaction_id")||isNull(p,"notify_at")||n(p,"amount")!=n(o,"wxpay_amount")||!oneOf(o,"status",1,2,3,5,6)))unknown("PAYMENT",p);
        }
        void checkRefund(JsonNode r){
            String phase=text(r,"execution_phase");int status=i(r,"status");
            if(!oneOf(r,"status",0,1,2)||!Set.of("LEGACY","PREPARED","HANDOVER_PENDING","CONFIRMED","COMPLETED","FAILED","CANCELLED").contains(phase==null?"":phase)||!amounts(r,"refund_amount","wxpay_amount","cash_amount","stored_principal_amount","stored_gift_amount","point_amount")||n(r,"refund_amount")<=0){unknown("REFUND",r);return;}
            if(status==0){block("PENDING_REFUND","REFUND",r);
                var os=named("ORDER","order_no",text(r,"order_no"));var ps=named("PAYMENT","payment_no",text(r,"payment_no"));
                if(os.size()==1&&i(os.get(0),"status")==4&&ps.size()==1&&n(r,"wxpay_amount")==n(ps.get(0),"amount")&&present(ps.get(0),"wx_transaction_id"))block("PENDING_COMPENSATION","REFUND",r);
                return;}
            boolean plan=validPlan(r);
            if("CANCELLED".equals(phase)&&status==2){
                if(!plan||present(r,"wx_refund_id")||!isNull(r,"confirmed_at")||!isNull(r,"refunded_at")||!isNull(r,"completion_result")||n(r,"confirmed_cash_amount")>0||!audit(r,"refund_plan_cancelled",!isNull(r,"started_at")))unknown("REFUND",r);
                return;
            }
            if(status==2){block("PENDING_REFUND","REFUND",r);unknown("REFUND",r);return;}
            if(!"COMPLETED".equals(phase)||isNull(r,"refunded_at")||!plan||!validCompletion(r))unknown("REFUND",r);
            if(n(r,"wxpay_amount")>0)unknown("REFUND",r); // Accepted wx_refund_id is not channel completion evidence.
            if(n(r,"cash_amount")>0&&(n(r,"confirmed_cash_amount")!=n(r,"cash_amount")||n(r,"confirmed_by")!=n(r,"actor_id")||isNull(r,"confirmed_at")||!audit(r,"cash_refund_confirmed",true)))unknown("REFUND",r);
            var os=named("ORDER","order_no",text(r,"order_no"));if(os.size()!=1){unknown("REFUND",r);return;}var o=os.get(0);String no=text(r,"refund_no");
            for(int account=1;account<=2;account++){
                long amount=n(r,account==1?"stored_principal_amount":"stored_gift_amount");int type=account;
                var flows=named("STORED","biz_no",no).stream().filter(f->i(f,"account_type")==type&&i(f,"biz_type")==3).toList();
                if(sum(flows,"amount")!=amount)unknown("REFUND",r);
                for(var f:flows)if(n(f,"member_id")!=n(o,"member_id")||!Objects.equals(text(f,"idempotent_key"),"REFUND:"+account+":"+no)||!delta(f,"before_balance","after_balance","amount"))unknown("STORED",f);
            }
            var returned=named("POINT","idempotent_key","POINT:REFUND:"+no);
            var earned=named("POINT","idempotent_key","POINT:EARN_BACK:"+no);
            if(n(r,"point_back")<0||n(r,"point_earn_back")<0||sum(returned,"amount")!=n(r,"point_back")||sum(earned,"amount")!=-n(r,"point_earn_back"))unknown("REFUND",r);
            for(var f:returned)if(!Objects.equals(text(f,"biz_no"),no))unknown("POINT",f);
            for(var f:earned)if(!Objects.equals(text(f,"biz_no"),text(o,"order_no")))unknown("POINT",f);
            for(var f:java.util.stream.Stream.concat(returned.stream(),earned.stream()).toList())if(i(f,"biz_type")!=3||n(f,"member_id")!=n(o,"member_id")||!delta(f,"before_balance","after_balance","amount"))unknown("POINT",f);
            var growth=named("GROWTH","biz_no",no).stream().filter(f->i(f,"biz_type")==2).toList();
            if(n(r,"growth_back")<0||sum(growth,"growth")!=-n(r,"growth_back"))unknown("REFUND",r);
            for(var f:growth)if(n(f,"member_id")!=n(o,"member_id")||!Objects.equals(text(f,"idempotent_key"),"GROWTH:REFUND:"+no)||!delta(f,"before_value","after_value","growth"))unknown("GROWTH",f);
        }
        JsonNode object(JsonNode r,String field){try{var v=r.get(field);return v==null?null:v.isObject()?v:v.isTextual()?json.readTree(v.textValue()):null;}catch(Exception e){return null;}}
        boolean audit(JsonNode r,String action,boolean confirmed){return children("AUDIT","target_id",n(r,"id")).stream().anyMatch(a->{var d=object(a,"after_json");return action.equals(text(a,"action"))&&n(a,"user_id")==n(r,"actor_id")&&d!=null&&Objects.equals(text(d,"refundNo"),text(r,"refund_no"))&&n(d,"cashAmount")==n(r,"cash_amount")&&(!confirmed||d.path("confirmed").isBoolean()&&d.path("confirmed").booleanValue());});}
        boolean validPlan(JsonNode r){
            var snapshot=object(r,"request_snapshot");if(snapshot==null||n(r,"plan_version")!=1||n(r,"actor_id")<=0||!Set.of("admin","admin_impersonate").contains(Objects.toString(text(r,"actor_type"),""))||!present(r,"operation_namespace")||!Objects.toString(text(r,"idempotency_key_hash"),"").matches("[0-9a-f]{64}")||!Objects.toString(text(r,"request_hash"),"").matches("[0-9a-f]{64}"))return false;
            var intent=snapshot.path("intent");if(!intent.isObject()||!snapshot.path("resolvedItems").isArray())return false;
            if(!"KITCHEN".equals(text(intent,"mode"))&&!Objects.equals(text(intent,"orderNo"),text(r,"order_no")))return false;
            if(!validIntentHash(r,intent))return false;
            if("AMOUNT".equals(text(intent,"mode"))&&(!intent.path("refundAmount").asText().equals(Long.toString(n(r,"refund_amount")))||!snapshot.path("resolvedItems").isEmpty()))return false;
            Map<String,Integer> expected=new HashMap<>(),actual=new HashMap<>();
            for(var x:snapshot.path("resolvedItems"))inc(expected,x.path("orderItemId").asText()+":"+x.path("qty").asText()+":"+x.path("amount").asText());
            for(var x:named("REFUND_ITEM","refund_no",text(r,"refund_no")))inc(actual,n(x,"order_item_id")+":"+n(x,"qty")+":"+n(x,"amount"));
            return expected.equals(actual)&&audit(r,"refund_plan_prepared",false);
        }
        boolean validIntentHash(JsonNode r,JsonNode intent){
            // MySQL JSON reorders object members. Rebuild the producer's explicit field order,
            // preserving the actual JSON types (long IDs are serialized as strings).
            boolean kitchen="KITCHEN".equals(text(intent,"mode"));
            if(!kitchen&&!Set.of("AMOUNT","ITEMS","FULL").contains(Objects.toString(text(intent,"mode"),"")))return false;
            if(!Objects.equals(text(r,"operation_namespace"),kitchen?"kitchen:refund:prepare":"refund:prepare")
                    &&!(!kitchen&&"refund:apply".equals(text(r,"operation_namespace"))))return false;
            String[] fields=kitchen?new String[]{"mode","kitchenItemId","qty","reason"}:new String[]{"mode","orderNo","items","refundAmount","reason"};
            if(intent.size()!=fields.length)return false;
            var canonical=json.createObjectNode();for(String field:fields){if(!intent.has(field))return false;canonical.set(field,intent.get(field));}
            if(!kitchen&&!intent.path("items").isNull()){
                if(!intent.path("items").isArray())return false;
                var items=json.createArrayNode();for(var item:intent.path("items")){
                    if(item.size()!=2||!item.has("orderItemId")||!item.has("qty"))return false;
                    var line=json.createObjectNode();line.set("orderItemId",item.get("orderItemId"));line.set("qty",item.get("qty"));items.add(line);
                }canonical.set("items",items);
            }
            try{return Objects.equals(text(r,"request_hash"),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(canonical))));}
            catch(java.io.IOException|java.security.NoSuchAlgorithmException e){throw new IllegalStateException("Cannot verify refund intent",e);}
        }
        boolean validCompletion(JsonNode r){var c=object(r,"completion_result");if(c==null||!Objects.equals(text(c,"refundNo"),text(r,"refund_no")))return false;String[] snake={"refund_amount","wxpay_amount","stored_principal_amount","stored_gift_amount","point_amount","point_earn_back","cash_amount"};String[] camel={"refundAmount","wxpayAmount","storedPrincipalAmount","storedGiftAmount","pointAmount","pointEarnBack","cashAmount"};for(int x=0;x<snake.length;x++)if(!c.has(camel[x])||!c.path(camel[x]).asText().equals(Long.toString(n(r,snake[x]))))return false;return true;}
        void checkKitchen(JsonNode k){
            var o=by("ORDER",n(k,"order_id"));var items=children("KITCHEN_ITEM","kitchen_order_id",n(k,"id"));
            boolean sameSession=o!=null&&(isNull(k,"session_id")&&isNull(o,"session_id")||reaches(n(k,"session_id"),n(o,"session_id")));
            if(o==null||n(k,"shop_id")!=shop||!sameSession||!oneOf(k,"status",0,1,2,3)||items.isEmpty()){unknown("KITCHEN",k);return;}
            int status=i(k,"status");boolean wholeRefund=i(o,"status")==6&&sum(named("REFUND","order_no",text(o,"order_no")).stream().filter(r->i(r,"status")==1).toList(),"refund_amount")==n(o,"pay_amount");
            if(status==0||status==1)block("UNFINISHED_FULFILLMENT","ORDER",o);
            if(status==2&&isNull(k,"finished_at"))unknown("KITCHEN",k);
            if(status==3&&(!wholeRefund&&i(o,"status")!=4||i(k,"cancel_source")!=1))unknown("KITCHEN",k);
            Map<String,Integer> expected=new HashMap<>(),actual=new HashMap<>();var orderItems=children("ITEM","order_id",n(o,"id"));
            for(var oi:orderItems)if(isNull(oi,"parent_item_id")){
                if(i(oi,"is_combo")==1){var subs=orderItems.stream().filter(x->n(x,"parent_item_id")==n(oi,"id")).toList();if(subs.isEmpty())unknown("ITEM",oi);for(var sub:subs)inc(expected,tuple(n(oi,"id"),n(sub,"dish_id"),n(sub,"qty"),1));}
                else inc(expected,tuple(n(oi,"id"),n(oi,"dish_id"),n(oi,"qty"),0));
            }
            for(var item:items){
                var oi=by("ITEM",n(item,"order_item_id"));long qty=n(item,"qty"),ref=n(item,"refunded_qty");
                inc(actual,tuple(n(item,"order_item_id"),n(item,"dish_id"),qty,i(item,"from_combo")));
                if(oi==null||n(oi,"order_id")!=n(o,"id")||qty<=0||ref<0||ref>qty||!oneOf(item,"status",0,1,2,3))unknown("KITCHEN_ITEM",item);
                else {
                    long pricedQty=n(oi,"qty");if(pricedQty<=0||qty%pricedQty!=0)unknown("KITCHEN_ITEM",item);
                    else if(!(status==3&&(wholeRefund||i(o,"status")==4))&&ref!=n(oi,"refund_qty")*(qty/pricedQty))unknown("KITCHEN_ITEM",item);
                }
                if(oneOf(item,"status",0,1)&&ref<qty)block("UNFINISHED_FULFILLMENT","ORDER",o);
                if(i(item,"status")==3&&ref!=qty||i(item,"status")==2&&isNull(item,"finished_at"))unknown("KITCHEN_ITEM",item);
                if(status==2&&!oneOf(item,"status",2,3))unknown("KITCHEN",k);
            }
            if(!expected.equals(actual))unknown("KITCHEN",k);
        }
        static String tuple(long line,long dish,long qty,int combo){return line+":"+dish+":"+qty+":"+combo;}
        static void inc(Map<String,Integer> counts,String key){counts.merge(key,1,Integer::sum);}
        static long sum(Collection<JsonNode> items,String field){try{long total=0;for(var row:items){if(!row.path(field).isIntegralNumber()||!row.path(field).canConvertToLong())return Long.MIN_VALUE;total=Math.addExact(total,n(row,field));}return total;}catch(ArithmeticException e){return Long.MIN_VALUE;}}
        static boolean delta(JsonNode f,String before,String after,String amount){try{return n(f,before)>=0&&n(f,after)>=0&&Math.addExact(n(f,before),n(f,amount))==n(f,after);}catch(ArithmeticException e){return false;}}
        static boolean amounts(JsonNode row,String sum,String... parts){try{long total=0;for(String p:parts){long n=n(row,p);if(n<0)return false;total=Math.addExact(total,n);}return n(row,sum)==total;}catch(ArithmeticException e){return false;}}
        static long n(JsonNode r,String key){return r!=null&&r.path(key).isIntegralNumber()&&r.path(key).canConvertToLong()?r.path(key).longValue():-1;}
        static int i(JsonNode r,String key){long n=n(r,key);return n>=Integer.MIN_VALUE&&n<=Integer.MAX_VALUE?(int)n:Integer.MIN_VALUE;}
        static String text(JsonNode r,String key){return r!=null&&r.path(key).isTextual()?r.path(key).textValue():null;}
        static boolean present(JsonNode r,String key){String s=text(r,key);return s!=null&&!s.isBlank();}
        static boolean isNull(JsonNode r,String key){return r!=null&&r.has(key)&&r.get(key).isNull();}
        static boolean oneOf(JsonNode r,String key,int... values){int n=i(r,key);for(int v:values)if(v==n)return true;return false;}
    }
}
