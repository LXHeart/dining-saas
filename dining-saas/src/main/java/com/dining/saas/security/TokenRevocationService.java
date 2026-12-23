package com.dining.saas.security;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.entity.AdminUserRole;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.module.account.mapper.AdminUserRoleMapper;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.platform.mapper.PlatformUserMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 令牌撤销（R12）：无状态 JWT 的即时失效靠「版本比对」——
 * 登录时把账号当前 {@code token_version} 写进声明，AuthInterceptor 每请求回查，
 * 任何一处 bump 之后，旧凭证立刻 401。
 *
 * <p>触发点必须覆盖：停用、删除、改密、降权（改角色 / 改角色权限）、商户停服、退出登录。
 * bump 是主键自增 UPDATE，成本可忽略；留痕走 ERROR 之外的操作日志体系。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TokenRevocationService {

    private final AdminUserMapper adminUserMapper;
    private final com.dining.saas.module.merchant.mapper.MerchantMapper merchants;
    private final AdminUserRoleMapper adminUserRoleMapper;
    private final MemberMapper memberMapper;
    private final com.dining.saas.module.mini.mapper.CustomerIdentityMapper customers;
    private final PlatformUserMapper platformUserMapper;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    /** 商户账号：停用 / 改密 / 改角色 / 退出登录时调用 */
    @Transactional(rollbackFor = Exception.class)
    public void revokeAdmin(Long userId) {
        if (userId == null) {
            return;
        }
        lockMerchant(TenantContext.getTenantId());
        adminUserMapper.bumpTokenVersion(userId);
        log.info("token version bumped: admin_user id={} — 旧凭证已即时失效", userId);
    }

    /** 角色权限变更：所有持有该角色的账号全部失效（降权即时生效） */
    @Transactional(rollbackFor = Exception.class)
    public void revokeAdminsOfRole(Long roleId) {
        if (roleId == null) {
            return;
        }
        lockMerchant(TenantContext.getTenantId());
        List<AdminUserRole> binds = adminUserRoleMapper.selectList(
                new LambdaQueryWrapper<AdminUserRole>().eq(AdminUserRole::getRoleId, roleId));
        var ids=binds.stream().map(AdminUserRole::getUserId).distinct().sorted().toList();
        // The merchant mutex stabilizes this exact set. Sorted bounded updates preserve account lock order.
        for(int start=0;start<ids.size();start+=250){
            var part=ids.subList(start,Math.min(start+250,ids.size()));var args=new java.util.ArrayList<Object>();
            args.add(TenantContext.getTenantId());args.addAll(part);
            jdbc.update("UPDATE admin_user SET token_version=token_version+1,authorization_version=authorization_version+1 WHERE merchant_id=? AND id IN ("+
                    String.join(",",java.util.Collections.nCopies(part.size(),"?"))+") ORDER BY id",args.toArray());
        }
        log.info("token versions bumped: merchant={}, role={}, accounts={}",TenantContext.getTenantId(),roleId,ids.size());
    }

    /** 商户停服：该商户全部后台账号立即失效（会员由 AuthInterceptor 查商户状态拦截） */
    @Transactional(rollbackFor = Exception.class)
    public void revokeAdminsOfMerchant(Long merchantId) {
        if (merchantId == null) {
            return;
        }
        lockMerchant(merchantId);
        List<AdminUser> users = TenantContext.supplyWithTenant(merchantId, () ->
                adminUserMapper.selectList(new LambdaQueryWrapper<AdminUser>()
                        .eq(AdminUser::getMerchantId, merchantId).orderByAsc(AdminUser::getId).last("FOR UPDATE")));
        for (AdminUser u : users) {
            TenantContext.supplyWithTenant(merchantId, () ->
                    adminUserMapper.bumpTokenVersion(u.getId()));
            log.info("token version bumped: admin_user id={} (merchant {} disabled)",
                    u.getId(), merchantId);
        }
    }

    private void lockMerchant(Long id) {
        if(merchants.selectOne(new LambdaQueryWrapper<com.dining.saas.module.merchant.entity.Merchant>()
                .eq(com.dining.saas.module.merchant.entity.Merchant::getId,id).last("FOR UPDATE"))==null)
            throw new com.dining.saas.common.BizException(com.dining.saas.common.ResultCode.UNAUTHORIZED);
    }

    /** 会员：冻结 / 退出登录时调用 */
    @Transactional(rollbackFor = Exception.class)
    public void revokeMember(Long memberId) {
        if (memberId == null) {
            return;
        }
        lockMerchant(TenantContext.getTenantId());
        memberMapper.bumpTokenVersion(memberId);
        customers.update(null,new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<com.dining.saas.module.mini.entity.CustomerIdentity>()
                .eq(com.dining.saas.module.mini.entity.CustomerIdentity::getMemberId,memberId)
                .setSql("token_version=token_version+1"));
        log.info("token version bumped: member id={} — 旧凭证已即时失效", memberId);
    }

    /** Customer logout shares the merchant safety mutex with sales and membership linking. */
    @Transactional(rollbackFor = Exception.class)
    public void revokeCustomer(Long customerId) {
        if(customerId==null)return;
        lockMerchant(TenantContext.getTenantId());
        customers.revoke(customerId);
    }

    /** 平台账号：停用 / 改密 / 改角色 / 退出登录时调用 */
    @Transactional(rollbackFor = Exception.class)
    public void revokePlatform(Long userId) {
        if (userId == null) {
            return;
        }
        platformUserMapper.bumpTokenVersion(userId);
        log.info("token version bumped: platform_user id={} — 旧凭证已即时失效", userId);
    }
}
