package com.dining.saas.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 定时任务开关。
 *
 * <p>默认开启；集成测试里关掉（{@code dining.job.enabled=false}）——
 * 测试跑几十秒，任务一旦被触发就会去动真实数据，测试用例之间会互相干扰。
 *
 * <p>生产多机部署时<b>只能有一台机器开</b>，否则同一批超时订单会被两个实例各取消一次。
 * 更稳的做法是引 Quartz / XXL-Job 做分布式调度，单体阶段先靠配置约定。
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "dining.job.enabled", havingValue = "true", matchIfMissing = true)
public class JobConfig {
}
