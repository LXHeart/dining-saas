package com.dining.saas.message;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/** 本地消息。 */
@Mapper
public interface LocalMessageMapper extends BaseMapper<LocalMessage> {

    @Select("SELECT * FROM local_message WHERE topic = #{topic} AND biz_key = #{bizKey}")
    LocalMessage find(@Param("topic") String topic, @Param("bizKey") String bizKey);

    /**
     * 拉待重试的消息。{@code status = 2} 的也要拉 —— 已经失败过一次不代表要放弃，
     * 只是要等到 {@code next_retry_at} 之后。
     */
    @Select("""
            SELECT * FROM local_message
             WHERE status IN (0, 2)
               AND (next_retry_at IS NULL OR next_retry_at <= #{now})
               AND retry_count < max_retry
             ORDER BY id ASC
             LIMIT #{limit}
            """)
    List<LocalMessage> pending(@Param("now") LocalDateTime now, @Param("limit") int limit);
}
