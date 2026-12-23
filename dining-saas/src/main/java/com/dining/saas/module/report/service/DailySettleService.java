package com.dining.saas.module.report.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.job.entity.DailyCheckLog;
import com.dining.saas.module.job.mapper.DailyCheckLogMapper;
import com.dining.saas.module.report.mapper.DailySettleMapper;
import com.dining.saas.module.report.mapper.ShiftMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * 日结报表（接口清单 T13）。
 *
 * <p><b>守恒校验是日结的灵魂</b>，三条恒等式任何一条不平都要写进
 * {@code checkResult}（给人看的差异描述，不是错误码）：
 * <ol>
 *   <li>Σ渠道拆分 == Σ订单实付；</li>
 *   <li>原价 − 优惠 == 实付；</li>
 *   <li>逐订单累计退款 ≤ 实付；跨日退款允许当日净额为负。</li>
 * </ol>
 * 另外把 {@code daily_check_log} 里该日不平的定时对账记录（储值总分/冻结悬挂等）
 * 一并并入结果 —— 店员看到的是"这一天账到底平不平"的一个总答案。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DailySettleService {

    private final DailySettleMapper settleMapper;
    private final ReportAccess access;
    private final DailyCheckLogMapper checkLogMapper;
    private final ShiftMapper shiftMapper;

    public record ChannelAmount(long wxpay, long storedPrincipal, long storedGift, long point, long cash) {
        public ChannelAmount(long wxpay, long principal, long gift, long point) {
            this(wxpay, principal, gift, point, 0);
        }
        public long total() { return wxpay + storedPrincipal + storedGift + point + cash; }
        public ChannelAmount minus(ChannelAmount other) {
            return new ChannelAmount(wxpay - other.wxpay, storedPrincipal - other.storedPrincipal,
                    storedGift - other.storedGift, point - other.point, cash - other.cash);
        }
    }

    public record ReportResult(String date, Long shopId, long orderCount,
                               long originAmount, long discountAmount, long payAmount,
                               ChannelAmount byChannel, long refundCount, long refundAmount,
                               long netAmount, long avgOrderAmount, String checkResult,
                               ChannelAmount refundByChannel, ChannelAmount netByChannel, List<String> restrictedMetrics) {
    }

    public ReportResult report(String date, Long shopId) {
        var scope = access.read("report:view", shopId);
        LocalDate day;
        if (date == null || date.isBlank()) {
            day = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        } else {
            try {
                day = LocalDate.parse(date);
            } catch (DateTimeParseException e) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "date 格式非法，应为 yyyy-MM-dd：" + date);
            }
        }
        LocalDateTime from = day.atStartOfDay();
        LocalDateTime to = day.plusDays(1).atStartOfDay();

        DailySettleMapper.OrderStat orders = settleMapper.orderStat(from, to, scope);
        long orderCount = orders == null ? 0 : nvl(orders.getOrderCount());
        long origin = orders == null ? 0 : nvl(orders.getOriginAmount());
        long discount = orders == null ? 0 : nvl(orders.getDiscountAmount());
        long pay = orders == null ? 0 : nvl(orders.getPayAmount());

        DailySettleMapper.RefundStat refundStat = settleMapper.refundStat(from, to, scope);
        long refundCount = refundStat == null ? 0 : nvl(refundStat.getRefundCount());
        long refundAmount = refundStat == null ? 0 : nvl(refundStat.getRefundAmount());

        long wxpay = 0, principal = 0, gift = 0, point = 0, cash = 0;
        List<String> problems = new ArrayList<>();
        for (ShiftMapper.ChannelSum s : settleMapper.channelStat(from, to, scope)) {
            if (s.getChannel() == null) {
                continue;
            }
            switch (s.getChannel()) {
                case 1 -> wxpay += nvl(s.getTotal());
                case 2 -> principal += nvl(s.getTotal());
                case 3 -> gift += nvl(s.getTotal());
                case 4 -> point += nvl(s.getTotal());
                case 5 -> cash += nvl(s.getTotal());
                default -> problems.add("未知收款渠道 " + s.getChannel());
            }
        }
        long channelSum = wxpay + principal + gift + point + cash;
        if (channelSum != pay) {
            problems.add("渠道拆分合计 " + channelSum + " 分 ≠ 订单实付合计 " + pay + " 分");
        }
        if (origin - discount != pay) {
            problems.add("原价 − 优惠 = " + (origin - discount) + " 分 ≠ 实付 " + pay + " 分");
        }
        var refundChannels = shiftMapper.refundByChannel(from, to, null, scope);
        ChannelAmount refunded = new ChannelAmount(nvl(refundChannels.getWxpay()),
                nvl(refundChannels.getStoredPrincipal()), nvl(refundChannels.getStoredGift()),
                nvl(refundChannels.getPoint()), nvl(refundChannels.getCash()));
        ChannelAmount received = new ChannelAmount(wxpay, principal, gift, point, cash);
        if (refunded.total() != refundAmount) {
            problems.add("退款渠道合计 " + refunded.total() + " 分 ≠ 退款合计 " + refundAmount + " 分");
        }
        problems.addAll(settleMapper.paymentProblems(from, to, scope));
        problems.addAll(settleMapper.refundProblems(from, to, scope));
        problems.addAll(settleMapper.overRefundProblems(from, to, scope));
        if (!problems.isEmpty()) {
            log.error("payment reconciliation mismatch: date={}, shopId={}, problems={}", day, shopId, problems);
        }

        // 定时对账日志（DailyCheckJob 每日跑）里该日的不平记录一并并入
        List<DailyCheckLog> badLogs = !scope.isAll() ? List.of() : checkLogMapper.selectList(
                new LambdaQueryWrapper<DailyCheckLog>()
                        .eq(DailyCheckLog::getMerchantId, scope.merchantId())
                        .eq(DailyCheckLog::getCheckDate, day)
                        .eq(DailyCheckLog::getStatus, 0));
        for (DailyCheckLog c : badLogs) {
            problems.add(checkProblem(c));
        }

        String checkResult = problems.isEmpty()
                ? "OK"
                : String.join("；", problems);

        long avg = orderCount > 0 ? pay / orderCount : 0;
        return new ReportResult(day.toString(), shopId, orderCount, origin, discount, pay,
                received,
                refundCount, refundAmount, pay - refundAmount, avg, checkResult, refunded, received.minus(refunded),
                scope.isAll() ? List.of() : List.of("TENANT_DAILY_CHECK"));
    }

    /** daily_check_log 的历史 amount 列也存数量，展示单位必须按实际检查来源区分。 */
    private String checkProblem(DailyCheckLog check) {
        Integer type = check.getCheckType();
        if (type == null) {
            return "日结检查异常：未知类型，差异值 " + nvl(check.getDiffAmount()) + "（单位未定义）";
        }
        return switch (type) {
            case 1 -> "日结检查异常：储值总分差异 " + nvl(check.getDiffAmount()) + " 分";
            case 2 -> "日结检查异常：积分总分差异 " + nvl(check.getDiffAmount()) + " 积分";
            case 3 -> "日结检查异常：冻结悬挂账户 " + nvl(check.getActualAmount()) + " 个";
            case 4 -> "日结检查异常：微信支付通知失败 " + nvl(check.getActualAmount()) + " 条";
            default -> "日结检查异常：未知类型(" + type + ")，差异值 "
                    + nvl(check.getDiffAmount()) + "（单位未定义）";
        };
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }
}
