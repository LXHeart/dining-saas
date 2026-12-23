package com.dining.saas.module.kitchen.ws;

import com.dining.saas.message.LocalMessage;
import com.dining.saas.message.LocalMessageMapper;
import com.dining.saas.message.LocalMessageService;
import com.dining.saas.module.kitchen.entity.KitchenOrder;
import com.dining.saas.module.kitchen.mapper.KitchenOrderMapper;
import com.dining.saas.module.platform.service.PlatformMerchantService;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * K08 投递器 —— 消费本地消息 {@code kds.push}，把新单推到在线的后厨屏。
 *
 * <p>链路（README 第 7 节）：支付确认 → {@code KitchenService.push}（事务内落
 * {@code kitchen_order} + {@code local_message}，先落库再异步，进程崩了消息还在）→
 * 本投递器轮询 → {@link KitchenWsRegistry} 按 merchant 下发。
 *
 * <p>三条硬要求：
 * <ol>
 *   <li><b>必须逐商户跑</b>（{@code runWithTenant}）：消费端没有请求上下文，
 *       {@code local_message} 不在租户白名单里，不带 tenant 查询会被拦截器直接拦下 ——
 *       绝不能为此加 {@code @SkipTenant}（GuardTest 会拦，也不该开）；</li>
 *   <li><b>merchant 校验用消息行上的 {@code merchant_id}，不信 payload</b>：
 *       payload 是文本，行上的列才是落库时从 {@code TenantContext} 取的权威值；</li>
 *   <li><b>0 个在线连接也算投递成功</b>：后厨屏没开时消息标记已发送，重连后靠
 *       K06 断线补偿无条件补拉（防丢单三件套之一），不能让消息挂着反复重试 ——
 *       打烊时段没有屏幕在线，重试只会把 retry_count 烧完转「已放弃」。</li>
 * </ol>
 *
 * <p>只消费 {@code kds.push}；{@code order.paid} / {@code order.refunded} 属于
 * 会员权益域，不是本投递器的事（它们被跳过、留在队列里等各自的消费者）。
 *
 * <p>部署约定与 {@code JobConfig} 一致：多机部署时每台机器只推自己持有的连接，
 * {@code local_message} 的状态是全局的，多机同时投递需要改造（引 MQ 或按机器记账），
 * 单体阶段先靠配置约定 —— 与超时取消任务的约束相同。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KdsPushDispatcher {

    private static final int BATCH = 100;

    private final PlatformMerchantService platformMerchantService;
    private final LocalMessageMapper messageMapper;
    private final LocalMessageService messageService;
    private final KitchenOrderMapper kitchenOrderMapper;
    private final com.dining.saas.module.order.mapper.OrderMapper orderMapper;
    private final com.dining.saas.module.merchant.mapper.ShopMapper shopMapper;
    private final KitchenWsRegistry registry;
    private final ObjectMapper objectMapper;

    /** 每秒一轮：后厨屏要的是秒级实时，1s 轮询 + K06 兜底已足够 */
    @Scheduled(fixedDelay = 1000)
    public void dispatchOnce() {
        List<Long> merchantIds = platformMerchantService.kdsMerchantIds();
        for (Long merchantId : merchantIds) {
            try {
                TenantContext.runWithTenant(merchantId, () -> dispatchOneMerchant(merchantId));
            } catch (Exception e) {
                // 一家出错不能拖垮全局，但必须留下 ERROR —— 静默吞掉等于没有监控
                log.error("★ kds push dispatch failed for merchantId={}", merchantId, e);
            }
        }
    }

    private void dispatchOneMerchant(Long merchantId) {
        List<LocalMessage> messages = messageMapper.pending(LocalDateTime.now(), BATCH);
        for (LocalMessage m : messages) {
            if (!LocalMessage.TOPIC_KDS_PUSH.equals(m.getTopic())) {
                continue;
            }
            try {
                deliverKds(merchantId, m);
                messageService.markSent(m.getId());
            } catch (Exception e) {
                // 走 markFailed 的指数退避重试；8 次都发不出去转「已放弃」并告警
                messageService.markFailed(m.getId(), String.valueOf(e));
                log.warn("kds push deliver failed: merchantId={}, bizKey={}, err={}",
                        merchantId, m.getBizKey(), e.getMessage());
            }
        }
    }

    private void deliverKds(Long merchantId, LocalMessage m) throws Exception {
        JsonNode payload = objectMapper.readTree(m.getPayloadJson());
        String kitchenNo = payload.path("kitchenNo").asText(null);

        KitchenOrder ko = kitchenNo == null || kitchenNo.isBlank() ? null : kitchenOrderMapper.findByKitchenNo(kitchenNo);
        var order = ko == null ? null : orderMapper.selectById(ko.getOrderId());
        if (ko == null || order == null || !java.util.Objects.equals(m.getMerchantId(), merchantId)
                || !java.util.Objects.equals(ko.getMerchantId(), merchantId)
                || !java.util.Objects.equals(order.getMerchantId(), merchantId)
                || !java.util.Objects.equals(ko.getShopId(), order.getShopId())
                || shopMapper.selectById(order.getShopId()) == null)
            throw new IllegalStateException("厨房推送缺少可信原订单归属，等待核对");
        Long shopId = order.getShopId();
        // Only reconstruct the supported event fields from the verified parent.
        // A stored payload is not allowed to supply another order ID or arbitrary data.
        var trusted = objectMapper.createObjectNode();
        trusted.put("kitchenNo", ko.getKitchenNo()); trusted.put("orderId", order.getId());

        KitchenWsRegistry.Delivery r = registry.deliver(merchantId, shopId, LocalMessage.TOPIC_KDS_PUSH, trusted);
        if (r.delivered() == 0 && r.failed() > 0) {
            // 一个都没送到、且有连接发送失败：按失败走重试（哪怕部分送达也算成功，
            // 重复推送前端按 kitchenNo 去重，漏推只能靠 K06 兜底）
            throw new IllegalStateException(
                    "kds push 全部连接发送失败：failed=" + r.failed());
        }
        if (r.delivered() == 0) {
            log.debug("kds push no online client: merchantId={}, kitchenNo={}（重连后靠 K06 补拉）",
                    merchantId, kitchenNo);
        }
    }
}
