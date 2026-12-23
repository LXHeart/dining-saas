package com.dining.saas.module.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.account.entity.AdminUser;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AdminUserMapper extends BaseMapper<AdminUser> {

    /** 令牌版本自增（R12）：停用/改密/降权/退出后旧 JWT 立即失效 */
    @Update("UPDATE admin_user SET token_version = token_version + 1, authorization_version = authorization_version + 1 WHERE id = #{id}")
    int bumpTokenVersion(@Param("id") Long id);
}
