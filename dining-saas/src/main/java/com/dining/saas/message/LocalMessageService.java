package com.dining.saas.message;

import com.dining.saas.id.IdGenerator;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 本地消息：发布与重试。
 *
 * <p><b>发布必须在业务事务里</b>（{@code @Transactional} Propagation.REQUIRED），
 * 业务回滚消息也回滚 —— 订单都没支付成功，却发了一条"已支付"的消息出去，
 * 比不发更糟。
 *
 * <p>{@code uk_topic_biz} 保证同一业务键不会重复排队：
 * 回调重推、前端重复提交都不会产生第二条消息。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LocalMessageService {

    private static final int DEFAULT_MAX_RETRY = 8;

    private final LocalMessageMapper mapper;
    private final IdGenerator idGenerator;

    /**
     * 发布一条消息。同 topic + bizKey 已存在则跳过（幂等）。
     *
     * @return 新插入的消息；已存在时返回 null
     */
    public LocalMessage publish(String topic, String bizKey, String payloadJson) {
        Long merchantId = TenantContext.getTenantId();
        if (mapper.find(topic, bizKey) != null) {
            log.info("local message already queued: topic={}, bizKey={}", topic, bizKey);
            return null;
        }
        LocalMessage m = new LocalMessage();
        m.setId(idGenerator.nextId());
        m.setMerchantId(merchantId);
        m.setTopic(topic);
        m.setBizKey(bizKey);
        m.setPayloadJson(payloadJson);
        m.setStatus(0);
        m.setRetryCount(0);
        m.setMaxRetry(DEFAULT_MAX_RETRY);
        mapper.insert(m);
        log.info("local message queued: topic={}, bizKey={}, merchantId={}", topic, bizKey, merchantId);
        return m;
    }

    /**
     * 标记发送成功。
     *
     * <p>这里只设 {@code status} —— MP 的 {@code updateById} 默认只更新非 null 字段，
     * 所以不会顺手把 payload 清空。
     */
    public void markSent(Long id) {
        LocalMessage m = new LocalMessage();
        m.setId(id);
        m.setStatus(1);
        mapper.updateById(m);
    }

    /**
     * 标记失败并安排重试。重试次数用满后转为「已放弃」并告警 ——
     * 静默丢弃是最坏的处理方式，8 次都发不出去说明有真问题，必须有人去看。
     */
    @Transactional(rollbackFor = Exception.class)
    public void markFailed(Long id, String errorMsg) {
        LocalMessage src = mapper.selectById(id);
        if (src == null) {
            return;
        }
        int retry = src.getRetryCount() + 1;
        int max = src.getMaxRetry() == null ? DEFAULT_MAX_RETRY : src.getMaxRetry();

        LocalMessage m = new LocalMessage();
        m.setId(id);
        if (retry >= max) {
            m.setStatus(3);
            log.error("★ local message abandoned after {} retries: topic={}, bizKey={}, err={}",
                    retry, src.getTopic(), src.getBizKey(), errorMsg);
        } else {
            m.setStatus(2);
            // 指数退避：1min → 2min → 4min …，别把下游打死
            m.setNextRetryAt(LocalDateTime.now().plusMinutes(1L << Math.min(retry, 6)));
        }
        m.setRetryCount(retry);
        m.setErrorMsg(errorMsg == null ? null : errorMsg.substring(0, Math.min(errorMsg.length(), 500)));
        mapper.updateById(m);
    }
}
