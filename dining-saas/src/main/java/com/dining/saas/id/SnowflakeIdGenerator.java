package com.dining.saas.id;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 雪花 ID 生成器。
 *
 * <p>为什么不用数据库自增：
 * <ul>
 *   <li>自增 ID 对外暴露会泄露业务规模（"你一共有多少订单"），方案 9.1 第 7 条明确禁止；</li>
 *   <li>分库分表后自增不可用。</li>
 * </ul>
 *
 * <p><b>时钟回拨</b>：回拨 5ms 内自旋等待，超过则直接抛异常 —— 宁可失败也不能生成重复 ID，
 * 重复 ID 会静默覆盖数据，是查不出来的那种错。
 */
@Slf4j
@Component
public class SnowflakeIdGenerator implements IdGenerator {

    /** 起始时间戳：2026-01-01 00:00:00 */
    private static final long EPOCH = 1767196800000L;

    private static final long WORKER_ID_BITS = 5L;
    private static final long DATACENTER_ID_BITS = 5L;
    private static final long SEQUENCE_BITS = 12L;

    private static final long MAX_WORKER_ID = ~(-1L << WORKER_ID_BITS);
    private static final long MAX_DATACENTER_ID = ~(-1L << DATACENTER_ID_BITS);

    private static final long WORKER_ID_SHIFT = SEQUENCE_BITS;
    private static final long DATACENTER_ID_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS;
    private static final long TIMESTAMP_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS + DATACENTER_ID_BITS;

    private static final long SEQUENCE_MASK = ~(-1L << SEQUENCE_BITS);

    private final long workerId;
    private final long datacenterId;

    private long sequence = 0L;
    private long lastTimestamp = -1L;

    public SnowflakeIdGenerator(@Value("${dining.snowflake.worker-id:0}") long workerId,
                                @Value("${dining.snowflake.datacenter-id:0}") long datacenterId) {
        if (workerId > MAX_WORKER_ID || workerId < 0) {
            throw new IllegalArgumentException("workerId 超出范围 [0," + MAX_WORKER_ID + "]");
        }
        if (datacenterId > MAX_DATACENTER_ID || datacenterId < 0) {
            throw new IllegalArgumentException("datacenterId 超出范围 [0," + MAX_DATACENTER_ID + "]");
        }
        this.workerId = workerId;
        this.datacenterId = datacenterId;
    }

    @Override
    public synchronized long nextId() {
        long timestamp = System.currentTimeMillis();

        if (timestamp < lastTimestamp) {
            long offset = lastTimestamp - timestamp;
            if (offset <= 5) {
                // 小回拨：自旋等一会儿
                try {
                    wait(offset << 1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new BizException(ResultCode.SYSTEM_ERROR, "生成 ID 被中断");
                }
                timestamp = System.currentTimeMillis();
                if (timestamp < lastTimestamp) {
                    throw new BizException(ResultCode.SYSTEM_ERROR, "时钟回拨，拒绝生成 ID");
                }
            } else {
                log.error("时钟回拨 {}ms，拒绝生成 ID", offset);
                throw new BizException(ResultCode.SYSTEM_ERROR, "服务器时钟异常，拒绝生成 ID");
            }
        }

        if (timestamp == lastTimestamp) {
            sequence = (sequence + 1) & SEQUENCE_MASK;
            if (sequence == 0) {
                // 同一毫秒内序列用尽，等到下一毫秒
                timestamp = tilNextMillis(lastTimestamp);
            }
        } else {
            sequence = 0L;
        }

        lastTimestamp = timestamp;

        return ((timestamp - EPOCH) << TIMESTAMP_SHIFT)
                | (datacenterId << DATACENTER_ID_SHIFT)
                | (workerId << WORKER_ID_SHIFT)
                | sequence;
    }

    private long tilNextMillis(long lastTimestamp) {
        long timestamp = System.currentTimeMillis();
        while (timestamp <= lastTimestamp) {
            timestamp = System.currentTimeMillis();
        }
        return timestamp;
    }
}
