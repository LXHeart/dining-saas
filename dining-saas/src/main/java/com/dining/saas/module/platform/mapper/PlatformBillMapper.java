package com.dining.saas.module.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.platform.entity.PlatformBill;
import org.apache.ibatis.annotations.Mapper;

/**
 * PlatformBill —— 平台账单（PB01–PB03）。
 *
 * <p>账单不是只增不改的流水表（PB03 会改 status / paid_at），
 * 所以保留 BaseMapper 的 update 能力，但<b>金额列插入后不允许再改</b>，
 * Service 层的收款更新只动状态列。
 */
@Mapper
public interface PlatformBillMapper extends BaseMapper<PlatformBill> {
}
