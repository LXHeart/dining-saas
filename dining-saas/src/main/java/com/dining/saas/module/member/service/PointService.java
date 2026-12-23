package com.dining.saas.module.member.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.member.entity.MemberGrowth;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.entity.PointAccount;
import com.dining.saas.module.member.entity.PointFlow;
import com.dining.saas.module.member.entity.PointRuleConfig;
import com.dining.saas.module.member.mapper.MemberGrowthMapper;
import com.dining.saas.module.member.mapper.MemberLevelConfigMapper;
import com.dining.saas.module.member.mapper.PointAccountMapper;
import com.dining.saas.module.member.mapper.PointFlowMapper;
import com.dining.saas.module.member.mapper.PointRuleConfigMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 积分（接口清单 M29–M31 / MB03）。
 *
 * <p><b>积分是商户负债</b>，可抵现（≤20%），不可换储值、不可换成长值。
 *
 * <p>{@code point_account} 没有冻结字段，所以积分抵现是「<b>下单即扣</b>」。
 * 这意味着冲正链路必须万无一失 —— 三条路都要退：
 * <ol>
 *   <li>顾客主动取消订单；</li>
 *   <li>15 分钟超时被定时任务取消；</li>
 *   <li>支付成功后再退款。</li>
 * </ol>
 * 漏任意一条就是吞顾客积分，而且顾客一定会发现（积分就在首页挂着）。
 *
 * <p><b>发积分在支付成功之后</b>，不能下单就发 —— 未支付就发，顾客跑单了积分已经送出去了。
 *
 * <p>策略 A（{@code base_type=1}）：<b>储值支付部分不计积分</b>。
 * 用了储值还按全额送，等于对同一笔钱让利两次（卖储值时已经送过赠送金）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PointService {

    /** 1消费获得 2抵现使用 3退款冲正 4人工调整 5过期 */
    private static final int T_EARN = 1;
    private static final int T_USE = 2;
    private static final int T_REFUND = 3;
    private static final int T_ADJUST = 4;

    /** 积分倍率缺省（100 = 1 倍）：没配等级 / 等级已停用 / 还没有成长值账户时用它 */
    static final int DEFAULT_POINT_RATE = 100;

    private final PointAccountMapper accountMapper;
    private final PointFlowMapper flowMapper;
    private final PointRuleConfigMapper ruleMapper;
    private final MemberGrowthMapper growthMapper;
    private final MemberLevelConfigMapper levelConfigMapper;
    private final AdminOperationLogMapper operationLogMapper;
    private final IdGenerator idGenerator;

    /* ==================== 查询 ==================== */

    public long balance(Long memberId) {
        PointAccount acc = accountMapper.findByMember(memberId);
        return acc == null ? 0L : nz(acc.getBalance());
    }

    public PointAccount account(Long memberId) {
        return ensureAccount(memberId);
    }

    public List<PointFlow> flow(Long memberId, int limit) {
        return flowMapper.selectList(
                new LambdaQueryWrapper<PointFlow>()
                        .eq(PointFlow::getMemberId, memberId)
                        .orderByDesc(PointFlow::getId)
                        .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
    }

    /** 规则没配时返回默认值，保证商户没做任何配置也能正常下单 */
    public PointRuleConfig rule() {
        PointRuleConfig r = ruleMapper.active(TenantContext.getTenantId());
        if (r != null) {
            return r;
        }
        PointRuleConfig def = new PointRuleConfig();
        def.setBaseType(1);
        def.setPointPerYuan(1);
        def.setMaxDeductPercent(20);
        def.setPointValue(1);
        return def;
    }

    /**
     * 保存积分规则（P11，权限 {@code account:manage}）。每商户一条配置：已有则改，没有则建。
     *
     * <p>校验：{@code maxDeductPercent ≤ 20}（结算引擎同样硬封顶，前后两道必须一致）；
     * {@code pointValue ≥ 1}。改 {@code pointValue} 会立刻改变存量积分的抵现购买力，
     * before/after 写入 {@code admin_operation_log} 留痕。
     * 改规则不追溯已发生的流水 —— 流水记的是数量，换算只发生在结算时刻。
     */
    @Idempotent("point:rule")
    @Transactional(rollbackFor = Exception.class)
    public boolean saveRule(PointRuleConfig input) {
        if (input == null
                || input.getBaseType() == null
                || (input.getBaseType() != 1 && input.getBaseType() != 2)) {
            throw new BizException(ResultCode.PARAM_ERROR, "积分基数类型只支持 1（按现金）或 2（按实付总额）");
        }
        if (input.getPointPerYuan() == null || input.getPointPerYuan() < 1) {
            throw new BizException(ResultCode.PARAM_ERROR, "每元积分必须大于等于 1");
        }
        if (input.getMaxDeductPercent() == null
                || input.getMaxDeductPercent() < 0 || input.getMaxDeductPercent() > 20) {
            throw new BizException(ResultCode.PARAM_ERROR, "积分抵现比例最高不能超过 20%");
        }
        if (input.getPointValue() == null || input.getPointValue() < 1) {
            throw new BizException(ResultCode.PARAM_ERROR, "积分换算率必须大于等于 1（1 积分抵多少分钱）");
        }

        PointRuleConfig before = ruleMapper.active(TenantContext.getTenantId());
        if (before == null) {
            PointRuleConfig insert = new PointRuleConfig();
            insert.setBaseType(input.getBaseType());
            insert.setPointPerYuan(input.getPointPerYuan());
            insert.setMaxDeductPercent(input.getMaxDeductPercent());
            insert.setPointValue(input.getPointValue());
            insert.setStatus(1);
            ruleMapper.insert(insert);
        } else {
            PointRuleConfig up = new PointRuleConfig();
            up.setId(before.getId());
            up.setBaseType(input.getBaseType());
            up.setPointPerYuan(input.getPointPerYuan());
            up.setMaxDeductPercent(input.getMaxDeductPercent());
            up.setPointValue(input.getPointValue());
            up.setStatus(before.getStatus());
            ruleMapper.updateById(up);
        }

        AdminOperationLog opLog = new AdminOperationLog();
        opLog.setId(idGenerator.nextId());
        opLog.setUserId(UserContext.getUserId());
        opLog.setModule("member");
        opLog.setAction("save_point_rule");
        opLog.setTargetType("point_rule_config");
        opLog.setTargetId(before == null ? null : before.getId());
        opLog.setBeforeJson(ruleJson(before));
        opLog.setAfterJson(ruleJson(input));
        opLog.setIp(clientIp());
        operationLogMapper.insert(opLog);

        log.info("point rule saved: merchant={}, baseType={}, pointPerYuan={}, maxDeductPercent={},"
                        + " pointValue={}, operator={}",
                TenantContext.getTenantId(), input.getBaseType(), input.getPointPerYuan(),
                input.getMaxDeductPercent(), input.getPointValue(), UserContext.getUserId());
        return true;
    }

    private String ruleJson(PointRuleConfig r) {
        if (r == null) {
            return null;
        }
        return "{\"baseType\":" + r.getBaseType()
                + ",\"pointPerYuan\":" + r.getPointPerYuan()
                + ",\"maxDeductPercent\":" + r.getMaxDeductPercent()
                + ",\"pointValue\":" + r.getPointValue() + "}";
    }

    /* ==================== 抵现扣减 ==================== */

    /**
     * 下单抵现：扣积分。
     *
     * @param points 积分数量（不是分钱）
     */
    @Transactional(rollbackFor = Exception.class)
    public void useForOrder(Long memberId, String orderNo, long points) {
        if (points <= 0) {
            return;
        }
        String key = "POINT:USE:" + orderNo;
        if (flowMapper.findByIdempotentKey(key) != null) {
            return;                       // 幂等：重复提交不能重复扣
        }
        ensureAccount(memberId);
        Long merchantId = TenantContext.getTenantId();
        if (accountMapper.deduct(merchantId, memberId, points) == 0) {
            throw new BizException(ResultCode.POINT_NOT_ENOUGH);
        }
        record(memberId, orderNo, T_USE, -points, key, "下单抵现");
        log.info("point used: memberId={}, orderNo={}, points={}", memberId, orderNo, points);
    }

    /**
     * 退还抵现的积分（取消订单 / 支付超时 / 退款）。
     *
     * <p>幂等键带 {@code refundNo} 而不是只带订单号 ——
     * 同一笔订单可能分多次退，只按订单号幂等会让第二次退款退不出去。
     */
    @Transactional(rollbackFor = Exception.class)
    public void refundToMember(Long memberId, String bizNo, long points) {
        if (points <= 0) {
            return;
        }
        String key = "POINT:REFUND:" + bizNo;
        if (flowMapper.findByIdempotentKey(key) != null) {
            return;
        }
        Long merchantId = TenantContext.getTenantId();
        ensureAccount(memberId);
        accountMapper.addBack(merchantId, memberId, points);
        record(memberId, bizNo, T_REFUND, points, key, "退款/取消退回积分");
        log.info("point refunded: memberId={}, bizNo={}, points={}", memberId, bizNo, points);
    }

    /**
     * 收回「消费获得」的积分（REC-01）：退款时赚的积分不能白留。
     *
     * <p>与 {@link #refundToMember} 的区别：那个退的是「抵现用掉的积分」（正数回补），
     * 这个收的是「支付后赚到的积分」（负数冲正）—— 消费赚积分再全额退款，
     * 不收回等于用积分套现。
     *
     * <p>余额不足按当前余额封顶（积分只能消费不能透支），短收部分不追；
     * 幂等键带 {@code refundNo}，同一退款单重放不会二次扣。
     *
     * @return 实际收回的积分数（可能小于应收回额）
     */
    @Transactional(rollbackFor = Exception.class)
    public long clawbackForOrder(Long memberId, String orderNo, String refundNo, long points) {
        if (points <= 0) {
            return 0;
        }
        String key = "POINT:EARN_BACK:" + refundNo;
        if (flowMapper.findByIdempotentKey(key) != null) {
            return 0;
        }
        Long merchantId = TenantContext.getTenantId();
        // 条件扣减原子进行；余额被并发消费挤掉时按当时余额最多再试两次。
        // 铁律：只有 deduct 真正扣成（影响行数 > 0）的金额才能记流水 ——
        // 重试扣减的返回值不检查，窄窗里余额又变了就会记出「没扣到钱的幻影流水」，
        // point_flow 与 point_account 从此对不上账（CR-003）
        long claw = 0;
        for (int i = 0; i < 3 && claw == 0; i++) {
            long tryClaw = Math.min(points, balanceOf(memberId));
            if (tryClaw <= 0) {
                break;                      // 余额已被并发耗尽：按短收处理
            }
            if (accountMapper.deduct(merchantId, memberId, tryClaw) > 0) {
                claw = tryClaw;
            }
        }
        if (claw > 0) {
            record(memberId, orderNo, T_REFUND, -claw, key, "退款收回消费积分");
            log.info("point earned clawed back: memberId={}, orderNo={}, refundNo={}, claw={}/{}",
                    memberId, orderNo, refundNo, claw, points);
        } else {
            log.warn("point clawback short: balance=0, memberId={}, orderNo={}, skip={}",
                    memberId, orderNo, points);
        }
        return claw;
    }

    /** 当前可用积分余额（无账户视为 0） */
    public long balanceOf(Long memberId) {
        PointAccount acc = accountMapper.findByMember(memberId);
        return acc == null || acc.getBalance() == null ? 0 : acc.getBalance();
    }

    /**
     * 本订单实际扣减的抵现积分数（R09）：取消/冲正按流水恢复，不按当前配置重算。
     *
     * @return 绝对值；无抵现流水返回 0
     */
    public long usedPointsOf(String orderNo) {
        return Math.abs(flowMapper.usedPointsOf(orderNo));
    }

    /**
     * 本订单实际发放过的「消费获得」积分数（M19 订单详情展示）。
     * 幂等键唯一，amount 即发放量；未发放（未支付/储值单）返回 0。
     */
    public long earnedOf(String orderNo) {
        PointFlow f = flowMapper.findByIdempotentKey("POINT:EARN:" + orderNo);
        return f == null || f.getAmount() == null ? 0 : f.getAmount();
    }

    /* ==================== 消费获得 ==================== */

    /**
     * 支付成功后发积分。
     *
     * <p>倍率按<b>本次发放时会员所处等级</b>读取（{@link #pointRateOf}，文档 07 册：
     * {@code point_rate} 在发积分时读取），不再写死 1 倍。等级权威在
     * {@code member_growth.level}；本单成长值由 GrowthService 在发积分之后入账，
     * 因此<b>升级当单按升级前的旧等级倍率发放</b>，新倍率从下一单生效（BUG-c7-03）。
     *
     * @param cashAmount 奖励基数（分）：策略 A（base_type=1）= 微信与现金实收金额，不含储值；
     *                   策略 B（base_type=2）= 订单实付总额。由 {@link #earnBaseFor} 裁决
     * @return 本次发放的积分数量
     */
    @Transactional(rollbackFor = Exception.class)
    public long earnForOrder(Long memberId, String orderNo, long cashAmount) {
        if (cashAmount <= 0) {
            return 0;
        }
        String key = "POINT:EARN:" + orderNo;
        if (flowMapper.findByIdempotentKey(key) != null) {
            return 0;                     // 回调重推不能重复发
        }
        PointRuleConfig rule = rule();
        int pointRate = pointRateOf(memberId);
        long points = pointsOf(cashAmount, rule, pointRate);
        if (points <= 0) {
            return 0;
        }
        Long merchantId = TenantContext.getTenantId();
        ensureAccount(memberId);
        accountMapper.earn(merchantId, memberId, points);
        record(memberId, orderNo, T_EARN, points, key, "消费获得积分");
        log.info("point earned: memberId={}, orderNo={}, cash={}, rate={}, points={}",
                memberId, orderNo, cashAmount, pointRate, points);
        return points;
    }

    /** Atomic caller persists the returned snapshot with payment and points in the same transaction. */
    @Transactional(rollbackFor = Exception.class)
    public OrderRewardSnapshot earnSnapshotForOrder(com.dining.saas.module.order.entity.Order order) {
        if (order.getRewardSnapshotJson() != null) return OrderRewardSnapshot.read(order.getRewardSnapshotJson());
        if (flowMapper.findByIdempotentKey("POINT:EARN:" + order.getOrderNo()) != null)
            throw new BizException(ResultCode.BIZ_ERROR, "原赠积分已有流水但快照缺失，请核对历史交易");
        PointRuleConfig rule = rule();
        int baseType = Integer.valueOf(2).equals(rule.getBaseType()) ? 2 : 1;
        int perYuan = rule.getPointPerYuan() == null ? 1 : rule.getPointPerYuan();
        int rate = pointRateOf(order.getMemberId());
        long base = baseType == 2 ? nz(order.getPayAmount())
                : com.dining.saas.common.MoneyMath.add(nz(order.getWxpayAmount()), nz(order.getCashAmount()));
        long points = pointsOf(base, rule, rate);
        Long flowId = null;
        if (points > 0) {
            ensureAccount(order.getMemberId());
            if (accountMapper.earn(TenantContext.getTenantId(), order.getMemberId(), points) != 1)
                throw new BizException(ResultCode.BIZ_ERROR, "消费积分入账失败");
            flowId = record(order.getMemberId(), order.getOrderNo(), T_EARN, points,
                    "POINT:EARN:" + order.getOrderNo(), "消费获得积分");
        }
        String canonical = "baseType=" + baseType + ";pointPerYuan=" + perYuan + ";pointRate=" + rate;
        String hash;
        try { hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        return new OrderRewardSnapshot(1, "ORIGINAL", rule.getId(), hash, baseType, base, perYuan,
                rate, points, flowId, java.time.LocalDateTime.now());
    }

    /** 人工调整（正=加，负=减） */
    @Transactional(rollbackFor = Exception.class)
    public void adjust(Long memberId, long delta, String remark) {
        throw com.dining.saas.security.MemberAssetAccess.manualClosed();
    }

    /* ==================== 计算 ==================== */

    /**
     * 积分换算：元 → 积分，再乘等级倍率。
     *
     * <p>全部整数运算，不用浮点 —— 浮点在金额上迟早出事。
     */
    public long pointsOf(long amountFen, PointRuleConfig rule, int pointRate) {
        long yuan = amountFen / 100;                       // 不足 1 元不计积分
        long perYuan = rule.getPointPerYuan() == null ? 1 : rule.getPointPerYuan();
        return com.dining.saas.common.MoneyMath.floorRatio(yuan,
                com.dining.saas.common.MoneyMath.floorRatio(perYuan, pointRate, 1), 100);
    }

    /**
     * 本次发放适用的积分倍率（100 = 1 倍）。
     *
     * <p>等级权威是 {@code member_growth.level}（文档 07：等级只由成长值判定，
     * 不信 {@code member.level} 展示快照）；倍率取该等级<b>启用中</b>的
     * {@code member_level_config.point_rate}。以下情形一律回落 1 倍，绝不放大商户负债：
     * 会员还没有成长值账户、商户没配等级、该等级已停用、配置值非法（&lt; 100）。
     */
    public int pointRateOf(Long memberId) {
        if (memberId == null) {
            return DEFAULT_POINT_RATE;
        }
        MemberGrowth g = growthMapper.findByMember(memberId);
        if (g == null || g.getLevel() == null) {
            return DEFAULT_POINT_RATE;
        }
        MemberLevelConfig cfg = levelConfigMapper.selectOne(
                new LambdaQueryWrapper<MemberLevelConfig>()
                        .eq(MemberLevelConfig::getLevel, g.getLevel())
                        .eq(MemberLevelConfig::getStatus, 1)
                        .last("LIMIT 1"));
        if (cfg == null || cfg.getPointRate() == null || cfg.getPointRate() < DEFAULT_POINT_RATE) {
            return DEFAULT_POINT_RATE;
        }
        return cfg.getPointRate();
    }

    /**
     * 积分基数（分）。
     *
     * <p>{@code base_type=1}（策略 A，默认）：<b>微信与现金实收部分</b>，
     * 储值本金、赠送金、积分抵现都不产生积分 —— 否则同一笔钱让利两次。
     */
    public long earnBaseFor(long externalReceived, long payAmount) {
        Integer baseType = rule().getBaseType();
        return baseType != null && baseType == 2 ? payAmount : externalReceived;
    }

    /* ==================== helpers ==================== */

    /** 账户不存在时创建 —— 会员第一次用积分时才有记录，不能让扣减直接失败 */
    @Transactional(rollbackFor = Exception.class)
    public PointAccount ensureAccount(Long memberId) {
        PointAccount acc = accountMapper.findByMember(memberId);
        if (acc != null) {
            return acc;
        }
        acc = new PointAccount();
        acc.setId(idGenerator.nextId());
        acc.setMerchantId(TenantContext.getTenantId());
        acc.setMemberId(memberId);
        acc.setBalance(0L);
        acc.setTotalEarn(0L);
        acc.setTotalUsed(0L);
        acc.setVersion(0);
        acc.setStatus(1);
        accountMapper.insert(acc);
        return acc;
    }

    /**
     * 记流水。{@code after} 用更新后的余额，{@code before} 反推 ——
     * 先查后写拿到的余额是脏的（并发下另一个事务可能已经改过）。
     */
    private Long record(Long memberId, String bizNo, int bizType, long delta,
                        String idempotentKey, String remark) {
        PointAccount acc = accountMapper.findByMember(memberId);
        long after = acc == null ? 0 : nz(acc.getBalance());

        PointFlow f = new PointFlow();
        f.setId(idGenerator.nextId());
        f.setMerchantId(TenantContext.getTenantId());
        f.setMemberId(memberId);
        f.setBizNo(bizNo);
        f.setBizType(bizType);
        f.setAmount(delta);
        f.setBeforeBalance(after - delta);
        f.setAfterBalance(after);
        f.setIdempotentKey(idempotentKey);
        f.setRemark(remark);
        f.setOperatorId(UserContext.getUserId());
        flowMapper.insert(f);
        return f.getId();
    }

    private long nz(Long v) {
        return v == null ? 0L : v;
    }
    /** 高危留痕带来源 IP（与 AdminReportService 同款实现） */
    private String clientIp() {
        var attrs = org.springframework.web.context.request.RequestContextHolder
                .getRequestAttributes();
        if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes sra
                && sra.getRequest() != null) {
            return sra.getRequest().getRemoteAddr();
        }
        return null;
    }

}
