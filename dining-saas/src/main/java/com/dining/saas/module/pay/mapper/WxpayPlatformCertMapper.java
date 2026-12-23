package com.dining.saas.module.pay.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.pay.entity.WxpayPlatformCert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 微信支付平台证书（验签公钥）。 */
@Mapper
public interface WxpayPlatformCertMapper extends BaseMapper<WxpayPlatformCert> {

    @Select("""
            SELECT * FROM wxpay_platform_cert
             WHERE serial_no = #{serialNo} AND status = 1
            """)
    WxpayPlatformCert findBySerial(@Param("serialNo") String serialNo);

    /** Re-download upserts exact serials. Other still-valid certificates remain available. */
    @Insert("""
            INSERT INTO wxpay_platform_cert
              (id, merchant_id, serial_no, cert_pem, effective_at, expire_at, status, created_at, updated_at)
            VALUES
              (#{id}, #{merchantId}, #{serialNo}, #{certPem}, #{effectiveAt}, #{expireAt}, 1, NOW(3), NOW(3))
            ON DUPLICATE KEY UPDATE
              cert_pem = VALUES(cert_pem),
              effective_at = VALUES(effective_at),
              expire_at = VALUES(expire_at),
              status = 1,
              updated_at = NOW(3)
            """)
    int upsert(WxpayPlatformCert cert);
}
