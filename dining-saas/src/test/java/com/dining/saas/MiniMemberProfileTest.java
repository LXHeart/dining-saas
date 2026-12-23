package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.member.entity.GrowthFlow;
import com.dining.saas.module.member.service.GrowthService;
import com.dining.saas.module.mini.gateway.StubWxLoginGateway;
import com.dining.saas.module.mini.service.MiniMemberService;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * C 端会员档案 —— 验证四条最容易出错的：
 *
 * <ol>
 *   <li><b>账户未初始化按 0 返回</b>：M03 读路径不建账户、不报错 ——
 *       新会员一登录就 500 是最常见的低级事故；</li>
 *   <li><b>手机号明文不出库</b>：AES 入库、展示掩码、同人同号幂等不重写；</li>
 *   <li><b>有资产冲突必须拒绝</b>：手机号是归一锚点，静默合并等于把两个人的钱包缝在一起；</li>
 *   <li><b>等级口径</b>：成长值权威在 member_growth，快照在 member.level，两者别用混。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("C 端会员档案（M03–M06）")
class MiniMemberProfileTest {

    private static final String MERCHANT_NO = "T0062";
    private static final String APPID = "wx-mini-member-test";

    /** 测试里既定的雪花位段 */
    private static final long MINIAPP_ID = 86201L;
    private static final long MEMBER_A = 86101L;
    private static final long MEMBER_B = 86102L;
    private static final long GROWTH_A = 86111L;
    private static final long STORED_A = 86121L;
    private static final long POINT_A = 86131L;
    private static final long LEVEL_CFG_1 = 86141L;
    private static final long LEVEL_CFG_2 = 86142L;
    private static final long LEVEL_CFG_3 = 86143L;
    private static final long COUPON_OK = 86161L;
    private static final long COUPON_EXPIRED = 86162L;
    private static final long COUPON_USED = 86163L;
    private static final long CARD_OK = 86171L;
    private static final long CARD_PAST = 86172L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MiniMemberService miniMemberService;
    @Autowired
    private GrowthService growthService;
    @Autowired
    private SecretCipher secretCipher;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();

        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
        jdbc.update("INSERT INTO merchant (merchant_no, name, status) VALUES (?,?,1)",
                MERCHANT_NO, "会员档案测试商户");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = ?", Long.class, MERCHANT_NO);

        jdbc.update("INSERT INTO merchant_miniapp (id, merchant_id, appid, refresh_token_enc,"
                        + " auth_status, authed_at) VALUES (?,?,?,?,1,NOW(3))",
                MINIAPP_ID, merchantId, APPID, secretCipher.encryptString("stub-authorizer-rt"));

        // 会员 A：资料齐全 + 各类资产；会员 B：光杆会员（无任何账户行）
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, avatar_url, level, status)"
                        + " VALUES (?,?,?,?,?,2,1)",
                MEMBER_A, merchantId, "o-member-a", "阿栗",
                "https://thirdwx.qlogo.cn/mmopen/example/132");
        jdbc.update("INSERT INTO member (id, merchant_id, openid, level, status) VALUES (?,?,?,1,1)",
                MEMBER_B, merchantId, "o-member-b");

        jdbc.update("INSERT INTO member_growth (id, merchant_id, member_id, growth_value,"
                        + " growth_total, level, version) VALUES (?,?,?,?,?,2,0)",
                GROWTH_A, merchantId, MEMBER_A, 780, 1280);
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance,"
                        + " status) VALUES (?,?,?,?,?,1)", STORED_A, merchantId, MEMBER_A, 35600L, 1200L);
        jdbc.update("INSERT INTO point_account (id, merchant_id, member_id, balance, total_earn,"
                        + " total_used, status) VALUES (?,?,?,?,?,0,1)",
                POINT_A, merchantId, MEMBER_A, 1860L, 1860L);

        jdbc.update("INSERT INTO member_level_config (id, merchant_id, level, name, growth_threshold,"
                        + " discount_percent, point_rate, description, status) VALUES (?,?,1,'普通',0,100,100,'注册即享',1)",
                LEVEL_CFG_1, merchantId);
        jdbc.update("INSERT INTO member_level_config (id, merchant_id, level, name, growth_threshold,"
                        + " discount_percent, point_rate, icon_url, description, status)"
                        + " VALUES (?,?,2,'银卡',500,98,110,'https://cdn.example.com/level/silver.png','整单98折、1.1倍积分',1)",
                LEVEL_CFG_2, merchantId);
        jdbc.update("INSERT INTO member_level_config (id, merchant_id, level, name, growth_threshold,"
                        + " discount_percent, point_rate, description, status) VALUES (?,?,3,'金卡',2000,95,130,'整单95折',1)",
                LEVEL_CFG_3, merchantId);

        // 券：1 可用 + 1 已过期 + 1 已使用 → 可用数 1
        insertCoupon(COUPON_OK, 0, "DATE_ADD(NOW(3), INTERVAL 30 DAY)");
        insertCoupon(COUPON_EXPIRED, 0, "DATE_SUB(NOW(3), INTERVAL 1 DAY)");
        insertCoupon(COUPON_USED, 1, "DATE_ADD(NOW(3), INTERVAL 30 DAY)");

        // 付费卡：1 有效 + 1 已过期 end_at → 有效数 1
        insertCard(CARD_OK, "DATE_ADD(NOW(3), INTERVAL 30 DAY)");
        insertCard(CARD_PAST, "DATE_SUB(NOW(3), INTERVAL 1 DAY)");

        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        jdbc.update("DELETE FROM coupon_instance WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_paid_card WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_level_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM growth_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member_growth WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM point_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_account WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_miniapp WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    private void insertCoupon(long id, int status, String expireExpr) {
        jdbc.update("INSERT INTO coupon_instance (id, merchant_id, template_id, coupon_no, member_id,"
                        + " status, expire_at) VALUES (?,?,90001,?,?," + status + "," + expireExpr + ")",
                id, merchantId, "C" + id, MEMBER_A);
    }

    private void insertCard(long id, String endExpr) {
        jdbc.update("INSERT INTO member_paid_card (id, merchant_id, member_id, product_id, card_no,"
                        + " start_at, end_at, status) VALUES (?,?,?,?,?,NOW(3)," + endExpr + ",1)",
                id, merchantId, MEMBER_A, 90002L, "K" + id);
    }

    /* ==================== 1. M03 会员概览 ==================== */

    @Test
    @DisplayName("概览聚合等级/成长值/储值/积分/券/卡，口径与 DDL 注释一致")
    void profileAggregatesAssetsAndLevel() {
        MiniMemberService.ProfileView p = miniMemberService.profile(MEMBER_A);

        assertEquals(String.valueOf(MEMBER_A), p.memberId());
        assertEquals("阿栗", p.nickname());
        assertNotNull(p.avatarUrl());
        assertNull(p.phoneMasked(), "未绑手机号为 null");
        assertNull(p.birthday());

        assertEquals(2, p.level().level(), "等级优先取 member_growth 权威；本例两表均为2");
        assertEquals("银卡", p.level().name());
        assertEquals("https://cdn.example.com/level/silver.png", p.level().iconUrl());
        assertNull(p.levelExpireAt());

        assertEquals(780, p.growth().value());
        assertEquals(1280, p.growth().total());
        assertEquals(3, p.growth().nextLevel().level());
        assertEquals(2000, p.growth().nextLevel().growthThreshold());
        assertEquals(720, p.growth().nextLevel().gap(), "gap = threshold - total");

        assertEquals(35600L, p.stored().balance(), "金额一律分");
        assertEquals(1200L, p.stored().giftBalance(), "本金与赠送金分离展示");
        assertEquals(1860L, p.points());
        assertEquals(1, p.couponCount(), "可用券 = status=0 且未过期");
        assertEquals(1, p.paidCardCount(), "有效付费卡 = status=1 且未过 end_at");
    }

    @Test
    @DisplayName("账户未初始化按 0 返回，不报错也不顺手建账户")
    void profileToleratesMissingAccounts() {
        MiniMemberService.ProfileView p = miniMemberService.profile(MEMBER_B);

        assertEquals(0, p.growth().value());
        assertEquals(0, p.growth().total());
        // 1 级阈值是 0，不满足 threshold > 0，所以累计 0 的下一级是 2 级
        assertEquals(2, p.growth().nextLevel().level());
        assertEquals(500, p.growth().nextLevel().gap());
        assertEquals(0L, p.stored().balance());
        assertEquals(0L, p.stored().giftBalance());
        assertEquals(0L, p.points());
        assertEquals(0, p.couponCount());
        assertEquals(0, p.paidCardCount());

        assertEquals(0L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM stored_account WHERE member_id = ?", Long.class, MEMBER_B),
                "读路径不允许顺手建账户");
    }

    @Test
    @DisplayName("冻结会员不能查看档案（3000，msg 给人看）")
    void frozenMemberCannotViewProfile() {
        jdbc.update("UPDATE member SET status = 0 WHERE id = ?", MEMBER_B);
        BizException e = assertThrows(BizException.class,
                () -> miniMemberService.profile(MEMBER_B));
        assertEquals(3000, e.getCode());
        assertTrue(e.getMessage().contains("冻结"));
    }

    /* ==================== 2. M04 修改资料 ==================== */

    @Test
    @DisplayName("修改昵称与生日落库，未传字段不被覆盖")
    void updateProfilePersists() {
        MiniMemberService.ProfileUpdateView v =
                miniMemberService.updateProfile(MEMBER_A, "栗子不吃香菜", "1998-06-15");

        assertEquals(String.valueOf(MEMBER_A), v.memberId());
        assertEquals("栗子不吃香菜", v.nickname());
        assertEquals("1998-06-15", v.birthday());

        assertEquals("栗子不吃香菜", jdbc.queryForObject(
                "SELECT nickname FROM member WHERE id = ?", String.class, MEMBER_A));
        assertEquals(java.time.LocalDate.of(1998, 6, 15), jdbc.queryForObject(
                "SELECT birthday FROM member WHERE id = ?", java.time.LocalDate.class, MEMBER_A));

        // 只改昵称：生日保持
        miniMemberService.updateProfile(MEMBER_A, "阿栗", null);
        assertEquals(java.time.LocalDate.of(1998, 6, 15), jdbc.queryForObject(
                "SELECT birthday FROM member WHERE id = ?", java.time.LocalDate.class, MEMBER_A));
    }

    @Test
    @DisplayName("两项都空 / 昵称超长 / 生日格式非法均 1000")
    void updateProfileValidatesInput() {
        assertEquals(1000, assertThrows(BizException.class,
                () -> miniMemberService.updateProfile(MEMBER_A, null, null)).getCode());
        assertEquals(1000, assertThrows(BizException.class,
                () -> miniMemberService.updateProfile(MEMBER_A, "栗".repeat(129), null)).getCode());
        assertEquals(1000, assertThrows(BizException.class,
                () -> miniMemberService.updateProfile(MEMBER_A, null, "1998-6-15")).getCode(),
                "生日必须是严格的 yyyy-MM-dd");
        assertEquals(1000, assertThrows(BizException.class,
                () -> miniMemberService.updateProfile(MEMBER_A, null, "not-a-date")).getCode());
    }

    /* ==================== 3. M05 绑定手机号 ==================== */

    @Test
    @DisplayName("手机号 AES 入库（非明文）、掩码回显、同人同号幂等不重写")
    void bindPhoneEncryptsAndMasks() {
        MiniMemberService.BindPhoneView v =
                miniMemberService.bindPhone(MEMBER_A, null, "pc_13800006299");

        assertEquals("138****6299", v.phoneMasked());

        byte[] enc = jdbc.queryForObject("SELECT phone_enc FROM member WHERE id = ?",
                byte[].class, MEMBER_A);
        assertNotNull(enc, "密文应已入库");
        assertFalse(Arrays.equals("13800006299".getBytes(), enc), "入库必须是密文，不能是明文");
        assertTrue(enc.length > 28, "AES-GCM：12 字节 IV + 16 字节 TAG + 密文体");
        assertEquals("13800006299", secretCipher.decryptToString(enc), "服务端可解回（掩码展示用）");

        // 档案回显掩码，明文不出库
        assertEquals("138****6299", miniMemberService.profile(MEMBER_A).phoneMasked());

        // 同人同号再授权：幂等返回成功，密文不重写
        MiniMemberService.BindPhoneView again =
                miniMemberService.bindPhone(MEMBER_A, "wechat", "pc_13800006299");
        assertEquals("138****6299", again.phoneMasked());
        byte[] enc2 = jdbc.queryForObject("SELECT phone_enc FROM member WHERE id = ?",
                byte[].class, MEMBER_A);
        assertArrayEquals(enc, enc2, "幂等路径不应产生新的密文写入");
    }

    @Test
    @DisplayName("手机号已被有资产会员持有时拒绝（3000），不静默合并")
    void bindPhoneRejectsPhoneOwnedByMemberWithAssets() {
        jdbc.update("UPDATE member SET phone_enc = ? WHERE id = ?",
                secretCipher.encryptString("13900001111"), MEMBER_B);
        jdbc.update("INSERT INTO stored_account (id, merchant_id, member_id, balance, gift_balance,"
                + " status) VALUES (?,?,?,1000,0,1)", 86221L, merchantId, MEMBER_B);

        BizException e = assertThrows(BizException.class,
                () -> miniMemberService.bindPhone(MEMBER_A, null, "pc_13900001111"));
        assertEquals(3000, e.getCode());
        assertTrue(e.getMessage().contains("已被使用"), "msg 要给人看：" + e.getMessage());
        assertNull(jdbc.queryForObject("SELECT phone_enc FROM member WHERE id = ?",
                byte[].class, MEMBER_A), "被拒绝时不能落库");
    }

    @Test
    @DisplayName("持号方是无资产空档时允许绑定（挂靠合并走线下强验证）")
    void bindPhoneAllowsWhenOtherHolderHasNoAssets() {
        jdbc.update("UPDATE member SET phone_enc = ? WHERE id = ?",
                secretCipher.encryptString("13900002222"), MEMBER_B);

        MiniMemberService.BindPhoneView v =
                miniMemberService.bindPhone(MEMBER_A, null, "pc_13900002222");
        assertEquals("139****2222", v.phoneMasked());
    }

    @Test
    @DisplayName("phoneCode 缺失 1001；网关拒绝（code 失效）3000")
    void bindPhoneRejectsBadCode() {
        assertEquals(1001, assertThrows(BizException.class,
                () -> miniMemberService.bindPhone(MEMBER_A, null, " ")).getCode());
        BizException e = assertThrows(BizException.class,
                () -> miniMemberService.bindPhone(MEMBER_A, null, StubWxLoginGateway.FAIL_CODE));
        assertEquals(3000, e.getCode());
        assertTrue(e.getMessage().contains("授权已失效"));
    }

    /* ==================== 4. M06 等级规则 ==================== */

    @Test
    @DisplayName("等级列表按 level 升序，权益字段原样透出；currentLevel 以 growth 为权威")
    void levelsViewMatchesConfig() {
        MiniMemberService.LevelsView v = miniMemberService.levels(MEMBER_A);

        assertEquals(2, v.currentLevel(), "当前等级权威在 member_growth");
        assertEquals(1280, v.growthTotal());
        assertEquals(3, v.levels().size());

        MiniMemberService.LevelRuleView l1 = v.levels().get(0);
        assertEquals(1, l1.level());
        assertEquals("普通", l1.name());
        assertEquals(0, l1.growthThreshold());
        assertEquals(100, l1.discountPercent());
        assertNull(l1.iconUrl());

        MiniMemberService.LevelRuleView l2 = v.levels().get(1);
        assertEquals("银卡", l2.name());
        assertEquals(500, l2.growthThreshold());
        assertEquals(98, l2.discountPercent(), "100=不打折 95=95折");
        assertEquals(110, l2.pointRate(), "100=1倍");
        assertEquals("https://cdn.example.com/level/silver.png", l2.iconUrl());
    }

    @Test
    @DisplayName("没有成长值账户的会员：当前级回退 member.level 快照")
    void levelsFallsBackToSnapshot() {
        MiniMemberService.LevelsView v = miniMemberService.levels(MEMBER_B);
        assertEquals(1, v.currentLevel());
        assertEquals(0, v.growthTotal());
    }

    /* ==================== M06 成长值流水（growth-flow 端点的服务契约） ==================== */

    @Test
    @DisplayName("成长值流水按 id 倒序、limit 截断且下限钳到 1；光杆会员返回空列表")
    void growthFlowOrderedLimitedAndSafeForEmpty() {
        for (int i = 0; i < 3; i++) {
            jdbc.update("INSERT INTO growth_flow (id, merchant_id, member_id, biz_no, biz_type,"
                            + " growth, before_value, after_value, idempotent_key, remark)"
                            + " VALUES (?,?,?,?,1,10,?,?,?,?)",
                    86181L + i, merchantId, MEMBER_A, "O-GF-TEST-" + i,
                    i * 10, i * 10 + 10, "GROWTH:TEST:" + (86181L + i), "测试流水");
        }

        List<GrowthFlow> two = growthService.flow(MEMBER_A, 2);
        assertEquals(2, two.size(), "limit 生效");
        assertEquals(86183L, two.get(0).getId(), "最新流水在前");
        assertEquals("测试流水", two.get(0).getRemark());

        assertEquals(1, growthService.flow(MEMBER_A, 0).size(), "limit 下限钳到 1");
        assertEquals(3, growthService.flow(MEMBER_A, 200).size());
        assertTrue(growthService.flow(MEMBER_B, 20).isEmpty(), "无流水的会员不报错");
    }
}
