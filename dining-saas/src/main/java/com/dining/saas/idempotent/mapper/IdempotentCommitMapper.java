package com.dining.saas.idempotent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.idempotent.entity.IdempotentCommit;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 幂等提交凭证（执行栅栏）。
 *
 * <p>查询方式与 {@link IdempotentRecordMapper#selectByKeyRaw} 一致：
 * 幂等键本身已含租户命名空间，按键精确查一行。
 */
@Mapper
public interface IdempotentCommitMapper extends BaseMapper<IdempotentCommit> {

    @Select("SELECT * FROM idempotent_commit WHERE idempotent_key = #{key} LIMIT 1")
    IdempotentCommit selectByKeyRaw(@Param("key") String key);
}
