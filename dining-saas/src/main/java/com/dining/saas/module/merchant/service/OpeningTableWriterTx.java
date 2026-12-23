package com.dining.saas.module.merchant.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.table.entity.*;
import com.dining.saas.module.table.service.TableConfigService;
import com.dining.saas.module.table.service.TableService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.*;
import java.util.function.*;

/** Five configuration commands own their transaction; operating occupancy changes are not writers. */
@Component
public final class OpeningTableWriterTx {
    private static final String AREA="id,merchant_id,shop_id,name,sort,status";
    private static final String TABLE="id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status,session_id";
    private final boolean enabled;
    private final JdbcTemplate jdbc;
    private final OpeningShopAuthorization authorization;
    private final OpeningCoverageEntryGate gate;
    private final IdGenerator ids;
    private final OpeningSourceTx sources;
    private final Clock clock;
    private final OpeningOnboardingTx onboarding;
    private final ObjectMapper json;
    private final String publicBaseUrl;
    private final TransactionTemplate own,legacy;
    private final SecureRandom random=new SecureRandom();
    private final Object key=new Object();
    private final ThreadLocal<State> owner=new ThreadLocal<>();
    private enum Command {
        AREA("TableConfigService.createArea"), CREATE("TableConfigService.createTable"),
        UPDATE("TableConfigService.updateTable"), DELETE("TableConfigService.deleteTable"), RESET("TableService.resetQrCode");
        final String entry;Command(String entry){this.entry=entry;}
    }
    private enum Phase {BUSINESS,VERIFYING,SEALED,FINISHED,COMPLETED}
    private static final class State {
        final Object connection;final long tenant,actor;final Command command;
        final OpeningShopAuthorization.Invocation invocation;
        OpeningShopAuthorization.Authority authority;OpeningLocalConnectionBinding physical;
        long shop;Long target,oldArea,requestedArea;boolean authorized;
        Phase phase=Phase.BUSINESS;boolean failed;Map<String,Object> parent,exact;
        Map<String,List<Map<String,Object>>> expected;
        Long auditId;String auditTableNo;
        OpeningSourceTx.CapturedSourceContext captured;
        List<TransactionSynchronization> synchronizations;
        State(Object connection,Command command,OpeningShopAuthorization.Invocation invocation){
            this.connection=connection;this.command=command;this.invocation=invocation;
            tenant=TenantContext.peekTenantId();actor=UserContext.getUserId();
        }
    }
    public OpeningTableWriterTx(PlatformTransactionManager manager,JdbcTemplate jdbc,OpeningShopAuthorization authorization,OpeningCoverageEntryGate gate,IdGenerator ids,OpeningSourceTx sources,Clock clock,OpeningOnboardingTx onboarding,ObjectMapper json,
            @Value("${dining.opening.writer-w1c-enabled:false}") boolean enabled,@Value("${dining.pay.public-base-url:}") String publicBaseUrl){
        this.jdbc=jdbc;this.authorization=authorization;this.gate=gate;this.ids=ids;this.sources=sources;this.clock=clock;this.enabled=enabled;this.onboarding=onboarding;this.json=json;this.publicBaseUrl=publicBaseUrl;
        own=template(manager,TransactionDefinition.PROPAGATION_REQUIRES_NEW,10);legacy=template(manager,TransactionDefinition.PROPAGATION_REQUIRED,TransactionDefinition.TIMEOUT_DEFAULT);
    }
    private static TransactionTemplate template(PlatformTransactionManager manager,int propagation,int timeout){var t=new TransactionTemplate(manager);t.setPropagationBehavior(propagation);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);t.setTimeout(timeout);return t;}
    @jakarta.annotation.PostConstruct void schema(){if(enabled)OpeningWriterSchema.verify(jdbc);}
    public boolean enabled(){return enabled;}
    private OpeningShopAuthorization.Invocation entry(){
        OpeningWriterOwners.entry();
        var active=owner.get();if(active!=null)throw invalid(active,"Table commands cannot be nested");
        onboarding.rejectNested();
        var invocation=authorization.invocation();
        if(UserContext.get().isImpersonate())throw new BizException(2001,"需要有效的员工身份");
        return invocation;
    }
    private IllegalStateException invalid(State s,String message){s.failed=true;return new IllegalStateException(message);}
    private State business(){
        var s=owner.get();if(s==null)throw new IllegalStateException("Missing table command");
        identity(s);if(s.failed||s.phase!=Phase.BUSINESS||!s.authorized)throw invalid(s,"Table command is not collecting business");return s;
    }
    private void identity(State s){try{
        if(s.failed||owner.get()!=s||!TransactionSynchronizationManager.isActualTransactionActive()
                ||TransactionSynchronizationManager.getResource(key)!=s||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=s.connection)
            throw invalid(s,"Table command belongs to another transaction");
        s.invocation.verify();if(s.physical!=null)s.physical.verify();
    }catch(RuntimeException e){s.failed=true;throw e;}}
    private void bind(State s){
        if(s.connection==null||owner.get()!=null||TransactionSynchronizationManager.hasResource(key))throw new IllegalStateException("Table command binding unavailable");
        owner.set(s);TransactionSynchronizationManager.bindResource(key,s);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void suspend(){TransactionSynchronizationManager.unbindResource(key);}
            @Override public void resume(){TransactionSynchronizationManager.bindResource(key,s);}
            @Override public void beforeCommit(boolean readOnly){verifyCommit(s,readOnly);}
            @Override public void afterCompletion(int status){
                if(TransactionSynchronizationManager.getResource(key)==s)TransactionSynchronizationManager.unbindResource(key);
                if(owner.get()==s)owner.remove();s.phase=Phase.COMPLETED;
            }
        });
        OpeningWriterOwners.bind(()->s.failed=true);
    }
    private <T>T execute(Command command,OpeningShopAuthorization.Invocation invocation,Function<State,T> work){
        invocation.verify();var deployment=gate.requireDeployment(command.entry);
        if(enabled&&TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Table writer must own its transaction");
        return (enabled?own:legacy).execute(tx->{
            var s=new State(TransactionSynchronizationManager.getResource(jdbc.getDataSource()),command,invocation);bind(s);
            try{
                identity(s);s.physical=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,deployment,command.entry);identity(s);
                s.authority=enabled?authorization.authorizeLocked(invocation):authorization.authorize(invocation,false,null);identity(s);
                T result=work.apply(s);identity(s);
                if(!s.authorized||s.parent==null)throw invalid(s,"Missing table command authorization");
                s.phase=Phase.VERIFYING;authorization.verify(invocation,s.authority);
                if(!s.parent.equals(one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?",s.tenant,s.shop)))throw changed();
                if(enabled){
                    if(s.expected==null||s.captured==null)throw invalid(s,"Missing table command expectation");
                    canonical(s.expected);if(!s.expected.equals(projection(s.tenant,s.shop)))throw changed();
                    if(s.target!=null&&!Objects.equals(s.exact,one("SELECT "+TABLE+" FROM dining_table WHERE merchant_id=? AND id=?",s.tenant,s.target)))throw changed();
                    if(s.auditId!=null)verifyResetAudit(s);
                    identity(s);sources.verifyCaptured(s,s.captured);identity(s);s.phase=Phase.SEALED;
                    sources.finishCaptured(s,s.captured,Set.of(OpeningSourceTx.Key.shop(s.tenant,s.shop,"TABLE")),clock.millis());
                }
                identity(s);s.phase=Phase.FINISHED;finish(s);return result;
            }catch(RuntimeException e){s.failed=true;throw e;}
        });
    }
    /** Both the retained owner and the final guard check the complete frozen identity list.
     * The owner detects removal/replacement of the guard; the guard also detects later callback changes. */
    private void verifyCommit(State s,boolean readOnly){
        try{
            var actual=TransactionSynchronizationManager.getSynchronizations();
            if(s.synchronizations==null||actual.size()!=s.synchronizations.size())
                throw invalid(s,"Table commit synchronization layout changed");
            for(int i=0;i<actual.size();i++)if(actual.get(i)!=s.synchronizations.get(i))throw invalid(s,"Table commit synchronization layout changed");
            identity(s);if(readOnly||!s.authorized||s.phase!=Phase.FINISHED)throw invalid(s,"Table command did not finish");
        }catch(RuntimeException e){s.failed=true;throw e;}
    }
    /** Last beforeCommit is memory-only, including for a joined legacy caller transaction. */
    private void finish(State s){
        var guard=new TransactionSynchronization(){@Override public void beforeCommit(boolean readOnly){verifyCommit(s,readOnly);}};
        TransactionSynchronizationManager.registerSynchronization(guard);
        s.synchronizations=List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        if(s.synchronizations.get(s.synchronizations.size()-1)!=guard)throw invalid(s,"Table commit guard is not last");
    }
    private String lock(){return enabled?" FOR UPDATE":"";}
    private void parent(State s,Long shop){
        s.authority.context().scope().require(shop);s.shop=shop;
        s.parent=one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?"+lock(),s.tenant,shop);
        if(s.parent==null)throw new BizException(3000,"门店不存在");identity(s);
    }
    private void area(State s,Long area){if(area==null)return;var row=one("SELECT "+AREA+" FROM table_area WHERE merchant_id=? AND id=?"+lock(),s.tenant,area);if(row==null||!Objects.equals(row.get("shop_id"),s.shop))throw new BizException(2003,"所属区域不属于当前门店");}
    private void authorize(State s){
        identity(s);if(s.authorized||s.parent==null)throw invalid(s,"Table write already authorized or has no parent");
        s.physical.authorizeWrite(gate.requireNewIntent(s.command.entry));s.authorized=true;identity(s);
        if(enabled){s.captured=sources.captureLegacy(s,s.tenant,Set.of(OpeningSourceTx.Key.shop(s.tenant,s.shop,"TABLE")));identity(s);}
    }
    private Map<String,Object> target(State s,long id,Long nextArea){
        var located=one("SELECT id,shop_id,area_id FROM dining_table WHERE merchant_id=? AND id=?",s.tenant,id);
        if(located==null)throw new BizException(3000,"桌台不存在");parent(s,(Long)located.get("shop_id"));
        var areaIds=new TreeSet<Long>();if(located.get("area_id")!=null)areaIds.add((Long)located.get("area_id"));if(nextArea!=null)areaIds.add(nextArea);
        for(long area:areaIds){
            if(Objects.equals(area,nextArea))area(s,area);
            else if(enabled)one("SELECT "+AREA+" FROM table_area WHERE merchant_id=? AND id=? FOR UPDATE",s.tenant,area);
        }
        var table=one("SELECT "+TABLE+" FROM dining_table WHERE merchant_id=? AND id=?"+lock(),s.tenant,id);
        if(table==null||!Objects.equals(table.get("shop_id"),located.get("shop_id"))||!Objects.equals(table.get("area_id"),located.get("area_id")))throw changed();
        s.target=id;s.oldArea=(Long)table.get("area_id");s.exact=new TreeMap<>(table);return table;
    }
    /** Called by the real service after its actor/object checks and immediately before its first DML. */
    public void beforeMutation(Long shop,Long target,Long oldArea,Long nextArea){
        var s=business();try{
            if(s.command==Command.CREATE&&!enabled&&s.target==null){if(target==null||target<=0)throw changed();s.target=target;}
            if(!Objects.equals(shop,s.shop)||!Objects.equals(target,s.target)||(target!=null&&!Objects.equals(oldArea,s.oldArea))||!Objects.equals(nextArea,s.requestedArea))throw changed();
            authorization.verify(s.invocation,s.authority);area(s,s.requestedArea);
            if(!s.parent.equals(one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?",s.tenant,s.shop)))throw changed();
            identity(s);
        }catch(RuntimeException e){s.failed=true;throw e;}
    }
    public <T>T createArea(TableArea input,Function<TableArea,T> work){
        var invocation=entry();TableArea copy=new TableArea();copy.setShopId(input.getShopId());copy.setName(input.getName());copy.setSort(input.getSort()==null?0:input.getSort());
        return execute(Command.AREA,invocation,s->{parent(s,copy.getShopId());authorize(s);
            if(!enabled)return work.apply(copy);
            if(copy.getName()==null||copy.getName().isBlank())throw new BizException(ResultCode.PARAM_MISSING,"区域名称不能为空");
            copy.setId(ids.nextId());copy.setMerchantId(s.tenant);copy.setStatus(1);s.expected=projection(s.tenant,s.shop);var expected=areaRow(copy);s.expected.get("table_area").add(expected);T result=work.apply(copy);if(!Objects.equals(result,expected.get("id")))throw invalid(s,"Area result differs from its command");return result;});
    }
    public <T>T createTable(DiningTable input,Function<DiningTable,T> work){
        var invocation=entry();var copy=copy(input);
        return execute(Command.CREATE,invocation,s->{parent(s,copy.getShopId());s.oldArea=copy.getAreaId();s.requestedArea=copy.getAreaId();area(s,s.requestedArea);authorize(s);
            if(!enabled)return work.apply(copy);
            if(copy.getTableNo()==null||copy.getTableNo().isBlank())throw new BizException(ResultCode.PARAM_MISSING,"桌号不能为空");
            // D-FIX-04a 补充批（E2E-BUG-OPEN-03）：W1C lane 不再对显式非正座位数静默置 4
            // （旧形态 null||<=0→4 会先于 createTableWork 的 1001 校验把 -1/0 归一化掉），
            // 仅保留 null 缺省→4 分支；显式非正整数原样透传，由 createTableWork 统一 1001 拒绝。
            copy.setId(ids.nextId());copy.setMerchantId(s.tenant);copy.setSeats(copy.getSeats()==null?4:copy.getSeats());copy.setStatus(0);copy.setQrToken(token());
            s.target=copy.getId();s.oldArea=copy.getAreaId();s.exact=tableRow(copy);s.expected=projection(s.tenant,s.shop);s.expected.get("dining_table").add(configRow(s.exact));T result=work.apply(copy);
            if(!(result instanceof TableConfigService.CreateTableResult r)||!Objects.equals(r.tableId(),s.target)||!Objects.equals(r.tableNo(),s.exact.get("table_no"))||!Objects.equals(r.qrToken(),s.exact.get("qr_token")))throw invalid(s,"Table result differs from its command");return result;});
    }
    public void update(long id,DiningTable input,Consumer<DiningTable> work){
        var invocation=entry();var copy=copy(input);
        execute(Command.UPDATE,invocation,s->{s.requestedArea=copy.getAreaId();target(s,id,s.requestedArea);if(copy.getShopId()!=null&&!Objects.equals(copy.getShopId(),s.shop))throw new BizException(2003,"不能通过编辑桌台改变所属门店");authorize(s);
            if(enabled){s.expected=projection(s.tenant,s.shop);if(copy.getAreaId()!=null)s.exact.put("area_id",copy.getAreaId());if(copy.getTableNo()!=null)s.exact.put("table_no",copy.getTableNo());if(copy.getSeats()!=null)s.exact.put("seats",copy.getSeats().longValue());replace(s);}
            work.accept(copy);return null;});
    }
    public void delete(long id,Runnable work){
        var invocation=entry();execute(Command.DELETE,invocation,s->{target(s,id,null);authorize(s);
            if(enabled){s.expected=projection(s.tenant,s.shop);s.exact=null;s.expected.get("dining_table").removeIf(row->Objects.equals(row.get("id"),id));}
            work.run();return null;});
    }
    public <T>T reset(long id,Function<String,T> work){
        var invocation=entry();return execute(Command.RESET,invocation,s->{target(s,id,null);authorize(s);
            if(!enabled)return work.apply(null);
            s.expected=projection(s.tenant,s.shop);String token=token();s.exact.put("qr_token",token);replace(s);s.auditId=ids.nextId();s.auditTableNo=(String)s.exact.get("table_no");T result=work.apply(token);
            if(!(result instanceof TableService.QrResult r)||!Objects.equals(r.tableId(),s.target)||!Objects.equals(r.tableNo(),s.auditTableNo)||!Objects.equals(r.qrToken(),token)||!Objects.equals(r.qrUrl(),publicBaseUrl+"/t/"+token))throw invalid(s,"Reset result differs from its command");return result;});
    }
    public Long resetAuditId(){
        var s=business();if(s.command!=Command.RESET||(enabled&&s.auditId==null))throw invalid(s,"Missing planned reset audit");return s.auditId;
    }
    private void verifyResetAudit(State s){
        var row=one("SELECT id,merchant_id,user_id,module,action,target_type,target_id,before_json,after_json,ip FROM admin_operation_log WHERE merchant_id=? AND id=?",s.tenant,s.auditId);
        if(row==null)throw changed();Object before=row.remove("before_json"),after=row.remove("after_json");var expected=new TreeMap<String,Object>();
        expected.put("id",s.auditId);expected.put("merchant_id",s.tenant);expected.put("user_id",s.actor);expected.put("module","table");expected.put("action","qrcode_reset");expected.put("target_type","dining_table");expected.put("target_id",s.target);expected.put("ip",null);
        if(!row.equals(expected))throw changed();
        try{if(!json.readTree((String)before).equals(json.valueToTree(Map.of("tableNo",s.auditTableNo)))||!json.readTree((String)after).equals(json.valueToTree(Map.of("tableNo",s.auditTableNo,"qrToken","***"))))throw changed();}catch(java.io.IOException|ClassCastException e){throw changed();}
    }
    private void replace(State s){s.expected.get("dining_table").removeIf(row->Objects.equals(row.get("id"),s.target));s.expected.get("dining_table").add(configRow(s.exact));}
    private static DiningTable copy(DiningTable input){var c=new DiningTable();c.setShopId(input.getShopId());c.setAreaId(input.getAreaId());c.setTableNo(input.getTableNo());c.setSeats(input.getSeats());return c;}
    private String token(){String chars="abcdefghijklmnopqrstuvwxyz0123456789";var out=new StringBuilder(16);for(int i=0;i<16;i++)out.append(chars.charAt(random.nextInt(chars.length())));return out.toString();}
    private Map<String,List<Map<String,Object>>> projection(long tenant,long shop){var out=new TreeMap<String,List<Map<String,Object>>>();out.put("table_area",rows("SELECT "+AREA+" FROM table_area WHERE merchant_id=? AND shop_id=?",tenant,shop));out.put("dining_table",new ArrayList<>(rows("SELECT "+TABLE+" FROM dining_table WHERE merchant_id=? AND shop_id=?",tenant,shop).stream().map(OpeningTableWriterTx::configRow).toList()));canonical(out);return out;}
    private static void canonical(Map<String,List<Map<String,Object>>> projection){projection.values().forEach(rows->rows.sort(Comparator.comparingLong(row->(Long)row.get("id"))));}
    private List<Map<String,Object>> rows(String sql,Object...args){return new ArrayList<>(jdbc.queryForList(sql,args).stream().map(OpeningTableWriterTx::normalized).toList());}
    private Map<String,Object> one(String sql,Object...args){var rows=rows(sql,args);return rows.size()==1?rows.get(0):null;}
    private static Map<String,Object> normalized(Map<String,Object> row){var result=new TreeMap<String,Object>();row.forEach((k,v)->result.put(k,v instanceof Number n?n.longValue():v));return result;}
    private static Map<String,Object> configRow(Map<String,Object> exact){var row=new TreeMap<>(exact);row.remove("session_id");Object status=row.remove("status");row.put("enabled_class",status instanceof Long n&&n>=0&&n<=2?"ENABLED":Objects.equals(status,3L)?"DISABLED":"INVALID:"+status);return row;}
    private static Map<String,Object> areaRow(TableArea a){var r=new TreeMap<String,Object>();r.put("id",a.getId());r.put("merchant_id",a.getMerchantId());r.put("shop_id",a.getShopId());r.put("name",a.getName());r.put("sort",a.getSort().longValue());r.put("status",a.getStatus().longValue());return r;}
    private static Map<String,Object> tableRow(DiningTable t){var r=new TreeMap<String,Object>();r.put("id",t.getId());r.put("merchant_id",t.getMerchantId());r.put("shop_id",t.getShopId());r.put("area_id",t.getAreaId());r.put("table_no",t.getTableNo());r.put("seats",t.getSeats().longValue());r.put("qr_token",t.getQrToken());r.put("status",t.getStatus().longValue());r.put("session_id",t.getSessionId());return r;}
    private static BizException changed(){return new BizException(3013,"桌台配置依据已变化，请刷新后重试");}
}
