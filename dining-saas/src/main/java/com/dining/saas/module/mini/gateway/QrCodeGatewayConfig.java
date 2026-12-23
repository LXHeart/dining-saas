package com.dining.saas.module.mini.gateway;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 小程序码网关实现的选择（照抄 {@code MiniGatewayConfig} 的模式）。
 *
 * <p>{@code dining.qrcode.gateway}：{@code stub}（缺省，matchIfMissing）/ {@code http}，
 * 独立于 {@code dining.mini.gateway} —— per-capability 网关开关先例（pay/mini 分离）。
 * 不配时默认 stub，保证测试与本地环境不依赖真实网络；真实实现
 * {@code HttpWxQrCodeGateway} 以 {@code @Component} 自注册（配 {@code http} 时生效），
 * 两个条件互斥不会共存。
 *
 * <p><b>生产必须显式配 {@code http}</b>：ProdConfigGuard 在 prod profile 上对 stub
 * （或缺配置）直接启动失败 —— stub 物料是可印刷的假码（占位图自带「非生产物料」
 * 标注但绝不能流入门店），比报错更危险的是静默产出假物料（R16）。
 */
@Configuration
public class QrCodeGatewayConfig {

    @Bean(name = "stubWxQrCodeGateway")
    @ConditionalOnProperty(name = "dining.qrcode.gateway", havingValue = "stub", matchIfMissing = true)
    public WxQrCodeGateway stubWxQrCodeGateway() {
        return new StubWxQrCodeGateway();
    }
}
