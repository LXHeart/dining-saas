package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.platform.entity.SaasPackage;
import com.dining.saas.module.platform.service.PlatformBillingService;
import com.dining.saas.module.platform.service.PlatformMerchantService;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 历史平台账单：旧出账已关闭；原金额、唯一约束、标记收款及审计保持。
 * 旧金额均摊测试已随IF011-B退役，原件归档history/entitlement-b3-before-001。
 * 旧背景（不再代表当前出账可用）：
 *
 * <ol>
 *   <li><b>按月出账幂等</b>：同月重复请求命中 @Idempotent 返回首次结果；
 *       幂等记录失效（过期/被清）后重跑也只会 skip，不会出第二张 ——
 *       {@code uk_merchant_month} 是最后一道防线；</li>
 *   <li><b>金额正确</b>：年费按计费周期均摊（basic 198000/12 = 16500 分）；</li>
 *   <li><b>收款只改状态不改金额</b>，重复/已取消的标记被拒绝；</li>
 *   <li><b>出账与收款强制留痕</b>（module=bill）。</li>
 * </ol>
 *
 * <p>查询统一走 JdbcTemplate（与 GuardTest / PlatformAdminTest 同风格）：
 * platform_bill 不在租户拦截器白名单里，Mapper 直查会因无租户上下文抛 3001。
 */
@SpringBootTest
@DisplayName("平台账单（按月出账幂等 / 标记收款 / 留痕）")
class PlatformBillingFlowTest {

    private static final long PLATFORM_USER_ID = 90002L;
    /** 远期账期：只属于本用例，收尾按账期整体清理，不污染共享测试库 */
    private static final String MONTH = "2030-01";

    @Autowired com.dining.saas.module.merchant.service.OpeningCoverageEntryGate openingGate;
    com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch openingLaunch;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformBillingService billingService;
    @Autowired
    private PlatformMerchantService merchantService;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private Merchant merchant;

    @BeforeEach
    void setUp() {
        TenantContext.clear();        openingLaunch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attach(openingGate,jdbc);

        UserContext.clear();

        // platform_bill 是 D11 新增表：共享测试库可能还没执行增量 DDL，先确保表存在
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS platform_bill (
                  id           BIGINT      NOT NULL COMMENT '雪花ID',
                  bill_no      VARCHAR(32) NOT NULL,
                  merchant_id  BIGINT      NOT NULL,
                  bill_month   CHAR(7)     NOT NULL,
                  package_code VARCHAR(32) NOT NULL,
                  amount       BIGINT      NOT NULL,
                  status       TINYINT     NOT NULL DEFAULT 0,
                  paid_at      DATETIME(3)          DEFAULT NULL,
                  paid_by      BIGINT               DEFAULT NULL,
                  remark       VARCHAR(500)         DEFAULT NULL,
                  created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
                  updated_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                    ON UPDATE CURRENT_TIMESTAMP(3),
                  PRIMARY KEY (id),
                  UNIQUE KEY uk_bill_no (bill_no),
                  UNIQUE KEY uk_merchant_month (merchant_id, bill_month),
                  KEY idx_month (bill_month),
                  KEY idx_status (status)
                ) ENGINE=InnoDB COMMENT='平台账单（B2B 服务费应收，线下收款后标记）'
                """);
        // 幂等记录按用例隔离（业务侧保留 72 小时，测试里每次重来）
        
        // 上一轮异常退出可能留下的远期账期数据
        jdbc.execute("DELETE FROM platform_bill WHERE merchant_id IN (SELECT id FROM merchant WHERE name LIKE '账单测试商户%')");

        jdbc.update("DELETE FROM platform_user_role WHERE user_id = ?", PLATFORM_USER_ID);
        jdbc.update("DELETE FROM platform_user WHERE id = ?", PLATFORM_USER_ID);
        jdbc.update("INSERT INTO platform_user (id, username, password_hash, real_name, status)"
                        + " VALUES (?,?,?,?,1)",
                PLATFORM_USER_ID, "billop", encoder.encode("Bill@12345"), "账单运营");
        jdbc.update("INSERT INTO platform_user_role (id, user_id, role_id) VALUES (?,?,1)",
                91002L, PLATFORM_USER_ID);

        CurrentUser cu = new CurrentUser();
        cu.setUserId(PLATFORM_USER_ID);
        cu.setTokenType(TokenType.PLATFORM);
        cu.setTokenVersion(0);cu.setSuperAdmin(true);
        UserContext.set(cu);

        // onboard 建出来的商户 status=2（待开通）不在出账范围，置为在营
        merchant = merchantService.onboard(new PlatformMerchantService.OnboardRequest(
                "账单测试商户A", "A店", "张三", "admin", "Admin@12345", "basic", null, "DRAFT_ONLY"), "127.0.0.1");
        jdbc.update("UPDATE merchant SET status = 1 WHERE id = ?", merchant.getId());
    }

    @AfterEach
    void tearDown() {
        if(openingLaunch!=null){openingLaunch.close();openingLaunch=null;}
        // 按账期整体清理：generate 会对库里全部在营商户出账，不能只清自己的商户
        jdbc.execute("DELETE FROM platform_bill WHERE merchant_id IN (SELECT id FROM merchant WHERE name LIKE '账单测试商户%')");
        
        jdbc.update("DELETE FROM platform_operation_log WHERE user_id = ?", PLATFORM_USER_ID);
        for(String t:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE() AND column_name='merchant_id'",String.class))
            jdbc.update("DELETE FROM `"+t+"` WHERE merchant_id IN (SELECT id FROM merchant WHERE name LIKE '账单测试商户%')");
        jdbc.execute("DELETE FROM merchant WHERE name LIKE '账单测试商户%'");

        jdbc.update("DELETE FROM platform_user_role WHERE user_id = ?", PLATFORM_USER_ID);
        jdbc.update("DELETE FROM platform_user WHERE id = ?", PLATFORM_USER_ID);
        UserContext.clear();
        TenantContext.clear();
    }

    @Test
    @DisplayName("旧自动出账关闭，新请求不得创建账单或成功日志")
    void generateIsUnavailable() {
        assertEquals(3013,assertThrows(BizException.class,()->billingService.generate(MONTH,"127.0.0.1")).getCode());
        assertEquals(0,countBillsOf(merchant.getId(),MONTH));assertFalse(logExists("generate"));
    }

    @Test
    @DisplayName("历史账单保留按商户账期唯一约束")
    void uniqueKeyRejectsDuplicateInsert() {
        seedHistoricalBill();assertThrows(DuplicateKeyException.class,()->jdbc.update("INSERT INTO platform_bill(id,bill_no,merchant_id,bill_month,package_code,amount,status) VALUES(999999,'BTESTDUP',?,?, 'basic',16500,0)",merchant.getId(),MONTH));
    }

    /* ==================== PB03 标记收款 ==================== */

    @Test
    @DisplayName("标记收款只改状态与收款人，金额不动，且强制留痕")
    void markPaidChangesStatusOnly() {
        seedHistoricalBill();
        Long billId = billIdOf(merchant.getId(), MONTH);
        long amountBefore = ((Number) billRow(merchant.getId(), MONTH).get("amount")).longValue();

        billingService.markPaid(billId, "对公转账到账", "127.0.0.1");

        Map<String, Object> row = billRow(merchant.getId(), MONTH);
        assertEquals(1, ((Number) row.get("status")).intValue(), "应变为已收款");
        assertNotNull(row.get("paid_at"), "收款时间必须记录");
        assertEquals(PLATFORM_USER_ID, ((Number) row.get("paid_by")).longValue(),
                "收款操作人必须记录");
        assertEquals(amountBefore, ((Number) row.get("amount")).longValue(),
                "收款绝不能改金额 —— 那是改账");
        assertTrue(logExists("paid"), "标记收款必须留痕");
    }

    @Test
    @DisplayName("同意图重试读取原结果，不同意图拒绝且不重复审计")
    void sameMarkPaidIntentRecovers() {
        seedHistoricalBill();
        Long billId = billIdOf(merchant.getId(), MONTH);
        var first = billingService.markPaid(billId, null, "127.0.0.1");
        var retry = billingService.markPaid(billId, null, "127.0.0.2");
        assertEquals(first.getPaidAt(), retry.getPaidAt());
        assertEquals(first.getAmount(), retry.getAmount());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log WHERE module='bill' AND action='paid' AND target_id=?", Integer.class, billId));
        assertThrows(BizException.class, () -> billingService.markPaid(billId, "不同备注", "127.0.0.1"));
    }

    @Test
    @DisplayName("已取消的账单不能标记收款")
    void cancelledBillCannotBePaid() {
        seedHistoricalBill();
        Long billId = billIdOf(merchant.getId(), MONTH);
        jdbc.update("UPDATE platform_bill SET status = 2 WHERE id = ?", billId);

        BizException e = assertThrows(BizException.class,
                () -> billingService.markPaid(billId, null, "127.0.0.1"));
        assertTrue(e.getMessage().contains("取消"), "实际=" + e.getMessage());
    }

    /* ==================== helpers（JdbcTemplate 直查，不走租户拦截器） ==================== */

    private void seedHistoricalBill() {
        jdbc.update("INSERT INTO platform_bill(id,bill_no,merchant_id,bill_month,package_code,amount,status) VALUES(?,?,?,?,'basic',16500,0)",merchant.getId()+200,"LOCAL-HIST-"+merchant.getId(),merchant.getId(),MONTH);
    }

    private Map<String, Object> billRow(Long merchantId, String month) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM platform_bill WHERE merchant_id = ? AND bill_month = ?",
                merchantId, month);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Long billIdOf(Long merchantId, String month) {
        return ((Number) billRow(merchantId, month).get("id")).longValue();
    }

    private long countBills(String month) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM platform_bill WHERE bill_month = ?",
                Long.class, month);
    }

    private long countBillsOf(Long merchantId, String month) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM platform_bill WHERE merchant_id = ? AND bill_month = ?",
                Long.class, merchantId, month);
    }

    private boolean logExists(String action) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log"
                        + " WHERE user_id = ? AND module = 'bill' AND action = ?",
                Integer.class, PLATFORM_USER_ID, action);
        return n != null && n > 0;
    }
}
