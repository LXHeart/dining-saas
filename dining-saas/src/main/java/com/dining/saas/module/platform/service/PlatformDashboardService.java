package com.dining.saas.module.platform.service;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.platform.mapper.PlatformStatsMapper;
import com.dining.saas.tenant.SkipTenant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 平台看板（接口清单 PB04）与单商户经营数据（PM09）。
 *
 * <p>口径与商户端报表同源（{@code AdminReportMapper}）：
 * 净营业额按 {@code paid_at} 计收入、按 {@code refunded_at} 扣成功退款 —— 平台看板上的 GMV
 * 必须能和商户自己看到的营业额对上，否则第一个客服电话就是你的。
 *
 * <p>注意：平台知道 GMV（订单都在系统里），但<b>不能按 GMV 实时抽佣</b>
 * （方案 17.5：钱不经过平台，没有可扣的地方）——
 * GMV 只用于看板展示与「阶梯年费」的次年定价。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformDashboardService {

    private final PlatformStatsMapper statsMapper;
    private final MerchantMapper merchantMapper;

    /* ==================== PB04 平台看板 ==================== */

    /**
     * 平台看板：GMV / 活跃商户 / ARR / 版本分布。
     *
     * <p>「活跃商户」口径 = 在营商户（1正常 + 3欠费停用）——
     * 欠费停用的仍是有效客户（正被催收），待开通（2）与驳回停用（0）不算。
     */
    @SkipTenant("平台层跨商户统计：平台数据看板")
    public Map<String, Object> stats() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime from30 = now.minusDays(30);

        PlatformStatsMapper.GmvRow gmv = statsMapper.gmvBetween(from30, now, null);
        long newMembers = statsMapper.newMemberCount(from30, now, null);
        long arr = statsMapper.arrAmount();
        List<PlatformStatsMapper.PlanRow> plans = statsMapper.planDistribution();

        long active = 0, pending = 0, disabled = 0;
        for (PlatformStatsMapper.MerchantStatusRow r : statsMapper.merchantCountByStatus()) {
            switch (r.getStatus() == null ? -1 : r.getStatus()) {
                case 1, 3 -> active += r.getCnt();
                case 2 -> pending += r.getCnt();
                case 0 -> disabled += r.getCnt();
                default -> { /* 未知状态忽略，不影响看板 */ }
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("gmv30d", gmv == null ? 0L : nullToZero(gmv.getGmv()));
        data.put("orderCount30d", gmv == null ? 0L : nullToZero(gmv.getOrderCount()));
        data.put("newMember30d", newMembers);
        data.put("merchantActive", active);
        data.put("merchantPending", pending);
        data.put("merchantDisabled", disabled);
        data.put("arrAmount", arr);
        data.put("planDistribution", plans);
        return data;
    }

    /* ==================== PM09 单商户经营数据 ==================== */

    /**
     * 单商户经营数据：GMV / 订单 / 会员 / 门店 / 账号数。
     *
     * <p>平台看单个商户的数据 = 拿着 impersonate 权限看经营底牌，
     * 这里只给聚合数（不给明细），明细走 PM10 impersonate 且强制留痕。
     */
    @SkipTenant("平台层跨商户统计：单商户经营数据")
    public Map<String, Object> merchantStats(Long merchantId) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "商户不存在");
        }

        LocalDateTime now = LocalDateTime.now();
        PlatformStatsMapper.GmvRow gmv30 = statsMapper.gmvBetween(now.minusDays(30), now, merchantId);
        PlatformStatsMapper.GmvRow gmvTotal = statsMapper.gmvBetween(
                LocalDateTime.of(2000, 1, 1, 0, 0), now, merchantId);
        long memberTotal = statsMapper.memberCount(now, merchantId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("merchantId", m.getId());
        data.put("merchantNo", m.getMerchantNo());
        data.put("name", m.getName());
        data.put("status", m.getStatus());
        data.put("planCode", m.getPlanCode());
        data.put("expireAt", m.getExpireAt());
        data.put("gmv30d", gmv30 == null ? 0L : nullToZero(gmv30.getGmv()));
        data.put("orderCount30d", gmv30 == null ? 0L : nullToZero(gmv30.getOrderCount()));
        data.put("gmvTotal", gmvTotal == null ? 0L : nullToZero(gmvTotal.getGmv()));
        data.put("orderCountTotal", gmvTotal == null ? 0L : nullToZero(gmvTotal.getOrderCount()));
        data.put("memberTotal", memberTotal);
        data.put("shopCount", statsMapper.shopCountOf(merchantId));
        data.put("staffCount", statsMapper.staffCountOf(merchantId));
        return data;
    }

    private long nullToZero(Long v) {
        return v == null ? 0L : v;
    }
}
