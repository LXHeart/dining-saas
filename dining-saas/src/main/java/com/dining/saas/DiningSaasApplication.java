package com.dining.saas;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 餐饮点餐会员系统 · 多商家 SaaS。
 *
 * <p>启动前确认三件事：
 * <ol>
 *   <li>数据库已执行 {@code 点餐SaaS系统-DDL-v4.sql}（61 张表）；</li>
 *   <li>{@code dining.jwt.secret} 已改成随机值（≥32 字节），不要用它处复制的默认值；</li>
 *   <li>多机部署时 {@code dining.snowflake.worker-id} 必须各不相同，否则 ID 会撞。</li>
 * </ol>
 */
@SpringBootApplication
public class DiningSaasApplication {

    public static void main(String[] args) {
        if(com.dining.saas.module.merchant.service.OpeningLocalProfileIssuer.requested(args)){
            com.dining.saas.module.merchant.service.OpeningLocalProfileIssuer.execute(args);return;
        }
        SpringApplication.run(DiningSaasApplication.class, args);
    }
}
