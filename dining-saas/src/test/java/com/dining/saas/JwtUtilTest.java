package com.dining.saas;

import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 三套账号体系共用同一套签名密钥，所以 token_type 的正确性至关重要。
 */
class JwtUtilTest {

    private JwtUtil jwtUtil;

    @BeforeEach
    void setUp() {
        jwtUtil = new JwtUtil();
        // closing-b B1 L5: 测试签名密钥经环境变量注入，缺省用固定 test-only 占位（非真实值）。
        ReflectionTestUtils.setField(jwtUtil, "secret",
                System.getenv().getOrDefault("DINING_JWT_SECRET","closing-b-test-only-jwt-secret-placeholder-0001"));
        ReflectionTestUtils.setField(jwtUtil, "expireMinutes", 60L);
        jwtUtil.init();
    }

    @Test
    void 生成与解析必须完整还原所有字段() {
        String token = jwtUtil.generate(1001L, TokenType.ADMIN, 88L, true,
                Set.of("dish:price:edit", "order:refund"));

        Claims claims = jwtUtil.parse(token);
        CurrentUser user = jwtUtil.toCurrentUser(claims);

        assertEquals(1001L, user.getUserId());
        assertEquals(TokenType.ADMIN, user.getTokenType());
        assertEquals(88L, user.getMerchantId());
        assertTrue(user.isSuperAdmin());
        assertTrue(user.getPermissions().contains("dish:price:edit"));
        assertFalse(user.isImpersonate());
    }

    @Test
    void 平台账号不带商户号() {
        CurrentUser u = jwtUtil.toCurrentUser(jwtUtil.parse(
                jwtUtil.generate(1L, TokenType.PLATFORM, null, false, Set.of())));
        assertNull(u.getMerchantId(), "平台账号不属于任何商户");
        assertEquals(TokenType.PLATFORM, u.getTokenType());
    }

    @Test
    void impersonate凭证带独立标记以便审计() {
        String token = jwtUtil.generate(1L, TokenType.ADMIN_IMPERSONATE, 5L, false,
                Set.of("member:view"), true, 30);
        CurrentUser u = jwtUtil.toCurrentUser(jwtUtil.parse(token));
        assertTrue(u.isImpersonate());
        assertEquals(TokenType.ADMIN_IMPERSONATE, u.getTokenType());
        assertEquals(5L, u.getMerchantId());
    }

    @Test
    void 短密钥必须被拒绝() {
        JwtUtil bad = new JwtUtil();
        ReflectionTestUtils.setField(bad, "secret", "too-short");
        ReflectionTestUtils.setField(bad, "expireMinutes", 60L);
        assertThrows(Exception.class, bad::init, "HMAC-SHA256 要求密钥至少 32 字节");
    }

    @Test
    void 篡改过的token必须解析失败() {
        String token = jwtUtil.generate(1L, TokenType.ADMIN, 1L, false, Set.of());
        String tampered = token.substring(0, token.length() - 2) + "xy";
        assertThrows(JwtException.class, () -> jwtUtil.parse(tampered));
        assertFalse(jwtUtil.valid(tampered));
    }

    @Test
    void 刷新凭证不能转成请求身份_CR25_001() {
        String refresh = jwtUtil.generate(3L, TokenType.MEMBER, 7L, false, Set.of(),
                false, 43200, 2, JwtUtil.Purpose.REFRESH);
        Claims claims = jwtUtil.parse(refresh);

        // 用途写在签名里：剥掉 rt_ 前缀的刷新凭证在访问路径（toCurrentUser）必须被拒绝
        assertThrows(IllegalArgumentException.class, () -> jwtUtil.toCurrentUser(claims),
                "30 天有效期的刷新凭证不能当访问通行证用");

        // 刷新链（toRefreshUser）可以还原身份与版本
        CurrentUser u = jwtUtil.toRefreshUser(claims);
        assertEquals(3L, u.getUserId());
        assertEquals(TokenType.MEMBER, u.getTokenType());
        assertEquals(7L, u.getMerchantId());
        assertEquals(2, u.getTokenVersion());
    }

    @Test
    void 访问凭证不能按刷新凭证解析_CR25_001() {
        String access = jwtUtil.generate(4L, TokenType.MEMBER, 7L, false, Set.of(), false, 0, 2);

        // accessToken 拼上 rt_ 前缀也过不了刷新链（MiniAuthService.refresh 走 toRefreshUser）
        assertThrows(IllegalArgumentException.class,
                () -> jwtUtil.toRefreshUser(jwtUtil.parse(access)));
        assertDoesNotThrow(() -> jwtUtil.toCurrentUser(jwtUtil.parse(access)),
                "普通访问凭证转请求身份不受影响");
    }
}
