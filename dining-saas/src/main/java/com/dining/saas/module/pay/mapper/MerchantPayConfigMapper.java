package com.dining.saas.module.pay.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 商户支付配置。
 *
 * <p>{@code findByNotifyToken} 是回调路由的入口：
 * 回调进来时<b>还不知道是哪个商户</b>（这正是 8.4.3 的死锁所在），
 * 只能靠 URL 里的随机 token 反查。所以调用方必须在 {@code @SkipTenant} 下执行。
 */
@Mapper
public interface MerchantPayConfigMapper extends BaseMapper<MerchantPayConfig> {

    /**
     * @return null 表示 token 不存在（可能是配置被删、也可能是有人在扫接口）
     */
    @Select("""
            SELECT * FROM merchant_pay_config
             WHERE notify_token = #{token} AND status = 1
            """)
    MerchantPayConfig findByNotifyToken(@Param("token") String token);

    /** 商户后台查看自己的配置（此时已有租户上下文，由拦截器注入条件） */
    @Select("SELECT * FROM merchant_pay_config WHERE merchant_id = #{merchantId} AND channel = 'wechat'")
    MerchantPayConfig findByMerchant(@Param("merchantId") Long merchantId);
    @Select("SELECT * FROM merchant_pay_config WHERE merchant_id=#{merchantId} AND channel='wechat' FOR UPDATE")
    MerchantPayConfig lockByMerchant(@Param("merchantId") Long merchantId);
    @Select("SELECT * FROM merchant_pay_config WHERE merchant_id=#{merchantId} AND channel='wechat' FOR SHARE")
    MerchantPayConfig shareByMerchant(@Param("merchantId") Long merchantId);

    @Select("SELECT COUNT(*) FROM payment_order WHERE merchant_id=#{merchantId} AND (mch_id<>#{mchId} OR appid<>#{appid})")
    long conflictingPayments(@Param("merchantId") Long merchantId,@Param("mchId") String mchId,@Param("appid") String appid);
}

