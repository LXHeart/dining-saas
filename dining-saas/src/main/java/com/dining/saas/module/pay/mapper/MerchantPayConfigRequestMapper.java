package com.dining.saas.module.pay.mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.pay.entity.MerchantPayConfigRequest;
import org.apache.ibatis.annotations.*;
import java.util.List;
@Mapper
public interface MerchantPayConfigRequestMapper extends BaseMapper<MerchantPayConfigRequest> {
    @Select("SELECT * FROM merchant_pay_config_request WHERE merchant_id=#{merchantId} AND actor_id=#{actorId} AND operation=#{operation} AND request_id=#{requestId}")
    MerchantPayConfigRequest find(@Param("merchantId") Long merchantId,@Param("actorId") Long actorId,@Param("operation") String operation,@Param("requestId") String requestId);
    @Select("SELECT * FROM merchant_pay_config_request WHERE merchant_id=#{merchantId} AND id=#{id} FOR UPDATE")
    MerchantPayConfigRequest lock(@Param("merchantId") Long merchantId,@Param("id") Long id);
    @Select("SELECT * FROM merchant_pay_config_request WHERE merchant_id=#{merchantId} AND config_id=#{configId} AND channel='wechat' AND state='SUCCEEDED' AND previous_active_version>0 AND previous_mch_id=#{mchId} AND previous_appid=#{appid} AND previous_api_v3_key_enc IS NOT NULL ORDER BY target_version DESC")
    List<MerchantPayConfigRequest> historicalKeys(@Param("merchantId") Long merchantId,@Param("configId") Long configId,@Param("mchId") String mchId,@Param("appid") String appid);
}
