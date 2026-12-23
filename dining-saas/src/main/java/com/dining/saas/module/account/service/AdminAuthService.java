package com.dining.saas.module.account.service;

import com.dining.saas.security.MerchantAccess;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.*;
import com.dining.saas.module.account.mapper.*;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.OnboardingAccess;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.SkipTenant;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 商户后台登录 / 权限加载。
 *
 * <p><b>为什么登录要传 merchantNo</b>：
 * {@code admin_user} 的唯一键是 {@code (merchant_id, username)}，
 * 同一用户名在不同商户可以重名。所以登录必须先把租户定位出来 ——
 * 这也是 SaaS 的通行做法（先输企业标识，再输账号）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminAuthService {

    private final MerchantMapper merchantMapper;
    private final AdminUserMapper adminUserMapper;
    private final com.dining.saas.security.AuthorizationMutationGuard authorizationGuard;
    private final AdminUserRoleMapper adminUserRoleMapper;
    private final AdminRoleMapper adminRoleMapper;
    private final AdminRolePermissionMapper adminRolePermissionMapper;
    private final AdminPermissionService adminPermissionService;
    private final AdminOperationLogMapper adminOperationLogMapper;
    private final JwtUtil jwtUtil;
    private final com.dining.saas.security.ShopScopeResolver scopeResolver;
    private final com.dining.saas.security.TokenRevocationService tokenRevocation;
    private final IdGenerator idGenerator;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /**
     * @param merchantStatus 商户当前状态（1 正常 / 2 待开通）—— 前端据此决定进完整后台还是开通配置页
     * @param roleNames 登录者角色名（BUG-c10-01：真实模式侧栏身份展示；is_super 无角色行 → 空表）
     */
    public record LoginResult(String token, CurrentUser user, int merchantStatus,
                              List<String> roleNames) {
        /** 受限登录：商户待开通，只开放开通配置接口（见 {@link OnboardingAccess}） */
        public boolean onboarding() {
            return merchantStatus == 2;
        }
    }

    /**
     * 登录。租户上下文正是由这个方法建立的，此刻当然还没有，所以必须 {@code @SkipTenant}，
     * 并且<b>自己显式带上 merchant_id 条件</b> —— 跳过拦截器不等于可以查全表。
     *
     * <p>⚠️ 本方法是 {@code GuardTest.APPROVED_METHODS} 里逐个登记的例外之一
     * （platform 包之外不允许随便用 {@code @SkipTenant}），
     * 改动时请确认仍然满足：① 确实还没有租户 ② 查询自带 tenant 条件。
     */
    @SkipTenant("登录时尚未建立租户上下文，按 merchantNo 定位商户后自行带上 tenant 条件")
    public LoginResult login(String merchantNo, String username, String rawPassword, String ip) {
        Merchant merchant = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getMerchantNo, merchantNo));

        if (merchant == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "商户不存在");
        }
        // CR25-002：待开通（status=2）必须能登录 —— 开通第 2 步「配置商户号」只能商户自助完成，
        // 整体拒绝就和开通流程互相死锁。放进来但受限（权限集收窄 + AuthInterceptor 路径守卫）。
        Integer merchantStatus = merchant.getStatus();
        boolean onboarding = Integer.valueOf(2).equals(merchantStatus);
        if (!MerchantAccess.permitsOrdinaryIdentity(merchantStatus) && !onboarding) {
            throw new BizException(ResultCode.BIZ_ERROR, "该商户已停用或状态异常，请联系平台");
        }

        AdminUser user = adminUserMapper.selectOne(
                new LambdaQueryWrapper<AdminUser>()
                        .eq(AdminUser::getMerchantId, merchant.getId())
                        .eq(AdminUser::getUsername, username));

        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "账号或密码错误");
        }
        if (user.getStatus() != null && user.getStatus() == 0) {
            throw new BizException(ResultCode.ACCOUNT_DISABLED);
        }
        if (user.getPasswordHash() == null
                || !passwordEncoder.matches(rawPassword, user.getPasswordHash())) {
            throw new BizException(ResultCode.UNAUTHORIZED, "账号或密码错误");
        }

        boolean isSuper = Integer.valueOf(1).equals(user.getIsSuper());
        Set<String> granted = adminPermissionService.loadPermissionCodes(
                user.getId(), merchant.getId(), isSuper);

        // 受限登录：不给 is_super 短路（否则 PermissionAspect 对它形同虚设），
        // 权限集只保留完成开通配置所需的那几个 —— 开业后 bump 版本强制重新登录拿完整权限
        boolean superAdmin = !onboarding && isSuper;
        Set<String> permissions = onboarding
                ? granted.stream().filter(OnboardingAccess.PERMISSIONS::contains)
                        .collect(Collectors.toUnmodifiableSet())
                : granted;

        String token = jwtUtil.generate(user.getId(), TokenType.ADMIN,
                merchant.getId(), superAdmin, permissions, false, 0,
                user.getTokenVersion() == null ? 0 : user.getTokenVersion());

        // 更新登录信息（同样要显式带租户条件）
        AdminUser update = new AdminUser();
        update.setId(user.getId());
        update.setMerchantId(merchant.getId());
        update.setLastLoginAt(java.time.LocalDateTime.now());
        adminUserMapper.updateById(update);

        CurrentUser cu = new CurrentUser();
        cu.setUserId(user.getId());
        cu.setTokenType(TokenType.ADMIN);
        cu.setMerchantId(merchant.getId());
        cu.setSuperAdmin(superAdmin);
        cu.setPermissions(permissions);
        cu.setTokenVersion(user.getTokenVersion()==null?0:user.getTokenVersion());
        cu.setShopScope(scopeResolver.of(user));

        log.info("login ok: merchant={}, user={}, super={}, perms={}, onboarding={}",
                merchantNo, username, superAdmin, permissions.size(), onboarding);
        return new LoginResult(token, cu, merchantStatus, roleNamesOf(user.getId()));
    }

    /**
     * 登录者的角色名列表（/admin/login 与 /admin/me 共用）。按 userId 查
     * admin_user_role → admin_role.name —— userId 是全局唯一雪花，天然不跨租户；
     * 超管（is_super=1）按建模没有角色行，返回空表，由前端显示「超级管理员」。
     */
    public List<String> roleNamesOf(Long userId) {
        List<Long> roleIds = adminUserRoleMapper.selectList(
                        new LambdaQueryWrapper<AdminUserRole>().eq(AdminUserRole::getUserId, userId))
                .stream().map(AdminUserRole::getRoleId).toList();
        if (roleIds.isEmpty()) {
            return List.of();
        }
        return adminRoleMapper.selectBatchIds(roleIds).stream()
                .map(AdminRole::getName)
                .filter(name -> name != null && !name.isBlank())
                .sorted()
                .toList();
    }

    /**
     * 加载权限点。
     *
     * <p><b>is_super 返回全部权限点而不是勾选列表</b> ——
     * 这样将来新增权限点时 admin 自动拥有，不会因为漏勾把自己卡住。
     */
    private Set<String> loadPermissions(Long userId, Long merchantId, boolean superAdmin) {
        return adminPermissionService.loadPermissionCodes(userId, merchantId, superAdmin);
    }

    /**
     * 改密码。
     *
     * <p>这里刻意<b>不绕过拦截器</b>：租户条件由 {@code TenantLineInnerInterceptor} 注入，
     * 加上按主键更新，天然不会改到别的商户的账号。
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor=Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void changePassword(Long userId, String oldPassword, String newPassword) {
        AdminUser user = authorizationGuard.lockSelf();
        if(!java.util.Objects.equals(userId,user.getId())) throw new BizException(ResultCode.FORBIDDEN);
        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        if (user.getPasswordHash() == null
                || !passwordEncoder.matches(oldPassword, user.getPasswordHash())) {
            throw new BizException(ResultCode.BIZ_ERROR, "原密码不正确");
        }
        if (newPassword == null || newPassword.length() < 8) {
            throw new BizException(ResultCode.PARAM_ERROR, "新密码至少 8 位");
        }
        AdminUser update = new AdminUser();
        update.setId(userId);
        update.setPasswordHash(passwordEncoder.encode(newPassword));
        adminUserMapper.updateById(update);
        // R12：自己改密也一样 —— 旧 token 全部失效（含当前这枚），改完要重新登录
        tokenRevocation.revokeAdmin(userId);
    }

    /**
     * 写操作日志。日志本身不带租户过滤（写的时候由调用方显式给 merchantId）。
     */
    public void log(String moduleName, String action, String targetType, Long targetId,
                    String beforeJson, String afterJson, String ip) {
        CurrentUser cu = UserContext.get();
        AdminOperationLog rec = new AdminOperationLog();
        rec.setId(idGenerator.nextId());
        Long tenantId = TenantContext.peekTenantId();
        rec.setMerchantId(tenantId != null ? tenantId : (cu == null ? null : cu.getMerchantId()));
        rec.setUserId(cu == null ? null : cu.getUserId());
        rec.setModule(moduleName);
        rec.setAction(action);
        rec.setTargetType(targetType);
        rec.setTargetId(targetId);
        rec.setBeforeJson(beforeJson);
        rec.setAfterJson(afterJson);
        rec.setIp(ip);
        adminOperationLogMapper.insert(rec);
    }

    /**
     * 登出：账号锁内撤销令牌并记录审计，旧令牌立即失效。
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor=Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void logout(String ip) {
        authorizationGuard.lockSelf();
        CurrentUser cu = UserContext.get();
        if (cu == null || cu.getUserId() == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        // R12：bump 版本让旧 token 立即失效，登出不是"客户端自己扔了就算"
        tokenRevocation.revokeAdmin(cu.getUserId());
        log("account", "logout", "admin_user", cu.getUserId(), null, null, ip);
        log.info("logout: merchant={}, user={}", cu.getMerchantId(), cu.getUserId());
    }

}
