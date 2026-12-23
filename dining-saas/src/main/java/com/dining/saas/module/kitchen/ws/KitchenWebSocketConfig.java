package com.dining.saas.module.kitchen.ws;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * K08 实时推单 —— WebSocket 端点注册（{@code /ws/kitchen}）。
 *
 * <p><b>握手不在 MVC 拦截器链上</b>：{@code AuthInterceptor} 挂在
 * {@code WebMvcConfigurer#addInterceptors} 上，只对 RequestMapping 生效；
 * WebSocket 升级请求走的是 {@code WebSocketHandlerMapping}，
 * 所以 token / token_type / merchant_id / {@code kitchen:view} 全部由
 * {@link KitchenHandshakeInterceptor} 在握手阶段自行校验 ——
 * 这是清单 K08 注释里点名的「最容易绕过租户拦截器的地方」。
 */
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class KitchenWebSocketConfig implements WebSocketConfigurer {

    private final KitchenWsHandler kitchenWsHandler;
    private final KitchenHandshakeInterceptor handshakeInterceptor;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(kitchenWsHandler, "/ws/kitchen")
                .addInterceptors(handshakeInterceptor)
                // 后厨屏是商户 Web 后台页面，跨域放行交给网关；单体阶段先全放开
                .setAllowedOrigins("*");
    }
}
