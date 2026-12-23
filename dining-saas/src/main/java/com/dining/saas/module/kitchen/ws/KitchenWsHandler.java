package com.dining.saas.module.kitchen.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;

/**
 * K08 WebSocket 消息处理器。
 *
 * <p>上行通道<b>不承载任何业务指令</b>：K02 接单、K03/K04 完成、K05 退菜
 * 全部走 HTTP 接口（那里有 {@code @RequirePermission} 与事务），
 * WS 只做「服务端 → 后厨屏」的单向推单 + 心跳应答。
 * 在 WS 上开放业务操作等于绕过整套权限/事务边界。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KitchenWsHandler extends TextWebSocketHandler {

    private final KitchenWsRegistry registry;
    private final ObjectMapper objectMapper;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        registry.register(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        JsonNode node;
        try {
            node = objectMapper.readTree(message.getPayload());
        } catch (IOException e) {
            log.debug("kds ws ignore non-json message: sessionId={}", session.getId());
            return;
        }
        // 只认 {"type":"ping"}；间隔建议 30s，3 次未应答由客户端判定断线重连
        if (!"ping".equals(node.path("type").asText())) {
            return;
        }
        ObjectNode pong = objectMapper.createObjectNode();
        pong.put("type", "pong");
        pong.put("traceId", String.valueOf(session.getAttributes().get(KitchenWsRegistry.ATTR_TRACE_ID)));
        pong.put("ts", System.currentTimeMillis());
        synchronized (session) {
            if (session.isOpen()) {
                session.sendMessage(new TextMessage(pong.toString()));
            }
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.info("kds ws transport error: sessionId={}, err={}", session.getId(), exception.getMessage());
        registry.remove(session);
        closeQuietly(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus) {
        registry.remove(session);
    }

    private void closeQuietly(WebSocketSession session) {
        try {
            session.close(CloseStatus.SERVER_ERROR);
        } catch (IOException ignored) {
            // 关不上的连接交给容器超时回收
        }
    }
}
