package com.dining.saas.module.platform.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.platform.entity.PlatformPermission;
import com.dining.saas.module.platform.entity.PlatformRole;
import com.dining.saas.module.platform.entity.PlatformRolePermission;
import com.dining.saas.module.platform.entity.PlatformUser;
import com.dining.saas.module.platform.entity.PlatformUserRole;
import com.dining.saas.module.platform.mapper.PlatformPermissionMapper;
import com.dining.saas.module.platform.mapper.PlatformRoleMapper;
import com.dining.saas.module.platform.mapper.PlatformRolePermissionMapper;
import com.dining.saas.module.platform.mapper.PlatformUserMapper;
import com.dining.saas.module.platform.mapper.PlatformUserRoleMapper;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import com.dining.saas.tenant.SkipTenant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 平台层登录（接口清单 PL01）与 impersonate（PM10）。
 *
 * <p><b>平台账号登录后 {@code merchantId} 必须是 null</b> ——
 * 它不属于任何商户。平台账号请求商户接口时，拦截器会因为
 * {@code token_type = platform ≠ admin} 直接拒绝，这是第一道防线。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformAuthService {

    private final PlatformUserMapper platformUserMapper;
    private final PlatformUserRoleMapper platformUserRoleMapper;
    private final PlatformRoleMapper platformRoleMapper;
    private final PlatformRolePermissionMapper platformRolePermissionMapper;
    private final PlatformPermissionMapper platformPermissionMapper;
    private final MerchantMapper merchantMapper;
    private final AdminUserMapper adminUserMapper;
    private final JwtUtil jwtUtil;
    private final PlatformLogService logService;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public record LoginResult(String token, CurrentUser user) {
    }

    /**
     * 平台登录。平台表不带 merchant_id，所以这里不需要 {@code @SkipTenant}。
     */
    public LoginResult login(String username, String rawPassword, String ip) {
        PlatformUser user = platformUserMapper.selectOne(
                new LambdaQueryWrapper<PlatformUser>().eq(PlatformUser::getUsername, username));
        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "账号或密码错误");
        }
        if (Integer.valueOf(0).equals(user.getStatus())) {
            throw new BizException(ResultCode.ACCOUNT_DISABLED);
        }
        if (user.getPasswordHash() == null
                || !passwordEncoder.matches(rawPassword, user.getPasswordHash())) {
            throw new BizException(ResultCode.UNAUTHORIZED, "账号或密码错误");
        }

        Set<String> permissions = loadPermissions(user.getId());
        boolean superAdmin = hasSuperRole(user.getId());

        // ★ merchantId 传 null：平台账号不属于任何商户
        String token = jwtUtil.generate(user.getId(), TokenType.PLATFORM,
                null, superAdmin, permissions, false, 0,
                user.getTokenVersion() == null ? 0 : user.getTokenVersion());

        PlatformUser update = new PlatformUser();
        update.setId(user.getId());
        update.setLastLoginAt(LocalDateTime.now());
        update.setLastLoginIp(ip);
        platformUserMapper.updateById(update);

        CurrentUser cu = new CurrentUser();
        cu.setUserId(user.getId());
        cu.setTokenType(TokenType.PLATFORM);
        cu.setMerchantId(null);
        cu.setSuperAdmin(superAdmin);
        cu.setPermissions(permissions);

        log.info("platform login ok: user={}, super={}, perms={}", username, superAdmin, permissions.size());
        return new LoginResult(token, cu);
    }

    /** Support sessions need explicit scope and lifetime enforcement before credentials can be issued. */
    @SkipTenant("平台支持会话关闭：签发凭证前拒绝")
    public String impersonate(Long merchantId, String reason, String ip) {
        throw new BizException(3013,"平台支持会话尚未启用，无法代入商户后台");
    }

    public Set<String> loadPermissions(Long userId) {
        List<PlatformUserRole> urs = platformUserRoleMapper.selectList(
                new LambdaQueryWrapper<PlatformUserRole>().eq(PlatformUserRole::getUserId, userId));
        if (urs.isEmpty()) {
            return Set.of();
        }
        List<Long> roleIds = urs.stream().map(PlatformUserRole::getRoleId).toList();
        List<PlatformRolePermission> rps = platformRolePermissionMapper.selectList(
                new LambdaQueryWrapper<PlatformRolePermission>()
                        .in(PlatformRolePermission::getRoleId, roleIds));
        if (rps.isEmpty()) {
            return Set.of();
        }
        List<Long> permIds = rps.stream().map(PlatformRolePermission::getPermId).distinct().toList();
        List<PlatformPermission> perms = platformPermissionMapper.selectList(
                new LambdaQueryWrapper<PlatformPermission>().in(PlatformPermission::getId, permIds));
        return perms.stream().map(PlatformPermission::getPermCode).collect(Collectors.toSet());
    }

    private boolean hasSuperRole(Long userId) {
        List<PlatformUserRole> urs = platformUserRoleMapper.selectList(
                new LambdaQueryWrapper<PlatformUserRole>().eq(PlatformUserRole::getUserId, userId));
        if (urs.isEmpty()) {
            return false;
        }
        List<Long> roleIds = urs.stream().map(PlatformUserRole::getRoleId).toList();
        return platformRoleMapper.selectList(
                new LambdaQueryWrapper<PlatformRole>()
                        .in(PlatformRole::getId, roleIds)
                        .eq(PlatformRole::getIsSuper, 1)).size() > 0;
    }

    private String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
