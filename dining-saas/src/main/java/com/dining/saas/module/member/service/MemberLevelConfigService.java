package com.dining.saas.module.member.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.mapper.MemberLevelConfigMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 保存会员等级配置（接口清单 MB07，权限 {@code account:manage}，与查看分离）。
 *
 * <p>整表保存：以 level 为对齐键 upsert（{@code uk_merchant_level}），
 * 请求里没有的等级删除。<b>门槛调整不自动重算存量会员等级</b> ——
 * 等级在成长值下一次变动（消费 / 退款冲正 / 人工调整触发 {@code GrowthService#apply}）
 * 时按新门槛重判，与实现的重判时机一致。
 *
 * <p>校验规则（契约）：等级从 1 开始连续不重复；门槛随等级严格递增且 1 级为 0；
 * 折扣 1–100；积分倍率 100–1000；至少保留一个启用中的等级。
 * 保存动作写 {@code admin_operation_log}（before/after 快照）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemberLevelConfigService {

    private final MemberLevelConfigMapper levelConfigMapper;
    private final AdminOperationLogMapper operationLogMapper;
    private final IdGenerator idGenerator;
    private final ObjectMapper objectMapper;

    /** MB07 请求体：全量等级数组 */
    public record SaveRequest(List<MemberLevelConfig> levels) {
    }

    /** MB07 响应 */
    public record SaveResult(int savedCount) {
    }

    @Idempotent("member:level-config")
    @Transactional(rollbackFor = Exception.class)
    public SaveResult save(SaveRequest request) {
        List<MemberLevelConfig> raw = request == null ? null : request.levels();
        if (raw == null || raw.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "等级配置不能为空");
        }
        // 复制后排序：入参可能是 List.of / Jackson 反序列化的不可变列表
        List<MemberLevelConfig> levels = new ArrayList<>(raw);
        validate(levels);

        Long merchantId = TenantContext.getTenantId();
        List<MemberLevelConfig> before = levelConfigMapper.selectList(
                new LambdaQueryWrapper<MemberLevelConfig>().orderByAsc(MemberLevelConfig::getLevel));

        for (MemberLevelConfig c : levels) {
            MemberLevelConfig e = new MemberLevelConfig();
            e.setId(idGenerator.nextId());          // 冲突时被 ON DUPLICATE KEY 分支忽略
            e.setMerchantId(merchantId);
            e.setLevel(c.getLevel());
            e.setName(c.getName().trim());
            e.setGrowthThreshold(c.getGrowthThreshold());
            e.setDiscountPercent(c.getDiscountPercent());
            e.setPointRate(c.getPointRate());
            e.setIconUrl(c.getIconUrl());
            e.setDescription(c.getDescription());
            e.setStatus(c.getStatus());
            levelConfigMapper.upsert(e);
        }

        // 整表保存：请求里没有的等级删除（改门槛重判发生在成长值下一次变动时）
        Set<Integer> kept = new HashSet<>();
        levels.forEach(c -> kept.add(c.getLevel()));
        for (MemberLevelConfig old : before) {
            if (!kept.contains(old.getLevel())) {
                levelConfigMapper.deleteById(old.getId());
            }
        }

        List<MemberLevelConfig> saved = levelConfigMapper.selectList(
                new LambdaQueryWrapper<MemberLevelConfig>().orderByAsc(MemberLevelConfig::getLevel));
        writeOperationLog(merchantId, before, saved);

        log.info("level config saved: merchant={}, count={}, operator={}",
                merchantId, levels.size(), UserContext.getUserId());
        return new SaveResult(levels.size());
    }

    /* ==================== helpers ==================== */

    private void validate(List<MemberLevelConfig> levels) {
        if (levels.stream().anyMatch(c -> c == null || c.getLevel() == null)) {
            throw new BizException(ResultCode.PARAM_ERROR, "等级条目和等级序号不能为空");
        }
        levels.sort(Comparator.comparingInt(MemberLevelConfig::getLevel));

        int expected = 1;
        int prevThreshold = -1;
        for (MemberLevelConfig c : levels) {
            if (c.getLevel() == null || c.getLevel() != expected) {
                throw new BizException(ResultCode.PARAM_ERROR, "等级序号必须从 1 开始且连续不重复");
            }
            if (c.getName() == null || c.getName().isBlank()) {
                throw new BizException(ResultCode.PARAM_ERROR, "等级名不能为空");
            }
            if (c.getName().length() > 64) {
                throw new BizException(ResultCode.PARAM_ERROR, "等级名太长了（最多 64 字）");
            }
            if (c.getGrowthThreshold() == null || c.getGrowthThreshold() < 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "等级门槛不能为负数");
            }
            if (expected == 1 && c.getGrowthThreshold() != 0) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "等级门槛必须随等级递增，且 1 级门槛为 0");
            }
            if (prevThreshold >= 0 && c.getGrowthThreshold() <= prevThreshold) {
                throw new BizException(ResultCode.PARAM_ERROR,
                        "等级门槛必须随等级递增，且 1 级门槛为 0");
            }
            prevThreshold = c.getGrowthThreshold();
            if (c.getDiscountPercent() == null
                    || c.getDiscountPercent() < 1 || c.getDiscountPercent() > 100) {
                throw new BizException(ResultCode.PARAM_ERROR, "整单折扣必须在 1–100 之间（100 = 不打折）");
            }
            if (c.getPointRate() == null || c.getPointRate() < 100 || c.getPointRate() > 1000) {
                throw new BizException(ResultCode.PARAM_ERROR, "积分倍率必须在 100–1000 之间（100 = 1 倍）");
            }
            if (c.getStatus() == null || (c.getStatus() != 0 && c.getStatus() != 1)) {
                throw new BizException(ResultCode.PARAM_ERROR, "等级状态非法");
            }
            expected++;
        }
        // 默认等级（1 级）必须启用：新会员入会即挂 1 级，停用它注册链路就没有合法等级可挂，
        // "至少保留一个启用等级"不够 —— 保留的必须是 1 级。
        if (levels.get(0).getStatus() == null || levels.get(0).getStatus() != 1) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "1 级（默认等级）必须启用，其余等级才可停用");
        }
    }

    private void writeOperationLog(Long merchantId, List<MemberLevelConfig> before,
                                   List<MemberLevelConfig> after) {
        try {
            AdminOperationLog opLog = new AdminOperationLog();
            opLog.setId(idGenerator.nextId());
            opLog.setMerchantId(merchantId);
            opLog.setUserId(UserContext.getUserId());
            opLog.setModule("member");
            opLog.setAction("save_level_config");
            opLog.setTargetType("member_level_config");
            opLog.setBeforeJson(objectMapper.writeValueAsString(before));
            opLog.setAfterJson(objectMapper.writeValueAsString(after));
            opLog.setIp(clientIp());
            operationLogMapper.insert(opLog);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new BizException(ResultCode.BIZ_ERROR, "等级配置审计无法生成，保存未提交");
        }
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
