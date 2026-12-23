package com.dining.saas.module.platform.service;

import com.dining.saas.security.MerchantAccess;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.PageResult;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.account.entity.AdminRole;
import com.dining.saas.module.account.mapper.AdminRoleMapper;
import com.dining.saas.module.dish.entity.DishCategory;
import com.dining.saas.module.dish.mapper.DishCategoryMapper;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.mapper.MemberLevelConfigMapper;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.mini.entity.MerchantMiniapp;
import com.dining.saas.module.mini.mapper.MerchantMiniappMapper;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.mapper.MerchantPayConfigMapper;
import com.dining.saas.module.table.entity.TableArea;
import com.dining.saas.module.table.mapper.TableAreaMapper;
import com.dining.saas.module.platform.mapper.PlatformOnboardingMapper;
import com.dining.saas.tenant.SkipTenant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.stream.Collectors;

/**
 * 开通流程（接口清单 PO01–PO04，方案 17.4 的 6 步状态机）。
 *
 * <p><b>刻意不建 onboarding 表</b>：每一步的完成状态都能从既有表推导 ——
 * <pre>
 *   1 注册        merchant 存在（PM03 onboard 时 status=2 待开通）
 *   2 收款开通   merchant_pay_config.status = 1（¥0.01 验证交易通过）
 *   3 平台应用配置   merchant_miniapp.auth_status = 1
 *   4 系统初始化   member_level_config 等默认数据已建（advance 时执行）
 *   5 平台版本发布     merchant_miniapp.deployed_version 非空（微信审核 1–3 天）
 *   6 开业        merchant.status = 1
 * </pre>
 * 状态另存一份 = 双写 = 迟早对不上（DDL 头部【修正 A】同款理由）。
 *
 * <p>路径 A 下只有第 5 步是外部等待（微信审核）；第 2、3 步虽是商户自助，
 * 但没有审核环节，配完即验 —— 所以商户当天就能走到第 4 步。
 * 商户自助的前提是<b>待开通（status=2）也能登录后台</b>：登录签发受限凭证，
 * 仅放行开通配置接口（见 {@code OnboardingAccess}），第 6 步开业时撤销受限凭证（CR25-002）。
 *
 * <p>平台能推进的只有第 4 步（执行初始化）与第 6 步（置为正常），
 * 第 2、3 步试图代推进的直接拒绝 —— 支付密钥只能商户自己填，
 * 平台代填等于平台掌握商户收款密钥，这条线绝不能开。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformOnboardingService {

    /* ==================== 6 步状态机（方案 17.4） ==================== */

    public static final int STEP_REGISTERED = 1;
    public static final int STEP_PAY_CONFIG = 2;
    public static final int STEP_MINIAPP_AUTH = 3;
    public static final int STEP_INIT = 4;
    public static final int STEP_DEPLOY = 5;
    public static final int STEP_OPEN = 6;

    private static final Map<Integer, String> STEP_NAMES = Map.of(
            STEP_REGISTERED, "销售/自助注册",
            STEP_PAY_CONFIG, "收款开通",
            STEP_MINIAPP_AUTH, "平台应用配置",
            STEP_INIT, "系统初始化",
            STEP_DEPLOY, "平台版本发布",
            STEP_OPEN, "商户登录后台开业");

    private final MerchantMapper merchantMapper;
    private final com.dining.saas.module.merchant.service.OpeningStaffWriterTx staffWriter;
    private final com.dining.saas.module.merchant.service.OpeningOnboardingTx onboardingWriter;
    private final MerchantPayConfigMapper payConfigMapper;
    private final MerchantMiniappMapper miniappMapper;
    @org.springframework.beans.factory.annotation.Autowired private UnifiedOnboardingFacts unified;
    private final AdminRoleMapper adminRoleMapper;
    private final MemberLevelConfigMapper levelConfigMapper;
    private final TableAreaMapper tableAreaMapper;
    private final DishCategoryMapper dishCategoryMapper;
    private final ShopMapper shopMapper;
    private final PlatformLogService logService;
    private final com.dining.saas.security.TokenRevocationService tokenRevocation;
    private final PlatformOnboardingMapper onboardingMapper;

    /* ==================== 响应结构 ==================== */

    public record StepStatus(int step, String name, boolean done, String note) {
    }

    public record OnboardingDetail(Long merchantId,
                                   String merchantNo,
                                   String name,
                                   Integer merchantStatus,
                                   int currentStep,
                                   boolean completed,
                                   String blockingReason,
                                   List<StepStatus> steps) {
        public OnboardingDetail { steps=List.copyOf(steps); }
    }

    public record AdvanceResult(String requestId, int expectedStep, OnboardingAdvanceCommand.Action action,
                                String outcome, OnboardingDetail detail) {}
    public record AdvanceLookup(String state, AdvanceResult result) {}

    public record OnboardingItem(Long merchantId, String merchantNo, String name,
                                 String contactName, int currentStep, String blockingReason,
                                 LocalDateTime createdAt) {
    }

    /* ==================== PO01 开通列表 ==================== */

    /**
     * 开通列表：所有「待开通」（status=2）的商户 + 各自当前步骤。
     *
     * <p>步骤先在 SQL 中过滤，再 count/LIMIT；当前页依赖以三条 IN 查询读取。
     * 同一只读快照保证 total、页面和步骤投影一致，不持久保存冗余步骤状态。
     */
    @SkipTenant("平台层跨商户查询：开通列表")
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public PageResult<OnboardingItem> list(Integer step, long page, long pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100 || page - 1 > Long.MAX_VALUE / pageSize
                || (step != null && (step < STEP_REGISTERED || step > STEP_OPEN))) {
            throw new BizException(ResultCode.PARAM_ERROR, "开通步骤或分页参数非法");
        }
        long total = unified==null ? onboardingMapper.count(step, PlatformOnboardingMapper.NON_BLANK_PATTERN) : onboardingMapper.unifiedCount(step,unified.applicationReady(),unified.publishedVersion()!=null,unified.approvedSubs(),unified.providerMch(),unified.appid());
        List<Merchant> pending = unified==null ? onboardingMapper.page(step, (page - 1) * pageSize, pageSize,
                PlatformOnboardingMapper.NON_BLANK_PATTERN) : onboardingMapper.unifiedPage(step,(page-1)*pageSize,pageSize,unified.applicationReady(),unified.publishedVersion()!=null,unified.approvedSubs(),unified.providerMch(),unified.appid());
        if (pending.isEmpty()) return PageResult.of(page, pageSize, total, List.of());
        List<Long> ids = pending.stream().map(Merchant::getId).toList();
        var paid = new HashSet<>(onboardingMapper.paidConfigurationIds(ids));
        var initialized = new HashSet<>(onboardingMapper.initializedIds(ids));
        var miniapps = onboardingMapper.latestMiniapps(ids).stream().collect(Collectors.toMap(
                PlatformOnboardingMapper.MiniFacts::getMerchantId, mini -> mini));
        List<OnboardingItem> result = new ArrayList<>(pending.size());
        for (Merchant m : pending) {
            var mini = miniapps.get(m.getId());
            int current = unified!=null ? currentStep(m) : OnboardingStepRules.current(m.getStatus(), paid.contains(m.getId()),
                    mini != null && Integer.valueOf(1).equals(mini.getAuthStatus()), initialized.contains(m.getId()),
                    mini != null && mini.getDeployedVersion() != null && !mini.getDeployedVersion().isBlank());
            result.add(new OnboardingItem(m.getId(), m.getMerchantNo(), m.getName(),
                    m.getContactName(), current, blockingReason(current), m.getCreatedAt()));
        }
        return PageResult.of(page, pageSize, total, result);
    }

    /* ==================== PO02 开通详情 ==================== */

    /** 开通详情：当前步骤、每步完成情况与阻塞原因 */
    @SkipTenant("平台层跨商户查询：开通详情")
    public OnboardingDetail detail(Long merchantId) {
        Merchant m = requireMerchant(merchantId);
        return buildDetail(m);
    }

    /* ==================== PO03 推进 ==================== */

    /**
     * 推进到下一步。只做三类事：
     * 第 4 步执行系统初始化；第 6 步把商户置为正常；其余步骤校验前置完成即确认。
     *
     * <p>第 2、3 步是商户自助动作（填密钥 / 扫码授权），<b>平台无法也不允许代推进</b> ——
     * 拒绝信息里必须写清楚该谁做，否则运营会一直点按钮然后来问"为什么推不动"。
     */
    /** Kept for source compatibility only; an old unbound command must not execute. */
    public OnboardingDetail advance(Long merchantId, String ip) { throw new BizException(1001, "缺少固定开通命令"); }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    @SkipTenant("平台层跨商户操作：固定开通命令")
    public AdvanceResult advance(Long merchantId, OnboardingAdvanceCommand command, String ip) {
        if(command==null) throw new BizException(1001,"缺少固定开通命令");
        return staffWriter.platformAdvance(merchantId,ip,command,()->advanceWork(merchantId,command,ip));
    }

    public AdvanceLookup advanceResult(Long merchantId, String requestId) {
        return onboardingWriter.advanceResult(merchantId, requestId);
    }

    private OnboardingDetail advanceWork(Long merchantId, OnboardingAdvanceCommand command, String ip) {
        Merchant m = requireMerchant(merchantId);
        requireOnboarding(m);

        int current = currentStep(m);
        if(current!=command.expectedStep()) throw new BizException(3007,"开通步骤已变化，请刷新");
        switch (command.action()) {
            case INITIALIZE -> initDefaults(m);
            case CONFIRM_DEPLOY -> throw new BizException(3000,"模板尚未部署完成");
            case OPEN -> {
                onboardingWriter.planOpen();
                staffWriter.planPlatformOpen();
                Merchant up = new Merchant();
                up.setId(merchantId);
                up.setStatus(1);
                merchantMapper.updateById(up);
                // CR25-002：开通期间商户拿的是受限凭证（权限集只够配支付、is_super 不短路），
                // 开业后 bump 版本让它们立即失效，重新登录才拿到完整权限 —— 不留"开业了还受限"的中间态
                tokenRevocation.revokeAdminsOfMerchant(merchantId);
                log.info("onboarding completed: merchantId={}", merchantId);
            }
            default -> throw new BizException(ResultCode.BIZ_ERROR,
                    "当前没有可推进的步骤（流程已完成）");
        }

        logService.record(operatorId(), "onboard", "advance", "merchant", merchantId, merchantId,
                false, "{\"step\":" + current + "}",
                "{\"step\":" + Math.min(current + 1, STEP_OPEN) + "}", ip, null);

        Merchant after = requireMerchant(merchantId);
        return buildDetail(after);
    }

    /* ==================== PO04 驳回 ==================== */

    /**
     * 驳回：资质不符 / 审核失败等，商户退出开通队列（status=0）。
     *
     * <p>驳回 <b>≠ 删除</b>：数据全保留，原因必填写进 remark，
     * 处理完问题后走 PM06 enable 重新进来。
     */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.SUPPORTS)
    @SkipTenant("平台层跨商户操作：驳回开通申请")
    public void reject(Long merchantId, String reason, String ip) {onboardingWriter.status(merchantId,com.dining.saas.module.merchant.service.OpeningServiceParticipant.Command.REJECT,reason,ip,()->rejectWork(merchantId,reason,ip));}
    private void rejectWork(Long merchantId, String reason, String ip) {
        Merchant m = requireMerchant(merchantId);
        requireOnboarding(m);
        if (reason == null || reason.isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "驳回必须填写原因");
        }

        Merchant up = new Merchant();
        up.setId(merchantId);
        up.setStatus(0);
        up.setRemark(reason);
        merchantMapper.updateById(up);

        logService.record(operatorId(), "onboard", "reject", "merchant", merchantId, merchantId,
                false, "{\"status\":2}", logService.json(java.util.Map.of("status",0,"reason",reason)),
                ip, null);
        log.warn("onboarding rejected: merchantId={}, reason={}", merchantId, reason);
    }

    /* ==================== 步骤推导 ==================== */

    /** 当前步骤 = 第一个未完成的步骤；全部完成返回 STEP_OPEN 且 completed=true */
    private OnboardingDetail buildDetail(Merchant m) {
        if(unified!=null)return describe(m.getId(),m.getMerchantNo(),m.getName(),m.getStatus(),unified.paid(m.getId()),unified.applicationReady(),levelConfigMapper.selectCount(new LambdaQueryWrapper<MemberLevelConfig>().eq(MemberLevelConfig::getMerchantId,m.getId()))>0,unified.publishedVersion());
        MerchantPayConfig pay = payConfigOf(m.getId());
        MerchantMiniapp mini = miniappOf(m.getId());
        boolean payDone = pay != null && Integer.valueOf(1).equals(pay.getStatus());
        boolean authDone = mini != null && Integer.valueOf(1).equals(mini.getAuthStatus());
        boolean initDone = levelConfigMapper.selectCount(
                new LambdaQueryWrapper<MemberLevelConfig>()
                        .eq(MemberLevelConfig::getMerchantId, m.getId())) > 0;
        return describe(m.getId(),m.getMerchantNo(),m.getName(),m.getStatus(),payDone,authDone,initDone,mini==null?null:mini.getDeployedVersion());
    }

    /** Pure projection shared by the reader and the writer's privately captured facts. */
    public static OnboardingDetail describe(Long merchantId,String merchantNo,String name,Integer status,
                                             boolean payDone,boolean authDone,boolean initDone,String deployedVersion) {
        boolean deployDone=deployedVersion!=null&&!deployedVersion.isBlank();
        boolean openDone = MerchantAccess.permitsOrdinaryIdentity(status);

        List<StepStatus> steps = new ArrayList<>();
        steps.add(new StepStatus(STEP_REGISTERED, STEP_NAMES.get(STEP_REGISTERED), true, null));
        steps.add(new StepStatus(STEP_PAY_CONFIG, STEP_NAMES.get(STEP_PAY_CONFIG), payDone,
                payDone ? "验证通过" : "等待商户签约并完成支付权限核验"));
        steps.add(new StepStatus(STEP_MINIAPP_AUTH, STEP_NAMES.get(STEP_MINIAPP_AUTH), authDone,
                authDone ? "平台应用已配置" : "等待平台配置统一小程序"));
        steps.add(new StepStatus(STEP_INIT, STEP_NAMES.get(STEP_INIT), initDone,
                initDone ? "默认数据已建" : "平台执行 advance 代为初始化"));
        steps.add(new StepStatus(STEP_DEPLOY, STEP_NAMES.get(STEP_DEPLOY), deployDone,
                deployDone ? "已部署 " + deployedVersion : "等待平台核验统一小程序发布版本"));
        steps.add(new StepStatus(STEP_OPEN, STEP_NAMES.get(STEP_OPEN), openDone,
                openDone ? "已开业" : "商户录菜品后开业；平台可 advance 代为置为正常"));

        // 当前步骤 = 按 2→3→4→5→6 顺序第一个未完成的步骤（与 currentStep() 同一口径：
        // status=1/3 即视为已走到第 6 步 —— 被 enable 提前放行的商户不再卡在流程里）
        int current = OnboardingStepRules.current(status,payDone,authDone,initDone,deployDone);

        // 只有第 2/3 步是「商户没做完」，第 4/6 步平台自己就能推进
        String blocking = openDone ? null : blockingReason(current);

        return new OnboardingDetail(merchantId, merchantNo, name,
                status, current, openDone, blocking, steps);
    }

    private int currentStep(Merchant m) {
        if (MerchantAccess.permitsOrdinaryIdentity(m.getStatus())) {
            return STEP_OPEN;
        }
        if(unified!=null)return OnboardingStepRules.current(m.getStatus(),unified.paid(m.getId()),unified.applicationReady(),levelConfigMapper.selectCount(new LambdaQueryWrapper<MemberLevelConfig>().eq(MemberLevelConfig::getMerchantId,m.getId()))>0,unified.publishedVersion()!=null);
        MerchantPayConfig pay = payConfigOf(m.getId());
        MerchantMiniapp mini = miniappOf(m.getId());
        return OnboardingStepRules.current(m.getStatus(),pay!=null&&Integer.valueOf(1).equals(pay.getStatus()),
                mini!=null&&Integer.valueOf(1).equals(mini.getAuthStatus()),
                levelConfigMapper.selectCount(new LambdaQueryWrapper<MemberLevelConfig>().eq(MemberLevelConfig::getMerchantId,m.getId()))>0,
                mini!=null&&mini.getDeployedVersion()!=null&&!mini.getDeployedVersion().isBlank());
    }

    private static String blockingReason(int step) {
        return switch (step) {
            case STEP_PAY_CONFIG -> "等待商户收款开通并通过验证交易";
            case STEP_MINIAPP_AUTH -> "等待平台配置统一小程序";
            case STEP_INIT -> "等待平台执行系统初始化（advance 可推进）";
            case STEP_DEPLOY -> "等待平台统一小程序发布";
            case STEP_OPEN -> "等待商户开业（平台可 advance 代为置为正常）";
            default -> null;
        };
    }

    /* ==================== 第 4 步：系统初始化（方案 17.4） ==================== */

    /**
     * 默认角色、桌台区域、菜品分类、等级规则 —— 新商户空着这几样就登录后台，
     * 第一眼全是空白页面，流失就是这么发生的。
     *
     * <p>幂等：每项先查再插（表上有 uk 的靠 uk，没有的靠名字），
     * 重复 advance 不会重复建。
     */
    private void initDefaults(Merchant m) {
        if(onboardingWriter.initializeDefaults(staffWriter))return;
        Long merchantId = m.getId();

        // 默认角色（超管在 onboard 时已建，这里补两个日常角色）
        insertRoleIfAbsent(merchantId, "manager", "店长");
        insertRoleIfAbsent(merchantId, "cashier", "收银员");

        // 等级规则：level=1 普通会员（成长值 0 起，不打折，积分 1 倍）
        if (levelConfigMapper.selectCount(new LambdaQueryWrapper<MemberLevelConfig>()
                .eq(MemberLevelConfig::getMerchantId, merchantId)) == 0) {
            MemberLevelConfig lv = new MemberLevelConfig();
            lv.setMerchantId(merchantId);
            lv.setLevel(1);
            lv.setName("普通会员");
            lv.setGrowthThreshold(0);
            lv.setDiscountPercent(100);
            lv.setPointRate(100);
            lv.setStatus(1);
            levelConfigMapper.insert(lv);
        }

        // 桌台区域 / 菜品分类挂在门店上 —— 没建门店的商户先跳过，
        // 建店后这两样商户后台一键就能补，不阻塞开通
        Shop shop = shopMapper.selectOne(new LambdaQueryWrapper<Shop>()
                .eq(Shop::getMerchantId, merchantId)
                .orderByAsc(Shop::getId)
                .last("LIMIT 1"));
        boolean menuHandled = onboardingWriter.initializeMenuCategory();
        if (shop != null) {
            if (tableAreaMapper.selectCount(new LambdaQueryWrapper<TableArea>()
                    .eq(TableArea::getMerchantId, merchantId)) == 0) {
                TableArea area = new TableArea();
                area.setMerchantId(merchantId);
                area.setShopId(shop.getId());
                area.setName("大厅");
                area.setSort(0);
                area.setStatus(1);
                onboardingWriter.planDefaultArea(area);
                tableAreaMapper.insert(area);
            }
            if (!menuHandled && dishCategoryMapper.selectCount(new LambdaQueryWrapper<DishCategory>()
                    .eq(DishCategory::getMerchantId, merchantId)) == 0) {
                DishCategory cat = new DishCategory();
                cat.setMerchantId(merchantId);
                cat.setShopId(shop.getId());
                cat.setName("默认分类");
                cat.setSort(0);
                cat.setStatus(1);
                dishCategoryMapper.insert(cat);
            }
        }
        log.info("onboarding defaults initialized: merchantId={}", merchantId);
    }

    private void insertRoleIfAbsent(Long merchantId, String roleCode, String name) {
        staffWriter.requireParticipant();
        if (adminRoleMapper.selectCount(new LambdaQueryWrapper<AdminRole>()
                .eq(AdminRole::getMerchantId, merchantId)
                .eq(AdminRole::getRoleCode, roleCode)) > 0) {
            return;
        }
        AdminRole role = new AdminRole();
        role.setMerchantId(merchantId);
        role.setRoleCode(roleCode);
        role.setName(name);
        role.setIsSuper(0);
        staffWriter.planDefaultRole(role);
        adminRoleMapper.insert(role);
    }

    /* ==================== helpers ==================== */

    private Merchant requireMerchant(Long merchantId) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) {
            throw new BizException(ResultCode.BIZ_ERROR, "商户不存在");
        }
        return m;
    }

    /** 只有「待开通」状态的商户才在流程里；停用/欠费/已开业的各有各的入口 */
    private void requireOnboarding(Merchant m) {
        OnboardingStepRules.requireDraft(m.getStatus());
    }

    private MerchantPayConfig payConfigOf(Long merchantId) {
        return payConfigMapper.selectOne(new LambdaQueryWrapper<MerchantPayConfig>()
                .eq(MerchantPayConfig::getMerchantId, merchantId)
                .eq(MerchantPayConfig::getChannel, "wechat"));
    }

    private MerchantMiniapp miniappOf(Long merchantId) {
        return miniappMapper.selectOne(new LambdaQueryWrapper<MerchantMiniapp>()
                .eq(MerchantMiniapp::getMerchantId, merchantId)
                .orderByDesc(MerchantMiniapp::getId)
                .last("LIMIT 1"));
    }

    private Long operatorId() {
        var cu = com.dining.saas.security.UserContext.get();
        return cu == null ? null : cu.getUserId();
    }

    private String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
