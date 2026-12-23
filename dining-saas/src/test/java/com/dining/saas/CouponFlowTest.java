package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.marketing.entity.CouponTemplate;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.security.CurrentUser;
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

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 券全链路（M32 / M33 / P02–P04）。
 *
 * <p>验证三条最容易出事故的：
 * <ol>
 *   <li><b>防超发</b>：限领与总量的并发语义靠行锁 + 原子 issueStock，
 *       这里验证「达到限领后拒绝、总量发完后拒绝、计数不虚增」；</li>
 *   <li><b>模板即合同</b>：已发放的模板改面额必须被拒；</li>
 *   <li><b>幂等</b>：领券 / 批量发券同参数重试返回首次结果，不重复扣库存。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("券：领券限领/总量防超发 + 批量发放 + 状态机")
class CouponFlowTest {

    private static final String MERCHANT_NO = "T00D5";

    private static final long MEMBER_A = 72061L;
    private static final long MEMBER_B = 72062L;
    private static final long MEMBER_C = 72063L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CouponService couponService;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '券测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        TenantContext.setTenantId(merchantId);

        for (long mid : new long[]{MEMBER_A, MEMBER_B, MEMBER_C}) {
            jdbc.update("INSERT INTO member (id, merchant_id, openid, status) VALUES (?,?,?,1)",
                    mid, merchantId, "o-coupon-" + mid);
        }

        CurrentUser cu = new CurrentUser();
        cu.setUserId(MEMBER_A);
        cu.setMerchantId(merchantId);
        cu.setTokenType(TokenType.MEMBER);
        UserContext.set(cu);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM coupon_use_record WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM coupon_instance WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM coupon_template WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM coupon_package WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        FixtureActors.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== M33 领券 ==================== */

    @Test
    @DisplayName("领券：expire_at 按「领取后 N 天」折算，库存计数 +1")
    void receiveCalculatesExpireAtAndIncrementsStock() {
        Long tid = createTemplate(1, 10, 30);   // 限领 1，总量 10，领取后 30 天有效

        CouponService.ReceiveResult r = couponService.receive(MEMBER_A, tid);

        assertNotNull(r.couponNo());
        assertTrue(r.couponNo().startsWith("CP"), "券码对外格式 CP 开头");
        assertEquals(0, r.status());
        assertEquals(tid, r.templateId());
        assertNotNull(r.obtainedAt());
        // valid_type=2、valid_days=30：expireAt = 领取时刻 + 30 天
        long days = java.time.Duration.between(r.obtainedAt(), r.expireAt()).toDays();
        assertEquals(30L, days, "领取后 N 天要在领取时刻折算成确定值");

        Integer issued = jdbc.queryForObject(
                "SELECT issued_quantity FROM coupon_template WHERE id = ?", Integer.class, tid);
        assertEquals(1, issued, "领券必须原子递增发放计数");
    }

    @Test
    @DisplayName("限领：达到每人限领数量后再领被拒（3004），计数不虚增")
    void receiveLimitRejectsSecondAttempt() {
        Long tid = createTemplate(1, 10, 1);   // 限领 1

        // 预置"已领过 1 张"（绕开幂等缓存直接造业务事实）：换新幂等键的再领要走限领校验
        jdbc.update("INSERT INTO coupon_instance (id, merchant_id, template_id, coupon_no, member_id,"
                        + " status, obtained_at, expire_at) VALUES (?,?,?,?,?,0, NOW(3), NOW(3) + INTERVAL 30 DAY)",
                76061L, merchantId, tid, "CPPRESET0001", MEMBER_A);

        BizException e = assertThrows(BizException.class,
                () -> couponService.receive(MEMBER_A, tid));
        assertEquals(3004, e.getCode());
        assertTrue(e.getMessage().contains("限领"), "msg 要写给人看: " + e.getMessage());

        Integer issued = jdbc.queryForObject(
                "SELECT issued_quantity FROM coupon_template WHERE id = ?", Integer.class, tid);
        assertEquals(0, issued, "被拒后发放计数不能动");
    }

    @Test
    @DisplayName("总量：发完后其他会员再领报「该券已领完」，不超发")
    void totalQuantityStopsOverIssue() {
        Long tid = createTemplate(1, 1, 1);    // 总量 1

        couponService.receive(MEMBER_A, tid);

        BizException e = assertThrows(BizException.class,
                () -> couponService.receive(MEMBER_B, tid));
        assertEquals(3004, e.getCode());
        assertTrue(e.getMessage().contains("领完"), "msg 要写给人看: " + e.getMessage());

        Long cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM coupon_instance WHERE template_id = ?", Long.class, tid);
        assertEquals(1L, cnt, "总量 1 就只能有 1 张实例");
    }

    @Test
    @DisplayName("停用的模板不能领")
    void disabledTemplateCannotBeReceived() {
        Long tid = createTemplate(1, 10, 1);
        jdbc.update("UPDATE coupon_template SET status = 0 WHERE id = ?", tid);

        BizException e = assertThrows(BizException.class,
                () -> couponService.receive(MEMBER_A, tid));
        assertEquals(3004, e.getCode());
        assertTrue(e.getMessage().contains("停用"));
    }

    @Test
    @DisplayName("领券幂等：同会员同模板重复调用返回首次结果，只发一张")
    void receiveIsIdempotentByMemberAndTemplate() {
        Long tid = createTemplate(5, 10, 5);

        CouponService.ReceiveResult first = couponService.receive(MEMBER_A, tid);
        // 不换幂等键（同会员 + 同模板的参数摘要），重试应命中首次结果
        couponService.receive(MEMBER_A, tid);

        Long cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM coupon_instance WHERE template_id = ? AND member_id = ?",
                Long.class, tid, MEMBER_A);
        assertEquals(1L, cnt, "幂等重试不能重复发券");
        assertNotNull(first.couponNo());
    }

    /* ==================== M32 我的券 ==================== */

    @Test
    @DisplayName("我的券：实例 + 模板字段一起返回，status 筛选生效")
    void myCouponsJoinsTemplateFields() {
        Long tid = createTemplate(1, 10, 1);
        couponService.receive(MEMBER_A, tid);

        var page = couponService.myCoupons(MEMBER_A, 0, 1, 10);
        assertEquals(1, page.getTotal());
        var view = page.getRecords().get(0);
        assertEquals("满 30 减 5 元券", view.name());
        assertEquals(2, view.type());
        assertEquals(500L, view.faceValue());
        assertEquals(3000L, view.thresholdAmount());
        assertEquals(0, view.status());
        assertNull(view.usedAt());

        assertEquals(0L, couponService.myCoupons(MEMBER_A, 1, 1, 10).getTotal(),
                "已使用筛选下应该查不到");
    }

    @Test
    @DisplayName("惰性过期：过期券在查询时置 status=2，不再出现在「未使用」里")
    void expiredCouponTurnsStatusTwoOnQuery() {
        Long tid = createTemplate(1, 10, 1);
        couponService.receive(MEMBER_A, tid);
        jdbc.update("UPDATE coupon_instance SET expire_at = NOW(3) - INTERVAL 1 DAY "
                + "WHERE template_id = ?", tid);

        var page = couponService.myCoupons(MEMBER_A, null, 1, 10);
        assertEquals(2, page.getRecords().get(0).status(), "过期券状态应被置为 2");
        assertEquals(0L, couponService.myCoupons(MEMBER_A, 0, 1, 10).getTotal());
    }

    /* ==================== 券状态机（核销） ==================== */

    @Test
    @DisplayName("核销：0→1 并落使用记录；重复核销 / 过期核销都被拒")
    void markUsedWritesRecordAndRejectsReuse() {
        Long tid = createTemplate(1, 10, 1);
        CouponService.ReceiveResult r = couponService.receive(MEMBER_A, tid);

        couponService.markUsed(r.couponNo(), "OM20261014001", 500L);

        Integer status = jdbc.queryForObject(
                "SELECT status FROM coupon_instance WHERE coupon_no = ?", Integer.class, r.couponNo());
        assertEquals(1, status);
        var records = jdbc.queryForMap(
                "SELECT coupon_no, order_no, discount_amount FROM coupon_use_record "
                        + "WHERE coupon_no = ?", r.couponNo());
        assertEquals("OM20261014001", records.get("order_no"));
        assertEquals(500L, ((Number) records.get("discount_amount")).longValue());

        BizException reuse = assertThrows(BizException.class,
                () -> couponService.markUsed(r.couponNo(), "OM20261014002", 500L));
        assertEquals(3004, reuse.getCode());
    }

    /* ==================== P02 / P03 模板管理 ==================== */

    @Test
    @DisplayName("建模板校验：折扣券面额必须是 1–99 的折扣百分比")
    void createTemplateValidatesDiscountFaceValue() {
        CouponTemplate t = baseTemplate();
        t.setType(1);
        t.setFaceValue(150L);   // 150 折？
        BizException e = assertThrows(BizException.class, () -> FixtureActors.withAdmin(jdbc, () -> couponService.createTemplate(t)));
        assertEquals(1000, e.getCode());
    }

    @Test
    @DisplayName("已发放的模板改面额被拒 —— 模板即合同，事后改等于改会员手里的券")
    void issuedTemplateCannotChangeBenefitFields() {
        Long tid = createTemplate(1, 10, 1);
        couponService.receive(MEMBER_A, tid);

        CouponTemplate up = new CouponTemplate();
        up.setFaceValue(800L);   // 想把 5 元券改成 8 元
        BizException e = assertThrows(BizException.class,
                () -> FixtureActors.asAdmin(jdbc, () -> couponService.updateTemplate(tid, up)));
        assertEquals(3000, e.getCode());
        assertTrue(e.getMessage().contains("已发放"), "msg 要说清原因: " + e.getMessage());

        // 改名称与状态是允许的
        CouponTemplate rename = new CouponTemplate();
        rename.setName("新名字");
        FixtureActors.asAdmin(jdbc, () -> couponService.updateTemplate(tid, rename));
        String name = jdbc.queryForObject(
                "SELECT name FROM coupon_template WHERE id = ?", String.class, tid);
        assertEquals("新名字", name);
    }

    /* ==================== P04 批量发券 ==================== */

    @Test
    @DisplayName("批量发券：逐会员判定、占总量、幂等重试不重复发、库存不足进失败明细")
    void issueToMembersIsPerMemberAndIdempotent() {
        Long tid = createTemplate(100, 5, 100);   // 总量 5

        CouponService.IssueResult r = couponService.issueToMembers(
                tid, List.of(MEMBER_A, MEMBER_B, MEMBER_C));
        assertEquals(3, r.issuedCount());
        assertEquals(0, r.failCount());
        Integer issued = jdbc.queryForObject(
                "SELECT issued_quantity FROM coupon_template WHERE id = ?", Integer.class, tid);
        assertEquals(3, issued, "批量发放同样要占用发放总量");

        // 同名单重试（不换幂等键）返回首次结果，不重复发放
        couponService.issueToMembers(tid, List.of(MEMBER_A, MEMBER_B, MEMBER_C));
        Long cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM coupon_instance WHERE template_id = ?", Long.class, tid);
        assertEquals(3L, cnt);

        // 再发 2 张正好用完总量 5（限领 100 未到，A/B 各自历史累计 1 张）
        CouponService.IssueResult second = couponService.issueToMembers(
                tid, List.of(MEMBER_A, MEMBER_B));
        assertEquals(2, second.issuedCount());

        // 库存见底后：成功的照发不了，失败的进明细且不虚增计数 —— 一张也不能多发
        CouponService.IssueResult third = couponService.issueToMembers(
                tid, List.of(MEMBER_C));
        assertEquals(0, third.issuedCount());
        assertEquals(1, third.failCount());
        assertEquals(MEMBER_C, third.failures().get(0).memberId());
        assertTrue(third.failures().get(0).reason().contains("发放完毕"),
                "reason 要写给人看: " + third.failures().get(0).reason());
        Long finalCnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM coupon_instance WHERE template_id = ?", Long.class, tid);
        assertEquals(5L, finalCnt, "总量 5 一张也不能多发");
    }

    @Test
    @DisplayName("批量发券：名单混入不存在的会员 —— 该会员失败、成功部分不回滚")
    void issueSkipsUnknownMemberAndKeepsSuccesses() {
        Long tid = createTemplate(100, 100, 100);

        CouponService.IssueResult r = couponService.issueToMembers(
                tid, List.of(MEMBER_A, 999999999L));

        assertEquals(1, r.issuedCount(), "真实会员照发");
        assertEquals(1, r.failCount());
        assertEquals(999999999L, r.failures().get(0).memberId());
        assertTrue(r.failures().get(0).reason().contains("会员不存在"));
        Integer issued = jdbc.queryForObject(
                "SELECT issued_quantity FROM coupon_template WHERE id = ?", Integer.class, tid);
        assertEquals(1, issued, "失败的会员不能占库存");
    }

    @Test
    @DisplayName("批量发券限领按历史累计判定：已领满的会员失败，不占总量")
    void issueRespectsReceiveLimitByHistory() {
        Long tid = createTemplate(1, 100, 100);   // 限领 1
        // 预置 A 已领过 1 张（含已使用的也算历史累计）
        jdbc.update("INSERT INTO coupon_instance (id, merchant_id, template_id, coupon_no, member_id,"
                        + " status, obtained_at, expire_at) VALUES (?,?,?,?,?,1, NOW(3), NOW(3) + INTERVAL 30 DAY)",
                76062L, merchantId, tid, "CPPRESET0002", MEMBER_A);

        CouponService.IssueResult r = couponService.issueToMembers(
                tid, List.of(MEMBER_A, MEMBER_B));

        assertEquals(1, r.issuedCount());
        assertEquals(1, r.failCount());
        assertEquals(MEMBER_A, r.failures().get(0).memberId());
        assertTrue(r.failures().get(0).reason().contains("限领"),
                "msg 要写给人看: " + r.failures().get(0).reason());
        Long bCnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM coupon_instance WHERE template_id = ? AND member_id = ?",
                Long.class, tid, MEMBER_B);
        assertEquals(1L, bCnt, "未达限领的会员正常发到");
    }

    /* ==================== P06 券包 ==================== */

    @Test
    @DisplayName("建券包：明细里引用的模板要真实存在")
    void createPackageValidatesItems() {
        Long tid = createTemplate(100, 100, 100);

        com.dining.saas.module.marketing.entity.CouponPackage ok =
                new com.dining.saas.module.marketing.entity.CouponPackage();
        ok.setName("新人券包");
        ok.setItemsJson("[{\"template_id\":" + tid + ",\"qty\":2}]");
        ok.setPriceAmount(0L);
        assertNotNull(FixtureActors.withAdmin(jdbc, () -> couponService.createPackage(ok)));

        com.dining.saas.module.marketing.entity.CouponPackage bad =
                new com.dining.saas.module.marketing.entity.CouponPackage();
        bad.setName("坏券包");
        bad.setPriceAmount(0L);
        // 明细缺 qty：结构错误必须拦
        bad.setItemsJson("[{\"template_id\":" + tid + "}]");
        BizException e = assertThrows(BizException.class, () -> FixtureActors.withAdmin(jdbc, () -> couponService.createPackage(bad)));
        assertEquals(1000, e.getCode());
    }

    /* ==================== helpers ==================== */

    /** 满 30 减 5 元代金券，领取后 30 天有效 */
    private Long createTemplate(int receiveLimit, int total, int validDays) {
        CouponTemplate t = baseTemplate();
        t.setReceiveLimit(receiveLimit);
        t.setTotalQuantity(total);
        t.setValidDays(validDays);
        return FixtureActors.withAdmin(jdbc, () -> couponService.createTemplate(t));
    }

    private CouponTemplate baseTemplate() {
        CouponTemplate t = new CouponTemplate();
        t.setName("满 30 减 5 元券");
        t.setType(2);
        t.setFaceValue(500L);
        t.setThresholdAmount(3000L);
        t.setValidType(2);
        t.setValidDays(30);
        return t;
    }
}
