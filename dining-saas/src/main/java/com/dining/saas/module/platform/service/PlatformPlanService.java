package com.dining.saas.module.platform.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.platform.entity.MerchantFeature;
import com.dining.saas.module.platform.entity.SaasPackage;
import com.dining.saas.module.platform.mapper.MerchantFeatureMapper;
import com.dining.saas.module.platform.mapper.SaasPackageMapper;
import com.dining.saas.tenant.SkipTenant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 旧套餐与功能历史只读；可变商业写按IF011-B拒绝。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformPlanService {

    private final SaasPackageMapper packageMapper;
    private final MerchantFeatureMapper featureMapper;
    private final MerchantMapper merchantMapper;
    private final PlatformLogService logService;
    private final IdGenerator idGenerator;

    public record PackageUpdate(String name, Long priceAmount, Integer periodMonth,
                                Integer maxShop, Integer maxStaff,
                                String featuresJson, Integer status) {
    }

    public record FeatureItem(String featureCode, Boolean enabled) {
    }

    /* ==================== PP01 套餐列表 ==================== */

    /**
     * 套餐列表。字典表（DDL 白名单），平台层查询不涉及租户。
     */
    public List<SaasPackage> list() {
        return packageMapper.selectList(
                new LambdaQueryWrapper<SaasPackage>()
                        .orderByAsc(SaasPackage::getSort));
    }

    /* ==================== PP02 编辑套餐 ==================== */

    /**
     * 编辑套餐（价格 / 门店数 / 功能 / 在售状态）。
     *
     * <p>价格单位<b>分</b>，年费。只改传入的字段，null 字段不动 ——
     * 运营常见操作是只调价，不该顺带把功能列表清空。
     */
    @Transactional(rollbackFor = Exception.class)
    public SaasPackage update(String packageCode, PackageUpdate req, String ip) {
        throw new BizException(3013, "旧套餐修改入口已关闭，历史模板仅供查询");
    }

    /* ==================== PM08 功能开关 ==================== */

    /**
     * 按商户设置功能开关（upsert，全量提交）。
     *
     * <p>平台能超套餐开开关（定制授权），但每一次都要留痕 ——
     * 「为什么这家旗舰版没有的功能他能用」三个月后必须答得上来。
     */
    @Transactional(rollbackFor = Exception.class)
    @SkipTenant("平台层跨商户操作：调整任意商户的功能开关")
    public List<MerchantFeature> updateFeatures(Long merchantId, List<FeatureItem> items, String ip) {
        throw new BizException(3013, "旧功能开关入口已关闭，请使用经确认的合同授权流程");
    }

    /** 商户当前功能开关（PM08 响应 / 排查用） */
    @SkipTenant("平台层跨商户查询：读取功能开关")
    public List<MerchantFeature> featuresOf(Long merchantId) {
        return featureMapper.selectList(
                new LambdaQueryWrapper<MerchantFeature>()
                        .eq(MerchantFeature::getMerchantId, merchantId)
                        .orderByAsc(MerchantFeature::getFeatureCode));
    }

}
