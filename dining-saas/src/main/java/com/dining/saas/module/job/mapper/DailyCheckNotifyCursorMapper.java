package com.dining.saas.module.job.mapper;

import com.dining.saas.module.job.entity.DailyCheckNotifyCursor;
import org.apache.ibatis.annotations.*;
import java.time.*;

@Mapper
public interface DailyCheckNotifyCursorMapper {
    @Select("SELECT * FROM daily_check_notify_cursor WHERE merchant_id=#{merchantId}")
    DailyCheckNotifyCursor find(@Param("merchantId") Long merchantId);
    @Select("SELECT * FROM daily_check_notify_cursor WHERE merchant_id=#{merchantId} FOR UPDATE")
    DailyCheckNotifyCursor lock(@Param("merchantId") Long merchantId);
    @Insert("""
        INSERT INTO daily_check_notify_cursor (merchant_id,first_date,next_date,version,last_attempt_at)
        VALUES (#{merchantId},#{firstDate},#{firstDate},0,#{now})
        ON DUPLICATE KEY UPDATE merchant_id=VALUES(merchant_id)
        """)
    int initialize(@Param("merchantId") Long merchantId, @Param("firstDate") LocalDate firstDate,
                   @Param("now") LocalDateTime now);
    @Update("""
        UPDATE daily_check_notify_cursor SET next_date=#{e.nextDate},version=version+1,
          last_attempt_at=#{e.lastAttemptAt},last_success_at=#{e.lastSuccessAt},last_error=#{e.lastError},
          unresolved_after_time=#{e.unresolvedAfterTime},unresolved_after_id=#{e.unresolvedAfterId},
          unresolved_pass_to=#{e.unresolvedPassTo}
        WHERE merchant_id=#{e.merchantId} AND version=#{e.version}
        """)
    int save(@Param("e") DailyCheckNotifyCursor cursor);
    @Update("""
        UPDATE daily_check_notify_cursor SET last_attempt_at=#{now},last_error=#{error},version=version+1
        WHERE merchant_id=#{merchantId} AND version=#{version}
        """)
    int recordFailure(@Param("merchantId") Long merchantId,@Param("version") long version,
                      @Param("now") LocalDateTime now,@Param("error") String error);
}
