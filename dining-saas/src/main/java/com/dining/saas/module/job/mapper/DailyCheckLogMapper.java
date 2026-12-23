package com.dining.saas.module.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.job.entity.DailyCheckLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 日结对账日志。 */
@Mapper
public interface DailyCheckLogMapper extends BaseMapper<DailyCheckLog> {

    @Select("""
            SELECT * FROM daily_check_log
             WHERE merchant_id = #{merchantId} AND check_date = #{date} AND check_type = #{type}
            """)
    DailyCheckLog find(@Param("merchantId") Long merchantId,
                       @Param("date") java.time.LocalDate date,
                       @Param("type") int type);

    /**
     * 同一天同一类型只保留一条 —— 定时任务可能被手动补跑，
     * 先删再插会破坏「历史上对过几次」的痕迹，所以走 upsert。
     */
    @Insert("""
            INSERT INTO daily_check_log
              (id, merchant_id, check_date, check_type, expected_amount, actual_amount,
               diff_amount, status, detail_json, checked_at, window_from, window_to, created_at)
            VALUES
              (#{e.id}, #{e.merchantId}, #{e.checkDate}, #{e.checkType}, #{e.expectedAmount},
               #{e.actualAmount}, #{e.diffAmount}, #{e.status}, #{e.detailJson}, #{e.checkedAt}, #{e.windowFrom}, #{e.windowTo}, NOW(3))
            ON DUPLICATE KEY UPDATE
               expected_amount = VALUES(expected_amount),
               actual_amount   = VALUES(actual_amount),
               diff_amount     = VALUES(diff_amount),
               status          = VALUES(status),
               detail_json     = VALUES(detail_json),
               checked_at      = VALUES(checked_at),
               window_from     = VALUES(window_from),
               window_to       = VALUES(window_to)
            """)
    int upsert(@Param("e") DailyCheckLog e);
}
