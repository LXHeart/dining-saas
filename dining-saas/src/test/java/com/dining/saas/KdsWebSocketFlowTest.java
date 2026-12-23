package com.dining.saas;

import com.dining.saas.module.kitchen.service.KitchenService;
import com.dining.saas.module.kitchen.ws.KdsPushDispatcher;
import com.dining.saas.module.kitchen.ws.KitchenHandshakeInterceptor;
import com.dining.saas.module.kitchen.ws.KitchenWsHandler;
import com.dining.saas.module.kitchen.ws.KitchenWsRegistry;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenRevocationService;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketExtension;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.Principal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * K08 WebSocket 实时推单 —— 验证四件最贵的事：
 *
 * <ol>
 *   <li><b>握手就是安全边界</b>：没 token / 会员 token / 无权限点的一律拒绝升级，
 *       不能进了消息循环再补校验；</li>
 *   <li><b>推送按 merchant 精确匹配</b>：A 商户的新单绝不能出现在 B 商户的后厨屏上
 *       （WebSocket 是最容易绕过租户拦截器的地方）；</li>
 *   <li><b>消费 local_message 必须带租户上下文</b>（runWithTenant），
 *       merchant 校验用消息行上的 merchant_id，不信 payload；</li>
 *   <li><b>投递成功要回写状态</b>：送达（含无人在线，K06 兜底）标记已发送，
 *       发送失败走重试，不能让消息被反复消费；</li>
 *   <li><b>CR25-005：握手合法 ≠ 永远合法</b>：握手必须回查账号状态 / 令牌版本 / 商户状态，
 *       已连接的会话在账号停用、登出、改角色、商户停服、token 到期后不再收单并被关闭，
 *       重新登录（续期）后的新连接照常收单。</li>
 * </ol>
 */
@SpringBootTest
@DisplayName("K08 WebSocket 推单（握手鉴权 / 租户隔离 / local_message 消费）")
class KdsWebSocketFlowTest {

    private static final String MERCHANT_NO_A = "T0080";
    private static final String MERCHANT_NO_B = "T0081";

    private static final long SHOP_1 = 70001L;
    private static final long SHOP_OTHER = 79999L;
    private static final long SHOP_B = 70002L;

    private static final long ORDER_A = 88801L;
    private static final long ORDER_B = 88802L;
    private static final long ORDER_ITEM_A = 88901L;
    private static final long ORDER_ITEM_B = 88902L;

    /** 持 kitchen:view 的 A 商户后厨账号（adminToken() 与 A 商户假连接都用它） */
    private static final long ADMIN_A = 77009L;
    /** A 商户里没有 kitchen:view 的普通账号（403 用例） */
    private static final long ADMIN_A_NO_PERM = 77002L;
    /** B 商户后厨账号 */
    private static final long ADMIN_B = 77019L;
    /** 改角色用例：角色与绑定行的 ID（admin_user_role 只需要绑定行，revokeAdminsOfRole 不读 admin_role） */
    private static final long ROLE_A_KITCHEN = 77801L;
    private static final long ROLE_BIND_A = 77901L;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private KitchenService kitchenService;
    @Autowired
    private KitchenHandshakeInterceptor handshakeInterceptor;
    @Autowired
    private KitchenWsRegistry registry;
    @Autowired
    private KitchenWsHandler wsHandler;
    @Autowired
    private KdsPushDispatcher dispatcher;
    @Autowired
    private JwtUtil jwtUtil;
    @Autowired
    private TokenRevocationService tokenRevocation;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** registry 是单例，测试里注册的假连接必须逐个清掉，不能泄到下一个用例 */
    private final List<FakeWsSession> created = new CopyOnWriteArrayList<>();

    private Long merchantA;
    private Long merchantB;

    @BeforeEach
    void setUp() {
        TenantContext.clear();

        jdbc.update("DELETE FROM admin_user_role WHERE user_id IN (?,?,?)", ADMIN_A, ADMIN_A_NO_PERM, ADMIN_B);
        jdbc.update("DELETE FROM admin_user WHERE id IN (?,?,?)", ADMIN_A, ADMIN_A_NO_PERM, ADMIN_B);
        jdbc.execute("DELETE FROM merchant WHERE merchant_no IN ('" + MERCHANT_NO_A + "','" + MERCHANT_NO_B + "')");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) VALUES ('" + MERCHANT_NO_A + "', 'KDS-WS测试商户A', 1)");
        jdbc.execute("INSERT INTO merchant (merchant_no, name, status) VALUES ('" + MERCHANT_NO_B + "', 'KDS-WS测试商户B', 1)");
        merchantA = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO_A + "'", Long.class);
        merchantB = jdbc.queryForObject(
                "SELECT id FROM merchant WHERE merchant_no = '" + MERCHANT_NO_B + "'", Long.class);

        // 握手与投递都要回查 admin_user（状态 / token_version），账号必须真实存在且启用
        insertAdmin(ADMIN_A, merchantA, "kds-ws-a");
        insertAdmin(ADMIN_A_NO_PERM, merchantA, "kds-ws-a-noperm");
        insertAdmin(ADMIN_B, merchantB, "kds-ws-b");
        jdbc.update("INSERT INTO shop(id,merchant_id,name) VALUES(?,?,'A1'),(?,?,'A2'),(?,?,'B1')",SHOP_1,merchantA,SHOP_OTHER,merchantA,SHOP_B,merchantB);

        // `order` / order_item 只补 NOT NULL 列，其余走默认值 —— 本域只关心 push 读到的字段
        jdbc.update("INSERT INTO `order` (id, merchant_id, shop_id, order_no, status)"
                        + " VALUES (?,?,?,? ,1)", ORDER_A, merchantA, SHOP_1, "OWS-A-0001");
        jdbc.update("INSERT INTO `order` (id, merchant_id, shop_id, order_no, status)"
                        + " VALUES (?,?,?,? ,1)", ORDER_B, merchantB, SHOP_B, "OWS-B-0001");
        jdbc.update("INSERT INTO order_item (id, merchant_id, order_id, dish_id, dish_name_snapshot, qty)"
                        + " VALUES (?,?,?,?,?,1)", ORDER_ITEM_A, merchantA, ORDER_A, 78001L, "WS测试菜A");
        jdbc.update("INSERT INTO order_item (id, merchant_id, order_id, dish_id, dish_name_snapshot, qty)"
                        + " VALUES (?,?,?,?,?,1)", ORDER_ITEM_B, merchantB, ORDER_B, 78002L, "WS测试菜B");
    }

    @AfterEach
    void tearDown() {
        for (FakeWsSession s : created) {
            s.open = false;
            registry.remove(s);
        }
        created.clear();
        TenantContext.clear();
        UserContext.clear();
        for (Long m : List.of(merchantA, merchantB)) {
            jdbc.update("DELETE FROM admin_user_shop WHERE merchant_id=?",m);
            jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=?",m);
            jdbc.update("DELETE FROM admin_role WHERE merchant_id=?",m);
            jdbc.update("DELETE FROM shop WHERE merchant_id=?",m);
            jdbc.update("DELETE FROM admin_operation_log WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM local_message WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM kitchen_order_item WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM kitchen_order WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM order_item WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM refund_order_item WHERE merchant_id = ?", m);
            FixtureActors.cleanup(jdbc,m);
            jdbc.update("DELETE FROM refund_order WHERE merchant_id = ?", m);
            jdbc.update("DELETE FROM `order` WHERE merchant_id = ?", m);
        }
        jdbc.update("DELETE FROM admin_user_role WHERE user_id IN (?,?,?)", ADMIN_A, ADMIN_A_NO_PERM, ADMIN_B);
        jdbc.update("DELETE FROM admin_user WHERE id IN (?,?,?)", ADMIN_A, ADMIN_A_NO_PERM, ADMIN_B);
        jdbc.execute("DELETE FROM merchant WHERE merchant_no IN ('" + MERCHANT_NO_A + "','" + MERCHANT_NO_B + "')");
    }

    /* ==================== 1. 握手鉴权 ==================== */

    @Test
    @DisplayName("没带 token 拒绝升级（401）")
    void handshakeRejectsMissingToken() {
        assertEquals(HttpStatus.UNAUTHORIZED.value(), handshake("/ws/kitchen").getStatus());
    }

    @Test
    @DisplayName("假 token / 会员 token 拒绝升级（401）—— 共用签名密钥，必须验 token_type")
    void handshakeRejectsBadAndWrongTypeToken() {
        assertEquals(HttpStatus.UNAUTHORIZED.value(),
                handshake("/ws/kitchen?token=not-a-jwt").getStatus());

        String memberToken = jwtUtil.generate(77001L, TokenType.MEMBER, merchantA, false, Set.of());
        assertEquals(HttpStatus.UNAUTHORIZED.value(),
                handshake("/ws/kitchen?token=" + memberToken).getStatus(),
                "会员 token 签名合法，但 KDS 是商户后台通道");
    }

    @Test
    @DisplayName("没有 kitchen:view 权限点拒绝升级（403）")
    void handshakeRejectsAdminWithoutKitchenView() {
        // 账号真实存在且启用（否则先被状态校验 401），只差权限点 → 必须是 403
        String token = jwtUtil.generate(ADMIN_A_NO_PERM, TokenType.ADMIN, merchantA, false, Set.of("table:operate"));
        assertEquals(HttpStatus.FORBIDDEN.value(), handshake("/ws/kitchen?token=" + token).getStatus());
    }

    @Test
    @DisplayName("shopId 非数字拒绝升级（400）")
    void handshakeRejectsMalformedShopId() {
        String token = adminToken(Set.of("kitchen:view"));
        assertEquals(HttpStatus.BAD_REQUEST.value(),
                handshake("/ws/kitchen?token=" + token + "&shopId=abc").getStatus());
    }

    @Test
    @DisplayName("合法 admin 握手通过，连接属性带 merchantId / shopId / traceId / 用户 / 凭证到期时刻")
    void handshakeAcceptsAdminWithKitchenView() {
        String token = adminToken(Set.of("kitchen:view"));
        MockHttpServletResponse resp = new MockHttpServletResponse();
        Map<String, Object> attrs = new HashMap<>();

        long before = System.currentTimeMillis();
        boolean ok = handshakeInterceptor.beforeHandshake(
                request("/ws/kitchen?token=" + token + "&traceId=trace-abc&shopId=" + SHOP_1),
                new ServletServerHttpResponse(resp), null, attrs);

        assertTrue(ok, "持 kitchen:view 的 admin 必须能连上后厨屏");
        assertEquals(HttpStatus.OK.value(), resp.getStatus());
        assertEquals(merchantA, attrs.get(KitchenWsRegistry.ATTR_MERCHANT_ID));
        assertEquals(SHOP_1, attrs.get(KitchenWsRegistry.ATTR_SHOP_ID));
        assertEquals("trace-abc", attrs.get(KitchenWsRegistry.ATTR_TRACE_ID));
        assertNotNull(attrs.get(KitchenWsRegistry.ATTR_USER));

        // 投递复查到期要靠这个属性：必须是握手 JWT 的 exp（测试配置 60 分钟），不能缺、不能是过去
        Object exp = attrs.get(KitchenWsRegistry.ATTR_TOKEN_EXPIRES_AT);
        assertInstanceOf(Long.class, exp, "握手必须记录凭证到期时刻");
        assertTrue((Long) exp > before, "到期时刻必须在未来");
        assertTrue((Long) exp <= before + 61 * 60_000L, "到期时刻应与 JWT exp 一致（60 分钟）");
    }

    /* ==================== 1b. CR25-005 握手回查账号 / 令牌版本 / 商户状态 ==================== */

    @Test
    void review_disabledMerchantMustNotOpenKitchenSocket() {
        String token = adminToken(Set.of("kitchen:view"));
        assertEquals(HttpStatus.OK.value(), handshake("/ws/kitchen?token=" + token).getStatus(),
                "前置：商户正常时同一枚 token 能握手成功，否则下面的 401 证明不了是商户状态挡的");
        jdbc.update("UPDATE merchant SET status=0 WHERE id=?", merchantA);
        assertEquals(401, handshake("/ws/kitchen?token=" + token).getStatus());
    }

    @Test
    @DisplayName("账号被停用后，签名仍合法的旧 token 握手 401")
    void handshakeRejectsDisabledAccount() {
        String token = adminToken(Set.of("kitchen:view"));
        assertEquals(HttpStatus.OK.value(), handshake("/ws/kitchen?token=" + token).getStatus());

        jdbc.update("UPDATE admin_user SET status=0 WHERE id=?", ADMIN_A);
        assertEquals(HttpStatus.UNAUTHORIZED.value(), handshake("/ws/kitchen?token=" + token).getStatus(),
                "停用账号的 token 在过期前也不能连后厨");
    }

    @Test
    @DisplayName("登出（bump token_version）后旧 token 握手 401；重新登录签发的新版本 token 可连")
    void handshakeRejectsTokenRevokedByLogout() {
        String oldToken = adminToken(Set.of("kitchen:view"));          // ver=0
        assertEquals(HttpStatus.OK.value(), handshake("/ws/kitchen?token=" + oldToken).getStatus());

        // 真实撤销路径：AdminAuthService.logout / AdminAccountService.disable 都走这里
        TenantContext.runWithTenant(merchantA, () -> tokenRevocation.revokeAdmin(ADMIN_A));

        assertEquals(HttpStatus.UNAUTHORIZED.value(), handshake("/ws/kitchen?token=" + oldToken).getStatus(),
                "登出后旧 token 必须立刻失效，不能等自然过期");

        // 续期：重新登录拿到的 token 带账号当前版本（1），必须能连
        String renewed = jwtUtil.generate(ADMIN_A, TokenType.ADMIN, merchantA, false,
                Set.of("kitchen:view"), false, 0, 1);
        assertEquals(HttpStatus.OK.value(), handshake("/ws/kitchen?token=" + renewed).getStatus(),
                "重新登录后的新 token 必须能连，不能把账号永久锁在后厨外");
    }

    @Test
    @DisplayName("改角色（revokeAdminsOfRole）后，持旧权限的 token 握手 401")
    void handshakeRejectsTokenRevokedByRoleChange() {
        jdbc.update("INSERT INTO admin_user_role (id, merchant_id, user_id, role_id) VALUES (?,?,?,?)",
                ROLE_BIND_A, merchantA, ADMIN_A, ROLE_A_KITCHEN);
        String token = adminToken(Set.of("kitchen:view"));
        assertEquals(HttpStatus.OK.value(), handshake("/ws/kitchen?token=" + token).getStatus());

        // 角色权限变更 → 所有持该角色的账号版本 +1（AdminRoleService 更新角色权限时调用）
        TenantContext.runWithTenant(merchantA, () -> tokenRevocation.revokeAdminsOfRole(ROLE_A_KITCHEN));

        assertEquals(HttpStatus.UNAUTHORIZED.value(), handshake("/ws/kitchen?token=" + token).getStatus(),
                "JWT 里的权限点是登录时的快照，改角色后旧快照不能继续当通行证");
    }

    /* ==================== 2. 推送租户隔离 ==================== */

    @Test
    @DisplayName("A 商户的新单只推给 A 的在线后厨屏，B 的屏收不到")
    void pushGoesOnlyToOwnMerchantScreens() throws Exception {
        FakeWsSession screenA = connect(merchantA, null, "trace-a");
        FakeWsSession screenB = connect(merchantB, null, "trace-b");

        TenantContext.runWithTenant(merchantA, () -> kitchenService.push(ORDER_A));
        dispatcher.dispatchOnce();

        assertEquals(1, screenA.received.size(), "A 的屏应收到一条 kds.push");
        assertEquals(0, screenB.received.size(), "B 的屏一条也不能收到 —— 这是串店事故的分界线");

        JsonNode msg = objectMapper.readTree(screenA.received.get(0));
        assertEquals("kds.push", msg.path("type").asText());
        assertEquals(merchantA, msg.path("merchantId").asLong(), "每条推送必须带 merchant_id 供前端校验");
        assertEquals(ORDER_A, msg.path("orderId").asLong());
        assertFalse(msg.path("kitchenNo").asText().isBlank());
        assertEquals("trace-a", msg.path("traceId").asText(), "回带握手 traceId");
        assertTrue(msg.path("ts").asLong() > 0);

        // 投递完成要回写 local_message 状态，不能被下轮重复消费
        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM local_message WHERE merchant_id = ? AND topic = 'kds.push'",
                Integer.class, merchantA));
    }

    @Test
    @DisplayName("门店级订阅：只订阅其他门店的屏收不到，订阅全店的屏能收到")
    void shopSubscriptionFiltersDelivery() {
        FakeWsSession subscribedShop = connect(merchantA, SHOP_1, "t1");
        FakeWsSession otherShop = connect(merchantA, SHOP_OTHER, "t2");
        FakeWsSession allShops = connect(merchantA, null, "t3");

        TenantContext.runWithTenant(merchantA, () -> kitchenService.push(ORDER_A));
        dispatcher.dispatchOnce();

        assertEquals(1, subscribedShop.received.size());
        assertEquals(0, otherShop.received.size(), "订阅了别的门店，本单不推");
        assertEquals(1, allShops.received.size(), "不传 shopId = 订阅商户全部门店");
    }

    @Test
    @DisplayName("两个商户各有新单：各推各的屏，互不串扰")
    void bothMerchantsDispatchIndependently() {
        FakeWsSession screenA = connect(merchantA, null, "ta");
        FakeWsSession screenB = connect(merchantB, null, "tb");

        TenantContext.runWithTenant(merchantA, () -> kitchenService.push(ORDER_A));
        TenantContext.runWithTenant(merchantB, () -> kitchenService.push(ORDER_B));
        dispatcher.dispatchOnce();

        assertEquals(1, screenA.received.size());
        assertEquals(1, screenB.received.size());
        assertEquals(ORDER_A, parse(screenA.received.get(0)).path("orderId").asLong());
        assertEquals(ORDER_B, parse(screenB.received.get(0)).path("orderId").asLong());
    }

    @Test void dispatcherRefusesMismatchedParentShopThenRecoversOriginalMessage() {
        FakeWsSession a=connect(merchantA,SHOP_1,"actual");FakeWsSession b=connect(merchantA,SHOP_OTHER,"wrong");
        TenantContext.runWithTenant(merchantA,()->kitchenService.push(ORDER_A));
        jdbc.update("UPDATE kitchen_order SET shop_id=? WHERE order_id=?",SHOP_OTHER,ORDER_A);
        dispatcher.dispatchOnce();assertEquals(0,a.received.size());assertEquals(0,b.received.size());
        assertEquals(2,jdbc.queryForObject("SELECT status FROM local_message WHERE merchant_id=? AND topic='kds.push'",Integer.class,merchantA));
        jdbc.update("UPDATE kitchen_order SET shop_id=? WHERE order_id=?",SHOP_1,ORDER_A);
        jdbc.update("UPDATE local_message SET next_retry_at=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE merchant_id=? AND topic='kds.push'",merchantA);
        dispatcher.dispatchOnce();assertEquals(1,a.received.size());assertEquals(0,b.received.size());
        assertEquals(1,jdbc.queryForObject("SELECT status FROM local_message WHERE merchant_id=? AND topic='kds.push'",Integer.class,merchantA));
    }
    @Test void dispatcherRebuildsOrderIdRatherThanTrustingStoredPayload() {
        FakeWsSession a=connect(merchantA,SHOP_1,"actual");TenantContext.runWithTenant(merchantA,()->kitchenService.push(ORDER_A));
        jdbc.update("UPDATE local_message SET payload_json=JSON_SET(payload_json,'$.orderId',?,'$.sensitive','foreign') WHERE merchant_id=? AND topic='kds.push'",ORDER_B,merchantA);
        dispatcher.dispatchOnce();assertEquals(1,a.received.size());var event=parse(a.received.get(0));assertEquals(ORDER_A,event.path("orderId").asLong());assertFalse(event.has("sensitive"));
    }

    /* ==================== 3. 投递异常 ==================== */

    @Test
    @DisplayName("连接已坏：消息转失败重试（status=2），不丢也不算成功")
    void brokenSessionMarksFailedForRetry() {
        FakeWsSession broken = new FakeWsSession(merchantA, null, "broken", true,
                kdsUser(ADMIN_A, merchantA, 0), System.currentTimeMillis() + 60 * 60_000L);
        registry.register(broken);
        created.add(broken);

        TenantContext.runWithTenant(merchantA, () -> kitchenService.push(ORDER_A));
        dispatcher.dispatchOnce();

        assertEquals(Integer.valueOf(2), jdbc.queryForObject(
                "SELECT status FROM local_message WHERE merchant_id = ? AND topic = 'kds.push'",
                Integer.class, merchantA), "发送失败必须标记重试");
        assertEquals(Integer.valueOf(1), jdbc.queryForObject(
                "SELECT retry_count FROM local_message WHERE merchant_id = ? AND topic = 'kds.push'",
                Integer.class, merchantA));
        assertEquals(0, registry.onlineCount(merchantA), "坏连接必须被移出注册表");
    }

    @Test
    @DisplayName("无人在线也算投递完成 —— 重连后靠 K06 补拉，不能把 retry_count 烧完")
    void noOnlineClientStillMarksSent() {
        TenantContext.runWithTenant(merchantA, () -> kitchenService.push(ORDER_A));
        dispatcher.dispatchOnce();

        assertEquals(1, jdbc.queryForObject(
                "SELECT status FROM local_message WHERE merchant_id = ? AND topic = 'kds.push'",
                Integer.class, merchantA));
    }

    /* ==================== 4. 心跳 ==================== */

    @Test
    @DisplayName("客户端 ping 服务端回 pong（带 traceId）")
    void pingGetsPong() throws Exception {
        FakeWsSession session = connect(merchantA, null, "ping-trace");
        // handleMessage 是 public 入口（handleTextMessage 是 protected，包外不可见）
        wsHandler.handleMessage(session, new TextMessage("{\"type\":\"ping\"}"));

        assertEquals(1, session.received.size());
        JsonNode pong = parse(session.received.get(0));
        assertEquals("pong", pong.path("type").asText());
        assertEquals("ping-trace", pong.path("traceId").asText());
        assertTrue(pong.path("ts").asLong() > 0);
    }

    /* ==================== 5. K09 取消票广播 ==================== */

    @Test
    @DisplayName("人工取消票广播 kds.status(status=3)；幂等重放不重复广播")
    void manualCancelBroadcastsKdsStatus() throws Exception {
        FakeWsSession screen = connect(merchantA, null, "cancel-trace");
        TenantContext.runWithTenant(merchantA, () -> kitchenService.push(ORDER_A));
        Long koId = jdbc.queryForObject(
                "SELECT id FROM kitchen_order WHERE order_id = ?", Long.class, ORDER_A);

        FixtureActors.admin(jdbc,merchantA,77010L);
        try {
            TenantContext.runWithTenant(merchantA, () -> kitchenService.cancelManually(koId, 1, null));
            // 幂等重放：终态语义直接返回，不能再广播第二条
            TenantContext.runWithTenant(merchantA, () -> kitchenService.cancelManually(koId, 1, null));
        } finally {
            UserContext.clear();
        }

        assertEquals(1, screen.received.size(), "重放不能重复广播");
        JsonNode msg = parse(screen.received.get(0));
        assertEquals("kds.status", msg.path("type").asText());
        assertEquals(3, msg.path("status").asInt());
        assertEquals(merchantA, msg.path("merchantId").asLong(), "取消广播同样必须带 merchant_id 供前端校验");
        assertFalse(msg.path("kitchenNo").asText().isBlank());
    }

    /* ==================== 6. CR25-005 已连接会话：撤销 / 停用 / 停服 / 到期复查 ==================== */

    @Test
    @DisplayName("已连接的屏：账号停用后不再收单、连接被关闭（1008），消息按无人在线标记已发送")
    void connectedScreenOfDisabledAccountStopsReceivingAndIsClosed() {
        FakeWsSession screen = connect(merchantA, null, "disabled-account");
        assertEquals(1, registry.onlineCount(merchantA));

        jdbc.update("UPDATE admin_user SET status=0 WHERE id=?", ADMIN_A);

        TenantContext.runWithTenant(merchantA, () -> kitchenService.push(ORDER_A));
        dispatcher.dispatchOnce();

        assertEquals(0, screen.received.size(), "停用账号的屏一条订单数据都不能再收到");
        assertFalse(screen.isOpen(), "失权连接必须被服务端关闭");
        assertEquals(CloseStatus.POLICY_VIOLATION.getCode(), screen.closeStatus.getCode());
        assertEquals(0, registry.onlineCount(merchantA), "失权连接必须移出注册表");
        // 失权屏 ≠ 发送失败：等价于无人在线，标记已发送（K06 补拉），不能烧 retry_count
        assertEquals(Integer.valueOf(1), jdbc.queryForObject(
                "SELECT status FROM local_message WHERE merchant_id = ? AND topic = 'kds.push'",
                Integer.class, merchantA));
        assertEquals(Integer.valueOf(0), jdbc.queryForObject(
                "SELECT retry_count FROM local_message WHERE merchant_id = ? AND topic = 'kds.push'",
                Integer.class, merchantA));
    }

    @Test
    @DisplayName("登出撤销旧会话：旧连接被关、不收单；重新登录（新版本）后的连接照常收单")
    void connectedScreenIsClosedAfterLogoutAndRenewedConnectionReceives() {
        FakeWsSession stale = connect(merchantA, null, "stale");               // ver=0

        TenantContext.runWithTenant(merchantA, () -> tokenRevocation.revokeAdmin(ADMIN_A));
        FakeWsSession renewed = connectAs(kdsUser(ADMIN_A, merchantA, 1), merchantA, null, "renewed",
                System.currentTimeMillis() + 60 * 60_000L);

        TenantContext.runWithTenant(merchantA, () -> kitchenService.push(ORDER_A));
        dispatcher.dispatchOnce();

        assertEquals(0, stale.received.size(), "登出前建立的连接不能继续收单");
        assertFalse(stale.isOpen());
        assertEquals(1, renewed.received.size(), "重新登录后的连接必须正常收单（续期不能被误伤）");
        assertTrue(renewed.isOpen());
        assertEquals(ORDER_A, parse(renewed.received.get(0)).path("orderId").asLong());
        assertEquals(1, registry.onlineCount(merchantA));
    }

    @Test
    @DisplayName("改角色（revokeAdminsOfRole）后已连接的屏被关闭，不再收单")
    void connectedScreenIsClosedAfterRoleChange() {
        jdbc.update("INSERT INTO admin_user_role (id, merchant_id, user_id, role_id) VALUES (?,?,?,?)",
                ROLE_BIND_A, merchantA, ADMIN_A, ROLE_A_KITCHEN);
        FakeWsSession screen = connect(merchantA, null, "role-changed");

        TenantContext.runWithTenant(merchantA, () -> tokenRevocation.revokeAdminsOfRole(ROLE_A_KITCHEN));

        TenantContext.runWithTenant(merchantA, () -> kitchenService.push(ORDER_A));
        dispatcher.dispatchOnce();

        assertEquals(0, screen.received.size(), "降权后的旧连接不能继续收单");
        assertFalse(screen.isOpen());
        assertEquals(0, registry.onlineCount(merchantA));
    }

    @Test
    @DisplayName("商户停用：该商户所有在线屏被清扫关闭，其他商户的屏不受影响")
    void connectedScreensOfDisabledMerchantAreEvicted() {
        FakeWsSession screenA1 = connect(merchantA, null, "a1");
        FakeWsSession screenA2 = connect(merchantA, SHOP_1, "a2");
        FakeWsSession screenB = connect(merchantB, null, "b");
        assertEquals(0, registry.evictRevokedSessions(), "全部有效时清扫不能误关任何连接");
        assertTrue(screenA1.isOpen() && screenA2.isOpen() && screenB.isOpen());

        jdbc.update("UPDATE merchant SET status=0 WHERE id=?", merchantA);

        // 停服商户不再被 dispatcher 枚举，空闲连接只能靠定时清扫关掉
        assertEquals(2, registry.evictRevokedSessions(), "A 的两块屏都要被关");
        assertFalse(screenA1.isOpen());
        assertFalse(screenA2.isOpen());
        assertEquals(CloseStatus.POLICY_VIOLATION.getCode(), screenA1.closeStatus.getCode());
        assertEquals(0, registry.onlineCount(merchantA));
        assertTrue(screenB.isOpen(), "B 商户正常营业，不能被 A 的停用连带");
        assertEquals(1, registry.onlineCount(merchantB));
        assertEquals(0, screenA1.received.size() + screenA2.received.size());
    }

    @Test
    @DisplayName("token 到期的连接不再收单并被关闭；重新握手（续期）的连接照常收单")
    void expiredSessionIsClosedAndRenewedSessionReceives() {
        FakeWsSession expired = connectAs(kdsUser(ADMIN_A, merchantA, 0), merchantA, null, "expired",
                System.currentTimeMillis() - 1_000L);
        FakeWsSession renewed = connect(merchantA, null, "renewed");

        TenantContext.runWithTenant(merchantA, () -> kitchenService.push(ORDER_A));
        dispatcher.dispatchOnce();

        assertEquals(0, expired.received.size(), "握手时合法不等于永远合法：到期连接不能继续收单");
        assertFalse(expired.isOpen());
        assertEquals(CloseStatus.POLICY_VIOLATION.getCode(), expired.closeStatus.getCode());
        assertEquals(1, renewed.received.size(), "续期后的新连接必须收到同一条推送");
        assertEquals(1, registry.onlineCount(merchantA));
        // 投递本身成功（有一块屏收到），消息标记已发送
        assertEquals(Integer.valueOf(1), jdbc.queryForObject(
                "SELECT status FROM local_message WHERE merchant_id = ? AND topic = 'kds.push'",
                Integer.class, merchantA));
    }


    @Test void noShopSubscriptionStillUsesCurrentAuthorizedSet() {
        jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",ADMIN_A);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(7999801,?,?,?)",merchantA,ADMIN_A,SHOP_1);
        FakeWsSession limited=connect(merchantA,null,"limited");
        assertEquals(1,registry.deliver(merchantA,SHOP_1,"scope-test",objectMapper.createObjectNode()).delivered());
        assertEquals(0,registry.deliver(merchantA,SHOP_OTHER,"scope-test",objectMapper.createObjectNode()).delivered());
        assertEquals(1,limited.received.size());
        assertEquals(HttpStatus.FORBIDDEN.value(),handshake("/ws/kitchen?token="+adminToken(Set.of("kitchen:view"))+"&shopId="+SHOP_OTHER).getStatus());
        assertEquals(HttpStatus.FORBIDDEN.value(),handshake("/ws/kitchen?token="+adminToken(Set.of("kitchen:view"))+"&shopId="+SHOP_B).getStatus());
        assertNull(TenantContext.peekTenantId(),"WS resolver must restore thread tenant");
    }
    @Test void changedScopeStopsNextDeliveryAndFreshIdentityCanUseNewShop() {
        jdbc.update("UPDATE admin_user SET scope_mode='SET' WHERE id=?",ADMIN_A);
        jdbc.update("INSERT INTO admin_user_shop(id,merchant_id,user_id,shop_id) VALUES(7999801,?,?,?)",merchantA,ADMIN_A,SHOP_1);
        FakeWsSession old=connect(merchantA,null,"old");registry.deliver(merchantA,SHOP_1,"scope-test",objectMapper.createObjectNode());
        jdbc.update("UPDATE admin_user_shop SET shop_id=? WHERE user_id=?",SHOP_OTHER,ADMIN_A);
        TenantContext.runWithTenant(merchantA,()->tokenRevocation.revokeAdmin(ADMIN_A));
        registry.deliver(merchantA,SHOP_1,"scope-test",objectMapper.createObjectNode());assertFalse(old.open);assertEquals(1,old.received.size());
        FakeWsSession fresh=connectAs(kdsUser(ADMIN_A,merchantA,1),merchantA,null,"fresh",System.currentTimeMillis()+60000);
        registry.deliver(merchantA,SHOP_1,"scope-test",objectMapper.createObjectNode());assertEquals(0,fresh.received.size());
        registry.deliver(merchantA,SHOP_OTHER,"scope-test",objectMapper.createObjectNode());assertEquals(1,fresh.received.size());
    }
    @Test void liveRoleRemovalAndNoneScopeCannotKeepSocketPrivileges(){
        FakeWsSession active=connect(merchantA,null,"active");
        jdbc.update("DELETE FROM admin_role_permission WHERE merchant_id=? AND perm_id=7",merchantA);
        registry.deliver(merchantA,SHOP_1,"scope-test",objectMapper.createObjectNode());assertEquals(0,active.received.size());assertFalse(active.open);
        jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",ADMIN_B);
        FakeWsSession none=connect(merchantB,null,"none");registry.deliver(merchantB,SHOP_B,"scope-test",objectMapper.createObjectNode());assertEquals(0,none.received.size());assertFalse(none.open);
    }

    @Test void queuedDeliveryRechecksRevocationAfterSendLock() throws Exception {
        FakeWsSession screen = connect(merchantA, null, "queued-revoke");
        var result = new java.util.concurrent.atomic.AtomicReference<KitchenWsRegistry.Delivery>();
        var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread queued = new Thread(() -> {
            try { result.set(registry.deliver(merchantA, SHOP_1, "queued", objectMapper.createObjectNode())); }
            catch (Throwable e) { failure.set(e); }
        }, "queued-ws-delivery");
        synchronized (screen) {
            queued.start();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while (queued.getState() != Thread.State.BLOCKED && queued.isAlive() && System.nanoTime() < deadline)
                Thread.sleep(5);
            assertEquals(Thread.State.BLOCKED, queued.getState(), "delivery must actually wait on the send monitor");
            TenantContext.runWithTenant(merchantA, () -> tokenRevocation.revokeAdmin(ADMIN_A));
        }
        queued.join(5000);
        assertFalse(queued.isAlive()); assertNull(failure.get());
        assertEquals(0, result.get().delivered()); assertEquals(0, result.get().failed());
        assertTrue(screen.received.isEmpty(), "a queued event cannot use pre-lock authorization");
        assertFalse(screen.isOpen());
        FakeWsSession fresh = connectAs(kdsUser(ADMIN_A, merchantA, 1), merchantA, null,
                "fresh-after-queue", System.currentTimeMillis() + 60000);
        assertEquals(1, registry.deliver(merchantA, SHOP_1, "fresh", objectMapper.createObjectNode()).delivered());
        assertEquals(1, fresh.received.size());
    }

    /* ==================== helpers ==================== */

    private String adminToken(Set<String> permissions) {
        return jwtUtil.generate(ADMIN_A, TokenType.ADMIN, merchantA, false, permissions);
    }

    private void insertAdmin(long id, Long merchantId, String username) {
        jdbc.update("INSERT INTO admin_user (id, merchant_id, username, password_hash, is_super, status, token_version,scope_mode)"
                        + " VALUES (?,?,?,?,0,1,0,'ALL')",
                id, merchantId, username, "kds-ws-test-hash");
        if(id!=ADMIN_A_NO_PERM) {
            jdbc.update("INSERT INTO admin_role(id,merchant_id,role_code,name) VALUES(?,?,?,'KDS test')",id+200000,merchantId,"kds_"+id);
            jdbc.update("INSERT INTO admin_user_role(id,merchant_id,user_id,role_id) VALUES(?,?,?,?)",id+300000,merchantId,id,id+200000);
            for(long perm:List.of(7L,12L))jdbc.update("INSERT INTO admin_role_permission(id,merchant_id,role_id,perm_id) VALUES(?,?,?,?)",id*10+perm,merchantId,id+200000,perm);
        }
    }

    /** 握手通过后写进会话属性的身份（与 JwtUtil.toCurrentUser 对 adminToken 的结果一致） */
    private CurrentUser kdsUser(long userId, Long merchantId, int tokenVersion) {
        CurrentUser u = new CurrentUser();
        u.setUserId(userId);
        u.setTokenType(TokenType.ADMIN);
        u.setMerchantId(merchantId);
        u.setPermissions(Set.of("kitchen:view"));
        u.setTokenVersion(tokenVersion);
        return u;
    }

    private long adminIdOf(Long merchantId) {
        return merchantId.equals(merchantA) ? ADMIN_A : ADMIN_B;
    }

    private JsonNode parse(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 发起一次握手，返回 servlet 响应（只关心状态码） */
    private MockHttpServletResponse handshake(String uriWithQuery) {
        MockHttpServletResponse resp = new MockHttpServletResponse();
        handshakeInterceptor.beforeHandshake(
                request(uriWithQuery), new ServletServerHttpResponse(resp), null, new HashMap<>());
        return resp;
    }

    /** 构造握手请求（query 参数直接拼在 URI 上，浏览器 WS 客户端就是这么传 token 的） */
    private ServletServerHttpRequest request(String uriWithQuery) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", uriWithQuery);
        int q = uriWithQuery.indexOf('?');
        req.setRequestURI(q >= 0 ? uriWithQuery.substring(0, q) : uriWithQuery);
        if (q >= 0) {
            req.setQueryString(uriWithQuery.substring(q + 1));
        }
        return new ServletServerHttpRequest(req);
    }

    /** 以该商户的有效后厨账号（当前版本、1 小时后到期）建立一条假连接 */
    private FakeWsSession connect(Long merchantId, Long shopId, String traceId) {
        return connectAs(kdsUser(adminIdOf(merchantId), merchantId, 0), merchantId, shopId, traceId,
                System.currentTimeMillis() + 60 * 60_000L);
    }

    private FakeWsSession connectAs(CurrentUser user, Long merchantId, Long shopId, String traceId,
                                    long tokenExpiresAt) {
        FakeWsSession s = new FakeWsSession(merchantId, shopId, traceId, false, user, tokenExpiresAt);
        registry.register(s);
        created.add(s);
        return s;
    }

    /** 内存版 WebSocketSession：记下收到的消息与关闭状态；可指定发送时抛异常模拟坏连接 */
    private static class FakeWsSession implements WebSocketSession {

        private final String id = UUID.randomUUID().toString();
        private final Map<String, Object> attributes = new HashMap<>();
        private final List<String> received = new CopyOnWriteArrayList<>();
        private final boolean broken;
        private volatile boolean open = true;
        private volatile CloseStatus closeStatus;

        /** 与握手拦截器写入的属性一致：身份 + 凭证到期时刻也要带上，投递前复查靠它们 */
        FakeWsSession(Long merchantId, Long shopId, String traceId, boolean broken,
                      CurrentUser user, long tokenExpiresAt) {
            attributes.put(KitchenWsRegistry.ATTR_MERCHANT_ID, merchantId);
            if (shopId != null) {
                attributes.put(KitchenWsRegistry.ATTR_SHOP_ID, shopId);
            }
            attributes.put(KitchenWsRegistry.ATTR_TRACE_ID, traceId);
            attributes.put(KitchenWsRegistry.ATTR_USER, user);
            attributes.put(KitchenWsRegistry.ATTR_TOKEN_EXPIRES_AT, tokenExpiresAt);
            this.broken = broken;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public URI getUri() {
            return URI.create("ws://localhost/ws/kitchen");
        }

        @Override
        public org.springframework.http.HttpHeaders getHandshakeHeaders() {
            return new org.springframework.http.HttpHeaders();
        }

        @Override
        public Map<String, Object> getAttributes() {
            return attributes;
        }

        @Override
        public InetSocketAddress getLocalAddress() {
            return new InetSocketAddress(8080);
        }

        @Override
        public InetSocketAddress getRemoteAddress() {
            return new InetSocketAddress(39000);
        }

        @Override
        public String getAcceptedProtocol() {
            return null;
        }

        @Override
        public List<WebSocketExtension> getExtensions() {
            return List.of();
        }

        @Override
        public Principal getPrincipal() {
            return null;
        }

        @Override
        public int getBinaryMessageSizeLimit() {
            return 8192;
        }

        @Override
        public void setBinaryMessageSizeLimit(int limit) {
        }

        @Override
        public int getTextMessageSizeLimit() {
            return 8192;
        }

        @Override
        public void setTextMessageSizeLimit(int limit) {
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void sendMessage(WebSocketMessage<?> message) throws IOException {
            if (broken) {
                throw new IOException("connection reset by peer (simulated)");
            }
            received.add(((TextMessage) message).getPayload());
        }

        @Override
        public void close() throws IOException {
            open = false;
            closeStatus = CloseStatus.NORMAL;
        }

        @Override
        public void close(CloseStatus status) throws IOException {
            open = false;
            closeStatus = status;
        }
    }
}
