package com.dining.saas.module.pay.gateway;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 支付网关实现的选择。
 *
 * <p>{@code dining.pay.gateway=stub} 时用假网关（测试环境），否则走真实 HTTP 网关。
 * bean 名必须是 {@code stubWxPayGateway} —— {@link HttpWxPayGateway} 靠
 * {@code @ConditionalOnMissingBean(name = "stubWxPayGateway")} 让位。
 */
@Configuration
public class PayGatewayConfig {

    @Bean(name = "stubWxPayGateway")
    @ConditionalOnProperty(name = "dining.pay.gateway", havingValue = "stub")
    public WxPayGateway stubWxPayGateway() {
        return new StubWxPayGateway();
    }
}
