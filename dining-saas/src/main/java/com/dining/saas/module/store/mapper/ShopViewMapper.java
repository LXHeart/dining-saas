package com.dining.saas.module.store.mapper;

import com.dining.saas.module.store.dto.ShopRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 门店 C 端只读投影。租户条件由拦截器注入（shop 在租户表内）。
 */
@Mapper
public interface ShopViewMapper {

    /** 按 id 查门店（含联系电话密文列）。跨商户查不到 → null */
    @Select("""
            SELECT id, merchant_id AS merchantId, name, type,
                   contact_phone_enc AS contactPhoneEnc, province, city, address,
                   business_status AS businessStatus, status
              FROM shop
             WHERE id = #{shopId}
            """)
    ShopRow findById(@Param("shopId") Long shopId);
}
