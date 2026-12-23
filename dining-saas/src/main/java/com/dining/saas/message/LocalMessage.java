package com.dining.saas.message;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 本地消息（{@code local_message}）—— 可靠异步的最后一道保险。
 *
 * <p>推 KDS、发积分、发成长值、发券都走这里。<b>先落库再异步</b>，
 * 进程挂了消息还在，重启能接着发；直接调 HTTP 或者丢给 MQ，挂了就真丢了。
 *
 * <p><b>消费端必须显式设置租户上下文</b>（{@code merchant_id} 就存在这一行里）。
 * 这是多租户系统最经典的事故：消费端没有请求上下文，租户拦截器拿不到值就抛异常，
 * 于是有人"顺手"加了个跳过租户的口子 —— 口子一开，全表数据就串了。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("local_message")
public class LocalMessage extends BaseEntity {

    public static final String TOPIC_KDS_PUSH = "kds.push";
    public static final String TOPIC_ORDER_PAID = "order.paid";
    public static final String TOPIC_ORDER_REFUNDED = "order.refunded";

    private String topic;
    private String bizKey;
    private String payloadJson;

    /** 0待发送 1已发送 2发送失败 3已放弃 */
    private Integer status;
    private Integer retryCount;
    private Integer maxRetry;
    private LocalDateTime nextRetryAt;
    private String errorMsg;
}
