package com.dining.saas.module.member.service;

import com.dining.saas.common.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.sql.Timestamp;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** IF12. Shared assets are tenant/member owned; source access remains independently scoped. */
@Service @RequiredArgsConstructor
public class MemberAssetFlowService {
    private final JdbcTemplate jdbc;
    private final MemberAssetAccess access;
    private final ShopScopeResolver scopes;
    public enum Kind { POINT, GROWTH, PRINCIPAL, GIFT }
    public record SourceView(String type, String businessNo, boolean canOpen, String reason, String orderNo,
                             Map<String,Object> detail) {}
    public record FlowView(String flowId, Kind kind, int bizType, String bizNo, String occurredAt,
                           long amount, long beforeBalance, long afterBalance, String unit,
                           String remark, SourceView source) {}
    public record AssetFlowPage(int page, int pageSize, long total, String snapshotMaxId,
                                String nextCursor, boolean hasMore, List<FlowView> records) {}
    public record Query(Kind kind, int page, int pageSize, LocalDate start, LocalDate end, Long snapshot, Long cursor) {
        public static Query parse(Map<String,String> p) {
            Set<String> allowed=Set.of("kind","page","pageSize","dateStart","dateEnd","snapshotMaxId","cursorBeforeId");
            if(!allowed.containsAll(p.keySet())) throw invalid("未知查询字段");
            try {
                var kind=Kind.valueOf(p.getOrDefault("kind",""));
                int page=Integer.parseInt(p.getOrDefault("page","1")),size=Integer.parseInt(p.getOrDefault("pageSize","20"));
                Long snapshot=p.containsKey("snapshotMaxId")?Long.valueOf(p.get("snapshotMaxId")):null;
                Long cursor=p.containsKey("cursorBeforeId")?Long.valueOf(p.get("cursorBeforeId")):null;
                LocalDate start=p.containsKey("dateStart")?LocalDate.parse(p.get("dateStart")):null;
                LocalDate end=p.containsKey("dateEnd")?LocalDate.parse(p.get("dateEnd")):null;
                if(page<1||size<1||size>100||snapshot!=null&&snapshot<0||cursor!=null&&cursor<1
                        ||page>1&&(snapshot==null||cursor==null)||page==1&&cursor!=null
                        ||(start==null)!=(end==null)||start!=null&&(start.isAfter(end)||end.equals(LocalDate.MAX))) throw invalid("分页或日期范围");
                return new Query(kind,page,size,start,end,snapshot,cursor);
            }catch(IllegalArgumentException|DateTimeException e){throw invalid("kind/分页/上海日期");}
        }
    }
    public AssetFlowPage page(Long member, boolean admin, Query q) {
        authorize(member,admin);
        String table=table(q.kind()),filter="merchant_id=? AND member_id=?";
        List<Object> values=new ArrayList<>(List.of(TenantContext.getTenantId(),member));
        if(stored(q.kind())){filter+=" AND account_type=?";values.add(q.kind()==Kind.PRINCIPAL?1:2);}
        long snapshot=q.snapshot()==null?jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM "+table+" WHERE "+filter,Long.class,values.toArray()):q.snapshot();
        filter+=" AND id<=?";values.add(snapshot);
        if(q.start()!=null){filter+=" AND created_at>=? AND created_at<?";values.add(Timestamp.valueOf(q.start().atStartOfDay()));values.add(Timestamp.valueOf(q.end().plusDays(1).atStartOfDay()));}
        long total=jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE "+filter,Long.class,values.toArray());
        if(q.cursor()!=null){filter+=" AND id<?";values.add(q.cursor());}
        values.add(q.pageSize()+1);
        var rows=jdbc.queryForList("SELECT * FROM "+table+" WHERE "+filter+" ORDER BY id DESC LIMIT ?",values.toArray());
        boolean more=rows.size()>q.pageSize();if(more)rows=rows.subList(0,q.pageSize());
        var sources=loadSources(member,q.kind(),rows);
        var records=rows.stream().map(r->view(member,admin,q.kind(),r,sources)).toList();
        String cursor=records.isEmpty()?null:records.get(records.size()-1).flowId();
        return new AssetFlowPage(q.page(),q.pageSize(),total,Long.toString(snapshot),cursor,more,records);
    }
    public SourceView source(Long member, boolean admin, Kind kind, Long id) {
        authorize(member,admin);
        var rows=jdbc.queryForList("SELECT * FROM "+table(kind)+" WHERE merchant_id=? AND member_id=? AND id=?"+(stored(kind)?" AND account_type="+(kind==Kind.PRINCIPAL?1:2):""),TenantContext.getTenantId(),member,id);
        if(rows.isEmpty())throw new BizException(404,"流水不存在或不可访问");
        return resolve(member,admin,kind,rows.get(0),true,loadSources(member,kind,rows));
    }
    private void authorize(Long member,boolean admin) {
        if(admin){access.asset(member);return;}
        if(!Objects.equals(member,UserContext.requireMemberId()))throw new BizException(ResultCode.FORBIDDEN);
        if(jdbc.queryForObject("SELECT COUNT(*) FROM member WHERE merchant_id=? AND id=?",Long.class,TenantContext.getTenantId(),member)!=1)throw new BizException(404,"会员不存在或不可访问");
    }
    private FlowView view(Long member,boolean admin,Kind kind,Map<String,Object> r,SourceRows sources) {
        boolean growth=kind==Kind.GROWTH;
        Object created=r.get("created_at");
        LocalDateTime local=created instanceof LocalDateTime t?t:((Timestamp)created).toLocalDateTime();
        var time=local.atOffset(ZoneOffset.ofHours(8)).toString();
        return new FlowView(r.get("id").toString(),kind,num(r,"biz_type").intValue(),(String)r.get("biz_no"),time,
                num(r,growth?"growth":"amount").longValue(),num(r,growth?"before_value":"before_balance").longValue(),num(r,growth?"after_value":"after_balance").longValue(),
                stored(kind)?"FEN":kind.name(),(String)r.get("remark"),resolve(member,admin,kind,r,false,sources));
    }
    /** One bounded key set per relation family; maps retain duplicates so conflicts never become first-match wins. */
    private record SourceRows(Map<String,List<Map<String,Object>>> adjustments,Map<String,List<Map<String,Object>>> recharges,
                              Map<String,List<Map<String,Object>>> refunds,Map<String,List<Map<String,Object>>> orders,
                              Map<String,List<Map<String,Object>>> storedRefunds,Map<String,List<Map<String,Object>>> segments) {}
    private SourceRows loadSources(Long member,Kind kind,List<Map<String,Object>> flows){
        Set<String> adjustments=new LinkedHashSet<>(),recharges=new LinkedHashSet<>(),refunds=new LinkedHashSet<>(),orders=new LinkedHashSet<>(),storedRefunds=new LinkedHashSet<>();
        for(var flow:flows){int type=num(flow,"biz_type").intValue();String no=(String)flow.get("biz_no");if(no==null)continue;
            if(kind==Kind.POINT&&type==4||stored(kind)&&type==6)adjustments.add(no);
            if(stored(kind)&&type==1)recharges.add(no);
            if(kind==Kind.POINT&&type==3||kind==Kind.GROWTH&&type==2||stored(kind)&&type==3){refunds.add(no);orders.add(no);}
            if(kind==Kind.POINT&&(type==1||type==2)||kind==Kind.GROWTH&&type==1||stored(kind)&&(type==2||type==4||type==5))orders.add(no);
            if(kind==Kind.PRINCIPAL&&type==3)storedRefunds.add(no);
        }
        var a=batch("SELECT application_no,kind,status,flow_id,delta,before_value,after_value,reason,applicant_id,reviewer_id,revision,created_at,approved_at,executed_at FROM member_asset_adjustment WHERE merchant_id=? AND member_id=? AND application_no IN ","application_no",member,adjustments);
        var c=batch("SELECT recharge_no,plan_name,status,recharge_amount,gift_amount,refunded_amount,created_at,paid_at FROM stored_recharge_order WHERE merchant_id=? AND member_id=? AND recharge_no IN ","recharge_no",member,recharges);
        var r=batch("SELECT o.order_no,o.shop_id,r.refund_no,r.status,r.refund_amount,r.wxpay_amount,r.cash_amount,r.stored_principal_amount,r.stored_gift_amount,r.point_back,r.growth_back,r.reason,r.created_at,r.refunded_at FROM refund_order r JOIN `order` o ON o.merchant_id=r.merchant_id AND o.order_no=r.order_no WHERE r.merchant_id=? AND o.member_id=? AND r.refund_no IN ","refund_no",member,refunds);
        var o=batch("SELECT order_no,shop_id,status,origin_amount,discount_amount,pay_amount,created_at,paid_at,completed_at FROM `order` WHERE merchant_id=? AND member_id=? AND order_no IN ","order_no",member,orders);
        var sr=batch("SELECT refund_no,refund_amount,status,created_at,refunded_at FROM stored_refund_order WHERE merchant_id=? AND member_id=? AND refund_no IN ","refund_no",member,storedRefunds);
        Map<String,List<Map<String,Object>>> segments=Map.of();
        if(!sr.isEmpty()){
            List<Object> args=new ArrayList<>(List.of(member,TenantContext.getTenantId()));args.addAll(sr.keySet());
            var rows=jdbc.queryForList("SELECT s.refund_no,s.member_id,s.seq,s.recharge_no,s.amount,s.status,s.channel_status,s.channel_confirmed_at,r.id recharge_id FROM stored_refund_segment s LEFT JOIN stored_recharge_order r ON r.merchant_id=s.merchant_id AND r.member_id=s.member_id AND r.member_id=? AND r.recharge_no=s.recharge_no WHERE s.merchant_id=? AND s.refund_no IN "+marks(sr.size())+" ORDER BY s.refund_no,s.seq",args.toArray());
            segments=group(rows,"refund_no");
        }
        return new SourceRows(a,c,r,o,sr,segments);
    }
    private Map<String,List<Map<String,Object>>> batch(String sql,String key,Long member,Set<String> nos){
        if(nos.isEmpty())return Map.of();List<Object> args=new ArrayList<>(List.of(TenantContext.getTenantId(),member));args.addAll(nos);
        return group(jdbc.queryForList(sql+marks(nos.size()),args.toArray()),key);
    }
    private static String marks(int size){return "("+String.join(",",Collections.nCopies(size,"?"))+")";}
    private static Map<String,List<Map<String,Object>>> group(List<Map<String,Object>> rows,String key){var out=new LinkedHashMap<String,List<Map<String,Object>>>();for(var row:rows)out.computeIfAbsent((String)row.get(key),k->new ArrayList<>()).add(row);return out;}
    private static List<Map<String,Object>> rows(Map<String,List<Map<String,Object>>> data,String no){return data.getOrDefault(no,List.of());}
    private SourceView resolve(Long member,boolean admin,Kind kind,Map<String,Object> flow,boolean explicit,SourceRows data) {
        int type=num(flow,"biz_type").intValue();String no=(String)flow.get("biz_no");boolean adminDetail=explicit&&admin;
        if(kind==Kind.POINT&&type==4||stored(kind)&&type==6){
            var found=rows(data.adjustments(),no).stream().filter(r->kind.name().equals(r.get("kind"))&&"SUCCEEDED".equals(r.get("status"))&&Objects.equals(r.get("flow_id"),flow.get("id"))).toList();
            if(found.size()!=1)return none("历史调整来源待核");var row=found.get(0);
            boolean open=!admin||scopes.current().mode()==ShopScope.Mode.ALL&&(!stored(kind)||UserContext.get().hasPermission("stored:refund"))&&(UserContext.get().hasPermission("member:asset:review")||UserContext.get().hasPermission("member:asset:adjust")&&num(row,"applicant_id").longValue()==UserContext.getUserId());
            return new SourceView("ASSET_ADJUSTMENT",open?no:null,open,open?(String)row.get("reason"):"无调整详情权限",null,
                    detail(adminDetail&&open,row,stored(kind)?"FEN":"POINT","application_no","kind","status","delta","before:before_value","after:after_value","reason","applicant_id","reviewer_id","revision","created_at","approved_at","executed_at"));
        }
        if(stored(kind)&&type==1){
            var found=rows(data.recharges(),no);if(found.size()!=1)return none("历史充值来源待核");boolean open=storedSourceAllowed(admin);
            return new SourceView("RECHARGE",open?no:null,open,open?null:"充值来源需储值权限和全商户范围",null,
                    detail(adminDetail&&open,found.get(0),"FEN","recharge_no","plan_name","status","recharge_amount","gift_amount","refunded_amount","created_at","paid_at"));
        }
        boolean refund=kind==Kind.POINT&&type==3||kind==Kind.GROWTH&&type==2||stored(kind)&&type==3;
        var r=refund?rows(data.refunds(),no):List.<Map<String,Object>>of();
        var sr=kind==Kind.PRINCIPAL&&type==3?rows(data.storedRefunds(),no):List.<Map<String,Object>>of();
        // A page neighbor may load the same business number without granting this flow an order source.
        boolean order=refund||kind==Kind.POINT&&(type==1||type==2)||kind==Kind.GROWTH&&type==1||stored(kind)&&(type==2||type==4||type==5);
        var orders=order?rows(data.orders(),no):List.<Map<String,Object>>of();
        if(r.size()+sr.size()+orders.size()>1)return none("来源冲突待核");
        if(sr.size()==1)return storedRefundSource(member,admin,explicit,no,flow,sr.get(0),rows(data.segments(),no));
        if(r.size()==1)return orderSource("REFUND",no,r.get(0),admin,adminDetail);
        if(orders.size()==1)return orderSource("ORDER",no,orders.get(0),admin,adminDetail);
        return none("历史来源待核");
    }
    private boolean storedSourceAllowed(boolean admin){return !admin||UserContext.get().hasPermission("stored:refund")&&scopes.current().mode()==ShopScope.Mode.ALL;}
    private SourceView storedRefundSource(Long member,boolean admin,boolean explicit,String no,Map<String,Object> flow,Map<String,Object> parent,List<Map<String,Object>> segments){
        if(!storedSourceAllowed(admin))return new SourceView("STORED_REFUND",null,false,"储值退款来源需储值权限和全商户范围",null,null);
        boolean complete=!segments.isEmpty();Set<Integer> seqs=new HashSet<>();BigDecimal total=BigDecimal.ZERO;var safe=new ArrayList<Map<String,Object>>();
        String effect="UNVERIFIED";Integer segmentSeq=null;long amount=num(flow,"amount").longValue();String key=(String)flow.get("idempotent_key");
        int restoreMatches=0;
        for(var seg:segments){
            int seq=num(seg,"seq").intValue();long value=num(seg,"amount").longValue();
            boolean linked=num(seg,"member_id").longValue()==member&&seg.get("recharge_id")!=null;
            if(!linked||seq<1||!seqs.add(seq)||value<=0)complete=false;
            if(!linked)continue; // Neither the foreign recharge number nor its state crosses the member boundary.
            total=total.add(BigDecimal.valueOf(value));
            var view=detail(true,seg,null,"seq","recharge_no","amount","status","channel_status","channel_confirmed_at");view.remove("unit");
            Object channel=view.get("channelStatus");if(channel!=null&&!Set.of("PROCESSING","SUCCESS","CLOSED","ABNORMAL").contains(channel)){view.put("channelStatus",null);complete=false;}
            safe.add(view);
            if(Integer.valueOf(2).equals(seg.get("status"))&&amount==value&&Objects.equals(key,"STORED:REFUND:CLOSED:"+no+"-"+seq)){restoreMatches++;segmentSeq=seq;}
        }
        long refundAmount=num(parent,"refund_amount").longValue();if(refundAmount<=0||total.compareTo(BigDecimal.valueOf(refundAmount))!=0)complete=false;
        if(refundAmount>0&&amount==-refundAmount&&Objects.equals(key,"STORED:REFUND:"+no))effect="REFUND_DEBIT";
        else if(restoreMatches==1)effect="CLOSED_RESTORE";else segmentSeq=null;
        String reason=!complete?"退款分段关联或金额不完整，来源待核":effect.equals("UNVERIFIED")?"本条流水与退款分段关系待核":null;
        Map<String,Object> projection=null;
        if(explicit){
            projection=detail(true,parent,"FEN","refund_no","refund_amount","status","created_at","refunded_at");
            var f=detail(true,flow,null,"flowId:id","amount","before_balance","after_balance","occurredAt:created_at");f.remove("unit");f.put("flowId",flow.get("id").toString());f.put("effect",effect);f.put("segmentSeq",segmentSeq);
            projection.put("flow",f);projection.put("segments",safe);projection.put("integrity",complete?"COMPLETE":"UNVERIFIED");
        }
        return new SourceView("STORED_REFUND",no,true,reason,null,projection);
    }
    private SourceView orderSource(String type,String no,Map<String,Object> order,boolean admin,boolean includeDetail){
        boolean open=!admin||UserContext.get().hasPermission(type.equals("REFUND")?"order:refund":"table:operate")&&scopes.current().allows(num(order,"shop_id").longValue());
        var fields=type.equals("ORDER")?new String[]{"order_no","shop_id","status","origin_amount","discount_amount","pay_amount","created_at","paid_at","completed_at"}
                :new String[]{"refund_no","order_no","shop_id","status","refund_amount","wxpay_amount","cash_amount","stored_principal_amount","stored_gift_amount","point_back","growth_back","reason","created_at","refunded_at"};
        return new SourceView(type,open?no:null,open,open?null:"无原订单门店范围或订单查看权限",open?(String)order.get("order_no"):null,detail(includeDetail&&open,order,"FEN",fields));
    }
    private static Map<String,Object> detail(boolean include,Map<String,Object> row,String unit,String... fields){
        if(!include)return null;
        var result=new LinkedHashMap<String,Object>();result.put("unit",unit);
        for(String field:fields){
            var pair=field.split(":",2);String column=pair.length==2?pair[1]:field;
            String key=pair.length==2?pair[0]:camel(column);Object value=row.get(column);
            if(value instanceof Timestamp t)value=t.toLocalDateTime().atOffset(ZoneOffset.ofHours(8)).toString();
            else if(value instanceof LocalDateTime t)value=t.atOffset(ZoneOffset.ofHours(8)).toString();
            else if(column.endsWith("_id")&&value!=null)value=value.toString();
            result.put(key,value);
        }
        return result;
    }
    private static String camel(String column){var parts=column.split("_");var text=new StringBuilder(parts[0]);for(int i=1;i<parts.length;i++)text.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));return text.toString();}
    private static SourceView none(String reason){return new SourceView("NONE",null,false,reason,null,null);}
    private static Number num(Map<String,Object> row,String key){return (Number)row.get(key);}
    private static boolean stored(Kind k){return k==Kind.PRINCIPAL||k==Kind.GIFT;}
    private static String table(Kind k){return k==Kind.POINT?"point_flow":k==Kind.GROWTH?"growth_flow":"stored_flow";}
    private static BizException invalid(String reason){return new BizException(ResultCode.PARAM_ERROR,reason);}
}
