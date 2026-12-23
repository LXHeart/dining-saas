package com.dining.saas.module.mini.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.mini.entity.CustomerIdentity;
import org.apache.ibatis.annotations.*;

@Mapper
public interface CustomerIdentityMapper extends BaseMapper<CustomerIdentity> {
    @Select("SELECT * FROM customer_identity WHERE id=#{id} FOR UPDATE")
    CustomerIdentity lockById(@Param("id") Long id);
    @Update("UPDATE customer_identity SET token_version=token_version+1 WHERE id=#{id}")
    int revoke(@Param("id") Long id);
}
