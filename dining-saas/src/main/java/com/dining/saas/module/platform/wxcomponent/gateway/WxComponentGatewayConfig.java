package com.dining.saas.module.platform.wxcomponent.gateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 开放平台网关实现的选择。
 *
 * <p>与 {@code MiniGatewayConfig} 同一套机制：<b>默认走 stub</b>（{@code matchIfMissing}），
 * 生产接入第三方平台时显式配 {@code dining.wx.component-gateway=http} ——
 * 与支付网关（默认 http）方向相反，原因是开放平台凭证默认没有配置，
 * 默认出网只会换来一片超时日志。
 *
 * <p>开放平台三项凭证（appid / token / EncodingAESKey）从 {@code dining.wx.*} 读取，
 * 不配就有空默认值：第三方平台是路径 B 配套能力，没接入时不影响主链路。
 */
@Configuration
public class WxComponentGatewayConfig {

    @Bean(name = "stubWxComponentGateway")
    @ConditionalOnProperty(name = "dining.wx.component-gateway",
            havingValue = "stub", matchIfMissing = true)
    public WxComponentGateway stubWxComponentGateway(
            @Value("${dining.wx.component-app-id:}") String componentAppId,
            @Value("${dining.wx.component-token:}") String token,
            @Value("${dining.wx.component-aes-key:}") String encodingAesKey) {
        return new StubWxComponentGateway(componentAppId, token, encodingAesKey);
    }
}
