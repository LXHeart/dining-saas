package com.dining.saas.security;

import com.dining.saas.common.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Live platform identity and role check for entitlement management projections. */
@Service @RequiredArgsConstructor
public class PlatformActionAccess {
    private final JdbcTemplate jdbc;

    /** Merchant is already locked by the caller; platform actor and its current grants follow it. */
    public Locked lock(String permission){
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                ||!Objects.equals(org.springframework.transaction.support.TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED))
            throw new IllegalStateException("Platform write authorization requires its RC transaction");
        CurrentUser user=principal();
        jdbc.queryForList("SELECT id FROM platform_user WHERE id=? FOR UPDATE",user.getUserId());
        var before=snapshot(user.getUserId(),true);read(permission);
        return new Locked(user.getUserId(),permission,before,org.springframework.transaction.support.TransactionSynchronizationManager.getResource(jdbc.getDataSource()));
    }
    public final class Locked {
        private final long actor;private final String permission;private final Map<String,List<Map<String,Object>>> before;private final Object connection;
        private Locked(long actor,String permission,Map<String,List<Map<String,Object>>> before,Object connection){this.actor=actor;this.permission=permission;this.before=before;this.connection=connection;}
        public void verify(){
            if(connection==null||connection!=org.springframework.transaction.support.TransactionSynchronizationManager.getResource(jdbc.getDataSource())||!Objects.equals(principal().getUserId(),actor))throw new IllegalStateException("Platform authorization belongs to another transaction");
            read(permission);if(!before.equals(snapshot(actor,false)))throw new BizException(2001,"平台授权依据已变化，请重新登录");
        }
    }
    private Map<String,List<Map<String,Object>>> snapshot(long actor,boolean locking){
        String suffix=locking?" FOR SHARE":"";var result=new LinkedHashMap<String,List<Map<String,Object>>>();
        result.put("actor",jdbc.queryForList("SELECT id,status,token_version FROM platform_user WHERE id=?"+suffix,actor));
        var binds=jdbc.queryForList("SELECT role_id FROM platform_user_role WHERE user_id=? ORDER BY role_id"+suffix,actor);result.put("bindings",binds);
        List<Long> roles=binds.stream().map(row->((Number)row.get("role_id")).longValue()).distinct().sorted().toList();
        var grants=new ArrayList<Map<String,Object>>();var roleRows=new ArrayList<Map<String,Object>>();
        for(long role:roles){roleRows.addAll(jdbc.queryForList("SELECT id,role_code,is_super FROM platform_role WHERE id=?"+suffix,role));grants.addAll(jdbc.queryForList("SELECT role_id,perm_id FROM platform_role_permission WHERE role_id=? ORDER BY perm_id"+suffix,role));}
        result.put("roles",roleRows);result.put("grants",grants);var permissions=new ArrayList<Map<String,Object>>();
        for(long id:grants.stream().map(row->((Number)row.get("perm_id")).longValue()).distinct().sorted().toList())permissions.addAll(jdbc.queryForList("SELECT id,perm_code FROM platform_permission WHERE id=?"+suffix,id));
        result.put("permissions",permissions);return result;
    }
    private CurrentUser principal(){
        CurrentUser user=UserContext.get();
        if(user==null||user.getTokenType()!=TokenType.PLATFORM||user.getUserId()==null||user.getMerchantId()!=null)throw new BizException(ResultCode.UNAUTHORIZED,"需要有效的平台身份");return user;
    }

    private State state(String permission) {
        CurrentUser user=principal();
        var rows=jdbc.query("""
                SELECT u.status,u.token_version,
                  EXISTS(SELECT 1 FROM platform_user_role ur JOIN platform_role r ON r.id=ur.role_id
                    WHERE ur.user_id=u.id AND r.is_super=1) AS live_super,
                  EXISTS(SELECT 1 FROM platform_user_role ur JOIN platform_role r ON r.id=ur.role_id
                    JOIN platform_role_permission rp ON rp.role_id=r.id
                    JOIN platform_permission p ON p.id=rp.perm_id
                    WHERE ur.user_id=u.id AND p.perm_code=?) AS live_permission
                FROM platform_user u WHERE u.id=?
                """,(rs,n)->new State(rs.getInt(1),rs.getInt(2),rs.getBoolean(3),rs.getBoolean(4)),permission,user.getUserId());
        if(rows.size()!=1 || rows.get(0).status()!=1 || rows.get(0).tokenVersion()!=user.getTokenVersion())
            throw new BizException(ResultCode.UNAUTHORIZED,"平台授权已变化，请重新登录");
        return rows.get(0);
    }
    public void read(String permission) {
        CurrentUser user=principal();
        State live=state(permission);
        if(!(user.isSuperAdmin() && live.superAdmin())
                && !(user.getPermissions().contains(permission) && live.permission()))
            throw new BizException(ResultCode.FORBIDDEN,"没有该操作权限："+permission);
    }
    /** Current effective projection; an old token cannot acquire grants added after it was issued. */
    public CurrentUser current() {
        CurrentUser token=principal();State live=state(null);
        Set<String> permissions=new HashSet<>(jdbc.queryForList("""
                SELECT DISTINCT p.perm_code FROM platform_user_role ur
                JOIN platform_role r ON r.id=ur.role_id
                JOIN platform_role_permission rp ON rp.role_id=r.id
                JOIN platform_permission p ON p.id=rp.perm_id WHERE ur.user_id=?
                """,String.class,token.getUserId()));
        boolean trustedSuper=token.isSuperAdmin()&&live.superAdmin();
        if(!trustedSuper)permissions.retainAll(token.getPermissions());
        CurrentUser result=new CurrentUser();result.setUserId(token.getUserId());result.setTokenType(TokenType.PLATFORM);
        result.setTokenVersion(token.getTokenVersion());result.setSuperAdmin(trustedSuper);result.setPermissions(Set.copyOf(permissions));
        return result;
    }
    private record State(int status,int tokenVersion,boolean superAdmin,boolean permission) {}
}
