package com.dining.saas.security;

import com.dining.saas.common.*;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.Objects;

/** Tenant member relations do not invent a shop for shared assets. */
@Service @RequiredArgsConstructor
public class MemberAssetAccess {
    private final ShopScopeResolver scopes;
    private final MemberMapper members;
    public boolean list() {
        scopes.resolve(UserContext.get());
        require("member:view");
        return UserContext.get().hasPermission("member:asset:view");
    }
    public Member asset(Long id) {
        scopes.resolve(UserContext.get()); require("member:asset:view"); return member(id);
    }
    public Member refundRead(Long id) {
        return refund(id, false);
    }
    public Member refundWrite(Long id) {
        return refund(id, true);
    }
    public void refundScopeRead(){refundScope(false);}
    private Member refund(Long id, boolean write) {refundScope(write);return member(id);}
    private void refundScope(boolean write) {
        ShopScope scope=write?scopes.lockForWrite():scopes.resolve(UserContext.get());
        require("stored:refund");require("member:asset:view");
        if(scope.mode()!=ShopScope.Mode.ALL) throw new BizException(ResultCode.FORBIDDEN,"储值退款需要全商户受理范围");
    }
    private Member member(Long id) {
        Member m=id==null?null:members.selectById(id);
        if(m==null || !Objects.equals(m.getMerchantId(),TenantContext.getTenantId()))
            throw new BizException(404,"会员不存在或不可访问");
        return m;
    }
    private void require(String code) {
        if(!UserContext.get().hasPermission(code)) throw new BizException(ResultCode.FORBIDDEN,"没有该操作权限："+code);
    }
    public static BizException manualClosed() {
        return new BizException(ResultCode.FORBIDDEN,"MANUAL_ASSET_REVIEW_REQUIRED：人工资产调整需通过双人复核申请，当前入口尚未开放");
    }
}
