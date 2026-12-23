package com.dining.saas.module.platform.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.platform.entity.PlatformBill;
import com.dining.saas.module.platform.entity.PlatformOperationLog;
import com.dining.saas.module.platform.entity.SaasPackage;
import com.dining.saas.module.platform.mapper.PlatformBillMapper;
import com.dining.saas.module.platform.mapper.PlatformOperationLogMapper;
import com.dining.saas.module.platform.mapper.SaasPackageMapper;
import com.dining.saas.tenant.SkipTenant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.UUID;

/** 历史平台账单查询与收款登记；旧自动出账已按IF011-B关闭。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformBillingService {

    /** 账单状态 */
    public static final int STATUS_UNPAID = 0;
    public static final int STATUS_PAID = 1;
    public static final int STATUS_CANCELLED = 2;

    private final PlatformBillMapper billMapper;
    private final com.dining.saas.security.PlatformActionAccess access;
    private final SaasPackageMapper packageMapper;
    private final MerchantMapper merchantMapper;
    private final PlatformLogService logService;
    private final IdGenerator idGenerator;
    private final PlatformOperationLogMapper operationLogMapper;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public record GenerateResult(String month, int created, int skipped, int failed) {
    }

    /* ==================== PB01 账单列表 ==================== */

    /**
     * 账单列表：按账期 / 商户 / 状态过滤。
     *
     * <p>platform_bill 不在租户白名单里，merchant_id 是「被账单的商户」；
     * 平台层查询必须挂 {@code @SkipTenant}，否则无租户上下文直接抛 3001。
     */
    @SkipTenant("平台层跨商户查询：账单列表")
    public PageResult<PlatformBill> list(String month, Long merchantId, Integer status,
                                         long page, long pageSize) {
        Page<PlatformBill> p = new Page<>(page, Math.min(Math.max(pageSize, 1), 100));
        Page<PlatformBill> res = billMapper.selectPage(p,
                new LambdaQueryWrapper<PlatformBill>()
                        .eq(month != null, PlatformBill::getBillMonth, month)
                        .eq(merchantId != null, PlatformBill::getMerchantId, merchantId)
                        .eq(status != null, PlatformBill::getStatus, status)
                        .orderByDesc(PlatformBill::getBillMonth)
                        .orderByDesc(PlatformBill::getMerchantId));
        return PageResult.of(res.getCurrent(), res.getSize(), res.getTotal(), res.getRecords());
    }

    /* ==================== PB02 生成账单（按月，幂等） ==================== */

    /** 旧客户端兼容入口：必须拒绝且不能经过旧幂等成功回放。 */
    @SkipTenant("平台层跨商户操作：按月批量出账")
    public GenerateResult generate(String month, String ip) {
        throw new BizException(3013, "旧自动出账入口已关闭，请核对历史账单；新出账须有明确合同和价格");
    }

    /* ==================== PB03 标记收款 ★ ==================== */

    /**
     * 标记收款（高危）。<b>只改状态，绝不改金额</b> ——
     * 金额是出账时定的，收款时"顺手调整"就是改账。
     *
     * <p>行锁与 {@code status=0} CAS 共同保证状态与强制审计一次提交。
     * 同一操作人、同一备注意图可读取原成功结果；没有可信原审计或不同意图必须报冲突。
     */
    @SkipTenant("平台层跨商户操作：账单标记收款")
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public PlatformBill markPaid(Long billId, String remark, String ip) {
        PlatformBill located=billMapper.selectById(billId);
        if(located==null || located.getMerchantId()==null)throw new BizException(ResultCode.BIZ_ERROR,"账单不存在");
        Merchant parent=merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getId,located.getMerchantId()).last("FOR UPDATE"));
        if(parent==null)throw new BizException(ResultCode.BIZ_ERROR,"商户不存在");
        var authority=access.lock("bill:operate");
        PlatformBill bill = billMapper.selectOne(new LambdaQueryWrapper<PlatformBill>()
                .eq(PlatformBill::getId, billId).last("FOR UPDATE"));
        if (bill == null || !Objects.equals(bill.getMerchantId(),parent.getId())) {
            throw new BizException(ResultCode.BIZ_ERROR, "账单不存在");
        }
        if (Integer.valueOf(STATUS_CANCELLED).equals(bill.getStatus())) {
            throw new BizException(ResultCode.BIZ_ERROR, "该账单已取消，不能标记收款");
        }
        Long actor = operatorId();
        String requestedRemark = remark == null || remark.isBlank() ? null : remark;
        if (Integer.valueOf(STATUS_PAID).equals(bill.getStatus())) {
            if (samePaidIntent(bill, actor, requestedRemark)) { authority.verify(); return bill; }
            throw new BizException(ResultCode.BIZ_ERROR,
                    "账单已收款，但本次操作与原收款记录不一致或原意图不可核实，请查询账单及审计记录");
        }
        String before = logService.json(billSnapshot(bill));

        int updated = billMapper.update(null, new LambdaUpdateWrapper<PlatformBill>()
                .eq(PlatformBill::getId, billId)
                .eq(PlatformBill::getStatus, STATUS_UNPAID)
                .set(PlatformBill::getStatus, STATUS_PAID)
                .set(PlatformBill::getPaidAt, LocalDateTime.now())
                .set(PlatformBill::getPaidBy, actor)
                .set(requestedRemark != null, PlatformBill::getRemark, requestedRemark));
        if (updated == 0) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "该账单已标记过收款，请勿重复操作（账单号 " + bill.getBillNo() + "）");
        }

        PlatformBill after = billMapper.selectById(billId);
        Map<String, Object> receipt = billSnapshot(after);
        receipt.put("intentVersion", 1);
        receipt.put("requestedRemark", requestedRemark);
        logService.record(actor, "bill", "paid", "platform_bill", billId,
                bill.getMerchantId(), false, before, logService.json(receipt), ip, null);
        log.info("bill marked paid: billNo={}, merchantId={}, amount={}",
                bill.getBillNo(), bill.getMerchantId(), bill.getAmount());

        authority.verify();
        return after;
    }

    private Map<String, Object> billSnapshot(PlatformBill bill) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("status", bill.getStatus());
        snapshot.put("amount", bill.getAmount());
        snapshot.put("paidBy", bill.getPaidBy());
        snapshot.put("paidAt", bill.getPaidAt() == null ? null : bill.getPaidAt().toString());
        snapshot.put("remark", bill.getRemark());
        return snapshot;
    }

    private boolean samePaidIntent(PlatformBill bill, Long actor, String requestedRemark) {
        if (actor == null || !Objects.equals(actor, bill.getPaidBy())) return false;
        PlatformOperationLog audit = operationLogMapper.selectOne(new LambdaQueryWrapper<PlatformOperationLog>()
                .eq(PlatformOperationLog::getModule, "bill")
                .eq(PlatformOperationLog::getAction, "paid")
                .eq(PlatformOperationLog::getTargetType, "platform_bill")
                .eq(PlatformOperationLog::getTargetId, bill.getId())
                .eq(PlatformOperationLog::getMerchantId, bill.getMerchantId())
                .eq(PlatformOperationLog::getUserId, actor)
                .orderByDesc(PlatformOperationLog::getId).last("LIMIT 1"));
        if (audit == null || audit.getAfterJson() == null) return false;
        try {
            var actual = objectMapper.readTree(audit.getAfterJson());
            // Parse both sides identically: persisted small BIGINTs deserialize as IntNode,
            // while valueToTree(Long) creates LongNode whose equals would reject the same amount.
            var expected = objectMapper.readTree(logService.json(billSnapshot(bill)));
            return actual != null && actual.path("intentVersion").asInt(-1) == 1
                    && actual.has("requestedRemark")
                    && Objects.equals(actual.get("requestedRemark"), objectMapper.valueToTree(requestedRemark))
                    && java.util.stream.Stream.of("status", "amount", "paidBy", "paidAt", "remark")
                    .allMatch(field -> Objects.equals(actual.get(field), expected.get(field)));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return false; // 旧/损坏审计无法证明原意图；只允许查询事实，不能猜测重放成功。
        }
    }

    private Long operatorId() {
        var cu = com.dining.saas.security.UserContext.get();
        return cu == null ? null : cu.getUserId();
    }
}
