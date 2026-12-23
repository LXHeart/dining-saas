package com.dining.saas.module.member.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 会员等级配置。 */
@Mapper
public interface MemberLevelConfigMapper extends BaseMapper<MemberLevelConfig> {

    @Select("""
            SELECT * FROM member_level_config
             WHERE status = 1
             ORDER BY level ASC
            """)
    List<MemberLevelConfig> activeList();

    /**
     * 按累计成长值判等级：取阈值不超过当前成长值的最高等级。
     *
     * <p>查不到任何配置时返回 null —— 商户没配等级就维持 1 级，
     * 不要自作主张造一套默认等级出来。
     */
    @Select("""
            SELECT * FROM member_level_config
             WHERE status = 1 AND growth_threshold <= #{total}
             ORDER BY growth_threshold DESC
             LIMIT 1
            """)
    MemberLevelConfig levelOf(@Param("total") int total);

    /**
     * MB07 整表保存的落库方式：按 {@code uk_merchant_level} 唯一键 upsert ——
     * 同一等级再次保存覆盖旧配置。INSERT 显式带 merchant_id / created_at，
     * 不依赖拦截器改写 INSERT 列。
     */
    @Insert("""
            INSERT INTO member_level_config
              (id, merchant_id, level, name, growth_threshold, discount_percent,
               point_rate, icon_url, description, status, created_at)
            VALUES
              (#{e.id}, #{e.merchantId}, #{e.level}, #{e.name}, #{e.growthThreshold},
               #{e.discountPercent}, #{e.pointRate}, #{e.iconUrl}, #{e.description},
               #{e.status}, NOW(3))
            ON DUPLICATE KEY UPDATE
               name             = VALUES(name),
               growth_threshold = VALUES(growth_threshold),
               discount_percent = VALUES(discount_percent),
               point_rate       = VALUES(point_rate),
               icon_url         = VALUES(icon_url),
               description      = VALUES(description),
               status           = VALUES(status)
            """)
    int upsert(@Param("e") MemberLevelConfig e);
}
