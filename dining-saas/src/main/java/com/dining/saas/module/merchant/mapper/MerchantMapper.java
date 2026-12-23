package com.dining.saas.module.merchant.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.merchant.entity.Merchant;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MerchantMapper extends BaseMapper<Merchant> {
    /** Platform-only ID enumeration. Old financial obligations survive every commercial/safety label. */
    @org.apache.ibatis.annotations.Select("""
        SELECT m.id FROM merchant m
        LEFT JOIN daily_check_notify_cursor c ON c.merchant_id=m.id
        WHERE m.status=1 OR c.merchant_id IS NOT NULL
          OR EXISTS (SELECT 1 FROM wxpay_notify_log n WHERE n.merchant_id=m.id)
          OR EXISTS (SELECT 1 FROM stored_account a WHERE a.merchant_id=m.id
              AND (a.balance != 0 OR a.gift_balance != 0 OR a.frozen_principal != 0 OR a.frozen_gift != 0 OR a.status=0))
          OR EXISTS (SELECT 1 FROM point_account p WHERE p.merchant_id=m.id AND (p.balance != 0 OR p.status=0))
          OR EXISTS (SELECT 1 FROM `order` o WHERE o.merchant_id=m.id AND o.status=0)
          OR EXISTS (SELECT 1 FROM refund_order r WHERE r.merchant_id=m.id AND r.status=0)
          OR EXISTS (SELECT 1 FROM stored_refund_order r WHERE r.merchant_id=m.id AND r.status=0)
        ORDER BY c.last_attempt_at,m.id LIMIT 100
        """)
    java.util.List<Long> dailyCheckMerchantIds();
}
