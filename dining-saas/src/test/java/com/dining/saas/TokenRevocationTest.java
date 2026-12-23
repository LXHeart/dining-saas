package com.dining.saas;

import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenRevocationService;
import com.dining.saas.security.TokenType;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * JWT 即时吊销（R12）—— 修的是「停用/改密/降权后旧 token 仍可用到自然过期」：
 *
 * <p>token_version 声明 + 每请求回查 DB 状态。用例覆盖：
 * <ol>
 *   <li>正常 token（版本一致、账号在册、商户启用）→ 放行；</li>
 *   <li>bump 版本（改密 / 登出 / 降权等效操作）→ 同一枚 token 立即 401；</li>
 *   <li>冻结会员 → 401（状态回查，不需要 bump）；</li>
 *   <li>停用商户 → 全商户会员 token 401。</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("JWT 即时吊销（token_version / 账号状态 / 商户状态）")
class TokenRevocationTest {

    private static final String MERCHANT_NO = "T9005";
    private static final long MEMBER = 79801L;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtUtil jwtUtil;
    @Autowired
    private TokenRevocationService tokenRevocationService;

    private Long merchantId;
    private String token;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        com.dining.saas.security.UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '吊销测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);

        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status, token_version)"
                + " VALUES (?,?,?,?,1,0)", MEMBER, merchantId, "o-revoke", "吊销顾客");

        token = jwtUtil.generate(MEMBER, TokenType.MEMBER, merchantId, false, Set.of(), false, 0, 0);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        com.dining.saas.security.UserContext.clear();
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    @Test
    @DisplayName("版本一致的正常 token 放行（业务 code=0）")
    void validTokenPasses() throws Exception {
        mockMvc.perform(get("/mini/member/profile").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("bump token_version 后同一枚 token 立即 401")
    void bumpedVersionKicksOldToken() throws Exception {
        mockMvc.perform(get("/mini/member/profile").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        // bump 走租户拦截器（member 是租户表），与线上调用方（MiniAuthService.logout，带 JWT 租户）同姿态
        TenantContext.runWithTenant(merchantId, () -> tokenRevocationService.revokeMember(MEMBER));

        mockMvc.perform(get("/mini/member/profile").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("冻结会员（不动版本）也会被状态回查拦下")
    void frozenMemberRejected() throws Exception {
        jdbc.update("UPDATE member SET status = 0 WHERE id = ?", MEMBER);

        mockMvc.perform(get("/mini/member/profile").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("停用商户：该商户会员 token 全部 401")
    void disabledMerchantKicksTokens() throws Exception {
        jdbc.update("UPDATE merchant SET status = 0 WHERE id = ?", merchantId);

        mockMvc.perform(get("/mini/member/profile").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("CR25-001 refreshToken 剥掉 rt_ 前缀也当不了访问凭证（用途在签名内，走真实拦截器 401）")
    void refreshTokenMustNotBeUsedAsAccessToken() throws Exception {
        // 与 MiniAuthService 签发姿态一致：member 刷新凭证（长有效期 30 天 + pur=refresh）
        String refreshJwt = jwtUtil.generate(MEMBER, TokenType.MEMBER, merchantId, false, Set.of(),
                false, 43200, 0, JwtUtil.Purpose.REFRESH);

        mockMvc.perform(get("/mini/member/profile").header("Authorization", "Bearer " + refreshJwt))
                .andExpect(status().isUnauthorized());
    }
}
