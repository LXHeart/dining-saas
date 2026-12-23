package com.dining.saas.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * JWT 工具。
 *
 * <p>权限点直接放进 token（本项目权限点只有 12 个，放得下），
 * 好处是权限校验零查询；缺点是改权限后要等 token 过期。
 * 若将来权限点变多，改成"token 只放 userId，权限点查 Redis"。
 */
@Slf4j
@Component
public class JwtUtil {

    private static final String CLAIM_TYPE = "tt";
    private static final String CLAIM_MID = "mid";
    private static final String CLAIM_SUPER = "su";
    private static final String CLAIM_PERMS = "pm";
    private static final String CLAIM_IMP = "imp";
    /** 令牌版本（R12）：登录时取自账号当前值，停用/改密/降权/退出时 +1，旧 token 立即失效 */
    private static final String CLAIM_VER = "ver";
    /**
     * 令牌用途（CR25-001）：access / refresh 写进签名，不能只靠 "rt_" 字符串前缀区分。
     * 声明缺省 = ACCESS（admin / platform 与存量凭证不受影响）；只有 REFRESH 会写出该声明。
     */
    private static final String CLAIM_PURPOSE = "pur";

    /** 令牌用途（CR25-001）。 */
    public enum Purpose { ACCESS, REFRESH }

    @Value("${dining.jwt.secret}")
    private String secret;

    @Value("${dining.jwt.expire-minutes:1440}")
    private long expireMinutes;

    private SecretKey key;

    @PostConstruct
    public void init() {
        // HMAC-SHA 要求密钥至少 256 bit（32 字节）
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    public String generate(long userId, TokenType type, Long merchantId,
                           boolean superAdmin, Set<String> permissions, boolean impersonate,
                           long expireMinutesOverride) {
        return generate(userId, type, merchantId, superAdmin, permissions, impersonate,
                expireMinutesOverride, 0);
    }

    /** 完整签名入口（R12）：带令牌版本。登录路径必须传账号当前 token_version */
    public String generate(long userId, TokenType type, Long merchantId,
                           boolean superAdmin, Set<String> permissions, boolean impersonate,
                           long expireMinutesOverride, int tokenVersion) {
        return generate(userId, type, merchantId, superAdmin, permissions, impersonate,
                expireMinutesOverride, tokenVersion, Purpose.ACCESS);
    }

    /**
     * 完整签名入口（CR25-001）：带令牌用途。会员 refreshToken 必须以 REFRESH 用途签发，
     * 使「access 凭证拼 rt_ 前缀冒充刷新凭证」和「剥掉 rt_ 前缀的刷新凭证冒充访问凭证」
     * 都在签名层被识破。
     */
    public String generate(long userId, TokenType type, Long merchantId,
                           boolean superAdmin, Set<String> permissions, boolean impersonate,
                           long expireMinutesOverride, int tokenVersion, Purpose purpose) {
        return generate(userId, type, merchantId, superAdmin, permissions, impersonate,
                expireMinutesOverride, tokenVersion, purpose, null);
    }

    public String generate(long userId, TokenType type, Long merchantId,
                           boolean superAdmin, Set<String> permissions, boolean impersonate,
                           long expireMinutesOverride, int tokenVersion, Purpose purpose, String appid) {
        long exp = expireMinutesOverride > 0 ? expireMinutesOverride : expireMinutes;
        Date now = new Date();
        JwtBuilder builder = Jwts.builder()
                // jti：保证每次签发的 token 唯一 —— 否则同一秒内「登录 + 刷新」
                // 两次签发会产出完全相同的串，滚动刷新形同虚设
                .id(UUID.randomUUID().toString())
                .subject(String.valueOf(userId))
                .claim(CLAIM_TYPE, type.name())
                .claim(CLAIM_MID, merchantId)
                .claim(CLAIM_SUPER, superAdmin)
                .claim(CLAIM_PERMS, permissions == null ? List.of() : List.copyOf(permissions))
                .claim(CLAIM_IMP, impersonate)
                .claim(CLAIM_VER, tokenVersion);
        if (appid != null) builder.claim("appid", appid);
        if (purpose == Purpose.REFRESH) {
            builder.claim(CLAIM_PURPOSE, Purpose.REFRESH.name());
        }
        return builder
                .issuedAt(now)
                .expiration(new Date(now.getTime() + exp * 60_000))
                .signWith(key)
                .compact();
    }

    public String generate(long userId, TokenType type, Long merchantId,
                           boolean superAdmin, Set<String> permissions) {
        return generate(userId, type, merchantId, superAdmin, permissions, false, 0);
    }

    public Claims parse(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    /**
     * 访问凭证 → 请求身份（AuthInterceptor / WS 握手走这里）。
     *
     * <p>CR25-001：用途为 REFRESH 的凭证不是访问凭证 —— 刷新凭证有效期长（默认 30 天），
     * 放行等于把「只该用来换新 token 的凭证」变成长期访问通行证。
     * 抛 {@link IllegalArgumentException}，AuthInterceptor / KitchenHandshakeInterceptor
     * 对 parse+本方法的 IllegalArgumentException 统一按 401 处理。
     */
    public CurrentUser toCurrentUser(Claims claims) {
        if (isRefreshPurpose(claims)) {
            throw new IllegalArgumentException("refresh token 不能作为访问凭证使用");
        }
        return mapUser(claims);
    }

    /**
     * 刷新凭证 → 会员身份（仅 MiniAuthService.refresh 刷新链走这里）。
     * 只接受用途为 REFRESH 的凭证：accessToken 拼上 "rt_" 前缀也冒充不了刷新凭证。
     */
    public CurrentUser toRefreshUser(Claims claims) {
        if (!isRefreshPurpose(claims)) {
            throw new IllegalArgumentException("access token 不能作为刷新凭证使用");
        }
        return mapUser(claims);
    }

    private boolean isRefreshPurpose(Claims claims) {
        return Purpose.REFRESH.name().equals(claims.get(CLAIM_PURPOSE, String.class));
    }

    @SuppressWarnings("unchecked")
    private CurrentUser mapUser(Claims claims) {
        CurrentUser u = new CurrentUser();
        u.setUserId(Long.valueOf(claims.getSubject()));
        u.setAppid(claims.get("appid", String.class));
        u.setTokenType(TokenType.valueOf(claims.get(CLAIM_TYPE, String.class)));
        Object mid = claims.get(CLAIM_MID);
        u.setMerchantId(mid == null ? null : Long.valueOf(String.valueOf(mid)));
        u.setSuperAdmin(Boolean.TRUE.equals(claims.get(CLAIM_SUPER, Boolean.class)));
        Object pm = claims.get(CLAIM_PERMS);
        u.setPermissions(pm == null ? Set.of() : Set.copyOf((List<String>) pm));
        u.setImpersonate(Boolean.TRUE.equals(claims.get(CLAIM_IMP, Boolean.class)));
        Object ver = claims.get(CLAIM_VER);
        u.setTokenVersion(ver == null ? -1 : Integer.valueOf(String.valueOf(ver)));
        return u;
    }

    public boolean valid(String token) {
        try {
            parse(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }
}
