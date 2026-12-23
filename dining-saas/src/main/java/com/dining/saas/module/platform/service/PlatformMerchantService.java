package com.dining.saas.module.platform.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.entity.RefundOrder;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.platform.entity.PlatformOperationLog;
import com.dining.saas.module.platform.mapper.PlatformOperationLogMapper;
import com.dining.saas.module.stored.entity.StoredRefundOrder;
import com.dining.saas.module.stored.mapper.StoredRefundOrderMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.SkipTenant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 平台层 · 商户管理（接口清单 PM01–PM10 / PO01）。
 *
 * <p><b>这是 {@code @SkipTenant} 唯一合法的使用位置 —— platform 包。</b>
 * 商户侧 Service 出现这个注解就是串号事故预定。
 *
 * <p>每一个会改动数据的方法都<b>必须</b>调 {@link PlatformLogService} 留痕。
 * 平台账号能看到所有商户，没有日志就无法追责。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformMerchantService {

    private final com.dining.saas.module.merchant.service.OpeningOnboardingTx onboardingWriter;
    private final com.dining.saas.module.merchant.service.OpeningServiceParticipant serviceWriter;
    private final MerchantMapper merchantMapper;
    private final com.dining.saas.security.PlatformActionAccess access;
    private final com.dining.saas.module.merchant.service.OpeningStaffWriterTx staffWriter;
    private final com.dining.saas.module.entitlement.service.EntitlementReader entitlements;
    private final com.dining.saas.security.TokenRevocationService tokenRevocation;
    private final AdminUserMapper adminUserMapper;
    private final PlatformOperationLogMapper logMapper;
    private final PlatformLogService logService;
    private final IdGenerator idGenerator;
    /** 仅用于 {@link #merchantIdsWithPendingSettlement()} 的跨商户 merchant_id 枚举，不读业务行 */
    private final com.dining.saas.module.order.mapper.OrderSkuOccupationMapper occupationMapper;
    private final OrderMapper orderMapper;
    private final RefundOrderMapper refundOrderMapper;
    private final StoredRefundOrderMapper storedRefundOrderMapper;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @lombok.Getter @lombok.Setter @lombok.NoArgsConstructor
    public static class OnboardRequest {
        private String name, shortName, contactName, adminUsername, adminPassword, packageCode, contractMode;
        private Integer months;
        @com.fasterxml.jackson.annotation.JsonIgnore
        private boolean monthsProvided;
        @com.fasterxml.jackson.annotation.JsonSetter("months")
        public void setMonths(Integer value) { months=value; monthsProvided=true; }
        @com.fasterxml.jackson.annotation.JsonIgnore
        private final java.util.Map<String,Object> unsupportedFields = new java.util.LinkedHashMap<>();
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unsupported(String field, Object value) { unsupportedFields.put(field, value); }
        /** Old Java callers remain recognizable and are rejected by onboard. */
        public OnboardRequest(String name, String shortName, String contactName, String adminUsername,
                              String adminPassword, String packageCode, Integer months) {
            this(name,shortName,contactName,adminUsername,adminPassword,packageCode,months,null);
        }
        public OnboardRequest(String name, String shortName, String contactName, String adminUsername,
                              String adminPassword, String packageCode, Integer months, String contractMode) {
            this.name=name;this.shortName=shortName;this.contactName=contactName;this.adminUsername=adminUsername;
            this.adminPassword=adminPassword;this.packageCode=packageCode;this.months=months;this.contractMode=contractMode;
        }
    }

    /* ==================== 查询 ==================== */

    /** 跨商户查询，不走租户条件 */
    @SkipTenant("平台层跨商户查询：商户管理列表")
    public List<Merchant> listAll() {
        return merchantMapper.selectList(null);
    }

    /**
     * 定时任务用：所有启用中的商户 ID。
     *
     * <p>放在 platform 包不是随手为之 —— 「遍历所有商户」本身就是平台级操作，
     * 而这里是全工程唯一允许跨商户查询的包（见 {@code GuardTest} 的批准清单）。
     * 定时任务拿到这份列表后，必须再 {@code TenantContext.runPerTenant} 逐个设置上下文，
     * <b>不能直接拿着列表去查业务表</b>。
     *
     * <p>只适用于「营业中才有意义」的任务（证书告警）；
     * 超时解冻与退款补跑这类<b>资金善后</b>任务不能用它 —— 见 {@link #merchantIdsWithPendingSettlement()}。
     */
    @SkipTenant("定时任务先枚举商户，随后逐个绑定租户上下文执行")
    public List<Long> activeMerchantIds() {
        return merchantMapper.selectList(
                        new LambdaQueryWrapper<Merchant>()
                                .eq(Merchant::getStatus, 1)
                                .select(Merchant::getId))
                .stream().map(Merchant::getId).toList();
    }

    /** KDS fulfils existing paid orders for both ordinary commercial labels. */
    @SkipTenant("KDS按商户安全状态1/3枚举ID，随后逐个绑定租户并实时复核连接资格")
    public List<Long> kdsMerchantIds() {
        return merchantMapper.selectList(new LambdaQueryWrapper<Merchant>()
                        .in(Merchant::getStatus, 1, 3).select(Merchant::getId))
                .stream().map(Merchant::getId).toList();
    }

    /**
     * 资金善后任务用（CR25-010）：<b>存在待处理资金业务的全部商户 ID，不看商户状态</b>。
     *
     * <p>{@link #activeMerchantIds()} 只给 status=1，但商户被停用 / 欠费停用时，
     * 存量的冻结待支付单、处理中退款、迟到支付补偿单并不会随之消失 ——
     * 「停止接新单」不能让已有的资金义务失去完成出口。所以超时解冻与退款补跑按
     * <b>待处理业务</b>枚举租户：有 status=0 订单 / 处理中退款单 / 处理中储值退款单的商户
     * 都要跑一遍，不论它现在是 1 / 0 / 2 / 3。
     *
     * <p>这里只拿 merchant_id（GROUP BY），<b>不碰业务行</b>；任务拿到列表后仍必须
     * {@code TenantContext.supplyWithTenant} 逐户执行，纪律与 {@link #activeMerchantIds()} 相同。
     * 三张表的 status=0 行都是短暂态（15 分钟窗口 / 2 分钟卡壳阈值），扫描量天然很小。
     */
    @SkipTenant("资金善后任务按待处理业务跨商户枚举租户，随后逐个绑定租户上下文执行")
    public List<Long> merchantIdsWithPendingSettlement() {
        Set<Long> ids = new LinkedHashSet<>();
        collectMerchantIds(ids, occupationMapper.selectObjs(new LambdaQueryWrapper<com.dining.saas.module.order.entity.OrderSkuOccupation>()
                .select(com.dining.saas.module.order.entity.OrderSkuOccupation::getMerchantId)
                .apply("release_target_qty <> refunded_qty")
                .groupBy(com.dining.saas.module.order.entity.OrderSkuOccupation::getMerchantId)));
        collectMerchantIds(ids, orderMapper.selectObjs(
                new LambdaQueryWrapper<Order>()
                        .select(Order::getMerchantId)
                        .eq(Order::getStatus, 0)
                        .groupBy(Order::getMerchantId)));
        collectMerchantIds(ids, refundOrderMapper.selectObjs(
                new LambdaQueryWrapper<RefundOrder>()
                        .select(RefundOrder::getMerchantId)
                        .eq(RefundOrder::getStatus, 0)
                        .groupBy(RefundOrder::getMerchantId)));
        collectMerchantIds(ids, storedRefundOrderMapper.selectObjs(
                new LambdaQueryWrapper<StoredRefundOrder>()
                        .select(StoredRefundOrder::getMerchantId)
                        .eq(StoredRefundOrder::getStatus, 0)
                        .groupBy(StoredRefundOrder::getMerchantId)));
        return List.copyOf(ids);
    }

    /** Fair bounded batch: only IDs cross tenant scope; all observation runs inside TenantContext. */
    @SkipTenant("日结通知与资产善后按持久尝试时间公平枚举商户ID，包括停用商户，不读取业务明细")
    public List<Long> dailyCheckMerchantIds() {
        return merchantMapper.dailyCheckMerchantIds();
    }

    private static void collectMerchantIds(Set<Long> into, List<Object> raw) {
        if (raw == null) {
            return;
        }
        for (Object o : raw) {
            if (o instanceof Number n) {
                into.add(n.longValue());
            }
        }
    }

    /** 跨商户统计，不走租户条件 */
    @SkipTenant("平台层跨商户统计：平台数据看板")
    public long countActive() {
        return merchantMapper.selectCount(null);
    }

    @SkipTenant("平台层：按主键查任意商户")
    public Merchant detail(Long merchantId) {
        return merchantMapper.selectById(merchantId);
    }

    @SkipTenant("平台操作日志不属于任何租户")
    public List<PlatformOperationLog> recentLogs(int limit) {
        return logMapper.selectList(
                new LambdaQueryWrapper<PlatformOperationLog>()
                        .orderByDesc(PlatformOperationLog::getId)
                        .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
    }

    /* ==================== 开通（PO01） ==================== */

    /**
     * 仅建草稿：商户、初始管理员、空权益guard；不生成订阅或服务期。
     *
     * <p><b>顺序不能乱</b>：先有 merchant_id，后面两张表才挂得上去。
     * 而且必须整体事务 —— 只建了商户没建超管，商户就永远登不进去。
     */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    @SkipTenant("平台层开通商户：此时还没有租户")
    public Merchant onboard(OnboardRequest req, String ip) {return staffWriter.platformCreate(ip,()->onboardWork(req,ip));}
    private Merchant onboardWork(OnboardRequest req, String ip) {
        if (req == null || !"DRAFT_ONLY".equals(req.getContractMode()) || req.getMonths() != null || req.isMonthsProvided()
                || !req.getUnsupportedFields().isEmpty()) {
            throw new BizException(3013, "仅支持 contractMode:DRAFT_ONLY 草稿建档，不接受月数、服务期、价格或授权输入");
        }
        if (req.getName() == null || req.getName().isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "商户名称必填");
        }
        if (req.getAdminUsername() == null || req.getAdminUsername().isBlank() || req.getAdminPassword() == null
                || req.getAdminPassword().length() < 8) {
            throw new BizException(ResultCode.PARAM_ERROR, "管理员账号必填，密码至少 8 位");
        }

        String merchantNo = generateMerchantNo();

        Merchant m = new Merchant();
        m.setMerchantNo(merchantNo);
        m.setName(req.getName());
        m.setShortName(req.getShortName());
        m.setContactName(req.getContactName());
        m.setPlanCode(req.getPackageCode()); // historical reference only; never an entitlement
        m.setExpireAt(null);
        // 2 = 待开通：支付配置还没配好，此时放进来会收不到款还接单
        m.setStatus(2);
        if(!onboardingWriter.insertNewMerchant(m))merchantMapper.insert(m);
        staffWriter.planEmptyGuard();serviceWriter.planEmptyGuard();
        entitlements.initializeForNewMerchant(m.getId());

        // 超管账号：is_super=1，不可删不可降级
        AdminUser admin = new AdminUser();
        admin.setId(idGenerator.nextId());
        admin.setMerchantId(m.getId());
        admin.setUsername(req.getAdminUsername());
        admin.setPasswordHash(passwordEncoder.encode(req.getAdminPassword()));
        admin.setRealName("管理员");
        admin.setIsSuper(1);
        admin.setScopeMode("ALL");
        admin.setAuthorizationVersion(0L);
        admin.setStatus(1);
        staffWriter.planInitialAdmin(admin);serviceWriter.planInitialAdmin(admin);
        adminUserMapper.insert(admin);

        logService.record(operatorId(), "onboard", "create", "merchant", m.getId(), m.getId(),
                false, null, "{\"merchantNo\":\"" + merchantNo + "\"}", ip, null);

        log.info("merchant draft created: id={}, no={}, name={}", m.getId(), merchantNo, req.getName());
        return m;
    }

    /* ==================== 编辑（PM04） ==================== */

    /**
     * 编辑商户基础信息。只认 name / shortName / contactName / 省市区地址 ——
     * <b>merchantNo、status、planCode 各有专门端点</b>（PM05/PM06/PM07），
     * 从这里改等于绕过那些端点的留痕与校验。
     */
    @SkipTenant("平台层：编辑任意商户的基础信息")
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void edit(Long merchantId, Merchant req, String ip) {
        Merchant m = lockMerchantForAuthorization(merchantId);
        var authority=access.lock("merchant:edit");
        if (req == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "商户基础信息不能为空");
        }
        if (req.getName() != null && req.getName().isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "商户名称不能为空");
        }
        if (req.getName() == null && req.getShortName() == null && req.getContactName() == null
                && req.getProvince() == null && req.getCity() == null && req.getAddress() == null) {
            authority.verify();
            return; // 没有任何要改的字段：不更新也不留痕（updateById 全空字段会生成非法 SQL）
        }

        Merchant up = new Merchant();
        up.setId(merchantId);
        up.setName(req.getName());
        up.setShortName(req.getShortName());
        up.setContactName(req.getContactName());
        up.setProvince(req.getProvince());
        up.setCity(req.getCity());
        up.setAddress(req.getAddress());
        if (merchantMapper.updateById(up) != 1) {
            throw new IllegalStateException("Merchant edit did not update exactly one row");
        }

        String before = logService.json(editableSnapshot(m));
        String after = logService.json(editableSnapshot(requireMerchant(merchantId)));
        logService.record(operatorId(), "merchant", "edit", "merchant", merchantId, merchantId,
                false, before, after, ip, null);
        authority.verify();
    }

    /** 完整基础信息快照；保留 null，不能把它伪装成空字符串。 */
    private java.util.Map<String, Object> editableSnapshot(Merchant merchant) {
        java.util.Map<String, Object> values = new java.util.LinkedHashMap<>();
        values.put("name", merchant.getName());
        values.put("shortName", merchant.getShortName());
        values.put("contactName", merchant.getContactName());
        values.put("province", merchant.getProvince());
        values.put("city", merchant.getCity());
        values.put("address", merchant.getAddress());
        return values;
    }

    /* ==================== 停启用 / 改套餐 ==================== */

    /**
     * 停用商户。<b>只改状态，不删数据</b> ——
     * 删租户是这类系统里最难收场的操作，欠费就停用，别删。
     */
    @SkipTenant("平台层：停用任意商户")
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void disable(Long merchantId, String reason, String ip) {onboardingWriter.status(merchantId,com.dining.saas.module.merchant.service.OpeningServiceParticipant.Command.DISABLE,reason,ip,()->disableWork(merchantId,reason,ip));}
    private void disableWork(Long merchantId, String reason, String ip) {
        Merchant m = lockMerchantForAuthorization(merchantId);
        String before = "{\"status\":" + m.getStatus() + "}";

        Merchant up = new Merchant();
        up.setId(merchantId);
        up.setStatus(0);
        up.setRemark(reason);
        merchantMapper.updateById(up);

        // R12：不能只挡新请求 —— 该商户所有在线 admin 的旧 token 立即失效
        tokenRevocation.revokeAdminsOfMerchant(merchantId);

        logService.record(operatorId(), "merchant", "disable", "merchant", merchantId, merchantId,
                false, before, "{\"status\":0}", ip, null);
        log.warn("merchant disabled: id={}, reason={}", merchantId, reason);
    }

    @SkipTenant("平台层：启用任意商户")
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    public void enable(Long merchantId, String ip) {onboardingWriter.status(merchantId,com.dining.saas.module.merchant.service.OpeningServiceParticipant.Command.ENABLE,null,ip,()->enableWork(merchantId,ip));}
    private void enableWork(Long merchantId, String ip) {
        Merchant m = lockMerchantForAuthorization(merchantId);
        String before = "{\"status\":" + m.getStatus() + "}";

        Merchant up = new Merchant();
        up.setId(merchantId);
        up.setStatus(1);
        merchantMapper.updateById(up);

        // CR25-002：待开通期间签发的是受限凭证（权限集只够配支付）；enable 直接放行为正常营业，
        // 必须让受限凭证失效、重新登录拿完整权限。0→1 恢复时 disable 已 bump 过，再 bump 无害。
        tokenRevocation.revokeAdminsOfMerchant(merchantId);

        logService.record(operatorId(), "merchant", "enable", "merchant", merchantId, merchantId,
                false, before, "{\"status\":1}", ip, null);
    }

    private Merchant lockMerchantForAuthorization(Long id) {
        Merchant merchant=merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>().eq(Merchant::getId,id).last("FOR UPDATE"));
        if(merchant==null) throw new BizException(ResultCode.BIZ_ERROR,"商户不存在");
        return merchant;
    }

    /** 旧套餐变更已关闭；当前权益只来自明确订阅合同。 */
    @SkipTenant("平台层：调整任意商户的套餐")
    public void changePlan(Long merchantId, String packageCode, int months, String ip) {
        throw new BizException(3013, "旧套餐变更入口已关闭，请使用经确认的订阅合同流程");
    }

    /* ==================== helpers ==================== */

    @SkipTenant("平台层：按主键校验商户")
    private Merchant requireMerchant(Long merchantId) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "商户不存在");
        }
        return m;
    }

    /**
     * 商户号。<b>不能用自增 id，也不能暴露顺序</b> ——
     * 用 {@code T + 随机} 而不是 {@code T0001} 这样递增，
     * 否则竞争对手注册两个号就能估算出你有多少商户。
     */
    private String generateMerchantNo() {
        for (int i = 0; i < 10; i++) {
            String no = "T" + UUID.randomUUID().toString()
                    .replace("-", "").substring(0, 10).toUpperCase();
            Long exists = merchantMapper.selectCount(
                    new LambdaQueryWrapper<Merchant>().eq(Merchant::getMerchantNo, no));
            if (exists == null || exists == 0) {
                return no;
            }
        }
        throw new BizException(ResultCode.SYSTEM_ERROR, "商户号生成失败");
    }

    /** 当前操作人（平台账号），用于留痕 */
    private Long operatorId() {
        var cu = UserContext.get();
        return cu == null ? null : cu.getUserId();
    }
}
