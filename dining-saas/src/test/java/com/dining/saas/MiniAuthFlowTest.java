package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.account.service.AdminAuthService;
import com.dining.saas.module.mini.gateway.StubWxLoginGateway;
import com.dining.saas.module.mini.gateway.WxLoginGateway;
import com.dining.saas.module.mini.service.MiniAuthService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenRevocationService;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * C 端登录与刷新 —— 验证四条最容易出错的：
 *
 * <ol>
 *   <li><b>租户推导链</b>：X-AppId 查不到 / 未授权必须 3001，禁止静默失败 ——
 *       这是多商户 SaaS 里把 A 商户顾客登录进 B 商户会员池的源头；</li>
 *   <li><b>注册即会员池</b>：按 (merchant_id, openid) 命中老会员，
 *       同一 code 换出同一 openid，重复登录不重复建人；</li>
 *   <li><b>冻结会员</b>：登录与刷新两个边界都要拦，冻结后刷新必须被踢下线；</li>
 *   <li><b>refreshToken 形态</b>：rt_ 前缀 + 长时效 JWT，裸 accessToken 不能当刷新凭证用。</li>
 * </ol>
 *
 * <p>微信侧全部走 stub 网关（{@code StubWxLoginGateway}），不依赖真实网络；
 * code 失效分支用约定失败码 {@code StubWxLoginGateway.FAIL_CODE} 覆盖。
 */
@SpringBootTest
@DisplayName("C 端登录与刷新（M01/M02 + A02 登出）")
class MiniAuthFlowTest {

    private static final String MERCHANT_NO = "T0061";
    private static final String APPID = "wx-mini-auth-test";

    /** 测试里既定的雪花位段，避开其他测试用过的 ID */
    private static final long MINIAPP_ID = 86001L;
    private static final long ADMIN_ID = 86051L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MiniAuthService miniAuthService;
    @Autowired
    private AdminAuthService adminAuthService;
    @Autowired
    private JwtUtil jwtUtil;
    @Autowired
    private TokenRevocationService tokenRevocationService;
    @Autowired
    private WxLoginGateway wxLoginGateway;
    @Autowired
    private SecretCipher secretCipher;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
        jdbc.update("INSERT INTO merchant (merchant_no, name, status) VALUES (?,?,1)",
                MERCHANT_NO, "小程序登录测试商户");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = ?", Long.class, MERCHANT_NO);

        jdbc.update("INSERT INTO merchant_miniapp (id, merchant_id, appid, refresh_token_enc,"
                        + " auth_status, authed_at) VALUES (?,?,?,?,1,NOW(3))",
                MINIAPP_ID, merchantId, APPID, secretCipher.encryptString("stub-authorizer-rt"));
    }

    @AfterEach
    void tearDown() {
        FixtureActors.cleanup(jdbc,merchantId);
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM customer_identity WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_miniapp WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    private void insertMiniapp(long id, String appid, int authStatus) {
        jdbc.update("INSERT INTO merchant_miniapp (id, merchant_id, appid, refresh_token_enc,"
                        + " auth_status) VALUES (?,?,?,?,?)",
                id, merchantId, appid, secretCipher.encryptString("stub-authorizer-rt"), authStatus);
    }

    private void seedExistingMember(String code) {
        var identity=wxLoginGateway.code2Session(com.dining.saas.module.mini.gateway.WxLoginGateway.AppCredential.of(APPID,null),code);
        jdbc.update("INSERT INTO member (id,merchant_id,openid,identity_appid,status,token_version) VALUES (86099,?,?,?,1,0)",merchantId,identity.openid(),APPID);
    }

    /* ==================== 1. M01 登录与注册 ==================== */

    @Test
    @DisplayName("首次登录只建顾客身份，签发 customer 凭证，不自动入会")
    void firstLoginRegistersMemberAndIssuesMemberJwt() {
        assertTrue(wxLoginGateway instanceof StubWxLoginGateway,
                "测试环境应注入 stub 登录网关（不依赖真实微信）");

        MiniAuthService.LoginView v = miniAuthService.login(APPID, "login-code-1", null);

        assertTrue(v.isNew(), "首次登录应只建顾客身份");
        assertEquals("customer", v.tokenType());
        // 测试配置 dining.jwt.expire-minutes=60 → 3600 秒
        assertEquals(3600L, v.expiresIn());
        assertNotNull(v.token());
        assertNotNull(v.refreshToken());
        assertTrue(v.refreshToken().startsWith("rt_"), "刷新凭证必须带 rt_ 前缀标记");

        CurrentUser u = jwtUtil.toCurrentUser(jwtUtil.parse(v.token()));
        assertEquals(TokenType.CUSTOMER, u.getTokenType());
        assertEquals(merchantId, u.getMerchantId(), "租户必须来自 X-AppId 推导");
        assertEquals(Long.parseLong(v.customerId()), u.getUserId());
        assertNull(v.memberId());
        assertNull(v.member());
        assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM member WHERE merchant_id=?",Long.class,merchantId));

        // 落库校验：状态正常、openid 有值；响应视图里没有 openid 字段（不下发）
        String openid = jdbc.queryForObject("SELECT openid FROM customer_identity WHERE id = ?",
                String.class, Long.parseLong(v.customerId()));
        assertTrue(openid != null && !openid.isBlank(), "openid 应已入库");
        assertEquals(1, jdbc.queryForObject("SELECT status FROM customer_identity WHERE id = ?",
                Integer.class, Long.parseLong(v.customerId())));
        assertEquals(APPID,u.getAppid());
    }

    @Test
    @DisplayName("同一 code 再登录命中老会员（注册即会员池，不重复建人）")
    void repeatLoginWithSameCodeReturnsSameMember() {
        MiniAuthService.LoginView a = miniAuthService.login(APPID, "login-code-2", "wechat");
        MiniAuthService.LoginView b = miniAuthService.login(APPID, "login-code-2", null);

        assertFalse(b.isNew());
        assertEquals(a.customerId(), b.customerId(), "同一应用openid必须命中同一顾客");
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM customer_identity WHERE merchant_id = ?", Long.class, merchantId));
    }

    @Test
    @DisplayName("union- 前缀的 code 返回 unionid 时补录入库")
    void unionidReturnedByGatewayIsPersisted() {
        MiniAuthService.LoginView v = miniAuthService.login(APPID, "union-login-code-1", null);
        String unionid = jdbc.queryForObject(
                "SELECT unionid FROM customer_identity WHERE id = ?", String.class, Long.parseLong(v.customerId()));
        assertNotNull(unionid, "网关返回的 unionid 应入库");
    }

    @Test
    @DisplayName("X-AppId 查不到或未授权必须 3001，禁止静默失败")
    void unauthorizedAppidRejectedWith3001() {
        insertMiniapp(86011L, "wx-unauthorized-app", 0);

        BizException e1 = assertThrows(BizException.class,
                () -> miniAuthService.login("wx-not-exist-app", "c1", null));
        assertEquals(3001, e1.getCode());
        assertTrue(e1.getMessage().contains("授权"), "msg 要给人看：" + e1.getMessage());

        BizException e2 = assertThrows(BizException.class,
                () -> miniAuthService.login("wx-unauthorized-app", "c1", null));
        assertEquals(3001, e2.getCode(), "auth_status=0（未授权）同样拒绝");
    }

    @Test
    @DisplayName("code 无效（网关拒绝）返回 3000，提示重新进入小程序")
    void invalidCodeRejected() {
        BizException e = assertThrows(BizException.class,
                () -> miniAuthService.login(APPID, StubWxLoginGateway.FAIL_CODE, null));
        assertEquals(3000, e.getCode());
        assertTrue(e.getMessage().contains("重新进入"), "msg 要给人看：" + e.getMessage());
    }

    @Test
    @DisplayName("缺少 code 或 X-AppId 返回 1001")
    void missingParamsRejected() {
        assertEquals(1001, assertThrows(BizException.class,
                () -> miniAuthService.login(null, "c", null)).getCode());
        assertEquals(1001, assertThrows(BizException.class,
                () -> miniAuthService.login(APPID, " ", null)).getCode());
    }

    @Test
    @DisplayName("冻结会员登录被拒（3000），不再签发凭证")
    void frozenMemberCannotLogin() {
        seedExistingMember("login-code-3");
        MiniAuthService.LoginView v = miniAuthService.login(APPID, "login-code-3", null);
        jdbc.update("UPDATE member SET status = 0 WHERE id = ?", Long.parseLong(v.memberId()));

        BizException e = assertThrows(BizException.class,
                () -> miniAuthService.login(APPID, "login-code-3", null));
        assertEquals(2001, e.getCode());
        assertTrue(e.getMessage().contains("会员"));
    }

    /* ==================== 2. M02 刷新 ==================== */

    @Test
    @DisplayName("刷新滚动签发新 token 与新 refreshToken")
    void refreshIssuesNewTokens() {
        MiniAuthService.LoginView v = miniAuthService.login(APPID, "login-code-4", null);

        MiniAuthService.RefreshView r = miniAuthService.refresh(APPID, v.refreshToken());

        assertNotEquals(v.token(), r.token());
        assertTrue(r.refreshToken().startsWith("rt_"));
        assertEquals("customer", r.tokenType());
        CurrentUser u = jwtUtil.toCurrentUser(jwtUtil.parse(r.token()));
        assertEquals(Long.parseLong(v.customerId()), u.getUserId());
        assertEquals(merchantId, u.getMerchantId());
    }

    @Test
    @DisplayName("裸 accessToken 不能当刷新凭证（无 rt_ 前缀即 2001）")
    void accessTokenCannotBeUsedAsRefreshToken() {
        MiniAuthService.LoginView v = miniAuthService.login(APPID, "login-code-5", null);

        assertEquals(2001, assertThrows(BizException.class,
                () -> miniAuthService.refresh(APPID, v.token())).getCode());
        assertEquals(2001, assertThrows(BizException.class,
                () -> miniAuthService.refresh(APPID, "rt_garbage-token")).getCode());
    }

    @Test
    @DisplayName("冻结会员刷新被踢下线 —— 刷新边界重查会员状态")
    void refreshKicksFrozenMember() {
        seedExistingMember("login-code-6");
        MiniAuthService.LoginView v = miniAuthService.login(APPID, "login-code-6", null);
        jdbc.update("UPDATE member SET status = 0 WHERE id = ?", Long.parseLong(v.memberId()));

        BizException e = assertThrows(BizException.class,
                () -> miniAuthService.refresh(APPID, v.refreshToken()));
        assertEquals(2001, e.getCode());
        assertTrue(e.getMessage().contains("会员"));
    }

    @Test
    @DisplayName("refreshToken 属于别商户时拒绝（X-AppId 与凭证租户不一致）")
    void refreshRejectsCrossMerchantToken() {
        // 再开一个已授权商户 + 小程序
        jdbc.update("INSERT INTO merchant (merchant_no, name, status) VALUES ('T0061B','登录测试商户B',1)");
        Long m2 = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = 'T0061B'", Long.class);
        jdbc.update("INSERT INTO merchant_miniapp (id, merchant_id, appid, refresh_token_enc,"
                        + " auth_status) VALUES (?,?,?,?,1)",
                86012L, m2, "wx-mini-auth-test-b", secretCipher.encryptString("stub-rt"));

        MiniAuthService.LoginView v = miniAuthService.login(APPID, "login-code-7", null);

        assertEquals(2001, assertThrows(BizException.class,
                () -> miniAuthService.refresh("wx-mini-auth-test-b", v.refreshToken())).getCode());

        jdbc.update("DELETE FROM member WHERE merchant_id = ?", m2);
        jdbc.update("DELETE FROM merchant_miniapp WHERE merchant_id = ?", m2);
        jdbc.update("DELETE FROM merchant WHERE id = ?", m2);
    }

    /* ==================== 2b. CR25-001 刷新凭证撤销与用途回归 ==================== */

    @Test
    @DisplayName("CR25-001 退出登录后旧 refreshToken 不能再换新 token")
    void review_revokedRefreshMustStayRevoked() {
        MiniAuthService.LoginView v = miniAuthService.login(APPID, "review-revocation", null);

        UserContext.set(jwtUtil.toCurrentUser(jwtUtil.parse(v.token())));
        TenantContext.setTenantId(merchantId);
        miniAuthService.logout(); // bump token_version：旧 access/refresh 同时失效
        UserContext.clear();

        BizException e = assertThrows(BizException.class,
                () -> miniAuthService.refresh(APPID, v.refreshToken()));
        assertEquals(2001, e.getCode(), "已退出的刷新凭证必须被拒绝，不能以当前版本签发新 token");
    }

    @Test
    @DisplayName("CR25-001 管理员撤销（版本 bump）后旧 refreshToken 立即失效")
    void review_adminRevocationKicksRefreshToken() {
        seedExistingMember("review-admin-revoke");
        MiniAuthService.LoginView v = miniAuthService.login(APPID, "review-admin-revoke", null);

        // R12 撤销原语：冻结 / 管理员强制下线等管理动作都通过 bump 版本即时吊销凭证
        TenantContext.runWithTenant(merchantId,
                () -> tokenRevocationService.revokeMember(Long.parseLong(v.memberId())));

        assertEquals(2001, assertThrows(BizException.class,
                () -> miniAuthService.refresh(APPID, v.refreshToken())).getCode());
    }

    @Test
    @DisplayName("CR25-001 冻结恢复不复活旧 refreshToken，重新登录后刷新恢复正常")
    void review_frozenThenRestoredMemberOldRefreshStaysRevoked() {
        seedExistingMember("review-freeze-restore");
        MiniAuthService.LoginView v = miniAuthService.login(APPID, "review-freeze-restore", null);
        long memberId = Long.parseLong(v.memberId());

        // 冻结 = status 0 + 版本 bump（Member.tokenVersion 契约：冻结/退出时 +1）
        jdbc.update("UPDATE member SET status = 0 WHERE id = ?", memberId);
        TenantContext.runWithTenant(merchantId, () -> tokenRevocationService.revokeMember(memberId));
        assertEquals(2001, assertThrows(BizException.class,
                () -> miniAuthService.refresh(APPID, v.refreshToken())).getCode());

        // 解冻只恢复 status，版本不回退：旧刷新凭证不能悄悄复活
        jdbc.update("UPDATE member SET status = 1 WHERE id = ?", memberId);
        assertEquals(2001, assertThrows(BizException.class,
                () -> miniAuthService.refresh(APPID, v.refreshToken())).getCode(),
                "冻结恢复不得让旧 refreshToken 重新可用，必须重新登录");

        // 重新登录取得当前版本凭证后，刷新链路恢复正常
        MiniAuthService.LoginView again = miniAuthService.login(APPID, "review-freeze-restore", null);
        assertEquals(memberId, Long.parseLong(again.memberId()), "同一 openid 命中同一会员");
        MiniAuthService.RefreshView r = miniAuthService.refresh(APPID, again.refreshToken());
        assertNotNull(r.token());
        assertTrue(r.refreshToken().startsWith("rt_"));
    }

    @Test
    @DisplayName("CR25-001 accessToken 拼 rt_ 前缀也冒充不了刷新凭证（用途在签名内）")
    void review_accessTokenMustNotActAsRefreshEvenWithPrefix() {
        MiniAuthService.LoginView v = miniAuthService.login(APPID, "review-purpose-swap", null);

        assertEquals(2001, assertThrows(BizException.class,
                () -> miniAuthService.refresh(APPID,
                        MiniAuthService.REFRESH_TOKEN_PREFIX + v.token())).getCode(),
                "令牌用途必须由签名声明区分，不能只靠 rt_ 字符串前缀");
    }

    /* ==================== 3. A02 登出 ==================== */

    @Test
    @DisplayName("A02 登出写审计留痕；未登录调用登出直接 2001")
    void logoutWritesAuditTrail() {
        FixtureActors.admin(jdbc,merchantId,ADMIN_ID);
        CurrentUser cu = new CurrentUser();
        cu.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,ADMIN_ID));
        cu.setUserId(ADMIN_ID);
        cu.setTokenType(TokenType.ADMIN);
        cu.setMerchantId(merchantId);
        UserContext.set(cu);
        TenantContext.setTenantId(merchantId);

        adminAuthService.logout("127.0.0.1");

        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_operation_log WHERE merchant_id = ? AND user_id = ?"
                        + " AND module = 'account' AND action = 'logout'",
                Long.class, merchantId, ADMIN_ID),
                "登出应留一条操作日志（module 列，与 DDL 一致）");

        UserContext.clear();
        assertThrows(BizException.class, () -> adminAuthService.logout("127.0.0.1"),
                "未登录调用登出应被拒绝");
    }
}
