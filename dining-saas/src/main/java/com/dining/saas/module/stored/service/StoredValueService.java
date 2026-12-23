package com.dining.saas.module.stored.service;

import com.dining.saas.module.pay.service.PaymentRouting;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.entity.StoredFlow;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.order.mapper.StoredFlowMapper;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.entity.PaymentOrder;
import com.dining.saas.module.pay.gateway.WxPayGateway;
import com.dining.saas.module.pay.mapper.PaymentOrderMapper;
import com.dining.saas.module.pay.service.MerchantPayConfigService;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.module.stored.entity.StoredRechargeOrder;
import com.dining.saas.module.stored.entity.StoredRechargePlan;
import com.dining.saas.module.stored.dto.StoredRechargePlanWriteRequest;
import com.dining.saas.security.MerchantConfigurationAccess;
import com.dining.saas.module.stored.entity.StoredRefundOrder;
import com.dining.saas.module.pay.gateway.RefundChannelResult;
import com.dining.saas.module.pay.notify.NotifyGateway;
import com.dining.saas.module.stored.entity.StoredRefundSegment;
import com.dining.saas.module.stored.mapper.StoredRechargeOrderMapper;
import com.dining.saas.module.stored.mapper.StoredRechargePlanMapper;
import com.dining.saas.module.stored.mapper.StoredRefundOrderMapper;
import com.dining.saas.module.stored.mapper.StoredRefundSegmentMapper;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 储值（接口清单 M23–M28 / P12–P14）。
 *
 * <p><b>储值是真金白银，发卡主体是商户</b>（方案 1.2）：充值款直接进商户自己的商户号，
 * 平台只是记账工具。四条不能破的：
 * <ol>
 *   <li><b>到账时机 = 微信支付回调成功之后</b>，不是发起充值时；
 *       入账同事务双写 {@code stored_flow}（本金一条、赠送金一条），
 *       日结对账铁律 {@code SUM(stored_flow) == balance} 不许破；</li>
 *   <li><b>仅本金可退，赠送金不退、不折现</b>（合规红线）；退款按 FIFO
 *       对原充值单部分退款、原路退回，受充值单剩余可退额与渠道 1 年时限约束；</li>
 *   <li><b>充值不产生积分</b> —— 让利已通过赠送金一次性兑现，
 *       再发积分等于同一笔钱让利两次（策略 A 的另一面）；</li>
 *   <li><b>赠送金规则必须原样明示</b>（M23 / M28），格式条款藏起来会无效。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StoredValueService {
    private final com.dining.saas.module.job.RefundRetryScan<StoredRefundOrder> retryScan =
            new com.dining.saas.module.job.RefundRetryScan<>("STORED", 100);

    /** stored_flow.biz_type：1充值 2消费 3退款 4冻结 5解冻 6人工调整 7过期 */
    private static final int T_RECHARGE = 1;
    private static final int T_REFUND = 3;

    /** stored_flow.account_type：1本金 2赠送金 */
    private static final int A_PRINCIPAL = 1;
    private static final int A_GIFT = 2;

    /** 微信渠道退款时限：自充值支付成功起 1 年（架构设计 4.5） */
    private static final int REFUND_DEADLINE_YEARS = 1;

    private final StoredRechargePlanMapper planMapper;
    private final StoredRechargeOrderMapper rechargeOrderMapper;
    private final StoredRefundOrderMapper refundOrderMapper;
    private final StoredRefundSegmentMapper segmentMapper;
    private final StoredAccountMapper storedAccountMapper;
    private final StoredFlowMapper storedFlowMapper;
    private final MemberMapper memberMapper;
    private final PaymentOrderMapper paymentOrderMapper;
    private final MerchantPayConfigService payConfigService;
    private final PaymentService paymentService;
    private final WxPayGateway wxPayGateway;
    private final SecretCipher secretCipher;
    private final IdGenerator idGenerator;
    /** 编排跨多段事务，自调用不走代理 —— 阶段事务必须用编程式开启（与 RefundService 同款） */
    private final TransactionTemplate transactionTemplate;
    private final com.dining.saas.security.MemberAssetAccess memberAccess;
    private final AdminStoredRefundResults staffRefundResults;

    @org.springframework.beans.factory.annotation.Value("${dining.pay.public-base-url:}")
    private String publicBaseUrl;

    /* ==================== 充值单号前缀（回调按它分发） ==================== */

    /** 充值单号前缀。WxpayNotifyService 靠它把回调分发到储值入账而不是订单销账 */
    public static final String RECHARGE_NO_PREFIX = "RC";

    /* ==================== M23 充值档位 ==================== */

    /** 启用中的档位，按 sort 升序。赠送金规则原样返回给前端展示。 */
    public List<StoredRechargePlan> plans() {
        return planMapper.selectList(new LambdaQueryWrapper<StoredRechargePlan>()
                .eq(StoredRechargePlan::getStatus, 1)
                .orderByAsc(StoredRechargePlan::getSort));
    }

    /* ==================== M24 储值账户 ==================== */

    /**
     * 本金 / 赠送金 / 冻结分开返回。账户不存在时返回全 0 对象、不报错 ——
     * 会员第一次充值前没有记录是常态（建户发生在首次充值入账时）。
     */
    public StoredAccount account(Long memberId) {
        StoredAccount acc = findByMember(memberId);
        if (acc != null) {
            return acc;
        }
        StoredAccount empty = new StoredAccount();
        empty.setMemberId(memberId);
        empty.setBalance(0L);
        empty.setGiftBalance(0L);
        empty.setFrozenPrincipal(0L);
        empty.setFrozenGift(0L);
        empty.setTotalRecharge(0L);
        empty.setVersion(0);
        empty.setStatus(1);
        return empty;
    }

    /* ==================== M25 发起充值 ==================== */

    /** 充值结果：充值单 + 拉起微信支付所需参数（可直接喂给 wx.requestPayment） */
    public record RechargeResult(String rechargeNo,
                                 Long planId,
                                 long rechargeAmount,
                                 long giftAmount,
                                 String paymentNo,
                                 String appId,
                                 String timeStamp,
                                 String nonceStr,
                                 String pkg,
                                 String signType,
                                 String paySign,
                                 /** 支付参数失效时间（毫秒时间戳） */
                                 long expireAt) {
    }

    /**
     * 发起充值。幂等键必传（请求头 {@code Idempotency-Key}）：
     * 同键重复请求返回同一张充值单与同一组支付参数，不会重复扣款。
     *
     * <p>这里只建充值单并拉起支付，<b>不 入 账</b> ——
     * 到账发生在 {@link #confirmRechargePaid}（微信回调成功之后）。
     */
    public RechargeResult recharge(Long memberId, Long planId) {
        throw new BizException(3013,"旧充值方式已停用，请按原充值单核对；新充值使用v2原请求恢复");
    }

    /* ==================== 支付回调入账 ==================== */

    /**
     * 充值支付成功：入账。
     *
     * <p>三道幂等防线一道都不能少（回调重推 / 网络重试不得重复入账）：
     * <ol>
     *   <li>{@code payment_order.markPaid} 的 {@code status=0} 条件（回调入口处）；</li>
     *   <li>充值单 {@code status != 0} 早退（本方法重放时）；</li>
     *   <li>{@code stored_flow.idempotent_key} 唯一索引（最后一道，数据库兜底）。</li>
     * </ol>
     *
     * <p>入账 = 同一事务里「账户累加 + 双写流水」：
     * 本金 {@code account_type=1} 一条、赠送金 {@code account_type=2} 一条，
     * {@code total_recharge} 只加本金。少写任何一条，日结对账就会凭空多出一块钱。
     */
    @Transactional(rollbackFor = Exception.class)
    public void confirmRechargePaid(String rechargeNo, String wxTransactionId) {
        StoredRechargeOrder rro = rechargeOrderMapper.findByRechargeNo(rechargeNo);
        if (rro == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "充值单不存在：" + rechargeNo);
        }
        if (!Integer.valueOf(0).equals(rro.getStatus())) {
            log.warn("recharge already credited, ignore: no={}, status={}",
                    rechargeNo, rro.getStatus());
            return;
        }
        if (rechargeOrderMapper.markCredited(rechargeNo, wxTransactionId) == 0) {
            return;   // 并发重放：状态条件没抢到，另一条已经入账
        }

        Long merchantId = rro.getMerchantId();
        long principal = nvl(rro.getRechargeAmount());
        long gift = nvl(rro.getGiftAmount());

        ensureAccount(merchantId, rro.getMemberId());
        storedAccountMapper.credit(merchantId, rro.getMemberId(), principal, gift);

        recordFlow(merchantId, rro.getMemberId(), rechargeNo, T_RECHARGE, A_PRINCIPAL,
                principal, "充值本金", "RECHARGE:1:" + rechargeNo);
        if (gift > 0) {
            recordFlow(merchantId, rro.getMemberId(), rechargeNo, T_RECHARGE, A_GIFT,
                    gift, "充值赠送金", "RECHARGE:2:" + rechargeNo);
        }

        log.info("recharge credited: no={}, principal=+{}, gift=+{}",
                rechargeNo, principal, gift);
    }

    /* ==================== M26 储值流水 ==================== */

    /** 流水分页。筛选：bizType 1..7、accountType 1..2，非法值直接报参数错误。 */
    public PageResult<StoredFlow> flow(Long memberId, long page, long pageSize,
                                       Integer bizType, Integer accountType) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BizException(ResultCode.PARAM_ERROR, "分页参数非法");
        }
        if (bizType != null && (bizType < 1 || bizType > 7)) {
            throw new BizException(ResultCode.PARAM_ERROR, "业务类型筛选值非法");
        }
        if (accountType != null && (accountType < 1 || accountType > 2)) {
            throw new BizException(ResultCode.PARAM_ERROR, "账户类型筛选值非法");
        }

        LambdaQueryWrapper<StoredFlow> w = new LambdaQueryWrapper<StoredFlow>()
                .eq(StoredFlow::getMemberId, memberId);
        if (bizType != null) {
            w.eq(StoredFlow::getBizType, bizType);
        }
        if (accountType != null) {
            w.eq(StoredFlow::getAccountType, accountType);
        }
        w.orderByDesc(StoredFlow::getId);

        Page<StoredFlow> p = storedFlowMapper.selectPage(new Page<>(page, pageSize), w);
        return PageResult.of(page, pageSize, p.getTotal(), p.getRecords());
    }

    /* ==================== M27 储值退款申请（三段式受理，v4.0.4） ==================== */

    /**
     * 退款申请结果。
     * 0 处理中；1 渠道受理并本地记账（不证明到账）；2 失败。
     */
    public record RefundResult(String refundNo,
                               long refundAmount,
                               /** 0 处理中 1 渠道受理/本地记账 2 失败 */
                               int status,
                               /** 申请时间（毫秒时间戳） */
                               long createdAt, String state, String channelStatus, List<RefundSegmentView> segments) {
        public RefundResult(String no, long amount, int status, long createdAt, String state) {
            this(no, amount, status, createdAt, state, null, List.of());
        }
        public RefundResult(String refundNo,long refundAmount,int status,long createdAt) {
            this(refundNo,refundAmount,status,createdAt,switch(status){case 0->"PROCESSING";case 1->"COMPLETED";case 2->"FAILED";default->"UNKNOWN";});
        }
    }

    public record RefundSegmentView(int seq, long amount, Integer status, String channelStatus) {}

    /** 受理计划（阶段 1 的产物，受理事务内定型；重试 / 回调按它续跑） */
    private record StoredRefundPlan(StoredRefundOrder order,
                                    List<StoredRefundSegment> segments) {
    }

    /**
     * 储值余额退款：<b>仅本金可退，赠送金不退、不折现</b>（三段式受理，R04 同款纪律）。
     *
     * <p>退款路径是对原充值交易按 FIFO 发部分退款（架构设计 4.5），受两条约束：
     * 该充值单剩余可退额（{@code rechargeAmount - refundedAmount - 处理中预占}）、
     * 渠道退款时限（微信为支付成功后 1 年）。超时限 / 不可退的部分
     * <b>降级为商户线下处理并留痕</b>（日志），不静默拒绝。
     *
     * <p>三段式（v4.0.4 修复 RISK-A —— 旧实现把外呼放在事务内、先于本地落账，
     * 崩溃窗口里微信已退而本地零记录）：
     * <ol>
     *   <li><b>事务 A（受理）</b>：账户行锁 → 校验（余额 / FIFO 可退含预占）→
     *       扣本金 + 负流水 + 落退款单（status=0）与 FIFO 拆段 —— 本地先动账，
     *       之后任何时刻崩溃，账上都有据可查；</li>
     *   <li><b>外部受理</b>：按段发微信部分退款（out_refund_no = 退款单号-N，
     *       稳定可重发）。任何一段结果不确定都<b>不回滚本地</b>，单据留 0，
     *       由 {@link #retryStuckStored} 以同单号幂等重发对账；</li>
     *   <li><b>事务 B（完成）</b>：0→1 完成闸门 + 回写各充值单可退额账本
     *       （受理 / 回调 / 重试三方共用，只回写一次）。</li>
     * </ol>
     *
     * <p>退款单号由幂等键确定性派生：受理后崩溃、同键重试找回同一张单续跑，
     * 不会二次扣本金、不会向微信发第二笔。显式不引入转账类产品（资金池 / 二清红线）。
     *
     * @param operatorId 当前受理员工；历史原单的空操作人仅在恢复时保留，不补造作者
     * @param idemKey    幂等键（控制器透传 Idempotency-Key 头），派生稳定退款单号
     */
    @Idempotent(value = "stored:refund", requireKey = true)
    public RefundResult refundApply(Long memberId, long refundAmount, String reason,
                                    Long operatorId, String idemKey) {
        memberAccess.refundRead(memberId);
        if(!Objects.equals(operatorId,com.dining.saas.security.UserContext.getUserId()))
            throw new BizException(ResultCode.FORBIDDEN,"退款操作人必须是当前员工");
        if (refundAmount <= 0) {
            throw new BizException(ResultCode.REFUND_AMOUNT_INVALID, "退款金额必须大于 0");
        }

        TransactionTemplate prepare=new TransactionTemplate(Objects.requireNonNull(transactionTemplate.getTransactionManager()));
        prepare.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        prepare.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        StoredRefundPlan plan = prepare.execute(tx -> prepareRefundTx(memberId, refundAmount, reason, operatorId, idemKey));

        if(Integer.valueOf(2).equals(plan.order().getStatus()))return staffRefundResults.byNo(plan.order().getRefundNo());
        // 阶段 2：外部微信受理（逐段）。结果不确定就停在处理中，交给重试任务
        if (!callExternalSegments(plan)) {
            log.warn("stored refund left processing (external result uncertain),"
                    + " retry job will reconcile: refundNo={}", plan.order().getRefundNo());
            return staffRefundResults.byNo(plan.order().getRefundNo());
        }

        // 阶段 3：完成落账
        transactionTemplate.execute(tx -> completeRefundTx(plan.order().getRefundNo()));
        return staffRefundResults.byNo(plan.order().getRefundNo());
    }

    /**
     * 阶段 1（事务 A）：账户行锁 → 校验 → 扣本金 + 落单（status=0）+ FIFO 拆段。
     *
     * <p>同键重放（受理后崩溃、幂等切面租约接管重执行）：单据已存在时
     * <b>不再扣一分钱</b>，只把计划恢复出来继续走外部受理 / 完成段。
     */
    private StoredRefundPlan prepareRefundTx(Long memberId, long refundAmount, String reason,
                                             Long operatorId, String idemKey) {
        Member member=memberAccess.refundWrite(memberId);
        Long merchantId = TenantContext.getTenantId();
        String refundNo = AdminStoredRefundResults.derive(merchantId, memberId, idemKey);
        StoredAccount acc = storedAccountMapper.lockByMember(merchantId, memberId);
        StoredRefundOrder existing = refundOrderMapper.findByRefundNo(refundNo);
        if (existing != null) {
            if(!Objects.equals(existing.getMemberId(),memberId)||!Objects.equals(existing.getRefundAmount(),refundAmount)
                ||!Objects.equals(existing.getReason(),reason)
                ||existing.getOperatorId()!=null&&!Objects.equals(existing.getOperatorId(),operatorId))
                throw new BizException(ResultCode.PARAM_ERROR,"原请求内容不一致，请核对原退款");
            return new StoredRefundPlan(existing, segmentMapper.listByRefundNo(refundNo));
        }

        // 账户行锁：余额校验 + FIFO 拆段 + 扣款必须锁内一气呵成，
        // 否则两笔并发退款会对同一笔充值单合计退超（微信按原支付单限额拒第二段，单据永久卡死）
        if(!Integer.valueOf(1).equals(member.getStatus()) || acc!=null&&!Integer.valueOf(1).equals(acc.getStatus()))
            throw new BizException(ResultCode.FORBIDDEN,"会员或储值账户当前不可受理新退款");
        long balance = acc == null ? 0L : nvl(acc.getBalance());
        if (refundAmount > balance) {
            throw new BizException(ResultCode.REFUND_AMOUNT_INVALID,
                    "退款金额超出可退范围，赠送金不可退，本金最多可退 " + balance + " 分");
        }

        // 处理中（status=0）段预占：充值单账本要等完成事务才回写，不预占就会合计退超
        Map<String, Long> pending = new HashMap<>();
        for (Map<String, Object> row : segmentMapper.pendingOccupation(merchantId, memberId)) {
            pending.put(String.valueOf(row.get("rechargeNo")),
                    ((Number) row.get("occupied")).longValue());
        }

        /* FIFO 候选：已入账、时限内、还有剩余可退额的充值单，早的在前 */
        List<StoredRechargeOrder> candidates = rechargeOrderMapper.selectList(
                new LambdaQueryWrapper<StoredRechargeOrder>()
                        .eq(StoredRechargeOrder::getMemberId, memberId)
                        .eq(StoredRechargeOrder::getStatus, 1)
                        .isNotNull(StoredRechargeOrder::getPaidAt)
                        .ge(StoredRechargeOrder::getPaidAt,
                                LocalDateTime.now().minusYears(REFUND_DEADLINE_YEARS))
                        .orderByAsc(StoredRechargeOrder::getPaidAt));

        long refundable = candidates.stream()
                .mapToLong(r -> nvl(r.getRechargeAmount()) - nvl(r.getRefundedAmount())
                        - pending.getOrDefault(r.getRechargeNo(), 0L))
                .sum();
        if (refundAmount > refundable) {
            // 留痕：超时限 / 不可退场景降级为商户线下处理，不能静默拒绝
            log.warn("stored refund over channel limit, downgrade to offline: memberId={},"
                            + " ask={}, balance={}, refundableIn1Year={}",
                    memberId, refundAmount, balance, refundable);
            throw new BizException(ResultCode.BIZ_ERROR,
                    "部分充值已超过渠道退款时限，请联系商户线下处理");
        }

        /* 拆段：退款额依次消耗各充值单的剩余可退额（扣掉处理中预占） */
        record Segment(String rechargeNo, long amount) {
        }
        List<Segment> segments = new ArrayList<>();
        long remain = refundAmount;
        for (StoredRechargeOrder r : candidates) {
            if (remain <= 0) {
                break;
            }
            long room = nvl(r.getRechargeAmount()) - nvl(r.getRefundedAmount())
                    - pending.getOrDefault(r.getRechargeNo(), 0L);
            long seg = Math.min(room, remain);
            if (seg > 0) {
                segments.add(new Segment(r.getRechargeNo(), seg));
                remain -= seg;
            }
        }
        // 守恒校验：拆段合计必须恰好等于退款额，差 1 分都不行
        if (remain != 0) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "退款拆段不平，拒绝执行");
        }

        // 原充值支付单必须存在 —— 扣钱之前判定死：受理中途才发现就只能靠冲正回补
        // 已扣的本金，多一条不必要的资金折返
        for (Segment seg : segments) {
            if (paymentOrderMapper.findByOrderNo(seg.rechargeNo()) == null) {
                throw new BizException(ResultCode.BIZ_ERROR,
                        "原充值支付单不存在，无法原路退款：" + seg.rechargeNo());
            }
        }

        /* 扣本金（锁内；条件扣减兜底）+ 负流水 */
        if (storedAccountMapper.deductForRefund(merchantId, memberId, refundAmount) == 0) {
            throw new BizException(ResultCode.REFUND_AMOUNT_INVALID,
                    "退款金额超出可退范围，本金余额已变化，请刷新后重试");
        }
        recordFlow(merchantId, memberId, refundNo, T_REFUND, A_PRINCIPAL,
                -refundAmount, "储值退款（仅本金，赠送金不退）", "STORED:REFUND:" + refundNo);

        /* 落单（status=0 处理中）+ 拆段 */
        StoredRefundOrder ro = new StoredRefundOrder();
        ro.setRefundNo(refundNo);
        ro.setMemberId(memberId);
        ro.setRefundAmount(refundAmount);
        ro.setReason(reason);
        ro.setStatus(0);
        ro.setOperatorId(operatorId);
        refundOrderMapper.insert(ro);

        List<StoredRefundSegment> segRows = new ArrayList<>();
        for (int i = 0; i < segments.size(); i++) {
            Segment seg = segments.get(i);
            StoredRefundSegment row = new StoredRefundSegment();
            row.setRefundNo(refundNo);
            row.setStatus(0);
            row.setMemberId(memberId);
            row.setSeq(i + 1);
            row.setRechargeNo(seg.rechargeNo());
            row.setAmount(seg.amount());
            segmentMapper.insert(row);
            segRows.add(row);
        }

        log.info("stored refund prepared: memberId={}, refundNo={}, amount={}, segments={}",
                memberId, refundNo, refundAmount, segRows.size());
        return new StoredRefundPlan(ro, segRows);
    }

    /**
     * 阶段 2：按段对微信发部分退款，受理凭证逐段落库（自动提交，逐段独立）。
     *
     * <p>返回 false = 有段结果不确定（超时 = 可能已受理）。此时<b>绝不按失败回滚
     * 本地已扣的本金</b> —— 外呼在本地动账之后，回滚就回到 RISK-A 的老窗口；
     * 单据留 0，由 {@link #retryStuckStored} 以同 out_refund_no 幂等重发对账。
     *
     * @return true = 全部段已取得受理凭证，可以进完成事务
     */
    private boolean callExternalSegments(StoredRefundPlan plan) {
        String refundNo = plan.order().getRefundNo();
        for (StoredRefundSegment seg : segmentMapper.listByRefundNo(refundNo)) {
            if (Integer.valueOf(1).equals(seg.getStatus()) || Integer.valueOf(2).equals(seg.getStatus())) continue;
            PaymentOrder po = paymentOrderMapper.findByOrderNo(seg.getRechargeNo());
            if (po == null
                    || !Objects.equals(po.getMerchantId(), plan.order().getMerchantId()))
                throw new BizException(ResultCode.BIZ_ERROR, "储值原支付商户或交易缺失，待核对");
            MerchantPayConfig cfg=payConfigService.forOriginalPayment(po);
            String notifyUrl=(publicBaseUrl==null?"":publicBaseUrl)+"/pay/refund-notify/"+cfg.getNotifyToken();
            String outNo = refundNo + "-" + seg.getSeq();
            boolean first = segmentMapper.claimInitialSend(refundNo, seg.getSeq()) == 1;
            try {
                var apply = new WxPayGateway.RefundApply(po.getPaymentNo(), outNo, plan.order().getReason(), notifyUrl, po.getAmount(), seg.getAmount(), po.getWxTransactionId());
                RefundChannelResult observed;
                if (first) observed = PaymentRouting.refund(wxPayGateway,cfg, secretCipher.decryptToString(cfg.getPrivateKeyEnc()), apply);
                else {
                    try { observed = PaymentRouting.queryRefund(wxPayGateway,cfg, secretCipher.decryptToString(cfg.getPrivateKeyEnc()), outNo); }
                    catch (WxPayGateway.WxPayException missing) {
                        if (!missing.confirmedNotFound(cfg.getMchId(), outNo)) throw missing;
                        observed = PaymentRouting.refund(wxPayGateway,cfg, secretCipher.decryptToString(cfg.getPrivateKeyEnc()), apply);
                    }
                }
                RefundChannelResult finalObservation = observed;
                storedRefundTransaction().execute(tx -> observeSegmentTx(refundNo, seg.getSeq(), finalObservation));
            } catch (WxPayGateway.WxPayException e) {
                log.warn("stored refund observation unresolved: refundNo={}, seq={}, code={}", refundNo, seg.getSeq(), e.getCode());
            }
        }
        return Integer.valueOf(1).equals(refundOrderMapper.findByRefundNo(refundNo).getStatus());
    }

    private TransactionTemplate storedRefundTransaction() {
        var tx = new TransactionTemplate(transactionTemplate.getTransactionManager());
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx;
    }

    /** Callback and query use the same account -> parent -> segment lock order and atomic segment ledger. */
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public NotifyGateway.ProcessResult observeSegment(String refundNo, int seq, RefundChannelResult result) {
        return observeSegmentTx(refundNo, seq, result);
    }

    private NotifyGateway.ProcessResult observeSegmentTx(String refundNo, int seq, RefundChannelResult result) {
        StoredRefundOrder initial = refundOrderMapper.findByRefundNo(refundNo);
        if (initial == null) return new NotifyGateway.ProcessResult(NotifyGateway.P_FAIL, "退款单不存在: " + refundNo);
        storedAccountMapper.lockByMember(initial.getMerchantId(), initial.getMemberId());
        StoredRefundOrder parent = refundOrderMapper.lockByRefundNo(refundNo);
        StoredRefundSegment seg = segmentMapper.lockSegment(refundNo, seq);
        if (seg == null) return new NotifyGateway.ProcessResult(NotifyGateway.P_FAIL, "退款分段不存在");
        PaymentOrder po = paymentOrderMapper.findByOrderNo(seg.getRechargeNo());
        if (po == null || !Objects.equals(po.getMerchantId(), parent.getMerchantId()))
            return new NotifyGateway.ProcessResult(NotifyGateway.P_FAIL, "原充值支付不存在");
        result.requireMatch(refundNo + "-" + seq, po.getPaymentNo(), po.getWxTransactionId(), po.getMchId(), seg.getAmount(), po.getAmount());
        if (Integer.valueOf(1).equals(seg.getStatus()) || Integer.valueOf(2).equals(seg.getStatus())
                || (seg.getStatus() == null && !Integer.valueOf(0).equals(parent.getStatus()))) {
            boolean same = Integer.valueOf(1).equals(seg.getStatus()) ? result.confirmedSuccess()
                    : Integer.valueOf(2).equals(seg.getStatus()) && "CLOSED".equals(result.channelStatus());
            if (!same) refundOrderMapper.recordConflict(refundNo, "CHANNEL_CONFLICT seq=" + seq + " status=" + result.channelStatus());
            return new NotifyGateway.ProcessResult(same ? NotifyGateway.P_DUP : NotifyGateway.P_FAIL, same ? null : "储值退款历史或终态冲突，保留原账待核对");
        }
        if (seg.getWxRefundId() != null && !Objects.equals(seg.getWxRefundId(), result.refundId())) {
            refundOrderMapper.recordConflict(refundNo, "CHANNEL_CONFLICT seq=" + seq + " refund_id changed");
            return new NotifyGateway.ProcessResult(NotifyGateway.P_FAIL, "原分段退款受理号不匹配");
        }
        String channel = result.source() == RefundChannelResult.Source.APPLY ? "PROCESSING" : result.channelStatus();
        int terminal = result.confirmedSuccess() ? 1 : result.source() != RefundChannelResult.Source.APPLY && "CLOSED".equals(channel) ? 2 : 0;
        String evidence = result.evidenceJson(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules(),
                LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")));
        if (segmentMapper.recordObservation(refundNo, seq, terminal, channel, evidence, result.refundId(),
                terminal == 1 ? result.successTime() : null) != 1) throw new BizException(ResultCode.BIZ_ERROR, "分段状态已变化");
        if (terminal == 1) {
            if (rechargeOrderMapper.addRefunded(seg.getRechargeNo(), seg.getAmount()) != 1)
                throw new BizException(ResultCode.BIZ_ERROR, "原充值可退额账本异常");
        } else if (terminal == 2) {
            if (storedAccountMapper.refundBack(parent.getMerchantId(), parent.getMemberId(), seg.getAmount(), 0) != 1)
                throw new BizException(ResultCode.BIZ_ERROR, "储值退款关闭恢复失败");
            recordFlow(parent.getMerchantId(), parent.getMemberId(), refundNo, T_REFUND, A_PRINCIPAL,
                    seg.getAmount(), "原路分段关闭，恢复本段未退本金", "STORED:REFUND:CLOSED:" + refundNo + "-" + seq);
        }
        completeRefundTx(refundNo);
        return new NotifyGateway.ProcessResult(NotifyGateway.P_DONE, null);
    }

    /** Only aggregates segment facts. Segment success already booked its own recharge ledger exactly once. */
    public RefundResult completeRefundTx(String refundNo) {
        StoredRefundOrder ro = refundOrderMapper.findByRefundNo(refundNo);
        if (ro == null) throw new BizException(ResultCode.BIZ_ERROR, "退款单不存在");
        List<StoredRefundSegment> segs = segmentMapper.listByRefundNo(refundNo);
        if (Integer.valueOf(0).equals(ro.getStatus()) && !segs.isEmpty()
                && segs.stream().allMatch(x -> Integer.valueOf(1).equals(x.getStatus()) && x.getChannelConfirmedAt() != null)) {
            String wxIds = segs.stream().map(StoredRefundSegment::getWxRefundId).filter(Objects::nonNull).collect(Collectors.joining(";"));
            LocalDateTime businessAt = segs.stream().map(StoredRefundSegment::getChannelConfirmedAt).max(LocalDateTime::compareTo).orElseThrow();
            if (refundOrderMapper.complete(refundNo, wxIds, businessAt) != 1)
                throw new BizException(ResultCode.BIZ_ERROR, "储值退款完成状态写入失败");
        } else if (!segs.isEmpty() && segs.stream().anyMatch(x -> Integer.valueOf(2).equals(x.getStatus()))
                && segs.stream().allMatch(x -> Integer.valueOf(1).equals(x.getStatus()) || Integer.valueOf(2).equals(x.getStatus()))) {
            refundOrderMapper.markFailedFromProcessing(refundNo, "部分或全部退款段已关闭，请核对分段结果");
        }
        StoredRefundOrder now = refundOrderMapper.findByRefundNo(refundNo);
        return new RefundResult(refundNo, nvl(now.getRefundAmount()), now.getStatus(), toMillis(now.getCreatedAt()));
    }

    public void retryStuckStored(LocalDateTime before) {
        retryScan.tick(TenantContext.getTenantId(), before, refundOrderMapper::stuckUpperId,
                p -> refundOrderMapper.findStuckPage(p.before(), p.afterId(), p.upperId()), StoredRefundOrder::getId,
                ro -> callExternalSegments(new StoredRefundPlan(ro, segmentMapper.listByRefundNo(ro.getRefundNo()))));
    }

    public void retainRetryTenants(java.util.Collection<Long> active) { retryScan.retainTenants(active); }

    public Map<String,Object> refundResult(Long memberId,String requestId) {
        return staffRefundResults.query(memberId,requestId);
    }

    private long toMillis(java.time.LocalDateTime t) {
        return t == null ? System.currentTimeMillis()
                : t.atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
    }

    /* ==================== M28 退款规则明示 ==================== */

    /** 结构化字段 + 完整文案并存，前端优先展示 {@code fullText}；由后端统一下发，前端不得自行拼接 */
    public record RefundRuleVO(boolean onlyPrincipalRefundable,
                               boolean giftNonRefundable,
                               String channelText,
                               String timeLimitText,
                               String fullText) {
    }

    /**
     * 退款规则明示（合规要求，方案 1.2）：
     * 退款入口不能藏；「赠送金不折现、不退款」属于格式条款，必须在展示页明示。
     * 文案须与充值页（M23 档位展示）口径一致；M27 下线后退款统一商户端受理。
     */
    public RefundRuleVO refundRule() {
        return new RefundRuleVO(
                true,
                true,
                "退款将沿您原充值使用的微信支付渠道原路退回",
                "微信渠道自充值支付成功起 1 年内可申请退款，超期请与商户协商线下处理",
                "储值余额中仅本金部分可退款；赠送金不可退款、不可折现。"
                        + "退款请与商户（门店）联系，由商户端统一受理；"
                        + "退款将沿原充值支付渠道原路退回，"
                        + "微信渠道退款时限为充值支付成功后 1 年。");
    }

    /* ==================== P12–P14 档位管理 ==================== */

    public PageResult<StoredRechargePlan> listPlans(long page, long pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BizException(ResultCode.PARAM_ERROR, "分页参数非法");
        }
        Page<StoredRechargePlan> p = planMapper.selectPage(
                new Page<>(page, pageSize),
                new LambdaQueryWrapper<StoredRechargePlan>()
                        .orderByAsc(StoredRechargePlan::getSort));
        return PageResult.of(page, pageSize, p.getTotal(), p.getRecords());
    }

    @Transactional(rollbackFor = Exception.class)
    public Long createPlan(StoredRechargePlan request) {
        Long merchantId = MerchantConfigurationAccess.requireWrite(request);
        StoredRechargePlan plan = StoredRechargePlanWriteRequest.copyBusinessFields(request);
        validatePlan(plan);
        plan.setId(idGenerator.nextId());
        plan.setMerchantId(merchantId);
        if (plan.getSort() == null) {
            plan.setSort(0);
        }
        if (plan.getStatus() == null) {
            plan.setStatus(1);
        }
        planMapper.insert(plan);
        log.info("stored plan created: id={}, name={} ({}+{})",
                plan.getId(), plan.getName(), plan.getRechargeAmount(), plan.getGiftAmount());
        return plan.getId();
    }

    @Transactional(rollbackFor = Exception.class)
    public void updatePlan(Long id, StoredRechargePlan plan) {
        Long merchantId = MerchantConfigurationAccess.requireWrite(plan);
        StoredRechargePlan exist = planMapper.selectById(id);
        if (exist == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "充值档位不存在");
        }
        MerchantConfigurationAccess.requireOwned(exist, merchantId);
        validatePlan(plan);
        StoredRechargePlan up = new StoredRechargePlan();
        up.setId(id);
        up.setMerchantId(exist.getMerchantId());
        up.setName(plan.getName());
        up.setRechargeAmount(plan.getRechargeAmount());
        up.setGiftAmount(plan.getGiftAmount());
        up.setSort(plan.getSort() == null ? exist.getSort() : plan.getSort());
        up.setStatus(plan.getStatus() == null ? exist.getStatus() : plan.getStatus());
        planMapper.updateById(up);
        // 改价只影响之后的新充值单；已创建的充值单持有金额快照，入账不受影响
        log.info("stored plan updated: id={}", id);
    }

    /** 档位涉及资金，字段必须自洽：本金必填且大于 0，赠送金不为负 */
    private void validatePlan(StoredRechargePlan plan) {
        if (plan == null || plan.getName() == null || plan.getName().isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "档位名称不能为空");
        }
        if (plan.getRechargeAmount() == null || plan.getRechargeAmount() <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "充值本金必须大于 0");
        }
        if (plan.getGiftAmount() == null || plan.getGiftAmount() < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "赠送金不能为负数");
        }
        if (plan.getStatus() != null && plan.getStatus() != 0 && plan.getStatus() != 1) {
            throw new BizException(ResultCode.PARAM_ERROR, "档位状态非法");
        }
    }

    /* ==================== helpers ==================== */

    private StoredAccount findByMember(Long memberId) {
        return storedAccountMapper.selectOne(
                new LambdaQueryWrapper<StoredAccount>().eq(StoredAccount::getMemberId, memberId));
    }

    /**
     * 建户（首次充值入账时）。并发首充靠 {@code uk_merchant_member} 唯一索引兜底：
     * 冲突就重查，绝不插出第二行 —— 两行账户等于日结对账永远平不了。
     */
    private StoredAccount ensureAccount(Long merchantId, Long memberId) {
        StoredAccount acc = findByMember(memberId);
        if (acc != null) {
            return acc;
        }
        acc = new StoredAccount();
        acc.setMerchantId(merchantId);
        acc.setMemberId(memberId);
        acc.setBalance(0L);
        acc.setGiftBalance(0L);
        acc.setFrozenPrincipal(0L);
        acc.setFrozenGift(0L);
        acc.setTotalRecharge(0L);
        acc.setVersion(0);
        acc.setStatus(1);
        try {
            storedAccountMapper.insert(acc);
        } catch (DuplicateKeyException e) {
            acc = findByMember(memberId);
        }
        return acc;
    }

    /**
     * 记一条储值流水。{@code after} 用更新后的余额、{@code before} 反推 ——
     * 先查后写拿到的 before 在并发下是脏值，反推出来的才是真值。
     * 幂等键唯一索引兜底：重复插入会炸出来，而不是静默双记。
     */
    private void recordFlow(Long merchantId, Long memberId, String bizNo,
                            int bizType, int accountType, long amount,
                            String remark, String idempotentKey) {
        if (amount == 0) {
            return;
        }
        StoredAccount acc = findByMember(memberId);
        long after = accountType == A_PRINCIPAL
                ? (acc == null ? 0L : nvl(acc.getBalance()))
                : (acc == null ? 0L : nvl(acc.getGiftBalance()));

        StoredFlow f = new StoredFlow();
        f.setMerchantId(merchantId);
        f.setMemberId(memberId);
        f.setBizNo(bizNo);
        f.setBizType(bizType);
        f.setAccountType(accountType);
        f.setAmount(amount);
        f.setAfterBalance(after);
        f.setBeforeBalance(after - amount);
        f.setIdempotentKey(idempotentKey);
        f.setRemark(remark);
        storedFlowMapper.insert(f);
    }

    private String newRechargeNo() {
        return RECHARGE_NO_PREFIX + System.currentTimeMillis()
                + String.format("%04d", (int) (Math.random() * 10000));
    }

    private String newRefundNo() {
        return "SR" + System.currentTimeMillis()
                + String.format("%04d", (int) (Math.random() * 10000));
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }
}
