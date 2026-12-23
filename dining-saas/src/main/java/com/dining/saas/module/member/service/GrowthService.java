package com.dining.saas.module.member.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.member.entity.GrowthFlow;
import com.dining.saas.module.member.entity.MemberGrowth;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.mapper.GrowthFlowMapper;
import com.dining.saas.module.member.mapper.MemberGrowthMapper;
import com.dining.saas.module.member.mapper.MemberLevelConfigMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 成长值（接口清单 M06 / MB04 / MB06–MB08）。
 *
 * <p><b>成长值只用来判等级，永不消费、永不兑换。</b>
 * 这是它与积分最本质的区别：积分是负债，成长值只是一个计量。
 * 一旦允许花成长值，"累计成长值"就不再是累计值，等级会来回跳。
 *
 * <p>两个容易做错的点：
 * <ol>
 *   <li><b>退款必须冲正</b>：不冲正的话，下单再退款就能白嫖成长值刷等级；</li>
 *   <li><b>等级只由 {@code growth_total} 判定</b>，不在别处冗余一份 ——
 *       冗余就一定会有两个地方不一致的那天。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GrowthService {

    /** 1消费 2退款冲正 3人工调整 4升级清零 */
    private static final int G_EARN = 1;
    private static final int G_REFUND = 2;
    private static final int G_ADJUST = 3;

    private final MemberGrowthMapper growthMapper;
    private final GrowthFlowMapper flowMapper;
    private final MemberLevelConfigMapper levelConfigMapper;
    private final IdGenerator idGenerator;

    public MemberGrowth account(Long memberId) {
        return ensureAccount(memberId);
    }

    public List<GrowthFlow> flow(Long memberId, int limit) {
        return flowMapper.selectList(
                new LambdaQueryWrapper<GrowthFlow>()
                        .eq(GrowthFlow::getMemberId, memberId)
                        .orderByDesc(GrowthFlow::getId)
                        .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
    }

    public List<MemberLevelConfig> levels() {
        return levelConfigMapper.activeList();
    }

    /**
     * 某笔订单实际发放过的成长值（退款按比例冲正时的基数）。
     *
     * <p>不能靠"订单金额反推"—— 退款冲正、人工调整之后，金额与成长值就不再是简单比例了。
     */
    public int earnedOf(String orderNo) {
        GrowthFlow f = flowMapper.findByIdempotentKey("GROWTH:EARN:" + orderNo);
        return f == null ? 0 : nz(f.getGrowth());
    }

    /**
     * 消费获得成长值并重新判等级。
     *
     * @param growth 成长值（默认按实付现金的元数）
     */
    @Transactional(rollbackFor = Exception.class)
    public void earnForOrder(Long memberId, String orderNo, int growth) {
        if (growth <= 0) {
            return;
        }
        String key = "GROWTH:EARN:" + orderNo;
        if (flowMapper.findByIdempotentKey(key) != null) {
            return;
        }
        apply(memberId, orderNo, G_EARN, growth, key, "消费获得成长值");
    }

    /** 退款冲正（负数） */
    @Transactional(rollbackFor = Exception.class)
    public void refundForOrder(Long memberId, String bizNo, int growth) {
        if (growth <= 0) {
            return;
        }
        String key = "GROWTH:REFUND:" + bizNo;
        if (flowMapper.findByIdempotentKey(key) != null) {
            return;
        }
        apply(memberId, bizNo, G_REFUND, -growth, key, "退款冲正成长值");
    }

    /** 人工调整（正=加，负=减） */
    @Transactional(rollbackFor = Exception.class)
    public void adjust(Long memberId, int delta, String remark) {
        throw com.dining.saas.security.MemberAssetAccess.manualClosed();
    }

    /** Trusted refund failure compensation; stable source key, no staff entry or arbitrary delta. */
    @Transactional(rollbackFor = Exception.class)
    public void restoreFailedRefund(Long memberId,String refundNo,int growthBack) {
        String key="GROWTH:RESTORE:"+refundNo;
        if(flowMapper.findByIdempotentKey(key)!=null)return;
        GrowthFlow original=flowMapper.findByIdempotentKey("GROWTH:REFUND:"+refundNo);
        if(original==null || !java.util.Objects.equals(original.getMemberId(),memberId)
            || original.getGrowth()==null || original.getGrowth()>=0 || -(long)original.getGrowth()!=growthBack)
            throw new com.dining.saas.common.BizException(com.dining.saas.common.ResultCode.BIZ_ERROR,"退款成长值来源无法核验");
        apply(memberId,refundNo,G_REFUND,growthBack,key,"退款失败恢复成长值");
    }

    /* ==================== helpers ==================== */

    /** 先落账户，再算等级，最后记流水 —— 顺序不能反，流水里的 after_value 要反映升级后的值 */
    private void apply(Long memberId, String bizNo, int bizType, int delta,
                       String idempotentKey, String remark) {
        MemberGrowth acc = ensureAccount(memberId);
        int before = nz(acc.getGrowthTotal());
        int total = Math.max(0, before + delta);

        int level = levelOf(total);
        Long merchantId = TenantContext.getTenantId();
        growthMapper.addGrowth(merchantId, memberId, delta, level);

        MemberGrowth after = growthMapper.findByMember(memberId);
        GrowthFlow f = new GrowthFlow();
        f.setId(idGenerator.nextId());
        f.setMerchantId(merchantId);
        f.setMemberId(memberId);
        f.setBizNo(bizNo);
        f.setBizType(bizType);
        f.setGrowth(delta);
        f.setBeforeValue(before);
        f.setAfterValue(after == null ? total : nz(after.getGrowthTotal()));
        f.setIdempotentKey(idempotentKey);
        f.setRemark(remark);
        f.setOperatorId(UserContext.getUserId());
        flowMapper.insert(f);

        if (after != null && after.getLevel() != null && after.getLevel() > levelOf(before)) {
            log.info("member level up: memberId={}, {} -> {}", memberId, levelOf(before), after.getLevel());
        }
    }

    /** 没配等级时维持 1 级，不要自作主张造一套默认等级 */
    private int levelOf(int growthTotal) {
        MemberLevelConfig cfg = levelConfigMapper.levelOf(growthTotal);
        return cfg == null ? 1 : (cfg.getLevel() == null ? 1 : cfg.getLevel());
    }

    @Transactional(rollbackFor = Exception.class)
    public MemberGrowth ensureAccount(Long memberId) {
        MemberGrowth acc = growthMapper.findByMember(memberId);
        if (acc != null) {
            return acc;
        }
        acc = new MemberGrowth();
        acc.setId(idGenerator.nextId());
        acc.setMerchantId(TenantContext.getTenantId());
        acc.setMemberId(memberId);
        acc.setGrowthValue(0);
        acc.setGrowthTotal(0);
        acc.setLevel(1);
        acc.setVersion(0);
        growthMapper.insert(acc);
        return acc;
    }

    private int nz(Integer v) {
        return v == null ? 0 : v;
    }
}
