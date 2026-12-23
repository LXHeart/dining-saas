package com.dining.saas.module.merchant.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.dish.mapper.*;
import com.dining.saas.module.dish.dto.SoldOutRequest;
import com.dining.saas.module.dish.dto.SoldOutResult;
import com.dining.saas.module.dish.service.CatalogAccess;
import com.dining.saas.module.dish.service.CatalogCommandStore;
import com.dining.saas.module.dish.dto.CatalogCommandInput;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.*;

/** A typed catalog command owns both the business write and its single MENU source tail. */
@Component
@lombok.extern.slf4j.Slf4j
public final class OpeningMenuWriterTx {
    static final String CATEGORY="id,merchant_id,shop_id,name,sort,status";
    private static final String DISH="id,merchant_id,shop_id,category_id,name,type,description,image_url,price,vip_price,origin_price,unit,sort,status,sold_out,sold_out_at";
    private static final String SPEC="id,merchant_id,dish_id,spec_group,spec_value,price_delta,sort,status";
    private static final String SKU="id,merchant_id,dish_id,spec_signature,sku_code,price_delta,status";
    private static final String ITEM="id,merchant_id,combo_id,dish_id,qty,replaceable,sort";
    private enum Command {
        CREATE_CATEGORY("DishService.createCategory"),UPDATE_CATEGORY("DishService.updateCategory"),DELETE_CATEGORY("DishService.deleteCategory"),
        CREATE("DishService.create"),UPDATE("DishService.update"),SET_STATUS("DishService.setStatus"),TOGGLE_SOLD_OUT("DishService.toggleSoldOut"),
        CHANGE_PRICE("DishService.changePrice"),ADD_SPEC("DishService.addSpec"),UPDATE_SPEC("DishService.updateSpec"),DELETE_SPEC("DishService.deleteSpec"),
        ENSURE_DEFAULT_SKU("DishService.ensureDefaultSku"),
        CATEGORY_COMMAND("DishService.createCategoryCommand"),PUBLISH("DishService.publish"),
        COMBO_CREATE("ComboService.create"),COMBO_UPDATE("ComboService.update"),COMBO_ADD_ITEM("ComboService.addItem"),COMBO_REMOVE_ITEM("ComboService.removeItem"),
        KITCHEN_SOLD_OUT("KitchenService.setSoldOut");
        final String entry;Command(String entry){this.entry=entry;}
    }
    private final boolean enabled;
    private final JdbcTemplate jdbc;
    private final ShopScopeResolver scopes;
    private final IdGenerator ids;
    private final OpeningSourceTx sources;
    private final OpeningCoverageEntryGate gate;
    private final Clock clock;
    private final DishMapper dishes;
    private final DishCategoryMapper categories;
    private final DishSpecMapper specs;
    private final ComboItemMapper items;
    private final TransactionTemplate own,legacy;
    private final Object key=new Object();
    private final CatalogCommandStore receipts;
    private enum Phase {BUSINESS,VERIFYING,SEALED,FINISHED,COMPLETED}
    private record Identity(CurrentUser instance,Long actor,Long tenant,TokenType type,int version,boolean superAdmin,boolean impersonate,Set<String> permissions,ShopScope scope){
        static Identity current(){var u=UserContext.get();if(u==null)throw new BizException(2001,"当前身份已失效");return new Identity(u,u.getUserId(),u.getMerchantId(),u.getTokenType(),u.getTokenVersion(),u.isSuperAdmin(),u.isImpersonate(),Set.copyOf(u.getPermissions()),u.getShopScope());}
        void verify(){if(UserContext.get()!=instance||!equals(current()))throw new BizException(2001,"提交身份已变化");}
        /** Legacy-path tolerance matches the tracked narrowed semantics: only core claims and non-widening grants may differ. */
        void verifyNarrowed(){var u=UserContext.get();
            if(u!=instance||!Objects.equals(actor,u.getUserId())||!Objects.equals(tenant,u.getMerchantId())||type!=u.getTokenType()||version!=u.getTokenVersion()||impersonate!=u.isImpersonate()
                    ||u.isSuperAdmin()&&!superAdmin||!superAdmin&&!permissions.containsAll(u.getPermissions()))throw new BizException(2001,"提交身份已变化");
        }
    }
    /** Core claims cannot change while the database locks are acquired. */
    private record Principal(CurrentUser instance,Long actor,Long tenant,TokenType type,int version,boolean superAdmin,boolean impersonate,Set<String> permissions){
        static Principal capture(CurrentUser u){return new Principal(u,u.getUserId(),u.getMerchantId(),u.getTokenType(),u.getTokenVersion(),u.isSuperAdmin(),u.isImpersonate(),Set.copyOf(u.getPermissions()));}
        void verify(boolean narrowed){var u=UserContext.get();
            if(u!=instance||!Objects.equals(actor,u.getUserId())||!Objects.equals(tenant,u.getMerchantId())||type!=u.getTokenType()||version!=u.getTokenVersion()||impersonate!=u.isImpersonate()
                    ||(!narrowed&&superAdmin!=u.isSuperAdmin())||(narrowed&&u.isSuperAdmin()&&!superAdmin)
                    ||(!narrowed&&!permissions.equals(u.getPermissions()))||(narrowed&&!superAdmin&&!permissions.containsAll(u.getPermissions())))throw new BizException(2001,"提交身份已变化");
        }
    }
    private static final class State {
        final Object connection;final long tenant;final OpeningWriterClock time;
        Identity identity;Phase phase=Phase.BUSINESS;boolean failed;boolean replay;long shop;
        Command command;OpeningDeploymentAuthority.Deployment deployment;OpeningLocalConnectionBinding physical;
        Map<String,Object> merchant,parent;Map<String,List<Map<String,Object>>> auth,expected;
        OpeningSourceTx.CapturedSourceContext captured;
        State(Object connection,long tenant,Clock clock){this.connection=connection;this.tenant=tenant;time=new OpeningWriterClock(clock);}
    }
    public OpeningMenuWriterTx(PlatformTransactionManager manager,JdbcTemplate jdbc,ShopScopeResolver scopes,IdGenerator ids,OpeningSourceTx sources,OpeningCoverageEntryGate gate,Clock clock,
            DishMapper dishes,DishCategoryMapper categories,DishSpecMapper specs,ComboItemMapper items,
            @Value("${dining.opening.writer-w3-enabled:false}") boolean enabled){
        this.jdbc=jdbc;this.scopes=scopes;this.ids=ids;this.sources=sources;this.gate=gate;this.clock=clock;this.dishes=dishes;this.categories=categories;this.specs=specs;this.items=items;this.enabled=enabled;this.receipts=new CatalogCommandStore(jdbc,ids);
        own=template(manager,TransactionDefinition.PROPAGATION_REQUIRES_NEW,10);legacy=template(manager,TransactionDefinition.PROPAGATION_REQUIRED,TransactionDefinition.TIMEOUT_DEFAULT);
    }
    private static TransactionTemplate template(PlatformTransactionManager m,int propagation,int timeout){var t=new TransactionTemplate(m);t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);t.setPropagationBehavior(propagation);t.setTimeout(timeout);return t;}
    @jakarta.annotation.PostConstruct void schema(){if(enabled)OpeningWriterSchema.verify(jdbc);}
    public boolean enabled(){return enabled;}
    /** The fixed command entry is captured here, before any SQL, and cannot be chosen by a callback. */
    private Identity entry(){
        OpeningWriterOwners.entry();
        var identity=Identity.current();
        if(identity.type!=TokenType.ADMIN||identity.actor==null||identity.tenant==null||identity.impersonate
                ||!Objects.equals(identity.tenant,TenantContext.peekTenantId()))throw new BizException(2001,"需要有效的员工身份");
        return identity;
    }
    /** Retained only to reject old untyped callers; a callback cannot choose a production entry. */
    public <T>T legacy(Supplier<T> work){OpeningWriterOwners.entry();throw new IllegalStateException("A fixed catalog command is required");}
    public void legacy(Runnable work){legacy(()->{work.run();return null;});}
    /** The disabled compatibility path runs its fixed command's work on this physical binding, lease and owner. */
    private <T>T legacyCommand(Command command,Identity entryIdentity,OpeningDeploymentAuthority.Deployment deployment,Supplier<T> work){
        entryIdentity.verify();
        return legacy.execute(tx->{
            var s=new State(TransactionSynchronizationManager.getResource(jdbc.getDataSource()),entryIdentity.tenant(),clock);
            s.identity=entryIdentity;s.command=command;s.deployment=deployment;
            if(s.connection==null||TransactionSynchronizationManager.hasResource(key))throw new IllegalStateException("Menu binding unavailable");
            OpeningWriterOwners.bind(()->s.failed=true);TransactionSynchronizationManager.bindResource(key,s);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void suspend(){TransactionSynchronizationManager.unbindResource(key);}
                @Override public void resume(){TransactionSynchronizationManager.bindResource(key,s);}
                @Override public void beforeCommit(boolean readOnly){if(readOnly)throw invalid(s,"Menu legacy command cannot commit read only");legacyIdentity(s);if(s.failed)throw invalid(s,"Menu legacy command was misused");}
                @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(key)==s)TransactionSynchronizationManager.unbindResource(key);s.phase=Phase.COMPLETED;}
            });
            try{
                legacyIdentity(s);s.physical=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,deployment,command.entry);legacyIdentity(s);
                s.physical.authorizeWrite(gate.requireNewIntent(command.entry));legacyIdentity(s);
                T result=work.get();legacyIdentity(s);
                return result;
            }catch(RuntimeException failure){s.failed=true;throw failure;}
        });
    }
    private IllegalStateException invalid(State s,String message){s.failed=true;return new IllegalStateException(message);}
    /** Connection and owner checks without the bounded-timeout requirement of the tracked writer transaction. */
    private void belongs(State s){
        if(!TransactionSynchronizationManager.isActualTransactionActive()||TransactionSynchronizationManager.getResource(key)!=s||TransactionSynchronizationManager.getResource(jdbc.getDataSource())!=s.connection)throw invalid(s,"Menu command belongs to another transaction");
    }
    private long bound(State s){
        belongs(s);
        if(!(s.connection instanceof ResourceHolderSupport h)||!h.hasTimeout())throw invalid(s,"Menu command needs a bounded transaction");
        try{h.getTimeToLiveInMillis();return s.time.now();}catch(RuntimeException e){s.failed=true;throw e;}
    }
    private void identity(State s){try{bound(s);if(!Objects.equals(s.tenant,TenantContext.peekTenantId()))throw new BizException(2001,"提交租户已变化");s.identity.verify();if(s.physical!=null)s.physical.verify();}catch(RuntimeException e){s.failed=true;throw e;}}
    private void legacyIdentity(State s){try{belongs(s);if(!Objects.equals(s.tenant,TenantContext.peekTenantId()))throw new BizException(2001,"提交租户已变化");s.identity.verifyNarrowed();if(s.physical!=null)s.physical.verify();}catch(RuntimeException e){s.failed=true;throw e;}}
    private <T>T execute(Command command,Identity entryIdentity,OpeningDeploymentAuthority.Deployment deployment,Function<State,T> work){
        OpeningWriterOwners.entry();if(!enabled)throw new IllegalStateException("Menu writer is disabled");
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Menu writer must own its transaction");
        entryIdentity.verify();
        var principal=Principal.capture(entryIdentity.instance());long tenant=entryIdentity.tenant();
        return own.execute(tx->{
            principal.verify(false);
            var s=new State(TransactionSynchronizationManager.getResource(jdbc.getDataSource()),tenant,clock);
            if(s.connection==null||TransactionSynchronizationManager.hasResource(key))throw new IllegalStateException("Menu binding unavailable");
            s.command=command;s.deployment=deployment;
            OpeningWriterOwners.bind(()->s.failed=true);TransactionSynchronizationManager.bindResource(key,s);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void suspend(){TransactionSynchronizationManager.unbindResource(key);}
                @Override public void resume(){TransactionSynchronizationManager.bindResource(key,s);}
                @Override public void beforeCommit(boolean readOnly){identity(s);if(readOnly||s.failed||s.phase!=Phase.FINISHED)throw invalid(s,"Menu command did not finish");}
                @Override public void afterCompletion(int status){if(TransactionSynchronizationManager.getResource(key)==s)TransactionSynchronizationManager.unbindResource(key);s.phase=Phase.COMPLETED;}
            });
            principal.verify(false);if(!Objects.equals(tenant,TenantContext.peekTenantId()))throw new BizException(2001,"提交租户已变化");
            s.physical=OpeningLocalConnectionBinding.newIntentAuthorization(jdbc,deployment,command.entry);
            principal.verify(false);if(!Objects.equals(tenant,TenantContext.peekTenantId()))throw new BizException(2001,"提交租户已变化");
            s.merchant=one("SELECT id,status FROM merchant WHERE id=? FOR UPDATE",tenant);
            principal.verify(false);if(!Objects.equals(tenant,TenantContext.peekTenantId()))throw new BizException(2001,"提交租户已变化");
            if(s.merchant==null||!MerchantAccess.permitsOrdinaryIdentity(((Number)s.merchant.get("status")).intValue()))throw new BizException(2001,"商户状态不可用");
            scopes.requireWrite("dish:price:edit");principal.verify(true);s.identity=Identity.current();
            s.physical.authorizeWrite(gate.requireNewIntent(command.entry));identity(s);s.auth=authorization(s);
            T result=work.apply(s);identity(s);if(s.replay){scopes.requireWrite("dish:price:edit").require(s.shop);identity(s);sources.verifyCaptured(s,s.captured);sources.finishCaptured(s,s.captured,Set.of(),bound(s));s.phase=Phase.FINISHED;return result;}if(s.failed||s.expected==null||s.parent==null)throw invalid(s,"Menu command has no private expectation");s.phase=Phase.VERIFYING;
            scopes.requireWrite("dish:price:edit").require(s.shop);identity(s);
            if(!s.auth.equals(authorization(s))||!s.merchant.equals(one("SELECT id,status FROM merchant WHERE id=?",tenant))||!s.parent.equals(one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?",tenant,s.shop)))throw changed();
            canonical(s.expected);if(!s.expected.equals(configuration(jdbc,tenant,s.shop)))throw changed();
            identity(s);if(s.failed)throw invalid(s,"Menu verification failed");sources.verifyCaptured(s,s.captured);identity(s);s.phase=Phase.SEALED;
            sources.finishCaptured(s,s.captured,Set.of(OpeningSourceTx.Key.shop(tenant,s.shop,"MENU")),bound(s));
            identity(s);if(s.failed)throw invalid(s,"Menu command was used after sealing");s.phase=Phase.FINISHED;return result;
        });
    }
    private void parent(State s,Long shop){
        s.identity.scope.require(shop);if(s.parent!=null){if(!Objects.equals(s.shop,shop))throw CatalogAccess.denied();return;}
        s.parent=one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=? FOR UPDATE",s.tenant,shop);if(s.parent==null)throw CatalogAccess.denied();s.shop=shop;s.expected=configuration(jdbc,s.tenant,shop);
        s.captured=sources.captureLegacy(s,s.tenant,Set.of(OpeningSourceTx.Key.shop(s.tenant,shop,"MENU")));identity(s);
    }
    private Map<String,Object> category(State s,Long id){return target(s,"dish_category",CATEGORY,id);}
    private Map<String,Object> dish(State s,Long id){return target(s,"dish",DISH,id);}
    private Map<String,Object> target(State s,String table,String columns,Long id){
        var before=one("SELECT id,shop_id FROM "+table+" WHERE merchant_id=? AND id=?",s.tenant,id);if(before==null)throw CatalogAccess.denied();parent(s,(Long)before.get("shop_id"));
        var row=one("SELECT "+columns+" FROM "+table+" WHERE merchant_id=? AND id=? FOR UPDATE",s.tenant,id);if(row==null||!Objects.equals(row.get("shop_id"),s.shop))throw CatalogAccess.denied();return row;
    }
    private void sameCategory(State s,Long id){if(id==null)return;var c=one("SELECT id,shop_id FROM dish_category WHERE merchant_id=? AND id=?",s.tenant,id);if(c==null||!Objects.equals(c.get("shop_id"),s.shop))throw CatalogAccess.denied();}
    private Map<String,Object> spec(State s,Long id){
        var before=one("SELECT dish_id FROM dish_spec WHERE merchant_id=? AND id=?",s.tenant,id);if(before==null)throw CatalogAccess.denied();dish(s,(Long)before.get("dish_id"));
        var row=one("SELECT "+SPEC+" FROM dish_spec WHERE merchant_id=? AND id=? FOR UPDATE",s.tenant,id);if(row==null||!Objects.equals(row.get("dish_id"),before.get("dish_id")))throw CatalogAccess.denied();return row;
    }
    private void replace(State s,String table,Map<String,Object> row){s.expected.get(table).removeIf(r->Objects.equals(r.get("id"),row.get("id")));s.expected.get(table).add(new TreeMap<>(row));}
    private void remove(State s,String table,Long id){s.expected.get(table).removeIf(r->Objects.equals(r.get("id"),id));}
    private static void supplied(Map<String,Object> row,Object... pairs){for(int i=0;i<pairs.length;i+=2)if(pairs[i+1]!=null)row.put((String)pairs[i],normalize(pairs[i+1]));}
    private static Map<String,Object> row(Object...pairs){var r=new TreeMap<String,Object>();for(int i=0;i<pairs.length;i+=2)r.put((String)pairs[i],normalize(pairs[i+1]));return r;}

    public com.dining.saas.module.dish.dto.DefaultSkuResult ensureDefaultSku(Long dishId) {
        var identity=entry();
        if (dishId == null || dishId <= 0) throw new BizException(1000,"菜品标识不正确");
        var deployment=gate.requireDeployment(Command.ENSURE_DEFAULT_SKU.entry);
        if (!enabled) throw new BizException(3013,"标准份配置尚未开放，请刷新核对");
        return execute(Command.ENSURE_DEFAULT_SKU,identity,deployment,s -> {
            var target = dish(s,dishId);
            if (!Objects.equals(target.get("type"),1L)) throw defaultSkuUnsupported();
            for (String table : List.of("dish_spec","sku")) {
                if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM "+table+
                        " WHERE dish_id=? AND (merchant_id<>? OR merchant_id IS NULL))",Boolean.class,dishId,s.tenant)))
                    throw defaultSkuUnsupported();
            }
            var targetSpecs = rows(jdbc,"SELECT "+SPEC+" FROM dish_spec WHERE merchant_id=? AND dish_id=? ORDER BY id FOR UPDATE",s.tenant,dishId);
            for (var spec : targetSpecs) if (!Objects.equals(spec.get("status"),0L)) throw defaultSkuUnsupported();
            var targetSkus = rows(jdbc,"SELECT "+SKU+" FROM sku WHERE merchant_id=? AND dish_id=? ORDER BY id FOR UPDATE",s.tenant,dishId);
            if (targetSkus.size()>1) throw defaultSkuUnsupported();
            boolean created = targetSkus.isEmpty();
            Map<String,Object> selected;
            if (created) {
                long newId = ids.nextId();
                if (newId<=0) throw defaultSkuUnsupported();
                selected = row("id",newId,"merchant_id",s.tenant,"dish_id",dishId,
                        "spec_signature","","sku_code",null,"price_delta",0,"status",1);
                replace(s,"sku",selected);
            } else {
                selected = targetSkus.get(0);
                if (!(selected.get("id") instanceof Long id) || id<=0
                        || !Objects.equals(selected.get("merchant_id"),s.tenant)
                        || !Objects.equals(selected.get("dish_id"),dishId)
                        || !Objects.equals(selected.get("spec_signature"),"")
                        || !Objects.equals(selected.get("price_delta"),0L)
                        || !Objects.equals(selected.get("status"),1L)
                        || selected.get("sku_code")!=null && (!(selected.get("sku_code") instanceof String code)
                        || code.codePointCount(0,code.length())>64)) throw defaultSkuUnsupported();
            }
            // Freeze both the allowed delta and response before the INSERT or source tail.
            var result = new com.dining.saas.module.dish.dto.DefaultSkuResult(
                    dishId.toString(),Long.toString(s.shop),selected.get("id").toString(),"",
                    (String)selected.get("sku_code"),0,1,created);
            if (created) {
                try {
                    if (jdbc.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,sku_code,price_delta,status) VALUES(?,?,?,'',NULL,0,1)",
                            selected.get("id"),s.tenant,dishId)!=1) throw changed();
                } catch (org.springframework.dao.DuplicateKeyException e) { throw changed(); }
            }
            var actual = one("SELECT "+SKU+" FROM sku WHERE merchant_id=? AND dish_id=? AND id=?",s.tenant,dishId,selected.get("id"));
            if (!selected.equals(actual)) throw changed();
            return result;
        });
    }
    private static BizException defaultSkuUnsupported() { return new BizException(3013,"当前配置不适用标准份配置，请刷新核对"); }

    /** IF09: fixed commands commit their receipt with the actual MENU writer transaction. */
    public Map<String,Object> createCategoryCommand(CatalogCommandInput.Category input) {
        return publication(Command.CATEGORY_COMMAND,input.shopId(),"CATEGORY_CREATE",input.requestId(),input,s->{
            var category=new DishCategory();category.setId(ids.nextId());category.setMerchantId(s.tenant);
            category.setShopId(input.shopId());category.setName(input.name());category.setSort(input.sort());category.setStatus(1);
            if(enabled)replace(s,"dish_category",row("id",category.getId(),"merchant_id",s.tenant,"shop_id",s.shop,"name",category.getName(),"sort",category.getSort(),"status",1));
            categories.insert(category);
            return new LinkedHashMap<>(Map.of("requestId",input.requestId(),"operation","CATEGORY_CREATE","categoryId",category.getId().toString(),"shopId",input.shopId().toString(),"name",input.name()));
        });
    }
    public Map<String,Object> publish(CatalogCommandInput.DishPublish input) {
        return publication(Command.PUBLISH,input.shopId(),"DISH_PUBLISH",input.requestId(),input,s->{
            var category=one("SELECT id,shop_id,status FROM dish_category WHERE merchant_id=? AND id=? FOR SHARE",s.tenant,input.categoryId());
            if(category==null||!Objects.equals(category.get("shop_id"),s.shop)||!Objects.equals(category.get("status"),1L))throw CatalogAccess.denied();
            long id; int dishType=1; Long defaultSku=null;
            if(input.dishId()==null){
                var d=new Dish();d.setShopId(input.shopId());d.setCategoryId(input.categoryId());d.setName(input.name());d.setDescription(input.description());d.setImageUrl(input.imageUrl());d.setPrice(input.price());d.setVipPrice(input.vipPrice());d.setOriginPrice(input.originPrice());d.setUnit(input.unit());d.setSort(input.sort());d.setStatus(input.status());
                if(enabled)id=createDishCore(s,d,false);else{d.setId(ids.nextId());d.setMerchantId(s.tenant);d.setType(1);d.setSoldOut(0);d.setMonthlySales(0);dishes.insert(d);id=d.getId();}
                defaultSku=ids.nextId();
                if(enabled)replace(s,"sku",row("id",defaultSku,"merchant_id",s.tenant,"dish_id",id,"spec_signature","","sku_code",null,"price_delta",0,"status",1));
                jdbc.update("INSERT INTO sku(id,merchant_id,dish_id,spec_signature,sku_code,price_delta,status) VALUES(?,?,?,'',NULL,0,1)",defaultSku,s.tenant,id);
            }else{
                id=input.dishId();var old=one("SELECT "+DISH+" FROM dish WHERE merchant_id=? AND id=? FOR UPDATE",s.tenant,id);
                if(old==null||!Objects.equals(old.get("shop_id"),s.shop))throw CatalogAccess.denied();
                if(!Objects.equals(receipts.dishRevision(s.tenant,id),input.expectedRevision()))throw new BizException(3000,"CATALOG_VERSION_CONFLICT：菜品已变化，请重新读取");
                dishType=((Number)old.get("type")).intValue();
                if(Objects.equals(old.get("type"),2L)&&input.vipPrice()!=null)throw new BizException(1000,"套餐不支持会员价");
                old.putAll(row("category_id",input.categoryId(),"name",input.name(),"description",input.description(),"image_url",input.imageUrl(),"price",input.price(),"vip_price",input.vipPrice(),"origin_price",input.originPrice(),"unit",input.unit(),"sort",input.sort(),"status",input.status()));
                if(enabled)replace(s,"dish",old);
                if(jdbc.update("UPDATE dish SET category_id=?,name=?,description=?,image_url=?,price=?,vip_price=?,origin_price=?,unit=?,sort=?,status=? WHERE merchant_id=? AND id=?",input.categoryId(),input.name(),input.description(),input.imageUrl(),input.price(),input.vipPrice(),input.originPrice(),input.unit(),input.sort(),input.status(),s.tenant,id)!=1)throw changed();
            }
            var skus=rows(jdbc,"SELECT "+SKU+" FROM sku WHERE merchant_id=? AND dish_id=? ORDER BY id FOR UPDATE",s.tenant,id);
            if(input.status()==1){
                var active=skus.stream().filter(r->Objects.equals(r.get("status"),1L)).toList();
                if(active.isEmpty()&&dishType==1)throw new BizException(3000,"菜品没有可售规格，请先配置规格");
                if(dishType==2&&active.isEmpty()&&input.price()==0)throw new BizException(3000,"CAPABILITY_NOT_CONFIGURED：零价上架许可尚未配置");
                for(var sku:active){long delta=((Number)sku.get("price_delta")).longValue();try{
                    long sale=Math.addExact(input.price(),delta);Long vip=input.vipPrice()==null?null:Math.addExact(input.vipPrice(),delta);
                    if(delta<0||sale<0||vip!=null&&vip<0)throw new BizException(1000,"SKU价格不合法");
                    if(sale==0||vip!=null&&vip==0)throw new BizException(3000,"CAPABILITY_NOT_CONFIGURED：零价上架许可尚未配置");
                }catch(ArithmeticException e){throw new BizException(1000,"SKU价格超出范围");}}
            }
            if(defaultSku==null&&skus.size()==1&&Objects.equals(skus.get(0).get("spec_signature"),""))defaultSku=(Long)skus.get(0).get("id");
            var result=new LinkedHashMap<String,Object>();result.put("requestId",input.requestId());result.put("operation","DISH_PUBLISH");result.put("dishId",Long.toString(id));result.put("shopId",Long.toString(s.shop));result.put("status",input.status());result.put("revision",receipts.dishRevision(s.tenant,id));result.put("defaultSkuId",defaultSku==null?null:defaultSku.toString());result.put("publishedAt",LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai"))).atOffset(ZoneOffset.ofHours(8)).toString());return result;
        });
    }
    private Map<String,Object> publication(Command command,Long shop,String operation,String request,Object input,Function<State,Map<String,Object>> work){
        var identity=entry();var deployment=gate.requireDeployment(command.entry);String hash=CatalogCommandStore.hash(input);
        Function<State,Map<String,Object>> action=s->{
            if(enabled)parent(s,shop);else{var scope=scopes.requireWrite("dish:price:edit");scope.require(shop);s.identity=Identity.current();s.shop=shop;if(one("SELECT id FROM shop WHERE merchant_id=? AND id=? FOR UPDATE",s.tenant,shop)==null)throw CatalogAccess.denied();}
            var prior=receipts.find(s.tenant,s.identity.actor,operation,request);
            if(prior!=null){if(prior.shopId()!=shop)throw CatalogAccess.denied();s.replay=true;return receipts.same(prior,hash);}
            var result=work.apply(s);long resource=Long.parseLong(result.get(operation.equals("CATEGORY_CREATE")?"categoryId":"dishId").toString());
            receipts.insert(s.tenant,s.identity.actor,s.shop,operation,request,hash,resource,result,LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai"))));return result;
        };
        if(enabled)return execute(command,identity,deployment,action);
        return legacyCommand(command,identity,deployment,()->action.apply((State)TransactionSynchronizationManager.getResource(key)));
    }

    public Long createCategory(DishCategory input,Function<DishCategory,Long> fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.CREATE_CATEGORY.entry);var c=copy(input);
        if(enabled)return execute(Command.CREATE_CATEGORY,identity,deployment,s->{parent(s,c.getShopId());c.setId(ids.nextId());c.setMerchantId(s.tenant);c.setStatus(1);if(c.getSort()==null)c.setSort(0);
            long id=c.getId();replace(s,"dish_category",row("id",id,"merchant_id",s.tenant,"shop_id",s.shop,"name",c.getName(),"sort",c.getSort(),"status",1));categories.insert(c);if(!Objects.equals(c.getId(),id))throw invalid(s,"Category identity changed");return id;});
        return legacyCommand(Command.CREATE_CATEGORY,identity,deployment,()->fallback.apply(c));}
    public void updateCategory(Long id,DishCategory input,Consumer<DishCategory> fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.UPDATE_CATEGORY.entry);var c=copy(input);
        if(enabled)execute(Command.UPDATE_CATEGORY,identity,deployment,s->{var r=category(s,id);if(c.getShopId()!=null&&!Objects.equals(c.getShopId(),s.shop))throw CatalogAccess.denied();
            supplied(r,"name",c.getName(),"sort",c.getSort(),"status",c.getStatus());replace(s,"dish_category",r);c.setId(id);c.setShopId(null);categories.updateById(c);return null;});
        else legacyCommand(Command.UPDATE_CATEGORY,identity,deployment,()->{fallback.accept(c);return null;});}
    public void deleteCategory(Long id,Runnable fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.DELETE_CATEGORY.entry);
        if(enabled)execute(Command.DELETE_CATEGORY,identity,deployment,s->{category(s,id);if(jdbc.queryForObject("SELECT COUNT(*) FROM dish WHERE merchant_id=? AND category_id=?",Long.class,s.tenant,id)>0)throw new BizException(3000,"该分类下还有菜品，不能删除");remove(s,"dish_category",id);categories.deleteById(id);return null;});
        else legacyCommand(Command.DELETE_CATEGORY,identity,deployment,()->{fallback.run();return null;});}
    public Long dishCreate(Dish input,Function<Dish,Long> fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.CREATE.entry);var d=copy(input);
        if(enabled)return execute(Command.CREATE,identity,deployment,s->createDishCore(s,d,false));
        return legacyCommand(Command.CREATE,identity,deployment,()->fallback.apply(d));}
    public void dishUpdate(Dish input,Consumer<Dish> fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.UPDATE.entry);
        Long id=input.getId();var d=copy(input);
        if(enabled)execute(Command.UPDATE,identity,deployment,s->updateDishCore(s,id,d,false));
        else legacyCommand(Command.UPDATE,identity,deployment,()->{fallback.accept(d);return null;});}
    public void setStatus(Long id,Integer status,Runnable fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.SET_STATUS.entry);
        if(enabled)execute(Command.SET_STATUS,identity,deployment,s->{var r=dish(s,id);if(status==null||(status!=0&&status!=1))throw new BizException(1000,"上下架状态不合法");r.put("status",status.longValue());replace(s,"dish",r);var d=new Dish();d.setId(id);d.setStatus(status);dishes.updateById(d);return null;});
        else legacyCommand(Command.SET_STATUS,identity,deployment,()->{fallback.run();return null;});}
    public SoldOutResult setSoldOut(Long id,Integer soldOut,Supplier<SoldOutResult> fallback){
        SoldOutRequest.requireTarget(soldOut);
        // The frozen deployment entry remains stable while its command now requires a target.
        var identity=entry();var deployment=gate.requireDeployment(Command.TOGGLE_SOLD_OUT.entry);
        if(enabled)return execute(Command.TOGGLE_SOLD_OUT,identity,deployment,s->setSoldOutCore(s,id,soldOut));
        return legacyCommand(Command.TOGGLE_SOLD_OUT,identity,deployment,fallback);}
    private SoldOutResult setSoldOutCore(State s,Long id,int soldOut){
        var r=dish(s,id);
        boolean changed=!Objects.equals(r.get("sold_out"),(long)soldOut);
        Object at=soldOut==0?null:changed?LocalDateTime.ofInstant(Instant.ofEpochMilli(bound(s)),ZoneId.of("Asia/Shanghai")):r.get("sold_out_at");
        if(changed||(soldOut==0&&r.get("sold_out_at")!=null)){
            r.put("sold_out",(long)soldOut);r.put("sold_out_at",at);replace(s,"dish",r);
            if(jdbc.update("UPDATE dish SET sold_out=?,sold_out_at=? WHERE merchant_id=? AND id=?",soldOut,at,s.tenant,id)!=1)
                throw invalid(s,"Dish sold-out update did not affect the locked row");
        }
        return new SoldOutResult((Long)r.get("id"),((Number)r.get("sold_out")).intValue(),((Number)r.get("status")).intValue());
    }
    public void changePrice(Long id,Long price,Long vip,Runnable fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.CHANGE_PRICE.entry);
        if(enabled)execute(Command.CHANGE_PRICE,identity,deployment,s->{var r=dish(s,id);if(price==null||price<0)throw new BizException(1000,"价格不合法");if(Objects.equals(r.get("type"),2L)&&vip!=null)throw new BizException(3000,"套餐不支持会员价");log.warn("price changed: dish={} ({} -> {}), operator={}",id,r.get("price"),price,s.identity.actor);supplied(r,"price",price,"vip_price",vip);replace(s,"dish",r);var d=new Dish();d.setId(id);d.setPrice(price);d.setVipPrice(vip);dishes.updateById(d);return null;});
        else legacyCommand(Command.CHANGE_PRICE,identity,deployment,()->{fallback.run();return null;});}
    public Long addSpec(DishSpec input,Function<DishSpec,Long> fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.ADD_SPEC.entry);var c=copy(input);
        if(enabled)return execute(Command.ADD_SPEC,identity,deployment,s->{dish(s,c.getDishId());if(c.getPriceDelta()!=null&&c.getPriceDelta()<0)throw new BizException(1000,"规格加价不合法");c.setId(ids.nextId());c.setMerchantId(s.tenant);c.setStatus(1);if(c.getPriceDelta()==null)c.setPriceDelta(0L);if(c.getSort()==null)c.setSort(0);
            long id=c.getId();replace(s,"dish_spec",row("id",id,"merchant_id",s.tenant,"dish_id",c.getDishId(),"spec_group",c.getSpecGroup(),"spec_value",c.getSpecValue(),"price_delta",c.getPriceDelta(),"sort",c.getSort(),"status",1));specs.insert(c);if(!Objects.equals(c.getId(),id))throw invalid(s,"Spec identity changed");return id;});
        return legacyCommand(Command.ADD_SPEC,identity,deployment,()->fallback.apply(c));}
    public void updateSpec(Long id,DishSpec input,Consumer<DishSpec> fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.UPDATE_SPEC.entry);var c=copy(input);
        if(enabled)execute(Command.UPDATE_SPEC,identity,deployment,s->{var r=spec(s,id);if(c.getDishId()!=null&&!Objects.equals(c.getDishId(),r.get("dish_id")))throw CatalogAccess.denied();if(c.getPriceDelta()!=null&&c.getPriceDelta()<0)throw new BizException(1000,"规格加价不合法");
            supplied(r,"spec_group",c.getSpecGroup(),"spec_value",c.getSpecValue(),"price_delta",c.getPriceDelta(),"sort",c.getSort(),"status",c.getStatus());replace(s,"dish_spec",r);c.setId(id);c.setDishId(null);specs.updateById(c);return null;});
        else legacyCommand(Command.UPDATE_SPEC,identity,deployment,()->{fallback.accept(c);return null;});}
    public void deleteSpec(Long id,Runnable fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.DELETE_SPEC.entry);
        if(enabled)execute(Command.DELETE_SPEC,identity,deployment,s->{spec(s,id);remove(s,"dish_spec",id);specs.deleteById(id);return null;});
        else legacyCommand(Command.DELETE_SPEC,identity,deployment,()->{fallback.run();return null;});}
    public Long comboCreate(Dish input,Function<Dish,Long> fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.COMBO_CREATE.entry);var d=copy(input);
        if(enabled)return execute(Command.COMBO_CREATE,identity,deployment,s->createDishCore(s,d,true));
        return legacyCommand(Command.COMBO_CREATE,identity,deployment,()->fallback.apply(d));}
    public void comboUpdate(Long id,Dish input,Consumer<Dish> fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.COMBO_UPDATE.entry);var d=copy(input);
        if(enabled)execute(Command.COMBO_UPDATE,identity,deployment,s->updateDishCore(s,id,d,true));
        else legacyCommand(Command.COMBO_UPDATE,identity,deployment,()->{fallback.accept(d);return null;});}
    public void comboAddItem(Long combo,ComboItem input,Consumer<ComboItem> fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.COMBO_ADD_ITEM.entry);var c=copy(input);
        if(enabled)execute(Command.COMBO_ADD_ITEM,identity,deployment,s->{var d=dish(s,combo);if(!Objects.equals(d.get("type"),2L))throw new BizException(3000,"套餐不存在或该菜品不是套餐");child(s,c.getDishId());
            if(c.getQty()==null||c.getQty()<=0)c.setQty(1);if(c.getReplaceable()==null)c.setReplaceable(0);if(c.getSort()==null)c.setSort(0);
            var old=one("SELECT "+ITEM+" FROM combo_item WHERE merchant_id=? AND combo_id=? AND dish_id=? FOR UPDATE",s.tenant,combo,c.getDishId());long insertId=ids.nextId(),id=old==null?insertId:(Long)old.get("id");replace(s,"combo_item",row("id",id,"merchant_id",s.tenant,"combo_id",combo,"dish_id",c.getDishId(),"qty",c.getQty(),"replaceable",c.getReplaceable(),"sort",c.getSort()));
            items.upsert(insertId,s.tenant,combo,c.getDishId(),c.getQty(),c.getReplaceable(),c.getSort());return null;});
        else legacyCommand(Command.COMBO_ADD_ITEM,identity,deployment,()->{fallback.accept(c);return null;});}
    public void comboRemoveItem(Long expectedCombo,Long id,Runnable fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.COMBO_REMOVE_ITEM.entry);
        if(enabled)execute(Command.COMBO_REMOVE_ITEM,identity,deployment,s->{var before=one("SELECT combo_id FROM combo_item WHERE merchant_id=? AND id=?",s.tenant,id);if(before==null||expectedCombo!=null&&!Objects.equals(expectedCombo,before.get("combo_id")))throw CatalogAccess.denied();
            var d=dish(s,(Long)before.get("combo_id"));if(!Objects.equals(d.get("type"),2L))throw CatalogAccess.denied();var r=one("SELECT "+ITEM+" FROM combo_item WHERE merchant_id=? AND id=? FOR UPDATE",s.tenant,id);if(r==null||!Objects.equals(r.get("combo_id"),before.get("combo_id")))throw CatalogAccess.denied();child(s,(Long)r.get("dish_id"));remove(s,"combo_item",id);items.deleteById(id);return null;});
        else legacyCommand(Command.COMBO_REMOVE_ITEM,identity,deployment,()->{fallback.run();return null;});}
    public void kitchenSoldOut(Long id,boolean soldOut,Runnable fallback){
        var identity=entry();var deployment=gate.requireDeployment(Command.KITCHEN_SOLD_OUT.entry);
        if(enabled)execute(Command.KITCHEN_SOLD_OUT,identity,deployment,s->{setSoldOutCore(s,id,soldOut?1:0);
            log.info("dish sold-out set: dishId={}, soldOut={}, operator={}",id,soldOut,s.identity.actor);return null;});
        else legacyCommand(Command.KITCHEN_SOLD_OUT,identity,deployment,()->{fallback.run();return null;});}
    private Long createDishCore(State s,Dish d,boolean combo){
        if(combo)d.setType(2);parent(s,d.getShopId());sameCategory(s,d.getCategoryId());d.setId(ids.nextId());d.setMerchantId(s.tenant);d.setType(d.getType()==null?1:d.getType());
        if(d.getType()!=1&&d.getType()!=2)throw new BizException(1000,"菜品类型不合法");if(d.getType()==2&&d.getVipPrice()!=null)throw new BizException(3000,"套餐不支持会员价");
        d.setStatus(d.getStatus()==null?1:d.getStatus());d.setSoldOut(0);d.setMonthlySales(0);if(d.getPrice()==null)d.setPrice(0L);if(d.getUnit()==null)d.setUnit("份");if(d.getSort()==null)d.setSort(0);
        long id=d.getId();replace(s,"dish",dishRow(d));dishes.insert(d);if(!Objects.equals(d.getId(),id))throw invalid(s,"Dish identity changed");return id;}
    private State updateDishCore(State s,Long id,Dish d,boolean combo){
        var r=dish(s,id);if(combo&&!Objects.equals(r.get("type"),2L))throw new BizException(3000,"该菜品不是套餐，请走菜品编辑");
        if(d.getShopId()!=null&&!Objects.equals(d.getShopId(),s.shop))throw CatalogAccess.denied();if(!combo&&d.getType()!=null&&!Objects.equals(d.getType().longValue(),r.get("type")))throw new BizException(1000,"不能变更菜品所属门店或单品/套餐类型");sameCategory(s,d.getCategoryId());
        if(Objects.equals(r.get("type"),2L)&&d.getVipPrice()!=null)throw new BizException(3000,"套餐不支持会员价");
        supplied(r,"category_id",d.getCategoryId(),"name",d.getName(),"description",d.getDescription(),"image_url",d.getImageUrl(),"price",d.getPrice(),"vip_price",d.getVipPrice(),"origin_price",d.getOriginPrice(),"unit",d.getUnit(),"sort",d.getSort(),"status",d.getStatus());replace(s,"dish",r);
        d.setId(id);d.setShopId(null);d.setType(null);d.setSoldOut(null);d.setSoldOutAt(null);dishes.updateById(d);return s;}
    private void child(State s,Long id){var d=one("SELECT id,shop_id,type FROM dish WHERE merchant_id=? AND id=?",s.tenant,id);if(d==null||!Objects.equals(d.get("shop_id"),s.shop))throw CatalogAccess.denied();if(!Objects.equals(d.get("type"),1L))throw new BizException(3000,"套餐暂不支持嵌套子套餐");}

    static Map<String,List<Map<String,Object>>> configuration(JdbcTemplate jdbc,long tenant,long shop){
        var out=new TreeMap<String,List<Map<String,Object>>>();out.put("dish_category",rows(jdbc,"SELECT "+CATEGORY+" FROM dish_category WHERE merchant_id=? AND shop_id=?",tenant,shop));out.put("dish",rows(jdbc,"SELECT "+DISH+" FROM dish WHERE merchant_id=? AND shop_id=?",tenant,shop));
        for(var pair:List.of(new String[]{"dish_spec",SPEC,"dish_id"},new String[]{"sku",SKU,"dish_id"},new String[]{"combo_item",ITEM,"combo_id"}))out.put(pair[0],rows(jdbc,"SELECT "+pair[1]+" FROM "+pair[0]+" WHERE merchant_id=? AND "+pair[2]+" IN (SELECT id FROM dish WHERE merchant_id=? AND shop_id=?)",tenant,tenant,shop));canonical(out);return out;
    }
    static void canonical(Map<String,List<Map<String,Object>>> projection){projection.values().forEach(rows->rows.sort(Comparator.comparingLong(r->(Long)r.get("id"))));}
    private Map<String,List<Map<String,Object>>> authorization(State s){long actor=s.identity.actor;var out=new TreeMap<String,List<Map<String,Object>>>();
        out.put("actor",rows(jdbc,"SELECT id,merchant_id,status,token_version,is_super,scope_mode,authorization_version FROM admin_user WHERE merchant_id=? AND id=?",s.tenant,actor));
        out.put("shops",rows(jdbc,"SELECT merchant_id,user_id,shop_id FROM admin_user_shop WHERE merchant_id=? AND user_id=? ORDER BY shop_id",s.tenant,actor));
        out.put("roles",rows(jdbc,"SELECT ur.role_id,r.role_code,r.is_super FROM admin_user_role ur LEFT JOIN admin_role r ON r.id=ur.role_id AND r.merchant_id=ur.merchant_id WHERE ur.merchant_id=? AND ur.user_id=? ORDER BY ur.role_id",s.tenant,actor));
        out.put("grants",rows(jdbc,"SELECT ur.role_id,rp.perm_id,p.perm_code FROM admin_user_role ur JOIN admin_role_permission rp ON rp.merchant_id=ur.merchant_id AND rp.role_id=ur.role_id LEFT JOIN admin_permission p ON p.id=rp.perm_id WHERE ur.merchant_id=? AND ur.user_id=? ORDER BY ur.role_id,rp.perm_id",s.tenant,actor));return out;
    }
    private Map<String,Object> one(String sql,Object...args){var r=rows(jdbc,sql,args);return r.size()==1?r.get(0):null;}
    private static List<Map<String,Object>> rows(JdbcTemplate jdbc,String sql,Object...args){var out=new ArrayList<Map<String,Object>>();for(var raw:jdbc.queryForList(sql,args)){var r=new TreeMap<String,Object>();raw.forEach((k,v)->r.put(k,normalize(v)));out.add(r);}return out;}
    private static Object normalize(Object v){return v instanceof Number n?n.longValue():v instanceof java.sql.Timestamp t?t.toLocalDateTime():v instanceof LocalDateTime t?t.truncatedTo(ChronoUnit.MILLIS):v;}
    private static Map<String,Object> dishRow(Dish d){return row("id",d.getId(),"merchant_id",d.getMerchantId(),"shop_id",d.getShopId(),"category_id",d.getCategoryId(),"name",d.getName(),"type",d.getType(),"description",d.getDescription(),"image_url",d.getImageUrl(),"price",d.getPrice(),"vip_price",d.getVipPrice(),"origin_price",d.getOriginPrice(),"unit",d.getUnit(),"sort",d.getSort(),"status",d.getStatus(),"sold_out",d.getSoldOut(),"sold_out_at",d.getSoldOutAt());}
    private static DishCategory copy(DishCategory a){var b=new DishCategory();b.setShopId(a.getShopId());b.setName(a.getName());b.setSort(a.getSort());b.setStatus(a.getStatus());return b;}
    private static Dish copy(Dish a){var b=new Dish();b.setId(a.getId());b.setShopId(a.getShopId());b.setCategoryId(a.getCategoryId());b.setName(a.getName());b.setType(a.getType());b.setDescription(a.getDescription());b.setImageUrl(a.getImageUrl());b.setPrice(a.getPrice());b.setVipPrice(a.getVipPrice());b.setOriginPrice(a.getOriginPrice());b.setUnit(a.getUnit());b.setSort(a.getSort());b.setStatus(a.getStatus());b.setSoldOutAt(a.getSoldOutAt()==null?null:a.getSoldOutAt().truncatedTo(ChronoUnit.MILLIS));return b;}
    private static DishSpec copy(DishSpec a){var b=new DishSpec();b.setDishId(a.getDishId());b.setSpecGroup(a.getSpecGroup());b.setSpecValue(a.getSpecValue());b.setPriceDelta(a.getPriceDelta());b.setSort(a.getSort());b.setStatus(a.getStatus());return b;}
    private static ComboItem copy(ComboItem a){var b=new ComboItem();b.setDishId(a.getDishId());b.setQty(a.getQty());b.setReplaceable(a.getReplaceable());b.setSort(a.getSort());return b;}
    private static BizException changed(){return new BizException(3013,"菜单配置依据已变化，请刷新后重试");}
}
