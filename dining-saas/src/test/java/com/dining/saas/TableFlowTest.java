package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.table.entity.DiningSession;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.security.CurrentUser;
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
 * 桌台链路（T01–T06）—— 钉住三件最贵的事：
 *
 * <ol>
 *   <li><b>并台必须留痕</b>（清单 T03 原文）：源会话置 4 + {@code merged_to}，
 *       物理删除源会话 = 对账与投诉追溯都没了；</li>
 *   <li><b>并台 / 转台的钱跟着会话走</b>：订单改挂目标会话，累计消费合并；</li>
 *   <li><b>清台必须先结账</b>：有未结消费就清台 = 这桌的钱永远收不回来。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("桌台链路（开台 / 并台留痕 / 转台 / 清台 / 桌码）")
class TableFlowTest {

    private static final String MERCHANT_NO = "T0006";

    private static final long SHOP = 75001L;
    private static final long AREA_HALL = 75101L;
    private static final long AREA_ROOM = 75102L;
    private static final long TABLE_A1 = 75201L;
    private static final long TABLE_A2 = 75202L;
    private static final long TABLE_B1 = 75203L;
    private static final long OPERATOR = 75301L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired
    private TableService tableService;
    @Autowired private com.dining.saas.module.merchant.service.OpeningCoverageEntryGate tableEntryGate;
    @Autowired
    private DiningTableMapper tableMapper;
    @Autowired
    private DiningSessionMapper sessionMapper;

    private Long merchantId;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '桌台测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        FixtureEntitlements.active(jdbc,merchantId);

        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,1,1)", SHOP, merchantId, "桌台测试门店");
        FixtureShopOpening.opened(jdbc, transactionManager, merchantId, SHOP, merchantId + 800000);
        FixtureShopCalendar.set(jdbc, transactionManager, merchantId, SHOP, FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO table_area (id, merchant_id, shop_id, name, sort, status)"
                + " VALUES (?,?,?,?,1,1)", AREA_HALL, merchantId, SHOP, "大厅");
        jdbc.update("INSERT INTO table_area (id, merchant_id, shop_id, name, sort, status)"
                + " VALUES (?,?,?,?,2,1)", AREA_ROOM, merchantId, SHOP, "包间");

        insertTable(TABLE_A1, AREA_HALL, "A01", 4, "qrtbl-a01-00000001");
        insertTable(TABLE_A2, AREA_HALL, "A02", 4, "qrtbl-a02-00000002");
        insertTable(TABLE_B1, AREA_ROOM, "B01", 8, "qrtbl-b01-00000003");

        login(OPERATOR);
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        FixtureShopCalendar.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?",merchantId);
        FixtureEntitlements.cleanup(jdbc,merchantId);
        FixtureActors.cleanup(jdbc,merchantId);
        TenantContext.clear();
        UserContext.clear();
        jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM table_area WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    /* ==================== T02 开台 ==================== */

    @Test
    @DisplayName("开台建 dining_session，桌台置占用；占用中的桌不能重复开台")
    void openCreatesSessionAndOccupiesTable() {
        TableService.OpenResult r = tableService.open(new TableService.OpenRequest(TABLE_A1, 3));

        assertNotNull(r.sessionNo());
        assertEquals("A01", r.tableNo());
        assertNotNull(r.openedAt());

        DiningSession s = session(r.sessionNo());
        assertEquals(1, s.getStatus(), "新会话应是用餐中");
        assertEquals(OPERATOR, s.getOpenedBy(), "开台操作员必须留痕");
        assertEquals(Long.valueOf(0L), s.getTotalAmount(), "开台不产生消费");
        assertEquals(TABLE_A1, s.getTableId());

        DiningTable t = tableMapper.selectById(TABLE_A1);
        assertEquals(1, t.getStatus());
        assertEquals(s.getId(), t.getSessionId());

        // 状态机：占用中的桌再开台必须拒绝（并发由条件 UPDATE 兜底，这里验证语义）
        BizException e = assertThrows(BizException.class,
                () -> tableService.open(new TableService.OpenRequest(TABLE_A1, 2)));
        assertEquals(3007, e.getCode(), "占用中的桌再开台是状态错误");
    }

    @Test
    @DisplayName("门店打烊不能开台")
    void openRejectedWhenShopClosed() {
        jdbc.update("UPDATE shop SET business_status = 0 WHERE id = ?", SHOP);
        BizException e = assertThrows(BizException.class,
                () -> tableService.open(new TableService.OpenRequest(TABLE_A1, 2)));
        assertEquals(3011, e.getCode(), "人工暂停按当前服务准入契约拒绝新增开台");
    }

    /* ==================== T03 并台（留痕是本域必测项） ==================== */

    @Test
    @DisplayName("并台留痕：源会话 status=4 + merged_to，不删除；订单与累计消费归并目标")
    void mergeKeepsTrailAndMovesMoney() {
        TableService.OpenResult s1 = tableService.open(new TableService.OpenRequest(TABLE_A1, 2));
        TableService.OpenResult s2 = tableService.open(new TableService.OpenRequest(TABLE_B1, 4));

        // 源桌已有一笔结过的消费 + 一笔待支付单（代客下单后未结）
        DiningSession src = session(s1.sessionNo());
        jdbc.update("UPDATE dining_session SET total_amount = 6800 WHERE id = ?", src.getId());
        insertOrder(80001L, src.getId(), TABLE_A1, "OMERGE0001", 6800L, 1);
        insertOrder(80002L, src.getId(), TABLE_A1, "OMERGE0002", 2000L, 0);

        DiningSession dst = session(s2.sessionNo());
        jdbc.update("UPDATE dining_session SET total_amount = 1200 WHERE id = ?", dst.getId());
        insertOrder(80003L, dst.getId(), TABLE_B1, "OMERGE0003", 1200L, 1);

        TableService.MergeResult r = tableService.merge(
                new TableService.MergeRequest(s1.sessionNo(), s2.sessionNo()));

        // 1) 源会话留痕：不删除，置已并台并指向目标
        DiningSession merged = session(s1.sessionNo());
        assertNotNull(merged, "并台不许物理删除源会话 —— 对账与投诉追溯全靠它");
        assertEquals(4, merged.getStatus());
        assertEquals(dst.getId(), merged.getMergedTo(), "merged_to 必须指向目标会话");
        assertNotNull(merged.getClosedAt());

        // 2) 订单（含待支付）全部改挂目标会话
        Long moved = jdbc.queryForObject(
                "SELECT COUNT(*) FROM `order` WHERE session_id = ? AND id IN (80001, 80002)",
                Long.class, dst.getId());
        assertEquals(Long.valueOf(2L), moved, "源会话的订单必须跟着会话走");

        // 3) 目标累计消费 = 目标原有 + 源已结部分（待支付单结账时再加）
        assertEquals(6800L + 1200L, r.totalAmount());
        assertEquals(Long.valueOf(6800L + 1200L), session(s2.sessionNo()).getTotalAmount());

        // 4) 源桌释放、目标桌保持占用
        assertEquals(0, tableMapper.selectById(TABLE_A1).getStatus());
        assertNull(tableMapper.selectById(TABLE_A1).getSessionId());
        assertEquals(1, tableMapper.selectById(TABLE_B1).getStatus());
        assertEquals(dst.getId(), tableMapper.selectById(TABLE_B1).getSessionId());
    }

    @Test
    @DisplayName("并台状态机：自并 / 已并台的会话再并 / 并入非用餐中会话，全部拒绝")
    void mergeRejectsInvalidStates() {
        TableService.OpenResult s1 = tableService.open(new TableService.OpenRequest(TABLE_A1, 2));
        TableService.OpenResult s2 = tableService.open(new TableService.OpenRequest(TABLE_B1, 4));

        // 自并
        BizException self = assertThrows(BizException.class, () -> tableService.merge(
                new TableService.MergeRequest(s1.sessionNo(), s1.sessionNo())));
        assertEquals(3000, self.getCode());

        // 正常并一次
        tableService.merge(new TableService.MergeRequest(s1.sessionNo(), s2.sessionNo()));

        // 已并台的源不能再当源（终态）
        BizException reMerge = assertThrows(BizException.class, () -> tableService.merge(
                new TableService.MergeRequest(s1.sessionNo(), s2.sessionNo())));
        assertEquals(3007, reMerge.getCode());

        // 已并台的会话不能当目标（防环形：A→B 后 B 再并别人）
        TableService.OpenResult s3 = tableService.open(new TableService.OpenRequest(TABLE_A2, 2));
        jdbc.update("UPDATE dining_session SET merged_to = 999 WHERE session_no = ?",
                s2.sessionNo());
        BizException cycle = assertThrows(BizException.class, () -> tableService.merge(
                new TableService.MergeRequest(s3.sessionNo(), s2.sessionNo())));
        assertEquals(3007, cycle.getCode(), "目标自身是并台痕迹时必须拒绝，否则成环");
    }

    /* ==================== T04 转台 ==================== */

    @Test
    @DisplayName("转台只改归属：新桌占用、旧桌释放、订单不动")
    void transferMovesSessionOnly() {
        TableService.OpenResult s1 = tableService.open(new TableService.OpenRequest(TABLE_A1, 2));
        DiningSession src = session(s1.sessionNo());
        insertOrder(80011L, src.getId(), TABLE_A1, "OTRANS0001", 6800L, 1);

        TableService.TransferResult r = tableService.transfer(
                new TableService.TransferRequest(s1.sessionNo(), TABLE_A2));

        assertEquals("A01", r.fromTableNo());
        assertEquals("A02", r.toTableNo());

        assertEquals(TABLE_A2, session(s1.sessionNo()).getTableId());
        assertEquals(1, tableMapper.selectById(TABLE_A2).getStatus());
        assertEquals(src.getId(), tableMapper.selectById(TABLE_A2).getSessionId());
        assertEquals(0, tableMapper.selectById(TABLE_A1).getStatus());
        assertNull(tableMapper.selectById(TABLE_A1).getSessionId());

        Long stay = jdbc.queryForObject(
                "SELECT COUNT(*) FROM `order` WHERE session_id = ?", Long.class, src.getId());
        assertEquals(Long.valueOf(1L), stay, "转台不该动订单");

        // 非空闲目标桌拒绝：另开会话占住 B01，s1 转入必须被拒（3007）
        tableService.open(new TableService.OpenRequest(TABLE_B1, 2));
        BizException e = assertThrows(BizException.class, () -> tableService.transfer(
                new TableService.TransferRequest(s1.sessionNo(), TABLE_B1)));
        assertEquals(3007, e.getCode());
    }

    /* ==================== T05 清台 ==================== */

    @Test
    @DisplayName("有未结账消费不能清台；全付/已终结会话可清台（R8：顾客自付桌不再锁死）")
    void closeRequiresSettledSession() {
        TableService.OpenResult s1 = tableService.open(new TableService.OpenRequest(TABLE_A1, 2));
        Long sessionId = jdbc.queryForObject(
                "SELECT id FROM dining_session WHERE session_no = ?", Long.class, s1.sessionNo());

        // 会话挂一张待支付订单 → 有未结消费，拒绝
        jdbc.update("INSERT INTO `order` (id, merchant_id, shop_id, session_id, table_id,"
                        + " order_no, status, pay_amount) VALUES (?,?,?,?,?,?,0,1000)",
                950001L, merchantId, SHOP, sessionId, TABLE_A1, "TF-CLOSE-1");
        BizException e = assertThrows(BizException.class,
                () -> tableService.close(new TableService.CloseRequest(TABLE_A1)));
        assertEquals(3007, e.getCode());
        assertEquals(1, tableMapper.selectById(TABLE_A1).getStatus(),
                "被拒绝的清台不能改桌台状态");

        // 订单支付后（顾客自付场景：会话仍用餐中但已无待付单）→ R8 放行：
        // 会话就地终结、桌台直接释放 —— 不再要求先走店员 settle
        jdbc.update("UPDATE `order` SET status = 1 WHERE order_no = ?", "TF-CLOSE-1");
        TableService.CloseResult paid = tableService.close(
                new TableService.CloseRequest(TABLE_A1));
        assertEquals(0, paid.status());
        assertEquals(0, tableMapper.selectById(TABLE_A1).getStatus());
        assertNull(tableMapper.selectById(TABLE_A1).getSessionId());
        assertEquals(2, jdbc.queryForObject(
                "SELECT status FROM dining_session WHERE id = ?", Integer.class, sessionId),
                "清台时就地终结会话");

        // 已结账（status=2）会话同样允许清台（settle 联动待清后的常规路径）
        TableService.OpenResult s2 = tableService.open(new TableService.OpenRequest(TABLE_A1, 2));
        jdbc.update("UPDATE dining_session SET status = 2, closed_at = NOW(3)"
                + " WHERE session_no = ?", s2.sessionNo());
        TableService.CloseResult r = tableService.close(new TableService.CloseRequest(TABLE_A1));
        assertEquals(0, r.status());
        assertEquals(0, tableMapper.selectById(TABLE_A1).getStatus());
        assertNull(tableMapper.selectById(TABLE_A1).getSessionId());

        // 重复清台无害
        assertEquals(0, tableService.close(new TableService.CloseRequest(TABLE_A1)).status());
    }

    /* ==================== T06 桌码 ==================== */

    @Test
    @DisplayName("重置桌码换新 token、写操作日志且日志不落 token 明文")
    void resetQrTokenLeavesAuditTrail() {
        try(var launch=com.dining.saas.module.merchant.service.OpeningCreationSyntheticLaunch.attachLegacy(tableEntryGate,jdbc)) {
        DiningTable before = tableMapper.selectById(TABLE_A1);
        TableService.QrResult r = tableService.resetQrCode(TABLE_A1);

        assertNotEquals(before.getQrToken(), r.qrToken(), "桌码必须重新生成");
        assertEquals(16, r.qrToken().length());
        assertTrue(r.qrUrl().endsWith("/t/" + r.qrToken()), "qrUrl 由 token 拼出");
        assertEquals(r.qrToken(), tableMapper.selectById(TABLE_A1).getQrToken());

        String afterJson = jdbc.queryForObject(
                "SELECT after_json FROM admin_operation_log WHERE module = 'table'"
                        + " AND action = 'qrcode_reset' AND target_id = ?",
                String.class, TABLE_A1);
        assertNotNull(afterJson, "重置桌码必须写操作日志（高危留痕）");
        assertFalse(afterJson.contains(r.qrToken()),
                "日志是内部留痕，不落新 token 明文 —— 会跟着采集系统满天飞");
        }
    }

    /* ==================== T01 列表 ==================== */

    @Test
    @DisplayName("桌台列表按区域分组，占用桌带会话摘要，且不暴露 qr_token")
    void listGroupsByAreaWithSessionSummary() {
        TableService.OpenResult s1 = tableService.open(new TableService.OpenRequest(TABLE_A1, 3));
        jdbc.update("UPDATE dining_session SET total_amount = 5000 WHERE session_no = ?",
                s1.sessionNo());

        TableService.ListView view = tableService.list(SHOP);

        assertEquals(2, view.areas().size(), "大厅 + 包间");
        TableService.AreaView hall = view.areas().get(0);
        assertEquals("大厅", hall.name());
        assertEquals(2, hall.tables().size());

        TableService.TableView a1 = hall.tables().stream()
                .filter(t -> t.tableId().equals(TABLE_A1)).findFirst().orElseThrow();
        assertEquals(1, a1.status());
        assertNotNull(a1.session(), "占用中的桌必须带回会话摘要");
        assertEquals(s1.sessionNo(), a1.session().sessionNo());
        assertEquals(5000L, a1.session().totalAmount());

        TableService.TableView a2 = hall.tables().stream()
                .filter(t -> t.tableId().equals(TABLE_A2)).findFirst().orElseThrow();
        assertNull(a2.session(), "空闲桌没有会话摘要");
    }

    @Test
    @DisplayName("门店打烊的桌台列表仍可查询（查询不受营业状态影响）")
    void listIgnoresBusinessStatus() {
        jdbc.update("UPDATE shop SET business_status = 0 WHERE id = ?", SHOP);
        assertEquals(2, tableService.list(SHOP).areas().size());
    }

    /* ==================== helpers ==================== */

    private void insertTable(long id, long areaId, String no, int seats, String token) {
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, area_id, table_no,"
                        + " seats, qr_token, status) VALUES (?,?,?,?,?,?,?,0)",
                id, merchantId, SHOP, areaId, no, seats, token);
    }

    private void insertOrder(long id, Long sessionId, Long tableId, String orderNo,
                             long payAmount, int status) {
        jdbc.update("INSERT INTO `order` (id, merchant_id, shop_id, session_id, table_id,"
                        + " order_no, status, origin_amount, discount_amount, point_amount,"
                        + " stored_principal_amount, stored_gift_amount, wxpay_amount,"
                        + " pay_amount) VALUES (?,?,?,?,?,?,?,?,0,0,0,0,?,?)",
                id, merchantId, SHOP, sessionId, tableId, orderNo, status,
                payAmount, payAmount, payAmount);
    }

    private DiningSession session(String sessionNo) {
        return sessionMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query
                .LambdaQueryWrapper<DiningSession>()
                .eq(DiningSession::getSessionNo, sessionNo));
    }

    private void login(long userId) {
        FixtureActors.admin(jdbc,merchantId,userId);
    }
}
