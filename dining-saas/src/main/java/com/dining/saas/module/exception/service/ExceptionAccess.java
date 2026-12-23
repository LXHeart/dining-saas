package com.dining.saas.module.exception.service;

import com.dining.saas.common.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.springframework.stereotype.Component;
import java.util.*;
import static com.dining.saas.module.exception.service.ExceptionStore.*;

@Component
class ExceptionAccess {
    private final ExceptionStore s;private final ShopScopeResolver scopes;private final PlatformActionAccess platform;
    ExceptionAccess(ExceptionStore s,ShopScopeResolver scopes,PlatformActionAccess platform){this.s=s;this.scopes=scopes;this.platform=platform;}
    record Actor(String type,long id,Long merchant,ShopScope scope,PlatformActionAccess.Locked locked){void verify(){if(locked!=null)locked.verify();}}
    Actor read(boolean isPlatform,String permission){
        if(isPlatform){platform.read("platform:"+permission);return new Actor("PLATFORM",UserContext.getUserId(),null,null,null);}
        ShopScope scope=scopes.resolve(UserContext.get());if(permission!=null&&!UserContext.get().hasPermission(permission))throw forbidden();
        return new Actor("ADMIN",UserContext.getUserId(),TenantContext.getTenantId(),scope,null);
    }
    Actor sourceRead(){Actor a=read(false,null);if(!UserContext.get().hasPermission("report:view")&&!UserContext.get().hasPermission("exception:view"))throw forbidden();return a;}
    Actor write(boolean isPlatform,String permission){
        if(isPlatform){var lock=platform.lock("platform:"+permission);return new Actor("PLATFORM",UserContext.getUserId(),null,null,lock);}
        ShopScope scope=scopes.requireWrite(permission);return new Actor("ADMIN",UserContext.getUserId(),TenantContext.getTenantId(),scope,null);
    }
    void visible(Actor actor,long merchant,Long shop){if(actor.type.equals("PLATFORM"))return;if(!Objects.equals(actor.merchant,merchant)||actor.scope.mode()==ShopScope.Mode.NONE||shop==null&&actor.scope.mode()!=ShopScope.Mode.ALL||shop!=null&&!actor.scope.allows(shop))throw forbidden();}
    String restriction(Actor a,String alias,List<Object> args,Long shop){
        String sql="";if(a.merchant!=null){sql+=" AND "+alias+".merchant_id=?";args.add(a.merchant);if(a.scope.mode()==ShopScope.Mode.NONE)sql+=" AND 1=0";else if(a.scope.mode()==ShopScope.Mode.SET){sql+=" AND "+alias+".shop_id IN ("+String.join(",",Collections.nCopies(a.scope.shopIds().size(),"?"))+")";args.addAll(new TreeSet<>(a.scope.shopIds()));}}
        if(shop!=null){if(a.merchant!=null)a.scope.require(shop);sql+=" AND "+alias+".shop_id=?";args.add(shop);}return sql;
    }
    /** Current recipient identity and permission; a configured ID never grants authority. */
    boolean qualified(String type,long id,long merchant,Long shop,boolean lock){
        if(type.equals("PLATFORM")){
            var rows=s.db.queryForList("SELECT status FROM platform_user WHERE id=?"+(lock?" FOR UPDATE":""),id);if(rows.isEmpty()||n(rows.get(0),"status")!=1)return false;
            if(lock){var roles=s.db.queryForList("SELECT role_id FROM platform_user_role WHERE user_id=? ORDER BY role_id FOR SHARE",id);for(var role:roles){s.db.queryForList("SELECT id FROM platform_role WHERE id=? FOR SHARE",role.get("role_id"));s.db.queryForList("SELECT perm_id FROM platform_role_permission WHERE role_id=? ORDER BY perm_id FOR SHARE",role.get("role_id"));}}
            for(String permission:List.of("platform:exception:view","platform:exception:handle"))if(s.db.queryForObject("SELECT COUNT(*) FROM platform_user_role ur JOIN platform_role r ON r.id=ur.role_id LEFT JOIN platform_role_permission rp ON rp.role_id=r.id LEFT JOIN platform_permission p ON p.id=rp.perm_id WHERE ur.user_id=? AND (r.is_super=1 OR p.perm_code=?)",Long.class,id,permission)==0)return false;return true;
        }
        if(!type.equals("ADMIN"))return false;
        var users=s.db.queryForList("SELECT status,is_super,scope_mode FROM admin_user WHERE merchant_id=? AND id=?"+(lock?" FOR UPDATE":""),merchant,id);if(users.isEmpty()||n(users.get(0),"status")!=1)return false;var u=users.get(0);
        if(!"ALL".equals(u.get("scope_mode"))){if(shop==null||!"SET".equals(u.get("scope_mode")))return false;var links=s.db.queryForList("SELECT shop_id FROM admin_user_shop WHERE merchant_id=? AND user_id=? AND shop_id=?"+(lock?" FOR SHARE":""),merchant,id,shop);if(links.isEmpty())return false;}
        if(n(u,"is_super")==1)return true;
        if(lock){var roles=s.db.queryForList("SELECT role_id FROM admin_user_role WHERE merchant_id=? AND user_id=? ORDER BY role_id FOR SHARE",merchant,id);for(var r:roles)s.db.queryForList("SELECT perm_id FROM admin_role_permission WHERE merchant_id=? AND role_id=? ORDER BY perm_id FOR SHARE",merchant,r.get("role_id"));}
        for(String permission:List.of("exception:view","exception:handle"))if(s.db.queryForObject("SELECT COUNT(*) FROM admin_user_role ur JOIN admin_role_permission rp ON rp.merchant_id=ur.merchant_id AND rp.role_id=ur.role_id JOIN admin_permission p ON p.id=rp.perm_id WHERE ur.merchant_id=? AND ur.user_id=? AND p.perm_code=?",Long.class,merchant,id,permission)==0)return false;return true;
    }
    static BizException forbidden(){return new BizException(2003,"没有此异常对象的当前权限或门店范围");}
}
