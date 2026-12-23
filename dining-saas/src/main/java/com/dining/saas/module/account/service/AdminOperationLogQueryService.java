package com.dining.saas.module.account.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.dining.saas.common.*;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;

/** IF015: tenant-wide metadata only; raw snapshots and IP are never selected. */
@Service @RequiredArgsConstructor
public class AdminOperationLogQueryService {
    private final AdminOperationLogMapper operationLogMapper;
    private final ShopScopeResolver scopes;
    private static final Set<String> MODULES=Set.of("overview","dish","home","table","order","member","report","account","marketing","pay","kitchen","refund","shift");
    private static final Set<String> ACTIONS=Set.of("adjust_stored","adjust_point","adjust_growth","save_point_rule","save_level_config","coupon_issue","qrcode_reset","cancel","shop_scope_update","logout","disable","update","reset_pwd","assign_roles","role_create","role_update","role_delete","role_grant","handover","rerun_daily_check","staff_update_items","staff_settle","cash_refund_confirmed","prepare","start","confirm","refund_prepare","refund_confirm","refund_cancel","config_accepted","config_resumed","config_succeeded","config_failed","config_unknown","config_stale","config_denied");
    private static final Set<String> TARGETS=Set.of("member","point_rule_config","member_level_config","coupon_template","dining_table","kitchen_order","admin_user","admin_role","daily_check","order","refund_order","pay_config_request","dish","shop");
    public record Metadata(Long id,Long userId,String module,String action,String targetType,Long targetId,Long createdAt) {}
    public PageResult<Metadata> query(String module,Long userId,String action,String targetType,Long targetId,
        Long startTime,Long endTime,long page,long pageSize) {
        var scope=scopes.resolve(UserContext.get());
        if(scope.mode()!=ShopScope.Mode.ALL||!UserContext.get().hasPermission("audit:tenant:view"))
            throw new BizException(ResultCode.FORBIDDEN,"全商户操作记录需要独立审计权限与全部门店范围");
        if(page<1||pageSize<1||pageSize>100||page>Long.MAX_VALUE/pageSize)throw new BizException(ResultCode.PARAM_ERROR,"分页参数非法");
        if(startTime!=null&&endTime!=null&&startTime>endTime)throw new BizException(ResultCode.PARAM_ERROR,"时间范围的开始不能晚于结束");
        module=filter(module,MODULES);action=filter(action,ACTIONS);targetType=filter(targetType,TARGETS);
        LambdaQueryWrapper<AdminOperationLog> w=new LambdaQueryWrapper<>();
        w.select(AdminOperationLog::getId,AdminOperationLog::getUserId,AdminOperationLog::getModule,AdminOperationLog::getAction,
            AdminOperationLog::getTargetType,AdminOperationLog::getTargetId,AdminOperationLog::getCreatedAt);
        if(module!=null)w.eq(AdminOperationLog::getModule,module);
        if(action!=null)w.eq(AdminOperationLog::getAction,action);
        if(targetType!=null)w.eq(AdminOperationLog::getTargetType,targetType);
        if(userId!=null)w.eq(AdminOperationLog::getUserId,userId);
        if(targetId!=null)w.eq(AdminOperationLog::getTargetId,targetId);
        if(startTime!=null)w.ge(AdminOperationLog::getCreatedAt,datetime(startTime));
        if(endTime!=null)w.le(AdminOperationLog::getCreatedAt,datetime(endTime));
        w.orderByDesc(AdminOperationLog::getId);
        var p=operationLogMapper.selectPage(new Page<>(page,pageSize),w);
        return PageResult.of(page,pageSize,p.getTotal(),p.getRecords().stream().map(l->new Metadata(l.getId(),l.getUserId(),
            safe(l.getModule(),MODULES),safe(l.getAction(),ACTIONS),safe(l.getTargetType(),TARGETS),l.getTargetId(),
            l.getCreatedAt()==null?null:l.getCreatedAt().atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli())).toList());
    }
    private String filter(String value,Set<String> allowed){if(value==null||value.isBlank())return null;String v=value.trim();if(!allowed.contains(v))throw new BizException(ResultCode.PARAM_ERROR,"操作记录筛选类别不可用");return v;}
    private String safe(String value,Set<String> allowed){return value!=null&&allowed.contains(value)?value:"OTHER";}
    private LocalDateTime datetime(long t){return LocalDateTime.ofInstant(Instant.ofEpochMilli(t),ZoneId.of("Asia/Shanghai"));}
}
