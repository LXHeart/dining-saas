package com.dining.saas.module.store.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.store.entity.BusinessHour;
import com.dining.saas.module.store.mapper.BusinessHourMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 营业时段（接口清单 S04）。
 *
 * <p>day_type：1–7 周一至周日；8 工作日；9 周末 —— 前者可单独配，
 * 后两者是"批量指代"，判定是否营业见 {@link BusinessHourMatcher}
 * （跨夜时段 {@code close_time < open_time} 合法，如 21:00–02:00）。
 *
 * <p>保存是<b>全量替换</b>：配置页展示的就是这家店的完整时段表，
 * 增量同步要前端算 diff，必错，不做。
 */
@Service
@RequiredArgsConstructor
public class BusinessHourService {

    private static final Pattern HH_MM = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");

    private final BusinessHourMapper hourMapper;
    private final ShopMapper shopMapper;
    private final com.dining.saas.security.ShopScopeResolver scopes;
    private final IdGenerator idGenerator;

    /** 门店当前时段表（含停用行，管理端要看到全量） */
    public List<BusinessHour> list(Long shopId) {
        requireShop(shopId);
        return hourMapper.selectList(new LambdaQueryWrapper<BusinessHour>()
                .eq(BusinessHour::getShopId, shopId)
                .orderByAsc(BusinessHour::getDayType)
                .orderByAsc(BusinessHour::getOpenTime));
    }

    /** S04：保存营业时段（全量替换）。空列表 = 清空（表示"未设置，全天可下单"由 C 端兜底） */
    public void save(Long shopId,List<BusinessHour> hours){throw new BizException(3013,"旧营业时段写入方式已停用，请使用v2版本校验");}

    private void validate(BusinessHour h) {
        if (h.getDayType() == null || h.getDayType() < 1 || h.getDayType() > 9) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "dayType 只能是 1-7（周一至周日）、8 工作日、9 周末");
        }
        if (h.getOpenTime() == null || !HH_MM.matcher(h.getOpenTime()).matches()
                || h.getCloseTime() == null || !HH_MM.matcher(h.getCloseTime()).matches()) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "时间必须是 HH:mm 格式（如 09:30）：" + h.getOpenTime() + "-" + h.getCloseTime());
        }
        if (h.getOpenTime().equals(h.getCloseTime())) {
            throw new BizException(ResultCode.PARAM_ERROR, "开门关门时间不能相同");
        }
        // closeTime < openTime 是跨夜时段（21:00-02:00），合法 —— BusinessHourMatcher 会回看前一天
    }

    /** selectById 已被租户拦截器过滤，查不到即"不存在或不是本商户的门店" */
    private void requireShop(Long shopId) {
        scopes.current().require(shopId);
        if (shopMapper.selectById(shopId) == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "门店不存在");
        }
    }
}
