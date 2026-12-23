package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.common.Result;
import com.dining.saas.common.ResultCode;
import com.dining.saas.idempotent.IdempotentAspect;
import com.dining.saas.idempotent.entity.IdempotentCommit;
import com.dining.saas.idempotent.entity.IdempotentRecord;
import com.dining.saas.idempotent.mapper.IdempotentCommitMapper;
import com.dining.saas.idempotent.mapper.IdempotentRecordMapper;
import com.dining.saas.module.order.controller.MiniOrderController;
import com.dining.saas.module.order.controller.AdminRefundController;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 幂等切面租约模型（R06）—— 修的是「占位被删重执行」导致的资金双动账风险：
 *
 * <ol>
 *   <li><b>同键同参重试回放</b>：网络重试拿到首次结果，业务只执行一次；</li>
 *   <li><b>同键不同参拒绝</b>：拿别人的键回放不是自己的结果 = 伪造响应；</li>
 *   <li><b>租约内处理中拒绝</b>：首请求还在跑（占位无结果）时，重复提交被拒，
 *       绝不删占位重执行；</li>
 *   <li><b>租约过期接管</b>：持有者崩溃（占位超 60s 无结果、且没有提交凭证），
 *       重试接管重执行；</li>
 *   <li><b>requireKey 强制</b>：高危接口没带 Idempotency-Key 直接参数缺失拒绝。</li>
 * </ol>
 *
 * <p><b>CR25-003 追加</b>（结果保存与业务提交原子化 + 提交凭证 / 执行栅栏）：
 * <ol start="6">
 *   <li>业务已提交而占位结果丢失、租约已过 → 同键重试<b>回放首单</b>，绝不重复建单；</li>
 *   <li>结果（提交凭证）写不进去 → 业务<b>整体回滚</b>、占位释放，重试真的重执行；</li>
 *   <li>占位已不在而凭证仍在 → 回放，不重执行；凭证摘要不匹配 → 拒绝；</li>
 *   <li>执行栅栏：两个执行者都跑到提交点，后到者业务回滚并回放先到者结果；</li>
 *   <li>并发重试：同键同参多线程同时提交，库里只有一张订单，成功响应全是同一单。</li>
 * </ol>
 */
@SpringBootTest(properties = "dining.order.quote-signing-key=ZW5naW5lZXJpbmctdGVzdC1vbmx5LXF1b3RlLXNpZ25pbmcta2V5LTIwMjYxMTI5")
@DisplayName("幂等租约（回放 / 参数绑定 / 处理中拒绝 / 崩溃接管 / requireKey / 提交凭证栅栏）")
class IdempotentLeaseTest {

    private static final String MERCHANT_NO = "T9004";
    private static final long TABLE_ID = 91401L;
    private static final long SESSION_ID = 91402L;
    private static final long SHOP = 79601L;
    private static final long DISH_A = 79611L;
    private static final long MEMBER = 79621L;
    private static final long ADMIN = 79699L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MiniOrderController miniOrderController;
    @Autowired
    private AdminRefundController adminRefundController;
    @Autowired
    private IdempotentRecordMapper idempotentRecordMapper;
    @Autowired
    private IdempotentCommitMapper idempotentCommitMapper;
    @Autowired
    private IdempotentAspect idempotentAspect;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private com.dining.saas.module.pay.crypto.SecretCipher secretCipher;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager fixtureTransactions;

    private Long merchantId;
    /** member.token_version 读自库（R12 身份核验要求凭证版本与库一致，CurrentUser 默认 -1 必被拒） */
    private int memberTokenVersion;

    @BeforeEach
    void setUp() {
        quotedRequests.clear();
        TenantContext.clear();
        UserContext.clear();

        jdbc.execute("DELETE FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) "
                + "VALUES ('" + MERCHANT_NO + "', '幂等测试商户', 1)");
        merchantId = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO + "'", Long.class);
        FixtureEntitlements.active(jdbc,merchantId);

        // R15 会话校验：下单必须挂在真实门店/桌台/用餐会话上，且门店需受信开业证据 + 营业日历
        jdbc.update("INSERT INTO shop (id, merchant_id, name, business_status, status)"
                + " VALUES (?,?,?,?,1)", SHOP, merchantId, "会话夹具门店91401", 1);
        FixtureShopOpening.opened(jdbc,fixtureTransactions,merchantId,SHOP,merchantId+860001);
        FixtureShopCalendar.set(jdbc,fixtureTransactions,merchantId,SHOP,FixtureShopCalendar.allDay());
        jdbc.update("INSERT INTO dining_table (id, merchant_id, shop_id, table_no, seats, qr_token, status)"
                + " VALUES (?,?,?,?,4,?,1)", TABLE_ID, merchantId, SHOP, "T91401", "qrtk91401");
        jdbc.update("INSERT INTO dining_session (id, merchant_id, shop_id, table_id, session_no, status)"
                + " VALUES (?,?,?,?,?,1)", SESSION_ID, merchantId, SHOP, TABLE_ID, "SN91401");

        jdbc.update("INSERT INTO dish (id, merchant_id, shop_id, name, type, price, status, sold_out)"
                + " VALUES (?,?,?,?,1,?,1,0)", DISH_A, merchantId, SHOP, "幂等测试菜", 3000L);
        jdbc.update("INSERT INTO member (id, merchant_id, openid, nickname, status)"
                + " VALUES (?,?,?,?,1)", MEMBER, merchantId, "o-idem", "幂等顾客");

        jdbc.update("INSERT INTO merchant_pay_config (id, merchant_id, channel, appid, mch_id,"
                        + " api_v3_key_enc, private_key_enc, cert_serial_no, notify_token, status)"
                        + " VALUES (?,?,'wechat',?,?,?,?,?,?,1)",
                79731L, merchantId, "wxappid-idem", "1900000109",
                secretCipher.encryptString("0123456789abcdef0123456789abcdef"),
                secretCipher.encryptString(RsaKeyForTest.PRIVATE_KEY_PEM),
                "IDEMSERIAL001", "idemtoken001aaaaaaaaaaaaaaa");

        jdbc.update("UPDATE member SET identity_appid='wx-idempotent-test' WHERE id=? AND merchant_id=?", MEMBER, merchantId);
        jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,appid,refresh_token_enc,auth_status) VALUES(?,?,?,X'01',1)",
                79741L, merchantId, "wx-idempotent-test");
        FixtureActors.bindMember(jdbc,merchantId,"SN91401",MEMBER);
        memberTokenVersion = jdbc.queryForObject(
                "SELECT token_version FROM member WHERE id=? AND merchant_id=?", Integer.class, MEMBER, merchantId);
        CurrentUser member = new CurrentUser();
        member.setUserId(MEMBER);
        member.setTokenType(TokenType.MEMBER);
        member.setMerchantId(merchantId);
        member.setTokenVersion(memberTokenVersion);
        UserContext.set(member);
        TenantContext.setTenantId(merchantId);
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        TenantContext.clear();
        UserContext.clear();
        if (merchantId != null) {
            for (String table : java.util.List.of("shop_calendar_request","shop_calendar_rule","shop_calendar")) {
                jdbc.update("DELETE FROM " + table + " WHERE merchant_id=?", merchantId);
            }
            FixtureEntitlements.cleanup(jdbc,merchantId);
            jdbc.update("DELETE FROM shop_opening_evidence WHERE merchant_id=?", merchantId);
        }
        jdbc.update("DELETE FROM idempotent_record WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM idempotent_commit WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_miniapp WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM merchant_pay_config WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_payment WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM payment_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_discount WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM stored_flow WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM member WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dish WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session_participant WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_session WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM dining_table WHERE merchant_id = ?", merchantId);
        jdbc.update("DELETE FROM shop WHERE merchant_id = ?", merchantId);
        FixtureActors.cleanup(jdbc,merchantId);
        jdbc.update("DELETE FROM merchant WHERE merchant_no = ?", MERCHANT_NO);
    }

    @Test
    @DisplayName("同键同参重试：回放首次结果，库里只有一张订单")
    void sameKeySameBodyReplaysFirstResult() {
        withHeader("lease-replay-1");
        OrderService.CreateRequest req = oneDish();

        Result<Object> first = miniOrderController.create(req);
        assertNotNull(createdOrder(first).getOrderNo());

        Result<Object> second = miniOrderController.create(req);

        assertEquals(createdOrder(first).getOrderNo(), createdOrder(second).getOrderNo(),
                "重试必须回放首次结果");
        assertEquals(1L, orderCount(), "业务只执行一次");
    }

    @Test
    @DisplayName("同键不同参：拒绝，防止拿别人的键回放伪造响应")
    void sameKeyDifferentBodyRejected() {
        withHeader("lease-hash-1");
        miniOrderController.create(oneDish());

        BizException e = assertThrows(BizException.class,
                () -> miniOrderController.create(twoDishes()));
        assertTrue(e.getMessage().contains("幂等键已被使用"), "应明确指出键冲突原因: " + e.getMessage());
        assertEquals(1L, orderCount());
    }

    @Test
    @DisplayName("租约内处理中：拒绝重复提交，绝不删占位重执行")
    void inFlightPlaceholderRejected() {
        // 直接造一张"无结果的占位"（模拟首请求还在跑 / 刚崩）
        insertPlaceholder("mini:order:create:" + merchantId + ":lease-inflight-1",
                LocalDateTime.now());

        withHeader("lease-inflight-1");
        BizException e = assertThrows(BizException.class,
                () -> miniOrderController.create(oneDish()));
        assertTrue(e.getMessage().contains("处理中"), "处理中占位必须按重复提交拒绝: " + e.getMessage());
        assertEquals(0L, orderCount(), "重执行被挡住，没有产生订单");

        IdempotentRecord still = idempotentRecordMapper.selectByKeyRaw(
                "mini:order:create:" + merchantId + ":lease-inflight-1");
        assertNotNull(still, "处理中的占位不能被删");
    }

    @Test
    @DisplayName("租约过期（持有者崩溃）：接管重执行，业务真正跑一遍")
    void expiredLeaseTakenOver() {
        insertPlaceholder("mini:order:create:" + merchantId + ":lease-takeover-1",
                LocalDateTime.now().minusSeconds(120));

        withHeader("lease-takeover-1");
        Result<Object> r = miniOrderController.create(oneDish());

        assertNotNull(createdOrder(r).getOrderNo(), "接管后必须真的执行");
        assertEquals(1L, orderCount());
    }

    @Test
    @DisplayName("requireKey 接口缺 Idempotency-Key：参数缺失拒绝，业务不执行")
    void requireKeyEnforced() {
        withHeader(""); // 没带键

        FixtureActors.admin(jdbc,merchantId,ADMIN);

        BizException e = assertThrows(BizException.class, () -> adminRefundController.apply(
                null, new com.dining.saas.module.order.service.RefundService.RefundRequest(
                        "O-not-exist", null, "缺键", null)));
        assertEquals(1001, e.getCode());
        assertTrue(e.getMessage().contains("幂等"), "提示要指明缺少幂等键: " + e.getMessage());
    }

    /* ==================== CR25-003：提交凭证 / 执行栅栏 ==================== */

    /**
     * 移植自 2026-10-25 审查 reproduction.patch：故障注入模拟「订单事务已提交、进程在保存
     * resultJson 前中断」（结果清空 + 占位回拨到租约之外），同键同参重试不得再建一单。
     */
    @Test
    @DisplayName("CR25-003 业务已提交但占位结果丢失且租约已过：同键重试回放首单，绝不重复建单")
    void review_lostResultMustNotDuplicateCommittedOrder() {
        withHeader("review-result-lost");
        Result<Object> first = miniOrderController.create(oneDish());
        jdbc.update("UPDATE idempotent_record SET result_json=NULL,"
                + " created_at=DATE_SUB(NOW(),INTERVAL 120 SECOND) WHERE merchant_id=?", merchantId);

        Result<Object> retry = miniOrderController.create(oneDish());

        assertEquals(1L, orderCount(), "已提交的订单不能因结果丢失被再建一次");
        assertEquals(createdOrder(first).getOrderNo(), createdOrder(retry).getOrderNo(),
                "重试必须拿回首单结果，而不是新单");
        IdempotentRecord healed = idempotentRecordMapper.selectByKeyRaw(key("review-result-lost"));
        assertNotNull(healed, "回放不应删占位");
        assertNotNull(healed.getResultJson(), "回放后应把首次结果回填进占位，后续重试走快速回放");
    }

    @Test
    @DisplayName("CR25-003 提交凭证写入失败：业务整体回滚、占位释放，调用方拿到失败；重试真的重执行")
    void resultWriteFailureRollsBackBusiness() {
        IdempotentCommitMapper real = realCommitMapper();
        IdempotentCommitMapper failing = Mockito.mock(IdempotentCommitMapper.class,
                AdditionalAnswers.delegatesTo(real));
        Mockito.doThrow(new DataAccessResourceFailureException("inject: commit store unavailable"))
                .when(failing).insert(ArgumentMatchers.any(IdempotentCommit.class));

        withHeader("lease-result-write-fail");
        ReflectionTestUtils.setField(idempotentAspect, "commitMapper", failing);
        try {
            assertThrows(DataAccessResourceFailureException.class,
                    () -> miniOrderController.create(oneDish()),
                    "结果写不进去不能向调用方报成功");
        } finally {
            ReflectionTestUtils.setField(idempotentAspect, "commitMapper", real);
        }
        assertEquals(0L, orderCount(), "结果不可恢复时业务必须一起回滚，不能留下无凭证的订单");
        assertNull(idempotentRecordMapper.selectByKeyRaw(key("lease-result-write-fail")),
                "失败后占位必须释放，否则重试会被判成处理中");
        assertNull(idempotentCommitMapper.selectByKeyRaw(key("lease-result-write-fail")));

        // 存储恢复后同键重试：真的重执行，且只建一单、必有凭证
        Result<Object> r = miniOrderController.create(oneDish());
        assertNotNull(createdOrder(r).getOrderNo());
        assertEquals(1L, orderCount());
        IdempotentCommit commit = idempotentCommitMapper.selectByKeyRaw(key("lease-result-write-fail"));
        assertNotNull(commit, "成功提交必有凭证");
        assertNotNull(commit.getResultJson());
    }

    @Test
    @DisplayName("CR25-003 占位已不在而提交凭证仍在：重建占位也必须回放；凭证摘要不匹配则拒绝且不污染占位")
    void committedWithoutPlaceholderReplaysAndGuardsHash() {
        withHeader("lease-commit-only");
        Result<Object> first = miniOrderController.create(oneDish());
        // 故障注入：占位被清理（过期清理 / 人工删除），凭证仍在
        jdbc.update("DELETE FROM idempotent_record WHERE idempotent_key = ?", key("lease-commit-only"));

        Result<Object> retry = miniOrderController.create(oneDish());
        assertEquals(createdOrder(first).getOrderNo(), createdOrder(retry).getOrderNo());
        assertEquals(1L, orderCount(), "凭证在 = 业务已提交，重建占位也不能再执行一遍");

        // 同键不同参：凭证摘要不匹配 → 拒绝，且不能留下自己的占位污染同键
        jdbc.update("DELETE FROM idempotent_record WHERE idempotent_key = ?", key("lease-commit-only"));
        BizException e = assertThrows(BizException.class,
                () -> miniOrderController.create(twoDishes()));
        assertTrue(e.getMessage().contains("幂等键已被使用"), "应明确指出键冲突原因: " + e.getMessage());
        assertEquals(1L, orderCount());
        assertNull(idempotentRecordMapper.selectByKeyRaw(key("lease-commit-only")),
                "不同参请求被拒后不能留下占位，否则合法重试会被误判参数不同");
        // 合法重试仍能回放首单
        assertEquals(createdOrder(first).getOrderNo(),
                createdOrder(miniOrderController.create(oneDish())).getOrderNo());
        assertEquals(1L, orderCount());
    }

    /**
     * 执行栅栏：首执行超过租约、接管者先完成提交，随后首执行也跑到提交点。
     * 用 delegatesTo 替身在「本次写凭证」之前，由独立连接插入接管者的凭证（模拟其先提交），
     * 真写时撞唯一键 → 本次业务整体回滚、回放接管者结果 —— 同键业务只生效一次。
     */
    @Test
    @DisplayName("CR25-003 执行栅栏：两个执行者都跑到提交点，后到者业务回滚并回放先到者结果")
    void commitFenceRollsBackLateCommitter() throws Exception {
        String key = key("lease-fence");
        Order firstOrder = new Order();
        firstOrder.setOrderNo("FENCE-FIRST-0001");
        String firstJson = objectMapper.writeValueAsString(Result.ok(firstOrder));

        IdempotentCommitMapper real = realCommitMapper();
        IdempotentCommitMapper raced = Mockito.mock(IdempotentCommitMapper.class,
                AdditionalAnswers.delegatesTo(real));
        Mockito.doAnswer(inv -> {
            IdempotentCommit mine = inv.getArgument(0);
            // 先到者在独立连接提交凭证（新线程不在本事务内，autocommit 立即可见）
            Thread other = new Thread(() -> jdbc.update(
                    "INSERT INTO idempotent_commit (id, idempotent_key, merchant_id, biz_type,"
                            + " result_json, request_hash, expire_at) VALUES (?,?,?,?,?,?,?)",
                    797999L, key, merchantId, "mini:order:create", firstJson,
                    mine.getRequestHash(), LocalDateTime.now().plusHours(2)));
            other.start();
            other.join(10_000);
            return real.insert(mine);   // 真写：撞 uk_idempotent_key
        }).when(raced).insert(ArgumentMatchers.any(IdempotentCommit.class));

        withHeader("lease-fence");
        ReflectionTestUtils.setField(idempotentAspect, "commitMapper", raced);
        Result<Object> r;
        try {
            r = miniOrderController.create(oneDish());
        } finally {
            ReflectionTestUtils.setField(idempotentAspect, "commitMapper", real);
        }

        assertEquals("FENCE-FIRST-0001", createdOrder(r).getOrderNo(), "后到者必须回放先到者的结果");
        assertEquals(0L, orderCount(), "后到者自己建的单必须随栅栏命中整体回滚");
        IdempotentRecord mine = idempotentRecordMapper.selectByKeyRaw(key);
        assertNotNull(mine, "后到者的占位保留");
        assertNotNull(mine.getResultJson(), "占位回填先到者结果");
        // 再次重试：直接回放，不再执行
        assertEquals("FENCE-FIRST-0001", createdOrder(miniOrderController.create(oneDish())).getOrderNo());
        assertEquals(0L, orderCount());
    }

    @Test
    @DisplayName("CR25-003 并发重试：同键同参多线程同时提交，只建一单；成功响应是同一单，落败方只能是「处理中」")
    void concurrentRetriesCreateSingleOrder() throws Exception {
        int threads = 4;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<String> orderNos = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
        Long tenant = merchantId;
        List<Thread> pool = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    // ThreadLocal 上下文每个线程自己带（身份版本与库一致，见 setUp）
                    CurrentUser member = new CurrentUser();
                    member.setUserId(MEMBER);
                    member.setTokenType(TokenType.MEMBER);
                    member.setMerchantId(tenant);
                    member.setTokenVersion(memberTokenVersion);
                    UserContext.set(member);
                    TenantContext.setTenantId(tenant);
                    withHeader("lease-concurrent");
                    ready.countDown();
                    go.await(10, TimeUnit.SECONDS);
                    orderNos.add(createdOrder(miniOrderController.create(oneDish())).getOrderNo());
                } catch (Throwable e) {
                    failures.add(e);
                } finally {
                    RequestContextHolder.resetRequestAttributes();
                    TenantContext.clear();
                    UserContext.clear();
                }
            });
            pool.add(t);
            t.start();
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS), "工作线程未就绪");
        go.countDown();
        for (Thread t : pool) {
            t.join(30_000);
        }

        assertEquals(threads, orderNos.size() + failures.size(), "每个线程必须有结果或异常");
        assertEquals(1L, orderCount(), "并发重试只能产生一张订单");
        assertFalse(orderNos.isEmpty(), "至少一个请求拿到订单结果");
        assertEquals(1, orderNos.stream().distinct().count(), "成功响应必须是同一张订单: " + orderNos);
        for (Throwable f : failures) {
            assertTrue(f instanceof BizException
                            && ((BizException) f).getCode() == ResultCode.IDEMPOTENT_REPEAT.getCode(),
                    "并发落败方只能是「处理中」拒绝，不能是其他错误: " + f);
        }
    }

    /* ==================== 夹具 ==================== */

    private String key(String header) {
        return "mini:order:create:" + merchantId + ":" + header;
    }

    /** 切面当前持有的真实提交凭证 Mapper（ReflectionTestUtils 会自动穿透代理） */
    private IdempotentCommitMapper realCommitMapper() {
        Object field = ReflectionTestUtils.getField(idempotentAspect, "commitMapper");
        assertNotNull(field, "IdempotentAspect.commitMapper 字段不存在或为空——测试与实现脱节");
        return (IdempotentCommitMapper) field;
    }

    private final java.util.Map<String, OrderService.CreateRequest> quotedRequests = new java.util.concurrent.ConcurrentHashMap<>();

    private Order createdOrder(Result<Object> result) {
        assertEquals(0, result.getCode(), "Expected a successful order, not a quote rejection: " + result.getMsg());
        Order order = objectMapper.convertValue(result.getData(), Order.class);
        assertNotNull(order.getOrderNo(), "Successful creation/replay must contain an order number");
        return order;
    }

    private OrderService.CreateRequest oneDish() { return quotedRequest(1); }
    private OrderService.CreateRequest twoDishes() { return quotedRequest(2); }

    /** Acquire a real preview once per key/body; retries must preserve the exact original proof. */
    private OrderService.CreateRequest quotedRequest(int quantity) {
        var servlet = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
        String requestId = servlet.getRequest().getHeader("Idempotency-Key");
        return quotedRequests.computeIfAbsent(requestId + ":" + quantity, ignored -> {
            var raw = OrderService.CreateRequest.forMini("SN91401", MEMBER,
                    List.of(new OrderService.Line(DISH_A, quantity)), 0L, false, null, null);
            var preview = miniOrderController.preview(raw);
            assertEquals(0, preview.getCode());
            assertNotNull(preview.getData().quote());
            return new OrderService.CreateRequest(raw.sessionNo(), raw.shopId(), raw.tableId(), raw.sessionId(),
                    raw.memberId(), raw.items(), raw.usePoint(), raw.useStored(), raw.couponNo(), raw.remark(),
                    preview.getData().quote().proof());
        });
    }

    private void withHeader(String idempotencyKey) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            request.addHeader("Idempotency-Key", idempotencyKey);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private static final java.util.concurrent.atomic.AtomicLong PLACEHOLDER_ID =
            new java.util.concurrent.atomic.AtomicLong(797000L);

    /** 造一张无结果占位；createdAt 决定租约是否已过 */
    private void insertPlaceholder(String key, LocalDateTime createdAt) {
        jdbc.update("INSERT INTO idempotent_record (id, idempotent_key, merchant_id, biz_type,"
                        + " request_hash, expire_at, created_at)"
                        + " VALUES (?, ?, ?, 'mini:order:create', '', ?, ?)",
                PLACEHOLDER_ID.incrementAndGet(), key, merchantId,
                createdAt.plusHours(2), createdAt);
    }

    private long orderCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM `order` WHERE merchant_id = ?",
                Long.class, merchantId);
    }
}
