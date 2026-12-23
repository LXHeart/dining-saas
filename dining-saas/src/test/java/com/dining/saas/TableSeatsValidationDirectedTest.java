package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.entity.TableArea;
import com.dining.saas.module.table.service.TableConfigService;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

/**
 * E2E-BUG-OPEN-03 / D-FIX-04a 定向电池（3407 兼容）：
 * 建桌/改桌 seats 显式非正整数（-1 / 0）→ 1001 校验族 + DB 零写入（AD-15 写前写后计数对照）。
 *
 * <p><b>为什么直驱 work 方法</b>：桌台写链整流经 {@code OpeningTableWriterTx.execute}，
 * 其 entry 依赖 coverage 会话，而会话信任校验把 DB 目标硬钉在 3418 lane
 * （{@code OpeningLocalBootstrapProtocol#target} 的 {@code check(v.port()==3418)}）——
 * 3407 上整个 writer 门控族（含 TableFlowTest / DishShopConfigFlowTest 全腿）结构性不可执行，
 * 属环境族红而非产品红。本类按既有测试树的内部驱动模式（{@code OpeningCreationSyntheticLaunch}
 * 同款 {@code ReflectionTestUtils} 反射内省）直达本次修复的两个 work 方法：
 * 拒绝腿在 {@code requireArea} / 查重 / {@code beforeMutation} / 任何 DML 之前抛出，
 * 故可用真实 DB 做零写入对照。
 *
 * <p><b>正向腿落位</b>：null 缺省→4 / 正整数正常 / 改桌 null 不改列 —— 走
 * {@code DishShopConfigFlowTest#seatsExplicitNonPositiveRejected}（coverage lane 绿态运行，
 * QA 统一栈回归承接）；本类不重复断言正向写入语义。
 *
 * <p>JSON 绑定探针腿（"abc" / 2.5）只核实既有绑定行为并留证，不扩面改框架。
 */
@SpringBootTest
@DisplayName("S07/S08 座位数校验定向（E2E-BUG-OPEN-03）：显式非正整数 1001+零写入（3407 电池）")
class TableSeatsValidationDirectedTest {

    private static final String MERCHANT_NO = "OPEN03";
    private static final long SHOP = 76101L;
    private static final long OPERATOR = 76201L;
    private static final long AREA_ID = 76111L;
    private static final long TABLE_ID = 76110L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TableConfigService tableConfigService;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM dining_table WHERE shop_id = ?", SHOP);
        jdbc.update("DELETE FROM table_area WHERE shop_id = ?", SHOP);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
        jdbc.update("INSERT INTO merchant (merchant_no, name, status) VALUES (?, '座位校验定向商户', 1)", MERCHANT_NO);
        merchantId = jdbc.queryForObject("SELECT id FROM merchant WHERE merchant_no = ?", Long.class, MERCHANT_NO);
        jdbc.update("INSERT INTO shop (id, merchant_id, name, type, business_status, status)"
                + " VALUES (?,?,?,1,1,1)", SHOP, merchantId, "座位校验定向门店");
        FixtureActors.admin(jdbc, merchantId, OPERATOR);
    }

    @AfterEach
    void tearDown() {
        FixtureActors.cleanup(jdbc, merchantId);
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE shop_id = ?", SHOP);
        jdbc.update("DELETE FROM table_area WHERE shop_id = ?", SHOP);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    @Test
    @DisplayName("建桌：seats=-1 / 0 → 1001「座位数必须为正整数」，写前写后行数不变（零写入）")
    void createRejectsExplicitNonPositiveSeatsWithZeroWrite() {
        long rowsBefore = tableRows();
        BizException neg = assertThrows(BizException.class,
                () -> invokeCreateWork(tableInput("NEG-01", -1)), "显式负座位数必须 1001，不得静默取默认 4");
        assertEquals(1001, neg.getCode());
        assertTrue(neg.getMessage().contains("座位数"), "拒绝文案点名座位数：" + neg.getMessage());

        BizException zero = assertThrows(BizException.class,
                () -> invokeCreateWork(tableInput("NEG-02", 0)), "显式 0 座位必须 1001");
        assertEquals(1001, zero.getCode());
        assertTrue(zero.getMessage().contains("座位数"), "拒绝文案点名座位数：" + zero.getMessage());

        assertEquals(rowsBefore, tableRows(), "显式非正整数建桌被拒时 DB 零写入");
    }

    @Test
    @DisplayName("改桌：seats=-1 → 1001，落库值与行数均不变（不透传非正值）")
    void updateRejectsExplicitNonPositiveSeatsWithZeroWrite() {
        jdbc.update("INSERT INTO table_area(id,merchant_id,shop_id,name,sort,status) VALUES(?,?,?,'定向大厅',0,1)",
                AREA_ID, merchantId, SHOP);
        jdbc.update("INSERT INTO dining_table(id,merchant_id,shop_id,area_id,table_no,seats,qr_token,status)"
                        + " VALUES(?,?,?,?,?,?,'OPEN03-TOKEN',0)",
                TABLE_ID, merchantId, SHOP, AREA_ID, "NEG-EXIST", 6);
        long rowsBefore = tableRows();

        DiningTable input = new DiningTable();
        input.setSeats(-1);
        BizException e = assertThrows(BizException.class,
                () -> invokeUpdateWork(TABLE_ID, input),
                "显式非正座位数改桌必须 1001，不得透传落库");
        assertEquals(1001, e.getCode());
        assertTrue(e.getMessage().contains("座位数"), "拒绝文案点名座位数：" + e.getMessage());

        assertEquals(Integer.valueOf(6),
                jdbc.queryForObject("SELECT seats FROM dining_table WHERE id = ?", Integer.class, TABLE_ID),
                "拒绝改桌不透传非正值落库");
        assertEquals(rowsBefore, tableRows(), "拒绝改桌 DB 零写入");
    }

    @Test
    @DisplayName("seats 字段级严格绑定（补充批第 2 腿）：2.5 拒绝不再截断；\"abc\" 同形态；整数/数字字符串/null/缺省不回归")
    void jsonBindingBehaviorProbe() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        long rowsBefore = tableRows();
        // 2.5：字段级严格绑定拒绝（修前 Jackson 默认 ACCEPT_FLOAT_AS_INT 静默截断为 2）
        var floatRejected = assertThrows(com.fasterxml.jackson.databind.exc.InvalidFormatException.class,
                () -> mapper.readValue("{\"shopId\":201,\"tableNo\":\"X\",\"seats\":2.5}", DiningTable.class),
                "JSON 浮点座位数必须绑定失败，不得静默截断落库");
        assertTrue(String.valueOf(floatRejected.getMessage()).contains("座位数"),
                "拒绝文案点名座位数：" + floatRejected.getMessage());
        // "abc"：字符串非法同形态绑定失败（HTTP 层由全局处理器 HttpMessageNotReadableException → 1000 承接）
        assertThrows(com.fasterxml.jackson.databind.exc.InvalidFormatException.class,
                () -> mapper.readValue("{\"shopId\":201,\"tableNo\":\"X\",\"seats\":\"abc\"}", DiningTable.class),
                "字符串座位数绑定失败形态不变");
        // 正常绑定不回归：整数数字 / 数字字符串（默认强转语义保留）
        assertEquals(Integer.valueOf(6),
                mapper.readValue("{\"shopId\":201,\"tableNo\":\"X\",\"seats\":6}", DiningTable.class).getSeats());
        assertEquals(Integer.valueOf(7),
                mapper.readValue("{\"shopId\":201,\"tableNo\":\"X\",\"seats\":\"7\"}", DiningTable.class).getSeats());
        // 缺省 / 显式 null 不受影响
        assertNull(mapper.readValue("{\"shopId\":201,\"tableNo\":\"X\"}", DiningTable.class).getSeats());
        assertNull(mapper.readValue("{\"shopId\":201,\"tableNo\":\"X\",\"seats\":null}", DiningTable.class).getSeats());
        // 绑定层拒绝先于任何业务/DB 代码 → 零写入
        assertEquals(rowsBefore, tableRows(), "绑定失败腿 DB 零写入");
    }

    /* ==================== helpers ==================== */

    /** 直驱被修私有 work 方法（拒绝腿在任何 DML 之前抛出，见类注释）。
     *  work 方法首行 {@code scopes.requireWrite} 要求活动 READ_COMMITTED 短事务（真实链路由
     *  writer 事务包裹，OpeningWriterW1cLegacyTest 同款事务边界），拒绝异常传出即回滚，零写入不受影响。 */
    private void invokeCreateWork(DiningTable input) {
        org.springframework.transaction.support.TransactionTemplate tx = txTemplate();
        tx.executeWithoutResult(status -> ReflectionTestUtils.invokeMethod(tableConfigService, "createTableWork", input));
    }

    private void invokeUpdateWork(long id, DiningTable input) {
        org.springframework.transaction.support.TransactionTemplate tx = txTemplate();
        tx.executeWithoutResult(status -> ReflectionTestUtils.invokeMethod(tableConfigService, "updateTableWork", id, input));
    }

    private org.springframework.transaction.support.TransactionTemplate txTemplate() {
        var tx = new org.springframework.transaction.support.TransactionTemplate(fixtureTransactions);
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx;
    }

    private DiningTable tableInput(String tableNo, Integer seats) {
        DiningTable t = new DiningTable();
        t.setShopId(SHOP);
        t.setTableNo(tableNo);
        t.setSeats(seats);
        return t;
    }

    /** 本店 dining_table 行数（AD-15 写前写后对照）。 */
    private long tableRows() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM dining_table WHERE shop_id = ?", Long.class, SHOP);
        return n == null ? 0 : n;
    }
}
