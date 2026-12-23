package com.dining.saas.idempotent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.idempotent.entity.IdempotentRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface IdempotentRecordMapper extends BaseMapper<IdempotentRecord> {

    /**
     * 跨租户查询幂等记录。
     * 这里刻意不走租户拦截器：幂等键本身全局唯一，且查询发生在业务执行之前，
     * 加租户条件反而会让"平台级操作"查不到自己的记录。
     */
    @Select("SELECT * FROM idempotent_record WHERE idempotent_key = #{key} LIMIT 1")
    IdempotentRecord selectByKeyRaw(@Param("key") String key);
}
