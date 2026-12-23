package com.dining.saas.module.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.platform.entity.MerchantFeature;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/**
 * MerchantFeature —— 功能开关（PM08）。
 *
 * <p>开关是「有则更新、无则插入」，且 {@code uk_merchant_feature}
 * 天然适合 ON DUPLICATE KEY UPDATE。按约定 upsert 用 @Insert 原生 SQL，
 * 不走 MP 的 updateById —— 后者对「不存在时」没有语义。
 */
@Mapper
public interface MerchantFeatureMapper extends BaseMapper<MerchantFeature> {

    /**
     * 插入或覆盖一个开关。
     *
     * <p>⚠️ 原生 SQL 不经过 MetaObjectHandler，id / merchant_id 必须由调用方显式填好。
     */
    @Insert("""
            INSERT INTO merchant_feature (id, merchant_id, feature_code, enabled)
            VALUES (#{id}, #{merchantId}, #{featureCode}, #{enabled})
            ON DUPLICATE KEY UPDATE enabled = VALUES(enabled)
            """)
    int upsert(MerchantFeature feature);
}
