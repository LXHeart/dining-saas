package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.entitlement.service.ResourceAdmission.Context;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.*;

/** Current authorization for recovery, using only ordinary SELECTs and a bound invocation identity. */
@Component @RequiredArgsConstructor
final class OpeningShopAuthorization {
    private final JdbcTemplate jdbc;
    private final ShopScopeResolver scopes;
    private record Principal(CurrentUser instance,Long actor,Long tenant,TokenType type,int token,boolean superAdmin,boolean impersonate,Set<String> permissions,ShopScope scope,String appid,Long memberId,boolean skip){
        static Principal capture(){var u=UserContext.get();return new Principal(u,u.getUserId(),u.getMerchantId(),u.getTokenType(),u.getTokenVersion(),u.isSuperAdmin(),u.isImpersonate(),Set.copyOf(u.getPermissions()),u.getShopScope(),u.getAppid(),u.getMemberId(),TenantContext.isSkip());}
        void verify(boolean narrowed){var u=UserContext.get();
            if(u!=instance||!Objects.equals(actor,u.getUserId())||!Objects.equals(tenant,u.getMerchantId())||type!=u.getTokenType()||token!=u.getTokenVersion()||impersonate!=u.isImpersonate()
                    ||!Objects.equals(appid,u.getAppid())||!Objects.equals(memberId,u.getMemberId())||skip!=TenantContext.isSkip()||(!narrowed&&!Objects.equals(scope,u.getShopScope()))
                    ||!Objects.equals(tenant,TenantContext.peekTenantId())||(!narrowed&&superAdmin!=u.isSuperAdmin())||(narrowed&&!superAdmin&&u.isSuperAdmin())
                    ||(!narrowed&&!permissions.equals(u.getPermissions()))||(narrowed&&!superAdmin&&!permissions.containsAll(u.getPermissions())))throw identityChanged();
        }
    }
    private record Identity(Principal principal,ShopScope scope){
        static Identity capture(){return new Identity(Principal.capture(),UserContext.get().getShopScope());}
        void verify(){principal.verify(false);if(!Objects.equals(scope,UserContext.get().getShopScope()))throw identityChanged();}
    }
    /** One entry identity spans pre-read, write and rollback recovery, including transaction callbacks. */
    static final class Invocation {
        final Principal principal=Principal.capture();
        Identity identity=new Identity(principal,principal.scope);boolean failed;
        void verify(){
            if(failed)throw identityChanged();
            try{principal.verify(true);identity.verify();}catch(RuntimeException e){failed=true;throw e;}
        }
        ShopScope refresh(java.util.function.Supplier<ShopScope> action,java.util.function.Consumer<ShopScope> validate){
            verify();var previous=identity;
            try{
                var scope=action.get();principal.verify(true);previous.principal.verify(true);
                if(!Objects.equals(scope,UserContext.get().getShopScope()))throw identityChanged();
                validate.accept(scope);identity=Identity.capture();verify();return scope;
            }catch(RuntimeException e){failed=true;throw e;}
        }
    }
    private static BizException identityChanged(){return new BizException(2001,"门店操作身份已变化");}
    Invocation invocation(){
        var u=UserContext.get();if(u==null||u.getTokenType()!=TokenType.ADMIN||u.getUserId()==null||u.getMerchantId()==null
                ||!Objects.equals(u.getMerchantId(),TenantContext.peekTenantId())||TenantContext.isSkip())throw identityChanged();
        return new Invocation();
    }
    record Authority(Context context,Map<String,Object> account,Map<String,Object> merchant,Map<String,List<Map<String,Object>>> authorization,Map<String,Object> parent){}
    Authority authorize(Invocation invocation,boolean all,Long shop){
        return authorize(invocation,all,shop,false);
    }
    /** Configuration writers preserve merchant -> actor locking before locking their parent/object. */
    Authority authorizeLocked(Invocation invocation){return authorize(invocation,false,null,true);}
    private Authority authorize(Invocation invocation,boolean all,Long shop,boolean locked){
        invocation.verify();var p=invocation.principal;
        var merchant=one("SELECT id,status FROM merchant WHERE id=?"+(locked?" FOR UPDATE":""),p.tenant);
        if(merchant==null||!MerchantAccess.permitsOrdinaryIdentity(((Number)merchant.get("status")).intValue()))throw identityChanged();
        var account=one("SELECT id,merchant_id,status,token_version,is_super,scope_mode,authorization_version FROM admin_user WHERE merchant_id=? AND id=?"+(locked?" FOR UPDATE":""),p.tenant,p.actor);
        var auth=authorization(p.tenant,p.actor,account);invocation.verify();
        var scope=invocation.refresh(()->locked?scopes.requireWrite("account:manage"):scopes.resolve(p.instance),actual->verifyAttached(p,account,auth,actual));
        if(!p.instance.hasPermission("account:manage"))throw new BizException(2003,"没有门店管理权限");
        var c=new Context(p.tenant,p.actor,scope,((Number)merchant.get("status")).intValue(),null);if(all)c.requireAll();
        return new Authority(c,account,merchant,auth,shop==null?null:parent(c,shop));
    }
    void verify(Invocation invocation,Authority auth){
        invocation.verify();var c=auth.context;
        if(!Objects.equals(auth.account,one("SELECT id,merchant_id,status,token_version,is_super,scope_mode,authorization_version FROM admin_user WHERE merchant_id=? AND id=?",c.tenant(),c.actor()))
                ||!Objects.equals(auth.merchant,one("SELECT id,status FROM merchant WHERE id=?",c.tenant()))
                ||!auth.authorization.equals(authorization(c.tenant(),c.actor(),auth.account))
                ||auth.parent!=null&&!auth.parent.equals(parent(c,(Long)auth.parent.get("id"))))throw identityChanged();
        invocation.verify();
    }
    private List<Map<String,Object>> rows(String sql,Object...args){return jdbc.queryForList(sql,args).stream().map(row->{Map<String,Object> out=new TreeMap<>();row.forEach((k,v)->out.put(k,v instanceof Number n?n.longValue():v));return out;}).toList();}
    private Map<String,Object> one(String sql,Object...args){var rows=rows(sql,args);return rows.isEmpty()?null:rows.get(0);}
    private Map<String,List<Map<String,Object>>> authorization(long tenant,long actor,Map<String,Object> actorRow){
        var out=new TreeMap<String,List<Map<String,Object>>>();
        out.putAll(scopeProjection(tenant,actor));
        out.put("links",rows("SELECT id,merchant_id,user_id,role_id,created_at,updated_at FROM admin_user_role WHERE merchant_id=? AND user_id=? ORDER BY id",tenant,actor));
        out.put("roles",rows("SELECT id,merchant_id,role_code,name,is_super,remark,created_at,updated_at FROM admin_role WHERE merchant_id=? AND id IN (SELECT role_id FROM admin_user_role WHERE merchant_id=? AND user_id=?) ORDER BY id",tenant,tenant,actor));
        out.put("grants",rows("SELECT id,merchant_id,role_id,perm_id,created_at,updated_at FROM admin_role_permission WHERE merchant_id=? AND role_id IN (SELECT role_id FROM admin_user_role WHERE merchant_id=? AND user_id=?) ORDER BY id",tenant,tenant,actor));
        out.put("permissions",rows("SELECT id,perm_code,name,module,is_danger,sort,created_at FROM admin_permission WHERE id IN (SELECT perm_id FROM admin_role_permission WHERE merchant_id=? AND role_id IN (SELECT role_id FROM admin_user_role WHERE merchant_id=? AND user_id=?)) ORDER BY id",tenant,tenant,actor));
        if(actorRow!=null&&Objects.equals(actorRow.get("is_super"),1L))out.put("dictionary",rows("SELECT id,perm_code,name,module,is_danger,sort,created_at FROM admin_permission ORDER BY id"));return out;
    }
    private Map<String,List<Map<String,Object>>> scopeProjection(long tenant,long user){
        var out=new TreeMap<String,List<Map<String,Object>>>();out.put("scope",rows("SELECT id,merchant_id,user_id,shop_id,created_at,updated_at FROM admin_user_shop WHERE merchant_id=? AND user_id=? ORDER BY id",tenant,user));
        out.put("parents",rows("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id IN (SELECT shop_id FROM admin_user_shop WHERE merchant_id=? AND user_id=?) ORDER BY id",tenant,tenant,user));return out;
    }
    private void verifyAttached(Principal principal,Map<String,Object> actorRow,Map<String,List<Map<String,Object>>> auth,ShopScope actual){
        if(actorRow==null)throw identityChanged();boolean expectedSuper=principal.superAdmin&&Objects.equals(actorRow.get("is_super"),1L);
        Set<String> expectedPermissions=new HashSet<>();for(var row:auth.getOrDefault("dictionary",auth.get("permissions")))expectedPermissions.add((String)row.get("perm_code"));
        if(!expectedSuper)expectedPermissions.retainAll(principal.permissions);
        ShopScope.Mode mode;try{mode=ShopScope.Mode.valueOf((String)actorRow.get("scope_mode"));}catch(RuntimeException e){mode=ShopScope.Mode.NONE;}
        Set<Long> ids=new TreeSet<>();if(mode==ShopScope.Mode.SET)for(var row:auth.get("parents"))ids.add((Long)row.get("id"));
        var expectedScope=new ShopScope(mode,ids,actorRow.get("authorization_version")==null?0:(Long)actorRow.get("authorization_version"));
        var u=UserContext.get();if(expectedSuper!=u.isSuperAdmin()||!expectedPermissions.equals(u.getPermissions())||!expectedScope.equals(actual)||!actual.equals(u.getShopScope()))throw identityChanged();
    }
    Map<String,Object> parent(Context context,long shop){
        context.scope().require(shop);var row=one("SELECT id,merchant_id FROM shop WHERE merchant_id=? AND id=?",context.tenant(),shop);
        if(row==null)throw new BizException(2003,"门店不存在或不可访问");return row;
    }
}
