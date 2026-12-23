package com.dining.saas.module.report.service;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.report.mapper.ShiftMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/** 旧交班入口保留明确拒绝；历史日志保留，正式门店班次模型尚未开放。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShiftService {

    private final ShiftMapper shiftMapper;
    private final ReportAccess access;
    private final AdminOperationLogMapper operationLogMapper;
    private final IdGenerator idGenerator;

    /**
     * @param shopId 可选：按门店切口径；NULL = 全部门店（仍限定本人经手）
     */
    public record HandoverRequest(Long shopId, String remark) {
    }

    public record ChannelIncome(long wxpay, long storedPrincipal, long storedGift, long point, long cash) {
        public ChannelIncome(long wxpay, long principal, long gift, long point) {
            this(wxpay, principal, gift, point, 0);
        }
        public ChannelIncome minus(ChannelIncome other) {
            return new ChannelIncome(wxpay - other.wxpay, storedPrincipal - other.storedPrincipal,
                    storedGift - other.storedGift, point - other.point, cash - other.cash);
        }
    }

    public record HandoverResult(LocalDateTime fromTime, LocalDateTime toTime, Long operatorId,
                                 Long shopId,
                                 long orderCount, ChannelIncome incomeByChannel,
                                 long incomeTotal, long refundTotal, long netIncome,
                                 String remark, ChannelIncome refundByChannel, ChannelIncome netByChannel) {
    }

    /** Legacy global-operator cursor cannot represent shop shifts; no writes until F14 is implemented. */
    public HandoverResult handover(HandoverRequest req) {
        if (com.dining.saas.security.UserContext.getUserId() == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        throw closed();
    }

    public static BizException closed() {
        return new BizException(ResultCode.BIZ_ERROR, "交接班暂未开放，请查看日结报表核对收退款");
    }
}
