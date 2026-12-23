package com.dining.saas.security;

import com.dining.saas.common.*;
import java.util.*;

/** Shared command predicates for the original services and the source participant. */
public final class StaffMutationRules {
    private StaffMutationRules() {}
    public static final Set<String> BUILTIN_ROLES=Set.of("owner","manager","cashier","waiter","kitchen");
    public static void notSuper(Number flag,int code,String message){if(flag!=null&&flag.intValue()==1)throw new BizException(code,message);}
    public static void grant(boolean superAdmin,Set<String> held,Set<String> requested){
        if(!superAdmin&&!held.containsAll(requested))throw new BizException(ResultCode.FORBIDDEN,"不能给自己或他人提权，授予未持有的动作权限");
    }
    public static void scope(ShopScope held,ShopScope requested){if(!held.covers(requested))throw new BizException(ResultCode.FORBIDDEN,"只能授予自己当前可管理的门店范围");}
    public static void scopeRequest(Long version,String reason){if(version==null||version<0||reason==null||reason.isBlank()||reason.length()>256)throw new BizException(ResultCode.PARAM_ERROR,"请提供当前授权版本和变更原因（最多256字）");}
    public static void scopeVersion(long actual,long expected){if(actual!=expected)throw new BizException(3014,"授权已被修改，请刷新后确认");}
    public static Set<Long> gained(Collection<Long> before,Collection<Long> after){var gained=new TreeSet<Long>(after);gained.removeAll(before);return gained;}
    public static String roleCode(String value){
        if(value==null||value.isBlank())throw new BizException(ResultCode.PARAM_MISSING,"角色编码必填");
        String code=value.trim();if(!code.matches("[a-z][a-z0-9_]{1,63}"))throw new BizException(ResultCode.PARAM_ERROR,"角色编码只能用小写字母开头，含小写字母/数字/下划线，2–64 位");return code;
    }
    public static void customRole(String code){if(BUILTIN_ROLES.contains(code))throw new BizException(ResultCode.BIZ_ERROR,"角色编码 "+code+" 是系统内置编码，请换一个（如 "+code+"2）");}
    public static void deletableRoleCode(String code,String name){if(BUILTIN_ROLES.contains(code))throw new BizException(ResultCode.BIZ_ERROR,"内置角色「"+name+"」禁止删除");}
    public static void unusedRole(long count){if(count>0)throw new BizException(ResultCode.BIZ_ERROR,"该角色仍绑定着 "+count+" 个账号，请先在账号管理中解除绑定再删除");}
    public static String name(String value,String label){
        if(value==null||value.isBlank())throw new BizException(ResultCode.PARAM_MISSING,label+"必填");
        if(value.length()>64)throw new BizException(ResultCode.PARAM_ERROR,label+"过长（最多 64 字）");return value.trim();
    }
}
