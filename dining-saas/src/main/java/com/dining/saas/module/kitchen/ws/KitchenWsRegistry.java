package com.dining.saas.module.kitchen.ws;

import com.dining.saas.common.BizException;
import com.dining.saas.security.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * KDS 在线连接注册表：谁（merchant / shop）连着，推单就下发给谁。
 *
 * <p><b>租户隔离靠这里的精确匹配</b>：按 merchantId 分桶，投递时只遍历该商户的连接，
 * A 商户的推单永远不会出现在 B 商户的后厨屏上 —— 这是服务端的 merchant 校验；
 * 同时每条推送都带 {@code merchantId}，前端发现对不上要立即断开重连（清单 K08 注释），
 * 这是客户端侧的双保险。
 *
 * <p><b>CR25-005：握手合法 ≠ 永远合法。</b>长连接会跨过账号停用、退出登录、改角色、
 * 商户停服和 token 自然到期，所以每次投递前都用握手时写入的身份
 * （{@link #ATTR_USER} / {@link #ATTR_TOKEN_EXPIRES_AT}）复查一遍
 * {@link KitchenHandshakeInterceptor#verifyLive(CurrentUser)}；失权连接不发消息、
 * 移出注册表并以 1008 关闭。没有推送经过的空闲连接由 {@link #evictRevokedSessions()}
 * 定时清扫，保证停用 / 撤销后相关连接在一个周期内被关掉。
 *
 * <p>{@code WebSocketSession.sendMessage} 不是线程安全的（并发写会抛
 * {@code IllegalStateException: TEXT_PARTIAL_WRITING}），所以每个连接的发送都加锁串行。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KitchenWsRegistry {

    public static final String ATTR_USER = "kdsUser";
    public static final String ATTR_MERCHANT_ID = "kdsMerchantId";
    public static final String ATTR_SHOP_ID = "kdsShopId";
    public static final String ATTR_TRACE_ID = "kdsTraceId";
    /** 握手所用 JWT 的到期时刻（epoch millis）；到期后连接不再接收推送并被关闭 */
    public static final String ATTR_TOKEN_EXPIRES_AT = "kdsTokenExpiresAt";

    /** 状态变更消息类型（清单 K08 契约：kds.status，票取消/状态推进时直发，K06 兜底） */
    public static final String TYPE_KDS_STATUS = "kds.status";

    /** 失权连接清扫周期：空闲连接最晚在这个时间内被关掉（投递路径是即时的） */
    private static final long EVICT_INTERVAL_MS = 10_000L;

    private final KitchenHandshakeInterceptor accessGuard;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** merchantId → 该商户的在线后厨屏连接 */
    private final Map<Long, Set<WebSocketSession>> byMerchant = new ConcurrentHashMap<>();

    public void register(WebSocketSession session) {
        Long merchantId = attrMerchantId(session);
        if (merchantId == null) {
            // 握手拦截器保证会写入；到这说明握手链路被绕过，直接不收
            log.warn("kds ws register skipped: no merchantId on session {}", session.getId());
            return;
        }
        byMerchant.computeIfAbsent(merchantId, k -> new CopyOnWriteArraySet<>()).add(session);
        log.info("kds ws registered: sessionId={}, merchantId={}, online={}",
                session.getId(), merchantId, byMerchant.get(merchantId).size());
    }

    public void remove(WebSocketSession session) {
        Long merchantId = attrMerchantId(session);
        if (merchantId == null) {
            return;
        }
        Set<WebSocketSession> sessions = byMerchant.get(merchantId);
        if (sessions != null && sessions.remove(session) && sessions.isEmpty()) {
            byMerchant.remove(merchantId, sessions);
        }
        log.info("kds ws removed: sessionId={}, merchantId={}", session.getId(), merchantId);
    }

    public int onlineCount(Long merchantId) {
        Set<WebSocketSession> sessions = byMerchant.get(merchantId);
        return sessions == null ? 0 : sessions.size();
    }

    /** 一次投递的结果：送达几个连接、几个连接发送失败 */
    public record Delivery(int delivered, int failed) {
    }

    /**
     * 下发一条推送。
     *
     * <p>投递前逐连接复查身份（账号状态 / 令牌版本 / 商户状态 / token 到期）；
     * 失权连接<b>不计入 failed</b>：它等价于「这块屏不在线」，消息按无人在线处理
     * （标记已发送，重连后靠 K06 补拉），不能把 retry_count 烧在一个已经没资格收单的连接上。
     *
     * @param merchantId 消息归属商户（来自 local_message.merchant_id，不来自 payload）
     * @param shopId     厨房单门店；订阅了具体门店的连接只在门店一致时收到，订阅全店的都能收到
     * @param type       消息类型（kds.push）
     * @param payload    已落库的业务字段（kitchenNo / orderId ...）
     * @return 送达 / 失败的连接数（由调用方决定算不算投递成功）
     */
    public Delivery deliver(Long merchantId, Long shopId, String type, JsonNode payload) {
        Set<WebSocketSession> sessions = byMerchant.get(merchantId);
        if (sessions == null || sessions.isEmpty()) {
            return new Delivery(0, 0);
        }
        int delivered = 0;
        int failed = 0;
        for (WebSocketSession session : sessions) {
            // Check only after acquiring the send lock: a queued delivery must not
            // reuse authorization resolved before an earlier slow send/revocation.
            synchronized (session) {
                if (!session.isOpen()) { remove(session); continue; }
                String revoked = revokedReason(session);
                if (revoked != null) { evict(session, revoked); continue; }
                CurrentUser recipient = (CurrentUser) session.getAttributes().get(ATTR_USER);
                if (recipient.getShopScope() == null || !recipient.getShopScope().allows(shopId)) continue;
                Long subscribed = attrShopId(session);
                if (subscribed != null && !subscribed.equals(shopId)) continue;
                ObjectNode envelope = objectMapper.createObjectNode();
                if (payload instanceof ObjectNode o) envelope.setAll(o);
                else if (payload != null) envelope.set("payload", payload);
                envelope.put("type", type);
                envelope.put("merchantId", String.valueOf(merchantId));
                envelope.put("shopId", String.valueOf(shopId));
                if (envelope.hasNonNull("orderId")) envelope.put("orderId", envelope.get("orderId").asText());
                envelope.put("traceId", String.valueOf(session.getAttributes().get(ATTR_TRACE_ID)));
                envelope.put("ts", System.currentTimeMillis());
                try {
                    session.sendMessage(new TextMessage(envelope.toString()));
                    delivered++;
                } catch (IOException | IllegalStateException e) {
                    failed++;
                    log.warn("kds ws send failed, dropping session: sessionId={}, err={}",
                            session.getId(), e.getMessage());
                    remove(session);
                    closeQuietly(session, CloseStatus.SERVER_ERROR);
                }
            }
        }
        return new Delivery(delivered, failed);
    }

    /**
     * 定时清扫入口。测试环境 {@code dining.job.enabled=false} 不加载 {@code JobConfig}
     * （没有 @EnableScheduling），不会被调度，由用例直接调 {@link #evictRevokedSessions()}。
     */
    @Scheduled(fixedDelay = EVICT_INTERVAL_MS)
    public void evictRevokedSessionsScheduled() {
        evictRevokedSessions();
    }

    /**
     * 清扫所有在线连接：失权（账号停用 / 令牌撤销 / 商户停服 / token 到期）的连接立即关闭。
     *
     * <p>投递路径只能覆盖「有新单推过来」的连接；商户停服后 {@code KdsPushDispatcher}
     * 根本不会再为它投递，空闲的屏只能靠这里关掉。身份复查过程中的非业务异常（例如数据库
     * 瞬断）失败关闭，避免沿用无法确认的旧权限；客户端恢复后重新连接。
     *
     * @return 本轮关闭的连接数
     */
    public int evictRevokedSessions() {
        int evicted = 0;
        for (Set<WebSocketSession> sessions : byMerchant.values()) {
            for (WebSocketSession session : sessions) {
                // verifyLive refreshes the recipient state; serialize with delivery.
                synchronized (session) {
                    if (!session.isOpen()) { remove(session); continue; }
                    String reason = revokedReason(session);
                    if (reason != null) { evict(session, reason); evicted++; }
                }
            }
        }
        return evicted;
    }

    /**
     * 连接是否仍有资格收单。
     *
     * @return null = 仍有效；否则为面向用户的失权原因（随 1008 关闭帧回给前端）
     */
    private String revokedReason(WebSocketSession session) {
        Object exp = session.getAttributes().get(ATTR_TOKEN_EXPIRES_AT);
        if (!(exp instanceof Long expiresAt)) {
            // 握手必写；缺失说明不是经握手建立的会话，宁可关掉
            return "会话缺少凭证到期信息，请重新登录";
        }
        if (expiresAt <= System.currentTimeMillis()) {
            return "登录凭证已到期，请重新登录";
        }
        Object u = session.getAttributes().get(ATTR_USER);
        if (!(u instanceof CurrentUser user)) {
            return "会话缺少登录身份，请重新登录";
        }
        try {
            accessGuard.verifyLive(user);
            return null;
        } catch (BizException e) {
            return e.getMessage();
        } catch (RuntimeException e) {
            log.warn("KDS authorization lookup failed; refusing delivery for session {}",session.getId());
            return "授权状态暂不可确认，请重新连接";
        }
    }

    private void evict(WebSocketSession session, String reason) {
        remove(session);
        Object u = session.getAttributes().get(ATTR_USER);
        Long userId = u instanceof CurrentUser cu ? cu.getUserId() : null;
        log.warn("kds ws session evicted: sessionId={}, userId={}, merchantId={}, reason={}",
                session.getId(), userId, attrMerchantId(session), reason);
        closeQuietly(session, CloseStatus.POLICY_VIOLATION.withReason(reason));
    }

    private void closeQuietly(WebSocketSession session, CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException ignored) {
            // 关不上的连接交给容器超时回收
        }
    }

    private Long attrMerchantId(WebSocketSession session) {
        Object v = session.getAttributes().get(ATTR_MERCHANT_ID);
        return v instanceof Long l ? l : null;
    }

    private Long attrShopId(WebSocketSession session) {
        Object v = session.getAttributes().get(ATTR_SHOP_ID);
        return v instanceof Long l ? l : null;
    }
}
