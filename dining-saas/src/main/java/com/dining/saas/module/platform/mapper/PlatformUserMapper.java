package com.dining.saas.module.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.platform.entity.PlatformUser;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** PlatformUser —— 平台层表，不参与租户隔离。 */
@Mapper
public interface PlatformUserMapper extends BaseMapper<PlatformUser> {

    /** 令牌版本自增（R12）：停用/改密/降权/退出后旧 JWT 立即失效 */
    @Update("UPDATE platform_user SET token_version = token_version + 1 WHERE id = #{id}")
    int bumpTokenVersion(@Param("id") Long id);
}
