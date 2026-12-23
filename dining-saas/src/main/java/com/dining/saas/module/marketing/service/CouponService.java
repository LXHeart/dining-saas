package com.dining.saas.module.marketing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.dish.mapper.DishCategoryMapper;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.marketing.entity.CouponInstance;
import com.dining.saas.module.marketing.entity.CouponPackage;
import com.dining.saas.module.marketing.entity.CouponTemplate;
import com.dining.saas.module.marketing.entity.CouponUseRecord;
import com.dining.saas.module.marketing.dto.CouponTemplateWriteRequest;
import com.dining.saas.module.marketing.dto.CouponPackageWriteRequest;
import com.dining.saas.module.marketing.mapper.CouponInstanceMapper;
import com.dining.saas.module.marketing.mapper.CouponPackageMapper;
import com.dining.saas.module.marketing.mapper.CouponTemplateMapper;
import com.dining.saas.module.marketing.mapper.CouponUseRecordMapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.security.ShopScope;
import com.dining.saas.security.ShopScopeResolver;
import com.dining.saas.security.MerchantConfigurationAccess;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 券（接口清单 M32 / M33 / P01–P06）。
 *
 * <p>三条资金纪律：
 * <ol>
 *   <li><b>防超发</b>：发放量的递增只能走 {@code issueStock}（带总量条件的原子 UPDATE），
 *       行锁 {@code lockById} 把"查限领 → 查库存 → 扣库存"串行化；</li>
 *   <li><b>模板即合同</b>：已发放的模板不允许改面额 / 门槛 / 有效期 ——
 *       事后改等于单方面改会员手里已领的券；</li>
 *   <li><b>expire_at 是确定值</b>：领取 / 发放那一刻按 valid_type 折算落库，
 *       之后改模板有效期不影响已发出的券。</li>
 * </ol>
 *
 * <p>券在结算中的<b>使用</b>（核销、门槛校验、退款收回）由结算引擎裁决，
 * 本批结算引擎仍按券抵 0 处理（{@code OrderService#calc}），
 * 接入时调用 {@link #markUsed} 写状态机与使用记录。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponService {

    /** 批量发放单次上限：防误操作把全量会员一次性灌满 */
    private static final int MAX_ISSUE_BATCH = 1000;

    private final CouponTemplateMapper templateMapper;
    private final CouponInstanceMapper instanceMapper;
    private final CouponUseRecordMapper useRecordMapper;
    private final CouponPackageMapper packageMapper;
    private final MemberMapper memberMapper;
    private final OrderMapper orderMapper;
    private final AdminOperationLogMapper operationLogMapper;
    private final DishMapper dishMapper;
    private final DishCategoryMapper dishCategoryMapper;
    private final IdGenerator idGenerator;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ShopScopeResolver scopes;

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
    }

    /* ==================== VO ==================== */

    /** M32 我的券：实例字段 + 模板字段（join 展开）。excludeCombo 来自模板 exclude_combo（缺失=模板已删，null；非 0 即套餐不可叠加） */
    public record CouponView(String couponNo,
                             Long templateId,
                             String name,
                             Integer type,
                             Long faceValue,
                             Long thresholdAmount,
                             Long maxDiscount,
                             Integer excludeCombo,
                             Integer status,
                             LocalDateTime obtainedAt,
                             LocalDateTime expireAt,
                             LocalDateTime usedAt,
                             String usedOrderNo) {
    }

    /** M33 领券结果 */
    public record ReceiveResult(String couponNo,
                                Long templateId,
                                Integer status,
                                LocalDateTime obtainedAt,
                                LocalDateTime expireAt) {
    }

    /* ==================== C 端：M32 我的券 ==================== */

    public PageResult<CouponView> myCoupons(Long memberId, Integer status, long page, long pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BizException(ResultCode.PARAM_ERROR, "分页参数不合法");
        }
        if (status != null && (status < 0 || status > 3)) {
            throw new BizException(ResultCode.PARAM_ERROR, "券状态筛选值非法");
        }
        // 惰性过期：过期不是必须等定时任务，查询前先落库，前端拿到的状态即真实状态
        instanceMapper.expireOutdated(memberId);

        Page<CouponInstance> p = new Page<>(page, pageSize);
        var res = instanceMapper.selectPage(p, new LambdaQueryWrapper<CouponInstance>()
                .eq(CouponInstance::getMemberId, memberId)
                .eq(status != null, CouponInstance::getStatus, status)
                .orderByDesc(CouponInstance::getId));

        List<CouponInstance> list = res.getRecords();
        Map<Long, CouponTemplate> templates = loadTemplates(list);
        List<CouponView> views = new ArrayList<>(list.size());
        for (CouponInstance ins : list) {
            CouponTemplate t = templates.get(ins.getTemplateId());
            views.add(new CouponView(ins.getCouponNo(), ins.getTemplateId(),
                    t == null ? null : t.getName(),
                    t == null ? null : t.getType(),
                    t == null ? null : t.getFaceValue(),
                    t == null ? null : t.getThresholdAmount(),
                    t == null ? null : t.getMaxDiscount(),
                    t == null ? null : t.getExcludeCombo(),
                    ins.getStatus(), ins.getObtainedAt(), ins.getExpireAt(),
                    ins.getUsedAt(), ins.getUsedOrderNo()));
        }
        return PageResult.of(res.getCurrent(), res.getSize(), res.getTotal(), views);
    }

    /* ==================== C 端：M33 领券 ==================== */

    /**
     * 领券。限领校验 + 幂等（接口清单 M33 注记）。
     *
     * <p>幂等键优先取请求头 {@code Idempotency-Key}；未传时按
     * 「会员 + 模板」参数摘要 —— 相同会员对同一模板的重复点击视为同一次，
     * 不同会员不会互相顶掉。
     */
    @Idempotent("coupon:receive")
    @Transactional(rollbackFor = Exception.class)
    public ReceiveResult receive(Long memberId, Long templateId) {
        // 行锁串行化同模板的并发领取，否则限领 count 校验会被并发穿透
        CouponTemplate t = templateMapper.lockById(templateId);
        if (t == null) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE, "该券不存在或已停用");
        }
        if (!Integer.valueOf(1).equals(t.getStatus())) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE, "该券已停用");
        }
        LocalDateTime now = now();
        if (Integer.valueOf(1).equals(t.getValidType())) {
            if (t.getStartAt() != null && now.isBefore(t.getStartAt())) {
                throw new BizException(ResultCode.COUPON_UNAVAILABLE, "该券还未开始发放");
            }
            if (t.getEndAt() != null && !now.isBefore(t.getEndAt())) {
                throw new BizException(ResultCode.COUPON_UNAVAILABLE, "该券已结束发放");
            }
        }

        int limit = t.getReceiveLimit() == null || t.getReceiveLimit() <= 0 ? 1 : t.getReceiveLimit();
        long got = instanceMapper.countReceived(memberId, templateId);
        if (got >= limit) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE, "已达到每人限领数量");
        }

        // 扣库存：返回 0 = 发完了（总量条件在这条 UPDATE 里，才是原子防线）
        if (templateMapper.issueStock(templateId, 1) == 0) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE, "该券已领完");
        }

        CouponInstance ins = insertInstance(t, memberId, now);
        log.info("coupon received: couponNo={}, templateId={}, memberId={}, expireAt={}",
                ins.getCouponNo(), templateId, memberId, ins.getExpireAt());
        return new ReceiveResult(ins.getCouponNo(), templateId, ins.getStatus(),
                ins.getObtainedAt(), ins.getExpireAt());
    }

    /* ==================== 核销（结算引擎接入点） ==================== */

    /**
     * 核销券（0→1）并写使用记录。状态机带 status=0 条件，重复核销返回 0 行直接拒绝。
     *
     * <p>结算链路（M14/M16）在下单时调用：占用在前、失败回滚由订单事务保证。
     */
    @Transactional(rollbackFor = Exception.class)
    public void markUsed(String couponNo, String orderNo, long discountAmount) {
        CouponInstance ins = instanceMapper.findByCouponNo(couponNo);
        if (ins == null) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE, "券不存在");
        }
        LocalDateTime now = now();
        if (ins.getExpireAt() != null && !now.isBefore(ins.getExpireAt())) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE, "券已过期，不能使用");
        }
        if (instanceMapper.markUsed(couponNo, orderNo, now) == 0) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE, "券不是未使用状态，不能核销");
        }

        CouponUseRecord r = new CouponUseRecord();
        r.setId(idGenerator.nextId());
        r.setCouponNo(couponNo);
        r.setOrderNo(orderNo);
        r.setDiscountAmount(discountAmount);
        r.setUsedAt(now);
        useRecordMapper.insert(r);
        log.info("coupon used: couponNo={}, orderNo={}, discount={}", couponNo, orderNo, discountAmount);
    }

    /* ==================== 结算链路占用/释放（R08） ==================== */

    /** 结算行（券评估用）：与 SettlementEngine.Item 同构的入参子集 */
    public record CouponLine(Long dishId, Long categoryId, long unitPrice, Long vipPrice,
                             int qty, boolean combo) {
    }

    /** 券评估结果（M14 预览与 M16 下单共用）；资格与输入行一一对应，不能按 dishId 合并。 */
    public record CouponEval(boolean usable, long discountAmount, String reason,
                             List<Boolean> eligibleLines) {
        public CouponEval {
            eligibleLines = List.copyOf(eligibleLines);
        }

        /** 兼容不消费行分摊的调用方；缺少资格的成功结果不能用于实际下单分摊。 */
        public CouponEval(boolean usable, long discountAmount, String reason) {
            this(usable, discountAmount, reason, List.of());
        }

        static CouponEval unusable(String reason) {
            return new CouponEval(false, 0, reason);
        }
    }

    /**
     * 按模板规则评估一张券在本单的可用性与抵扣额（R08）。
     *
     * <p>口径与 C 端 {@code common/coupon.js} 一致，后端为准：
     * <ol>
     *   <li>券必须属于当前会员、未使用、未过期，模板启用；</li>
     *   <li>兑换券（type=3）是取物凭证，不参与金额抵扣；</li>
     *   <li>门槛基数 = 会员价之后的金额，不是原价；</li>
     *   <li>套餐不可叠加（exclude_combo=1）时只按非套餐行计门槛与抵扣，
     *       整单全是套餐则不可用；</li>
     *   <li>折扣券（type=1）：faceValue 存折扣百分比（85=85 折），
     *       封顶 maxDiscount；代金券（type=2）：faceValue 为面额（分）；</li>
     *   <li>scope_type 限定作用行：2 指定菜品 / 3 指定分类 / 4 指定菜品除外，
     *       不在范围内的行不进门槛也不参与抵扣。</li>
     * </ol>
     */
    public CouponEval evaluate(Long memberId, String couponNo, List<CouponLine> lines) {
        if (couponNo == null || couponNo.isBlank()) {
            return CouponEval.unusable("未选券");
        }
        CouponInstance ins = instanceMapper.findByCouponNo(couponNo);
        if (ins == null) {
            return CouponEval.unusable("券不存在或不属于本商户");
        }
        if (memberId == null || !memberId.equals(ins.getMemberId())) {
            return CouponEval.unusable("券不属于当前会员");
        }
        if (ins.getStatus() != null && ins.getStatus() != 0) {
            return CouponEval.unusable("券不可用：已使用/已过期/已作废");
        }
        LocalDateTime now = now();
        if (ins.getExpireAt() != null && !now.isBefore(ins.getExpireAt())) {
            return CouponEval.unusable("券已过期");
        }
        CouponTemplate t = templateMapper.selectById(ins.getTemplateId());
        if (t == null || !Integer.valueOf(1).equals(t.getStatus())) {
            return CouponEval.unusable("券模板已停用");
        }
        if (t.getType() != null && t.getType() == 3) {
            return CouponEval.unusable("兑换券不参与下单抵扣");
        }

        boolean excludeCombo = !Integer.valueOf(0).equals(t.getExcludeCombo());
        if (excludeCombo && !lines.isEmpty() && lines.stream().allMatch(CouponLine::combo)) {
            return CouponEval.unusable("套餐不可叠加优惠券");
        }

        // 作用范围过滤：不match的行既不进门槛也不参与抵扣
        List<Long> scopeIds = parseScopeIds(t);
        int scopeType = t.getScopeType() == null ? 1 : t.getScopeType();
        if (scopeType != 1 && (scopeIds == null || scopeIds.isEmpty())) {
            return CouponEval.unusable("优惠券适用范围配置无效");
        }
        if (scopeType < 1 || scopeType > 4) {
            return CouponEval.unusable("优惠券适用范围配置无效");
        }
        List<CouponLine> scoped = new ArrayList<>();
        List<Boolean> eligibleLines = new ArrayList<>(lines.size());
        for (CouponLine l : lines) {
            boolean eligible = !(excludeCombo && l.combo()) && inScope(t, scopeIds, l);
            eligibleLines.add(eligible);
            if (eligible) scoped.add(l);
        }
        if (scoped.isEmpty()) {
            return CouponEval.unusable("订单内没有该券适用的菜品");
        }

        // 门槛基数 = 会员价之后的金额
        long base = 0;
        for (CouponLine l : scoped) {
            long unit = (!l.combo() && l.vipPrice() != null && l.vipPrice() > 0
                    && l.vipPrice() < l.unitPrice()) ? l.vipPrice() : l.unitPrice();
            base += unit * l.qty();
        }
        long threshold = t.getThresholdAmount() == null ? 0 : t.getThresholdAmount();
        if (threshold > 0 && base < threshold) {
            return CouponEval.unusable("未满使用门槛");
        }

        long amount;
        if (t.getType() != null && t.getType() == 1) {
            // 折扣券：faceValue = 折扣百分比（85 = 85 折），优惠 = base * (100-折扣)%
            int percent = t.getFaceValue() == null ? 100 : t.getFaceValue().intValue();
            amount = base * Math.max(0, 100 - percent) / 100;
            if (t.getMaxDiscount() != null && t.getMaxDiscount() > 0) {
                amount = Math.min(amount, t.getMaxDiscount());
            }
        } else {
            // 代金券：faceValue = 面额（分）
            amount = t.getFaceValue() == null ? 0 : t.getFaceValue();
        }
        amount = Math.min(amount, base);
        if (amount <= 0) {
            return CouponEval.unusable("券抵扣金额为 0");
        }
        return new CouponEval(true, amount, "", eligibleLines);
    }

    private List<Long> parseScopeIds(CouponTemplate t) {
        if (t.getScopeIdsJson() == null || t.getScopeIdsJson().isBlank()) {
            return t.getScopeType() == null || t.getScopeType() == 1 ? List.of() : null;
        }
        try {
            JsonNode arr = objectMapper.readTree(t.getScopeIdsJson());
            if (arr == null || !arr.isArray() || arr.isEmpty()) return null;
            List<Long> ids = new ArrayList<>();
            for (JsonNode n : arr) {
                Long id = parseScopeId(n);
                if (id == null) return null;
                ids.add(id);
            }
            return ids;
        } catch (Exception e) {
            return null;
        }
    }

    /** Accept only positive integral IDs; asLong() on arbitrary JSON silently turns objects into zero. */
    private Long parseScopeId(JsonNode value) {
        if (value == null) return null;
        try {
            long id;
            if (value.isIntegralNumber() && value.canConvertToLong()) {
                id = value.longValue();
            } else if (value.isTextual() && value.textValue().matches("[1-9][0-9]*")) {
                id = Long.parseLong(value.textValue());
            } else {
                return null;
            }
            return id > 0 ? id : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private List<Long> requireScopeIds(String json) {
        JsonNode arr = parseJsonArray(json, "作用范围");
        if (arr == null || arr.isEmpty()) {
            throw new BizException(ResultCode.PARAM_MISSING, "指定了作用范围就必须填范围 ID 列表");
        }
        List<Long> ids = new ArrayList<>();
        for (JsonNode value : arr) {
            Long id = parseScopeId(value);
            if (id == null) {
                throw new BizException(ResultCode.PARAM_ERROR, "作用范围 ID 必须是正整数");
            }
            ids.add(id);
        }
        return ids;
    }

    private boolean inScope(CouponTemplate t, List<Long> scopeIds, CouponLine l) {
        int scope = t.getScopeType() == null ? 1 : t.getScopeType();
        return switch (scope) {
            case 1 -> true;                       // 全部
            case 2 -> scopeIds.contains(l.dishId());          // 指定菜品
            case 3 -> l.categoryId() != null && scopeIds.contains(l.categoryId()); // 指定分类
            case 4 -> !scopeIds.contains(l.dishId());        // 指定菜品除外
            default -> false;
        };
    }

    /**
     * 订单取消/超时释放券（1→0）：把下单时占用的券还给会员。
     * 只认本订单占用的那张，重复释放 0 行安全。
     */
    @Transactional(rollbackFor = Exception.class)
    public void releaseForOrder(String couponNo, String orderNo) {
        if (couponNo == null || couponNo.isBlank()) {
            return;
        }
        int n = instanceMapper.releaseUsed(couponNo, orderNo);
        if (n > 0) {
            log.info("coupon released: couponNo={}, orderNo={}", couponNo, orderNo);
        }
    }

    /**
     * 全额退款收回券（1→3）：整单钱都退了，券权益一并收回（状态机「退款收回」）。
     */
    @Transactional(rollbackFor = Exception.class)
    public void voidForOrder(String couponNo, String orderNo) {
        if (couponNo == null || couponNo.isBlank()) {
            return;
        }
        int n = instanceMapper.voidUsed(couponNo, orderNo);
        if (n > 0) {
            log.info("coupon voided by full refund: couponNo={}, orderNo={}", couponNo, orderNo);
        }
    }

    /**
     * 退款失败冲正还原券（3→1，R13）：与 {@link #voidForOrder} 对冲。
     */
    @Transactional(rollbackFor = Exception.class)
    public void restoreVoidedForOrder(String couponNo, String orderNo) {
        if (couponNo == null || couponNo.isBlank()) {
            return;
        }
        int n = instanceMapper.restoreVoided(couponNo, orderNo);
        if (n > 0) {
            log.info("coupon restored after refund rollback: couponNo={}, orderNo={}",
                    couponNo, orderNo);
        }
    }

    /* ==================== 商户端：T11 扫码核销（兑换券） ==================== */

    public record VerifyRequest(String couponNo, String orderNo) {
    }

    public record VerifyResult(String couponNo, String templateName, Integer type,
                               Long faceValue, LocalDateTime usedAt, Integer status) {
    }

    /**
     * 扫码核销（接口清单 T11，POST /admin/coupon/verify）。
     *
     * <p>本接口面向<b>兑换券（type=3）</b>：「凭券取物/取餐」的凭证，
     * 核销不产生金额抵扣（{@code discount_amount} 记 0）。折扣/代金券的下单抵扣走
     * C 端结算预览（M14）与下单链路，两类券的核销语义完全不同。
     *
     * <p>3004 的 msg 必须写给人看且带具体原因（已使用/已过期/已作废/不属于本商户），
     * 店员拿着它直接跟顾客解释。幂等键优先取请求头 {@code Idempotency-Key}，
     * 网络重试返回首次结果而不是二次扣券。
     */
    @Idempotent(value = "coupon:verify", digestFallback = false)
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public VerifyResult verify(VerifyRequest req) {
        if (req == null || req.couponNo() == null || req.couponNo().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数：couponNo");
        }
        // Lock current authorization before business reads; retain it through the actual write commit.
        ShopScope scope = scopes.requireWrite("table:operate");
        if (scope.mode() != ShopScope.Mode.ALL) {
            throw new BizException(ResultCode.FORBIDDEN, "此操作需要全部门店范围");
        }
        CouponInstance coupon = instanceMapper.findByCouponNo(req.couponNo());
        if (coupon == null) {
            // 跨商户的券码被租户条件过滤后同样查不到 —— 不区分"不存在/他店的"，话术统一给店员
            throw new BizException(ResultCode.COUPON_UNAVAILABLE,
                    "优惠券不可用：券码不存在或不属于本商户");
        }
        if (coupon.getStatus() != null && coupon.getStatus() != 0) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE,
                    "优惠券不可用：" + verifyStatusText(coupon.getStatus()));
        }
        if (coupon.getExpireAt() != null && !now().isBefore(coupon.getExpireAt())) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE, "优惠券不可用：已过期");
        }

        // 类型必须在任何券状态或流水写入之前校验。模板只读一次，返回沿用同一快照。
        CouponTemplate template = templateMapper.selectById(coupon.getTemplateId());
        if (template == null || !Integer.valueOf(3).equals(template.getType())) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE,
                    "优惠券不可用：仅兑换券可扫码核销，模板不存在或券类型不支持");
        }

        // 关联订单（兑换券实物发放场景可空）；传了就校验存在，防止随手填错单号
        String orderNo = req.orderNo() == null || req.orderNo().isBlank() ? null : req.orderNo();
        if (orderNo != null) {
            Order order = orderMapper.selectOne(
                    new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
            if (order == null) {
                throw new BizException(ResultCode.BIZ_ERROR, "关联订单不存在：" + orderNo);
            }
        }

        // 原子核销（0→1）：0 行 = 已被并发核销（或状态刚好变了）
        LocalDateTime usedAt = now();
        if (instanceMapper.markUsed(req.couponNo(), orderNo, usedAt) == 0) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE, "优惠券不可用：该券已使用");
        }

        // 使用记录（只增不改的流水）：兑换券无金额抵扣，discount_amount 记 0
        CouponUseRecord record = new CouponUseRecord();
        record.setId(idGenerator.nextId());
        record.setCouponNo(coupon.getCouponNo());
        record.setOrderNo(orderNo == null ? "" : orderNo);
        record.setDiscountAmount(0L);
        record.setUsedAt(usedAt);
        useRecordMapper.insert(record);

        log.info("coupon verified: couponNo={}, orderNo={}, operator={}",
                coupon.getCouponNo(), orderNo, UserContext.getUserId());

        return new VerifyResult(coupon.getCouponNo(),
                template == null ? "" : template.getName(),
                template == null ? null : template.getType(),
                template == null ? 0L : template.getFaceValue(),
                usedAt, 1);
    }

    /** 3004 的话术：给店员能直接转述给顾客的具体原因 */
    private String verifyStatusText(int status) {
        return switch (status) {
            case 1 -> "该券已使用";
            case 2 -> "已过期";
            case 3 -> "已作废";
            default -> "状态异常";
        };
    }

    /* ==================== 商户端：P01–P04 券模板 ==================== */

    /** P01 模板列表（type / status 筛选，name 模糊匹配） */
    public PageResult<CouponTemplate> templates(Integer status, String name, Integer type,
                                                long page, long pageSize) {
        if (type != null && (type < 1 || type > 3)) {
            throw new BizException(ResultCode.PARAM_ERROR, "券类型筛选值非法（1 折扣券 / 2 代金券 / 3 兑换券）");
        }
        Page<CouponTemplate> p = new Page<>(Math.max(page, 1), Math.min(Math.max(pageSize, 1), 100));
        var res = templateMapper.selectPage(p, new LambdaQueryWrapper<CouponTemplate>()
                .eq(status != null, CouponTemplate::getStatus, status)
                .eq(type != null, CouponTemplate::getType, type)
                .like(name != null && !name.isBlank(), CouponTemplate::getName, name)
                .orderByDesc(CouponTemplate::getId));
        return PageResult.of(res.getCurrent(), res.getSize(), res.getTotal(), res.getRecords());
    }

    /** P02 建模板 */
    @Idempotent(value = "coupon:template:create", requireKey = true)
    @Transactional(rollbackFor = Exception.class)
    public Long createTemplate(CouponTemplate request) {
        Long merchantId = MerchantConfigurationAccess.requireWrite(request);
        rejectIssuedQuantity(request);
        CouponTemplate t = CouponTemplateWriteRequest.copyBusinessFields(request);
            if (Integer.valueOf(1).equals(t.getScopeType())) t.setScopeIdsJson(null);
        int status = t.getStatus() == null ? 1 : t.getStatus();
        MerchantConfigurationAccess.requireBinary(status, "券状态");
        if (t.getName() == null || t.getName().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "券名称必填");
        }
        if (status == 0) {
            validateProvidedDraftFields(t);
            validateScopeEntities(t, merchantId);
            prepareDraftForStorage(t);
        } else {
            requireCompleteActivationRequest(t);
            applyActivationDefaults(t, t);
            requireAdvancedRuleChoices(t);
            validateTemplate(t, true);
            validateScopeEntities(t, merchantId);
        }
        clearIrrelevantTemplateTerms(t);
        t.setId(idGenerator.nextId());
        t.setMerchantId(merchantId);
        t.setIssuedQuantity(0);                       // 新模板从 0 计数，不接受前端带值
        t.setStatus(status);
        templateMapper.insert(t);
        writeTemplateOperationLog(merchantId, t.getId(), null, t, "coupon_template_create");
        log.info("coupon template created: id={}, name={}, type={}, faceValue={}",
                t.getId(), t.getName(), t.getType(), t.getFaceValue());
        return t.getId();
    }

    /** P03 编辑模板 */
    @Transactional(rollbackFor = Exception.class)
    public void updateTemplate(Long id, CouponTemplate req) {
        Long merchantId = MerchantConfigurationAccess.requireWrite(req);
        rejectIssuedQuantity(req);
        MerchantConfigurationAccess.requireBinary(req.getStatus(), "券状态");
        // Serialize partial edits so concurrent updates merge against the latest stored row.
        CouponTemplate exist = templateMapper.lockById(id);
        if (exist == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "券模板不存在");
        }
        MerchantConfigurationAccess.requireOwned(exist, merchantId);

        int issued = exist.getIssuedQuantity() == null ? 0 : exist.getIssuedQuantity();
        if (issued > 0 && benefitChanged(exist, req)) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "该券已发放 " + issued + " 张，优惠、范围、有效期与每人限领不能再改，只能改名称、状态与发放总量");
        }
        if (req.getTotalQuantity() != null && req.getTotalQuantity() < issued) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "发放总量不能小于已发放量（已发放 " + issued + " 张）");
        }
        if (Integer.valueOf(1).equals(req.getStatus())
                && req.getReceiveLimit() != null && req.getReceiveLimit() <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "每人限领至少为 1");
        }

        CouponTemplate up = new CouponTemplate();
        up.setId(id);
        up.setName(req.getName());
        up.setTotalQuantity(req.getTotalQuantity());
        up.setReceiveLimit(issued == 0 ? req.getReceiveLimit() : null);
        up.setStatus(req.getStatus());
        CouponTemplate mergedAfter = null;
        if (issued == 0) {
            int targetStatus = req.getStatus() == null
                    ? (exist.getStatus() == null ? 1 : exist.getStatus()) : req.getStatus();
            boolean existingInactive = !Integer.valueOf(1).equals(exist.getStatus());
            if (targetStatus == 0) {
                mergedAfter = existingInactive
                        ? mergeDraftFields(exist, req) : mergeForValidation(exist, req);
                validateProvidedDraftFields(mergedAfter);
                validateScopeEntities(mergedAfter, merchantId);
                prepareDraftForStorage(mergedAfter);
                copyTemplateTerms(mergedAfter, up);
            } else {
                mergedAfter = existingInactive
                        ? mergeDraftFields(exist, req) : mergeForValidation(exist, req);
                // Draft edits may retain previously saved fields, but activation is a
                // separate business decision: this request must explicitly carry the
                // complete rule set instead of relying on stored draft values.
                if (existingInactive && targetStatus == 1) {
                    requireCompleteActivationRequest(req);
                }
                if (targetStatus == 1) {
                    applyActivationDefaults(mergedAfter, req);
                    requireAdvancedRuleChoices(mergedAfter);
                }
                mergedAfter.setStatus(targetStatus);
                validateTemplate(mergedAfter, false);
                validateScopeEntities(mergedAfter, merchantId);
                copyTemplateTerms(mergedAfter, up);
            }
        }
        // issuedQuantity / merchantId 永远不从请求更新
        templateMapper.updateById(up);
        if (issued == 0) {
            Integer scopeType = up.getScopeType();
            Integer type = up.getType();
            Integer validType = up.getValidType();
            if (scopeType != null && (scopeType < 1 || scopeType > 4)) scopeType = null;
            if (type != null && (type < 1 || type > 3)) type = null;
            if (validType != null && validType != 1 && validType != 2) validType = null;
            boolean scopeTypeChanged = req.getScopeType() != null
                    && !Objects.equals(req.getScopeType(), exist.getScopeType());
            int cleared = templateMapper.clearUnusedTerms(id, merchantId, scopeType, type, validType,
                    Integer.valueOf(1).equals(scopeType)
                            || scopeTypeChanged && (req.getScopeIdsJson() == null || req.getScopeIdsJson().isBlank()));
            if (cleared != 1) {
                throw new BizException(ResultCode.BIZ_ERROR, "券模板配置未能安全保存，请重新读取后重试");
            }
        }
        CouponTemplate after = CouponTemplateWriteRequest.copyBusinessFields(exist);
        after.setId(exist.getId());
        after.setMerchantId(merchantId);
        after.setIssuedQuantity(issued);
        after.setName(req.getName() != null ? req.getName() : exist.getName());
        after.setTotalQuantity(req.getTotalQuantity() != null ? req.getTotalQuantity() : exist.getTotalQuantity());
        after.setStatus(req.getStatus() != null ? req.getStatus() : exist.getStatus());
        if (issued == 0) {
            copyTemplateTerms(mergedAfter, after);
            normalizeUnusedTemplateTerms(after, req, exist);
        }
        writeTemplateOperationLog(merchantId, id, exist, after, "coupon_template_update");
        log.info("coupon template updated: id={}, issued={}", id, issued);
    }

    /**
     * P04 批量发券（幂等）。
     *
     * <p>契约语义：<b>逐会员独立判定、部分成功不整体回滚</b> ——
     * 失败的会员进 {@code failures} 明细（会员不存在 / 已达每人限领 / 库存不足），
     * 成功的照发。整批拒绝只留给「模板不可发放」（不存在 / 停用 / 已结束发放）
     * 这类对所有人生效的原因。
     *
     * <p>每人限领按<b>历史累计已领</b>判定（含已使用 / 已过期的），
     * 与 C 端自助领取（{@link #receive}）同一把尺子；发放量占用总量预算，
     * 防超发仍靠行锁 + 原子 {@code issueStock}。
     */
    @Idempotent(value = "coupon:issue", requireKey = true)
    @Transactional(rollbackFor = Exception.class)
    public IssueResult issueToMembers(Long templateId, List<Long> memberIds) {
        if (memberIds == null || memberIds.isEmpty()) {
            throw new BizException(ResultCode.PARAM_MISSING, "发放名单不能为空");
        }
        if (memberIds.size() > MAX_ISSUE_BATCH) {
            throw new BizException(ResultCode.PARAM_ERROR, "单次最多发放 " + MAX_ISSUE_BATCH + " 人");
        }
        List<Long> distinct = memberIds.stream().distinct().toList();

        CouponTemplate t = templateMapper.lockById(templateId);
        if (t == null || !Integer.valueOf(1).equals(t.getStatus())) {
            throw new BizException(ResultCode.COUPON_UNAVAILABLE, "券模板不存在或已停用");
        }
        LocalDateTime now = now();
        if (Integer.valueOf(1).equals(t.getValidType())) {
            if (t.getStartAt() != null && now.isBefore(t.getStartAt())) {
                throw new BizException(ResultCode.COUPON_UNAVAILABLE, "该券还未开始发放");
            }
            if (t.getEndAt() != null && !now.isBefore(t.getEndAt())) {
                throw new BizException(ResultCode.COUPON_UNAVAILABLE, "该券已结束发放，发出的券会立即过期");
            }
        }

        int limit = t.getReceiveLimit() == null || t.getReceiveLimit() <= 0 ? 1 : t.getReceiveLimit();
        int issued = 0;
        List<IssueFailure> failures = new ArrayList<>();
        boolean soldOut = false;

        // 会员存在性与历史限领数按批预读，避免逐人 selectById/countReceived 形成 N+1。
        // BaseMapper 的批量 SELECT 仍受租户拦截器约束；只对本商户实际存在的会员聚合。
        Set<Long> existingMemberIds = memberMapper.selectBatchIds(distinct).stream()
                .map(Member::getId)
                .collect(Collectors.toSet());
        List<Long> existingIds = distinct.stream().filter(existingMemberIds::contains).toList();
        Map<Long, Long> receivedCounts = new HashMap<>();
        if (!existingIds.isEmpty()) {
            for (CouponInstanceMapper.MemberReceivedCount count :
                    instanceMapper.countReceivedByMembers(existingIds, templateId)) {
                receivedCounts.put(count.getMemberId(), count.getReceivedCount());
            }
        }

        for (Long mid : distinct) {
            // 名单里的会员必须真实存在（拦截器保证只查得到本商户的）
            if (!existingMemberIds.contains(mid)) {
                failures.add(new IssueFailure(mid, "会员不存在"));
                continue;
            }
            if (receivedCounts.getOrDefault(mid, 0L) >= limit) {
                failures.add(new IssueFailure(mid, "已达每人限领 " + limit + " 张的上限"));
                continue;
            }
            // 扣库存：返回 0 = 发完了（总量条件在这条 UPDATE 里，才是原子防线）。
            // 库存见底后剩下的会员不必再打 UPDATE，直接全部记失败。
            if (soldOut || templateMapper.issueStock(templateId, 1) == 0) {
                soldOut = true;
                failures.add(new IssueFailure(mid, "库存不足，该券已发放完毕"));
                continue;
            }
            insertInstance(t, mid, now);
            issued++;
        }
        log.info("coupons issued: templateId={}, issued={}, failed={}",
                templateId, issued, failures.size());
        writeIssueLog(templateId);
        return new IssueResult(issued, failures.size(), failures);
    }

    /** 发放留痕只记录操作类型、目标与操作者，不复制会员名单或结果快照。 */
    private void writeIssueLog(Long templateId) {
        AdminOperationLog opLog = new AdminOperationLog();
        opLog.setId(idGenerator.nextId());
        opLog.setUserId(UserContext.getUserId());
        opLog.setModule("marketing");
        opLog.setAction("coupon_issue");
        opLog.setTargetType("coupon_template");
        opLog.setTargetId(templateId);
        opLog.setBeforeJson(null);
        opLog.setAfterJson(null);
        operationLogMapper.insert(opLog);
    }

    /** Template create/update and its audit row share the enclosing transaction. */
    private void writeTemplateOperationLog(Long merchantId, Long templateId,
                                           CouponTemplate before, CouponTemplate after,
                                           String action) {
        AdminOperationLog opLog = new AdminOperationLog();
        opLog.setId(idGenerator.nextId());
        opLog.setMerchantId(merchantId);
        opLog.setUserId(UserContext.getUserId());
        opLog.setModule("marketing");
        opLog.setAction(action);
        opLog.setTargetType("coupon_template");
        opLog.setTargetId(templateId);
        opLog.setBeforeJson(before == null ? null : serializeTemplateAudit(before));
        opLog.setAfterJson(serializeTemplateAudit(after));
        operationLogMapper.insert(opLog);
    }

    /** Serialize only business fields; never copy persistence, tenant, or counter metadata. */
    private String serializeTemplateAudit(CouponTemplate template) {
        CouponTemplate source = Integer.valueOf(0).equals(template.getStatus())
                ? stripDraftSentinels(template) : template;
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", source.getName());
        snapshot.put("type", source.getType());
        snapshot.put("faceValue", source.getFaceValue());
        snapshot.put("thresholdAmount", source.getThresholdAmount());
        snapshot.put("maxDiscount", source.getMaxDiscount());
        snapshot.put("scopeType", source.getScopeType());
        snapshot.put("scopeIdsJson", source.getScopeIdsJson());
        snapshot.put("excludeCombo", source.getExcludeCombo());
        snapshot.put("validType", source.getValidType());
        snapshot.put("validDays", source.getValidDays());
        snapshot.put("startAt", source.getStartAt() == null ? null : source.getStartAt().toString());
        snapshot.put("endAt", source.getEndAt() == null ? null : source.getEndAt().toString());
        snapshot.put("receiveLimit", source.getReceiveLimit());
        snapshot.put("totalQuantity", source.getTotalQuantity());
        snapshot.put("stackable", source.getStackable());
        snapshot.put("status", source.getStatus());
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception failure) {
            // Audit failure must fail the write too; the surrounding transaction rolls back.
            throw new IllegalStateException("Unable to serialize coupon template audit snapshot", failure);
        }
    }

    private void normalizeUnusedTemplateTerms(CouponTemplate after, CouponTemplate request,
                                              CouponTemplate before) {
        if (!Set.of(2, 3, 4).contains(after.getScopeType())) {
            after.setScopeIdsJson(null);
        } else if (request.getScopeType() != null
                && !Objects.equals(request.getScopeType(), before.getScopeType())
                && (request.getScopeIdsJson() == null || request.getScopeIdsJson().isBlank())) {
            after.setScopeIdsJson(null);
        }
        if (!Integer.valueOf(1).equals(after.getType())) after.setMaxDiscount(null);
        if (Integer.valueOf(1).equals(after.getValidType())) {
            after.setValidDays(null);
        } else if (Integer.valueOf(2).equals(after.getValidType())) {
            after.setStartAt(null);
            after.setEndAt(null);
        } else {
            after.setValidDays(null);
            after.setStartAt(null);
            after.setEndAt(null);
        }
    }

    private void clearIrrelevantTemplateTerms(CouponTemplate template) {
        if (!Objects.equals(2, template.getScopeType()) && !Objects.equals(3, template.getScopeType())
                && !Objects.equals(4, template.getScopeType())) template.setScopeIdsJson(null);
        if (!Integer.valueOf(1).equals(template.getType())) template.setMaxDiscount(null);
        if (Integer.valueOf(1).equals(template.getValidType())) template.setValidDays(null);
        else if (Integer.valueOf(2).equals(template.getValidType())) {
            template.setStartAt(null);
            template.setEndAt(null);
        } else {
            template.setValidDays(null);
            template.setStartAt(null);
            template.setEndAt(null);
        }
    }

    /** P04 发放结果：成功张数 + 逐会员失败明细（部分成功不整体回滚） */
    public record IssueFailure(Long memberId, String reason) {
    }

    public record IssueResult(int issuedCount, int failCount, List<IssueFailure> failures) {
    }

    /* ==================== 商户端：P05 / P06 券包 ==================== */

    /** P05 券包列表（status 筛选：1 启用 0 停用，缺省 = 全部） */
    public PageResult<CouponPackage> packages(Integer status, long page, long pageSize) {
        Page<CouponPackage> p = new Page<>(Math.max(page, 1), Math.min(Math.max(pageSize, 1), 100));
        var res = packageMapper.selectPage(p, new LambdaQueryWrapper<CouponPackage>()
                .eq(status != null, CouponPackage::getStatus, status)
                .orderByDesc(CouponPackage::getId));
        return PageResult.of(res.getCurrent(), res.getSize(), res.getTotal(), res.getRecords());
    }

    @Transactional(rollbackFor = Exception.class)
    public Long createPackage(CouponPackage request) {
        Long merchantId = MerchantConfigurationAccess.requireWrite(request);
        CouponPackage pkg = CouponPackageWriteRequest.copyBusinessFields(request);
        MerchantConfigurationAccess.requireBinary(pkg.getStatus(), "券包状态");
        if (pkg.getName() == null || pkg.getName().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "券包名称必填");
        }
        validateItemsJson(pkg.getItemsJson());
        if (pkg.getPriceAmount() != null && pkg.getPriceAmount() < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "券包售价不能为负");
        }
        pkg.setId(idGenerator.nextId());
        pkg.setMerchantId(merchantId);
        pkg.setPriceAmount(nvl(pkg.getPriceAmount()));
        pkg.setStatus(pkg.getStatus() == null ? 1 : pkg.getStatus());
        packageMapper.insert(pkg);
        return pkg.getId();
    }

    /* ==================== helpers ==================== */

    /** 落一张券实例：expire_at 在此刻折算成确定值；券码撞唯一键时重试 */
    private CouponInstance insertInstance(CouponTemplate t, Long memberId, LocalDateTime now) {
        for (int i = 0; i < 5; i++) {
            CouponInstance ins = new CouponInstance();
            ins.setId(idGenerator.nextId());
            ins.setTemplateId(t.getId());
            ins.setCouponNo(newCouponNo());
            ins.setMemberId(memberId);
            ins.setStatus(0);
            ins.setObtainedAt(now);
            ins.setExpireAt(expireAtOf(t, now));
            try {
                instanceMapper.insert(ins);
                return ins;
            } catch (DuplicateKeyException e) {
                // (merchant_id, coupon_no) 撞了：换码重试，5 次还撞说明随机源有问题
                log.warn("coupon_no duplicate, retry #{}: {}", i, ins.getCouponNo());
            }
        }
        throw new BizException(ResultCode.SYSTEM_ERROR, "券码生成失败，请重试");
    }

    /** valid_type 折算：固定区间 → end_at；领取后 N 天 → now + valid_days */
    private LocalDateTime expireAtOf(CouponTemplate t, LocalDateTime now) {
        if (Integer.valueOf(2).equals(t.getValidType())) {
            int days = t.getValidDays() == null || t.getValidDays() <= 0 ? 30 : t.getValidDays();
            return now.plusDays(days);
        }
        if (t.getEndAt() == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "固定区间模板缺少结束时间，不能发券");
        }
        return t.getEndAt();
    }

    /** 新建 / 未发放模板的完整校验 */
    private void validateTemplate(CouponTemplate t, boolean creating) {
        MerchantConfigurationAccess.requireBinary(t.getStatus(), "券状态");
        MerchantConfigurationAccess.requireBinary(t.getExcludeCombo(), "套餐互斥标记");
        MerchantConfigurationAccess.requireBinary(t.getStackable(), "可叠加标记");
        if (t.getName() == null || t.getName().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "券名称必填");
        }
        if (t.getType() == null || t.getType() < 1 || t.getType() > 3) {
            throw new BizException(ResultCode.PARAM_ERROR, "券类型必须是 1 折扣券 / 2 代金券 / 3 兑换券");
        }
        long face = nvl(t.getFaceValue());
        if (t.getType() == 1) {
            if (face < 1 || face > 99) {
                throw new BizException(ResultCode.PARAM_ERROR, "折扣券面额必须是 1–99 的折扣百分比（如 85 = 85 折）");
            }
            if (t.getMaxDiscount() != null && t.getMaxDiscount() < 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "折扣封顶金额不能为负");
            }
        } else if (t.getType() == 2) {
            if (face <= 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "代金券面额必须大于 0（单位分）");
            }
        } else if (face < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "兑换券面额不能为负");
        }
        if (t.getThresholdAmount() == null || t.getThresholdAmount() < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "使用门槛不能为负");
        }
        if (t.getReceiveLimit() == null || t.getReceiveLimit() <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "每人限领至少为 1");
        }
        if (t.getTotalQuantity() == null || t.getTotalQuantity() < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "发放总量不能为负（0 = 不限）");
        }

        Integer validType = t.getValidType() == null ? 1 : t.getValidType();
        if (validType != 1 && validType != 2) {
            throw new BizException(ResultCode.PARAM_ERROR, "有效期类型必须是 1 固定区间 / 2 领取后 N 天");
        }
        if (validType == 1) {
            if (t.getStartAt() == null || t.getEndAt() == null) {
                throw new BizException(ResultCode.PARAM_MISSING, "固定区间的券必须填开始与结束时间");
            }
            if (!t.getEndAt().isAfter(t.getStartAt())) {
                throw new BizException(ResultCode.PARAM_ERROR, "结束时间必须晚于开始时间");
            }
        } else if (t.getValidDays() == null || t.getValidDays() <= 0) {
            throw new BizException(ResultCode.PARAM_MISSING, "「领取后 N 天」的券必须填有效天数");
        }

        Integer scopeType = t.getScopeType() == null ? 1 : t.getScopeType();
        if (scopeType < 1 || scopeType > 4) {
            throw new BizException(ResultCode.PARAM_ERROR, "作用范围类型非法");
        }
        if (scopeType != 1) requireScopeIds(t.getScopeIdsJson());
    }

    /** Validate restricted IDs against tenant-filtered catalog rows; templates are merchant-wide, not shop-bound. */
    private void validateScopeEntities(CouponTemplate template, Long merchantId) {
        int scopeType = template.getScopeType() == null ? 1 : template.getScopeType();
        // Inactive drafts may explicitly leave scope incomplete. Sentinels are not catalog choices.
        if (scopeType == 1 || scopeType == 0
                || template.getScopeIdsJson() == null || template.getScopeIdsJson().isBlank()) return;
        List<Long> ids = requireScopeIds(template.getScopeIdsJson()).stream().distinct().toList();
        List<Long> found = switch (scopeType) {
            case 2, 4 -> dishMapper.selectScopeIds(ids, merchantId);
            case 3 -> dishCategoryMapper.selectScopeIds(ids, merchantId);
            default -> throw new BizException(ResultCode.PARAM_ERROR, "作用范围类型非法");
        };
        Set<Long> foundIds = found == null ? Set.of() : Set.copyOf(found);
        if (!foundIds.containsAll(ids)) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "适用范围包含不存在或不属于当前商户的菜品/分类");
        }
    }

    /** Enabling an incomplete draft must supply each required commercial choice explicitly. */
    private void requireCompleteActivationRequest(CouponTemplate request) {
        if (!hasCompleteActivationRequest(request)) {
            throw new BizException(ResultCode.PARAM_MISSING,
                    "启用前必须明确优惠、发放预算与完整有效期规则");
        }
    }

    private void requireAdvancedRuleChoices(CouponTemplate merged) {
        if (!Integer.valueOf(0).equals(merged.getStackable())
                && !Integer.valueOf(1).equals(merged.getStackable())) {
            throw new BizException(ResultCode.PARAM_MISSING,
                    "启用前须明确叠加规则");
        }
        if (Integer.valueOf(1).equals(merged.getStackable())) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "当前订单结算仅支持每单使用一张券，不能启用叠加设置");
        }
    }

    private boolean hasCompleteActivationRequest(CouponTemplate request) {
        boolean requiredMissing = request.getType() == null
                || request.getFaceValue() == null
                || request.getThresholdAmount() == null
                || request.getScopeType() == null
                || request.getValidType() == null
                || request.getTotalQuantity() == null;
        boolean rangeMissing = Integer.valueOf(1).equals(request.getValidType())
                && (request.getStartAt() == null || request.getEndAt() == null)
                || Integer.valueOf(2).equals(request.getValidType()) && request.getValidDays() == null;
        boolean scopeMissing = request.getScopeType() != null
                && !Integer.valueOf(1).equals(request.getScopeType())
                && (request.getScopeIdsJson() == null || request.getScopeIdsJson().isBlank());
        return !requiredMissing && !rangeMissing && !scopeMissing;
    }

    /** Apply contract defaults while never treating stored draft sentinels as user choices. */
    private void applyActivationDefaults(CouponTemplate target, CouponTemplate request) {
        if (request.getExcludeCombo() == null && (target.getExcludeCombo() == null || target.getExcludeCombo() < 0)) target.setExcludeCombo(1);
        if (request.getReceiveLimit() == null && (target.getReceiveLimit() == null || target.getReceiveLimit() == 0)) target.setReceiveLimit(1);
        if (request.getStackable() == null && (target.getStackable() == null || target.getStackable() < 0)) target.setStackable(0);
    }

    /** Validate any supplied partial draft value; missing fields alone may use inactive sentinels. */
    private void validateProvidedDraftFields(CouponTemplate draft) {
        if (draft.getType() != null && (draft.getType() < 1 || draft.getType() > 3)) {
            throw new BizException(ResultCode.PARAM_ERROR, "券类型必须是 1 折扣券 / 2 代金券 / 3 兑换券");
        }
        if (draft.getFaceValue() != null && draft.getType() == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "请先选择券类型再填写优惠面额");
        }
        if (draft.getFaceValue() != null && draft.getType() != null) {
            long face = draft.getFaceValue();
            if (draft.getType() == 1 && (face < 1 || face > 99)
                    || draft.getType() == 2 && face <= 0 || draft.getType() == 3 && face < 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "已填写的优惠面额与券类型不匹配");
            }
        }
        if (draft.getThresholdAmount() != null && draft.getThresholdAmount() < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "使用门槛不能为负");
        }
        if (draft.getScopeType() != null && (draft.getScopeType() < 1 || draft.getScopeType() > 4)) {
            throw new BizException(ResultCode.PARAM_ERROR, "作用范围类型非法");
        }
        if (draft.getScopeIdsJson() != null && !draft.getScopeIdsJson().isBlank()) {
            if (draft.getScopeType() == null) {
                throw new BizException(ResultCode.PARAM_ERROR, "请先选择适用范围再配置范围 ID");
            }
            requireScopeIds(draft.getScopeIdsJson());
        }
        if (Integer.valueOf(1).equals(draft.getScopeType())) draft.setScopeIdsJson(null);
        if (draft.getMaxDiscount() != null && draft.getMaxDiscount() < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "折扣封顶金额不能为负");
        }
        MerchantConfigurationAccess.requireBinary(draft.getExcludeCombo(), "套餐互斥标记");
        MerchantConfigurationAccess.requireBinary(draft.getStackable(), "可叠加标记");
        if (draft.getReceiveLimit() != null && draft.getReceiveLimit() <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "每人限领至少为 1");
        }
        if (draft.getTotalQuantity() != null && draft.getTotalQuantity() < 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "发放总量不能为负（0 = 不限）");
        }
        if (draft.getValidType() != null && draft.getValidType() != 1 && draft.getValidType() != 2) {
            throw new BizException(ResultCode.PARAM_ERROR, "有效期类型必须是 1 固定区间 / 2 领取后 N 天");
        }
        if (draft.getValidType() == null && (draft.getValidDays() != null
                || draft.getStartAt() != null || draft.getEndAt() != null)) {
            throw new BizException(ResultCode.PARAM_ERROR, "请先选择有效期类型再填写有效期字段");
        }
        if (draft.getValidType() != null && draft.getValidType() == 1
                && draft.getStartAt() != null && draft.getEndAt() != null
                && !draft.getEndAt().isAfter(draft.getStartAt())) {
            throw new BizException(ResultCode.PARAM_ERROR, "结束时间必须晚于开始时间");
        }
        if (draft.getValidType() != null && draft.getValidType() == 2
                && draft.getValidDays() != null && draft.getValidDays() <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "领取后有效天数必须大于 0");
        }
    }

    private CouponTemplate stripDraftSentinels(CouponTemplate draft) {
        CouponTemplate actual = CouponTemplateWriteRequest.copyBusinessFields(draft);
        if (Integer.valueOf(0).equals(actual.getType())) actual.setType(null);
        if (Long.valueOf(-1L).equals(actual.getFaceValue())) actual.setFaceValue(null);
        if (Long.valueOf(-1L).equals(actual.getThresholdAmount())) actual.setThresholdAmount(null);
        if (Integer.valueOf(0).equals(actual.getScopeType())) actual.setScopeType(null);
        if (Integer.valueOf(-1).equals(actual.getExcludeCombo())) actual.setExcludeCombo(null);
        if (Integer.valueOf(0).equals(actual.getValidType())) actual.setValidType(null);
        if (Integer.valueOf(0).equals(actual.getReceiveLimit())) actual.setReceiveLimit(null);
        if (Integer.valueOf(-1).equals(actual.getTotalQuantity())) actual.setTotalQuantity(null);
        if (Integer.valueOf(-1).equals(actual.getStackable())) actual.setStackable(null);
        return actual;
    }

    private CouponTemplate mergeDraftFields(CouponTemplate existing, CouponTemplate request) {
        return mergeForValidation(stripDraftSentinels(existing), request, false);
    }

    /** Fill DDL NOT NULL columns with values that every active template validator rejects. */
    private void prepareDraftForStorage(CouponTemplate draft) {
        if (draft.getType() == null) draft.setType(0);
        if (draft.getFaceValue() == null) draft.setFaceValue(-1L);
        if (draft.getThresholdAmount() == null) draft.setThresholdAmount(-1L);
        if (draft.getScopeType() == null) draft.setScopeType(0);
        if (draft.getExcludeCombo() == null) draft.setExcludeCombo(1);
        if (draft.getValidType() == null) draft.setValidType(0);
        if (draft.getReceiveLimit() == null) draft.setReceiveLimit(1);
        if (draft.getTotalQuantity() == null) draft.setTotalQuantity(-1);
        if (draft.getStackable() == null) draft.setStackable(0);
        draft.setStatus(0);
    }

    private void copyTemplateTerms(CouponTemplate from, CouponTemplate to) {
        to.setType(from.getType());
        to.setFaceValue(from.getFaceValue());
        to.setThresholdAmount(from.getThresholdAmount());
        to.setMaxDiscount(from.getMaxDiscount());
        to.setScopeType(from.getScopeType());
        to.setScopeIdsJson(from.getScopeIdsJson());
        to.setExcludeCombo(from.getExcludeCombo());
        to.setValidType(from.getValidType());
        to.setValidDays(from.getValidDays());
        to.setStartAt(from.getStartAt());
        to.setEndAt(from.getEndAt());
        to.setReceiveLimit(from.getReceiveLimit());
        to.setTotalQuantity(from.getTotalQuantity());
        to.setStackable(from.getStackable());
    }

    private void rejectIssuedQuantity(CouponTemplate request) {
        if (request.getIssuedQuantity() != null) {
            throw new BizException(ResultCode.PARAM_ERROR, "已发放数量由系统维护，不能从配置请求修改");
        }
    }

    /** 已发放模板的敏感字段比对（null = 本次不改） */
    private boolean benefitChanged(CouponTemplate exist, CouponTemplate req) {
        return changed(req.getType(), exist.getType())
                || changed(req.getFaceValue(), exist.getFaceValue())
                || changed(req.getThresholdAmount(), exist.getThresholdAmount())
                || changed(req.getMaxDiscount(), exist.getMaxDiscount())
                || changed(req.getScopeType(), exist.getScopeType())
                || changed(req.getScopeIdsJson(), exist.getScopeIdsJson())
                || changed(req.getExcludeCombo(), exist.getExcludeCombo())
                || changed(req.getValidType(), exist.getValidType())
                || changed(req.getValidDays(), exist.getValidDays())
                || changed(req.getStartAt(), exist.getStartAt())
                || changed(req.getEndAt(), exist.getEndAt())
                || changed(req.getReceiveLimit(), exist.getReceiveLimit())
                || changed(req.getStackable(), exist.getStackable());
    }

    private <T> boolean changed(T req, T exist) {
        return req != null && !req.equals(exist);
    }

    /** 编辑未发放模板时，把请求字段合并到库中现值再做整体验证 */
    private CouponTemplate mergeForValidation(CouponTemplate exist, CouponTemplate req) {
        return mergeForValidation(exist, req, true);
    }

    private CouponTemplate mergeForValidation(CouponTemplate exist, CouponTemplate req,
                                               boolean requireNewScopeIds) {
        boolean scopeTypeChanged = req.getScopeType() != null
                && !Objects.equals(req.getScopeType(), exist.getScopeType());
        if (requireNewScopeIds && scopeTypeChanged
                && req.getScopeIdsJson() == null && req.getScopeType() != 1) {
            throw new BizException(ResultCode.PARAM_MISSING,
                    "变更受限适用范围类型时必须同时提交新的范围 ID");
        }
        CouponTemplate m = new CouponTemplate();
        m.setName(req.getName() != null ? req.getName() : exist.getName());
        m.setType(req.getType() != null ? req.getType() : exist.getType());
        m.setFaceValue(req.getFaceValue() != null ? req.getFaceValue() : exist.getFaceValue());
        m.setThresholdAmount(req.getThresholdAmount() != null ? req.getThresholdAmount() : exist.getThresholdAmount());
        m.setMaxDiscount(req.getMaxDiscount() != null ? req.getMaxDiscount() : exist.getMaxDiscount());
        m.setScopeType(req.getScopeType() != null ? req.getScopeType() : exist.getScopeType());
        m.setScopeIdsJson(scopeTypeChanged && req.getScopeIdsJson() == null
                ? null : req.getScopeType() != null && req.getScopeType() == 1
                ? null : req.getScopeIdsJson() != null ? req.getScopeIdsJson() : exist.getScopeIdsJson());
        m.setExcludeCombo(req.getExcludeCombo() != null ? req.getExcludeCombo() : exist.getExcludeCombo());
        m.setValidType(req.getValidType() != null ? req.getValidType() : exist.getValidType());
        m.setValidDays(req.getValidDays() != null ? req.getValidDays() : exist.getValidDays());
        m.setStartAt(req.getStartAt() != null ? req.getStartAt() : exist.getStartAt());
        m.setEndAt(req.getEndAt() != null ? req.getEndAt() : exist.getEndAt());
        m.setStackable(req.getStackable() != null ? req.getStackable() : exist.getStackable());
        m.setReceiveLimit(req.getReceiveLimit() != null ? req.getReceiveLimit() : exist.getReceiveLimit());
        m.setTotalQuantity(req.getTotalQuantity() != null ? req.getTotalQuantity() : exist.getTotalQuantity());
        return m;
    }

    private void validateItemsJson(String itemsJson) {
        JsonNode arr = parseJsonArray(itemsJson, "券包明细");
        if (arr == null || arr.isEmpty()) {
            throw new BizException(ResultCode.PARAM_MISSING, "券包明细不能为空");
        }
        for (JsonNode item : arr) {
            if (item.path("template_id").asLong(0) <= 0 || item.path("qty").asInt(0) <= 0) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "券包明细每项必须含 template_id 与 qty（均大于 0）");
            }
        }
    }

    private JsonNode parseJsonArray(String json, String what) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (!node.isArray()) {
                throw new BizException(ResultCode.PARAM_ERROR, what + "必须是 JSON 数组");
            }
            return node;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ResultCode.PARAM_ERROR, what + "不是合法的 JSON");
        }
    }

    private Map<Long, CouponTemplate> loadTemplates(List<CouponInstance> list) {
        Map<Long, CouponTemplate> map = new HashMap<>();
        if (list.isEmpty()) {
            return map;
        }
        List<Long> ids = list.stream().map(CouponInstance::getTemplateId).distinct().toList();
        for (CouponTemplate t : templateMapper.selectBatchIds(ids)) {
            map.put(t.getId(), t);
        }
        return map;
    }

    /** 券码：CP + 10 位无易混淆字符的随机串，(merchant_id, coupon_no) 唯一索引兜底 */
    private static final String NO_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final SecureRandom RANDOM = new SecureRandom();

    private String newCouponNo() {
        StringBuilder sb = new StringBuilder("CP");
        for (int i = 0; i < 10; i++) {
            sb.append(NO_ALPHABET.charAt(RANDOM.nextInt(NO_ALPHABET.length())));
        }
        return sb.toString();
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }
}
