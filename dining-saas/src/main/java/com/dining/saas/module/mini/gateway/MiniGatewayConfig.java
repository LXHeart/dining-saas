package com.dining.saas.module.mini.gateway;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 登录网关实现的选择（照抄 {@code PayGatewayConfig} 的模式）。
 *
 * <p>开发/离线测试必须显式配置 {@code dining.mini.gateway=stub}；测试资源已明确选择。
 * 缺配置不提供登录网关，依赖它的服务无法装配，避免漏配时静默接受编造的登录身份。
 * 真实实现 {@code HttpWxLoginGateway} 以 {@code @Component} 自注册
 * （配 {@code http} 时生效），两个条件互斥不会共存。
 *
 * <p><b>生产必须显式配 {@code http}</b>：ProdConfigGuard 在 prod profile 上
 * 对 stub（或缺配置）直接启动失败 —— 按默认配置部署时任意编造的 code 都能
 * 伪造身份登录，这种事不允许静默发生（R11）。
 */
@Configuration
public class MiniGatewayConfig {

    @Bean(name = "stubWxLoginGateway")
    @ConditionalOnProperty(name = "dining.mini.gateway", havingValue = "stub")
    public WxLoginGateway stubWxLoginGateway() {
        return new StubWxLoginGateway();
    }
}
