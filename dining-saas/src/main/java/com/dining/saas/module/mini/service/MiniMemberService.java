package com.dining.saas.module.mini.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.member.entity.MemberGrowth;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.mapper.MemberGrowthMapper;
import com.dining.saas.module.member.mapper.MemberLevelConfigMapper;
import com.dining.saas.module.member.service.PointService;
import com.dining.saas.module.mini.gateway.WxLoginGateway;
import com.dining.saas.module.mini.entity.MerchantMiniapp;
import com.dining.saas.module.mini.mapper.MiniMemberStatsMapper;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.ZoneId;
import java.util.List;

/**
 * C 端会员档案（接口清单 M03–M06）。
 *
 * <p>会员身份一律由调用方从 JWT 取（{@code UserContext.getUserId()}），
 * 服务方法以 memberId 为入参 —— <b>不接受前端传会员 ID</b>，
 * 传一个别人的 memberId 就能看到别人的资产，这是最典型的越权。
 *
 * <p>M03 的资产口径：账户未初始化（无 stored_account / point_account /
 * member_growth 行）时按 0 返回，不报错，也不在读路径上顺手建账户。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MiniMemberService {

    /** 大陆手机号：1 开头共 11 位 */
    private static final String PHONE_PATTERN = "^1\\d{10}$";

    private final MemberMapper memberMapper;
    private final MemberGrowthMapper growthMapper;
    private final MemberLevelConfigMapper levelConfigMapper;
    private final StoredAccountMapper storedAccountMapper;
    private final PointService pointService;
    private final MiniMemberStatsMapper statsMapper;
    private final SecretCipher secretCipher;
    private final WxLoginGateway wxLoginGateway;
    private final MiniAppIdResolver appIdResolver;

    /* ==================== 响应视图 ==================== */

    public record LevelView(int level, String name, String iconUrl) {
    }

    public record NextLevelView(int level, String name, int growthThreshold, int gap) {
    }

    public record GrowthView(int value, int total, NextLevelView nextLevel) {
    }

    public record StoredView(long balance, long giftBalance) {
    }

    public record ProfileView(String memberId, String nickname, String avatarUrl,
                              String phoneMasked, String birthday, LevelView level,
                              Long levelExpireAt, GrowthView growth, StoredView stored,
                              long points, int couponCount, int paidCardCount) {
    }

    public record ProfileUpdateView(String memberId, String nickname, String birthday) {
    }

    public record BindPhoneView(String phoneMasked) {
    }

    public record LevelRuleView(int level, String name, int growthThreshold,
                                int discountPercent, int pointRate,
                                String iconUrl, String description) {
    }

    public record LevelsView(int currentLevel, int growthTotal, List<LevelRuleView> levels) {
    }

    /* ==================== M03 会员概览 ==================== */

    public ProfileView profile(Long memberId) {
        Member m = requireActiveMember(memberId);

        // 等级权威在 member_growth，member.level 只是展示快照（DDL 注释）
        MemberGrowth g = growthMapper.findByMember(memberId);
        List<MemberLevelConfig> levels = levelConfigMapper.activeList();

        int displayLevel = (g != null && g.getLevel() != null) ? g.getLevel() : nz(m.getLevel());
        LevelView lv = levels.stream()
                .filter(c -> c.getLevel() != null && c.getLevel() == displayLevel)
                .findFirst()
                .map(c -> new LevelView(displayLevel, c.getName(), c.getIconUrl()))
                .orElse(new LevelView(displayLevel, null, null)); // 商户没配等级：不编造名称

        int total = g == null ? 0 : nz(g.getGrowthTotal());
        NextLevelView next = levels.stream()
                .filter(c -> c.getGrowthThreshold() != null && c.getGrowthThreshold() > total)
                .findFirst()
                .map(c -> new NextLevelView(c.getLevel(), c.getName(),
                        c.getGrowthThreshold(), c.getGrowthThreshold() - total))
                .orElse(null); // 最高等级时为 null

        // 储值：本金 + 赠送金分离展示，不可合并（退款分摊依据）
        StoredAccount sa = storedAccountMapper.selectOne(
                new LambdaQueryWrapper<StoredAccount>().eq(StoredAccount::getMemberId, memberId));

        return new ProfileView(
                String.valueOf(m.getId()),
                m.getNickname(),
                m.getAvatarUrl(),
                m.getPhoneEnc() == null ? null : mask(secretCipher.decryptToString(m.getPhoneEnc())),
                m.getBirthday() == null ? null : m.getBirthday().toString(),
                lv,
                m.getLevelExpireAt() == null ? null
                        : m.getLevelExpireAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                new GrowthView(g == null ? 0 : nz(g.getGrowthValue()), total, next),
                new StoredView(sa == null ? 0 : nzl(sa.getBalance()), sa == null ? 0 : nzl(sa.getGiftBalance())),
                pointService.balance(memberId),
                (int) statsMapper.usableCouponCount(memberId),
                (int) statsMapper.validPaidCardCount(memberId));
    }

    /* ==================== M04 修改资料 ==================== */

    /**
     * 仅允许改昵称与生日；手机号走 M05 专用流程，
     * openid / 等级 / 资产字段均不可由客户端修改。
     */
    public ProfileUpdateView updateProfile(Long memberId, String nickname, String birthday) {
        boolean hasNickname = nickname != null && !nickname.isBlank();
        boolean hasBirthday = birthday != null && !birthday.isBlank();
        if (!hasNickname && !hasBirthday) {
            throw new BizException(ResultCode.PARAM_ERROR, "请填写要修改的内容");
        }
        if (hasNickname && nickname.length() > 128) {
            throw new BizException(ResultCode.PARAM_ERROR, "昵称太长了");
        }
        LocalDate bd = null;
        if (hasBirthday) {
            try {
                bd = LocalDate.parse(birthday.trim(), DateTimeFormatter.ISO_LOCAL_DATE);
            } catch (DateTimeParseException e) {
                throw new BizException(ResultCode.PARAM_ERROR, "生日格式不对，请按 yyyy-MM-dd 填写");
            }
        }

        Member m = requireActiveMember(memberId);
        Member up = new Member();
        up.setId(m.getId());
        if (hasNickname) {
            up.setNickname(nickname.trim());
        }
        if (bd != null) {
            up.setBirthday(bd);
        }
        memberMapper.updateById(up); // 未传的字段为 null，MP 不覆盖；租户条件由拦截器注入

        String newNickname = hasNickname ? nickname.trim() : m.getNickname();
        LocalDate newBirthday = bd != null ? bd : m.getBirthday();
        return new ProfileUpdateView(String.valueOf(m.getId()), newNickname,
                newBirthday == null ? null : newBirthday.toString());
    }

    /* ==================== M05 绑定手机号 ==================== */

    /**
     * 微信手机号快速验证。手机号 AES 加密入库 {@code member.phone_enc}，
     * 明文不出库、不回显，展示一律掩码。
     *
     * <p>冲突规则（架构 3.3）：手机号是跨端归一唯一锚点 ——
     * 同号已绑在<b>有资产</b>的其他会员主档上时直接拒绝（3000），不允许静默合并，
     * 须短信 OTP + 旧渠道确认（线下流程）；对方是无资产空档时允许绑定，
     * 归一挂靠/合并不在本接口做。
     */
    public BindPhoneView bindPhone(Long memberId, String channel, String phoneCode) {
        if (phoneCode == null || phoneCode.isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "请先授权手机号");
        }
        String ch = (channel == null || channel.isBlank()) ? "wechat" : channel.trim();
        if ("alipay".equals(ch)) {
            throw new BizException(ResultCode.BIZ_ERROR, "支付宝渠道暂未开通，请用微信授权手机号");
        }
        if (!"wechat".equals(ch)) {
            throw new BizException(ResultCode.PARAM_ERROR, "不支持的渠道");
        }

        Member me = requireActiveMember(memberId);

        // 换取手机号的凭证一律取自 JWT 租户，不得取自 X-AppId 反查结果（架构 3.4）
        MerchantMiniapp app = appIdResolver.currentApp();

        String phone;
        try {
            phone = wxLoginGateway.getPhoneNumber(WxLoginGateway.AppCredential.of(
                    app.getAppid(), app.getAppSecretEnc()), phoneCode);
        } catch (WxLoginGateway.WxLoginException e) {
            log.warn("getPhoneNumber rejected: appid={}, wxCode={}, msg={}",
                    app.getAppid(), e.getCode(), e.getMessage());
            throw new BizException(ResultCode.BIZ_ERROR, "手机号授权已失效，请重试");
        } catch (Exception e) {
            log.error("getPhoneNumber failed: appid={}", app.getAppid(), e);
            throw new BizException(ResultCode.SYSTEM_ERROR, "网络开小差了，请稍后再试");
        }
        if (phone == null || !phone.matches(PHONE_PATTERN)) {
            throw new BizException(ResultCode.BIZ_ERROR, "手机号授权已失效，请重试");
        }

        // 幂等：同人同号再授权，直接返回掩码，不产生写入
        if (me.getPhoneEnc() != null && phone.equals(decryptQuietly(me.getPhoneEnc()))) {
            return new BindPhoneView(mask(phone));
        }

        // 冲突检测：phone_enc 是随机 IV 密文，库层无法等值查询，只能应用层解密比对
        for (MiniMemberStatsMapper.BoundPhone row : statsMapper.boundPhones()) {
            if (row.getId() == null || row.getId().equals(memberId)) {
                continue;
            }
            String other = decryptQuietly(row.getPhoneEnc());
            if (other == null || !phone.equals(other)) {
                continue;
            }
            if (hasAnyAssets(row.getId())) {
                throw new BizException(ResultCode.BIZ_ERROR, "该手机号已被使用，请联系店员处理");
            }
            // 对方是无资产空档：允许继续绑定，归一挂靠走线下强验证流程
        }

        Member up = new Member();
        up.setId(me.getId());
        up.setPhoneEnc(secretCipher.encryptString(phone));
        memberMapper.updateById(up);
        log.info("phone bound: merchant={}, member={}", TenantContext.peekTenantId(), memberId);
        return new BindPhoneView(mask(phone));
    }

    /* ==================== M06 等级规则 ==================== */

    public LevelsView levels(Long memberId) {
        Member m = requireActiveMember(memberId);
        MemberGrowth g = growthMapper.findByMember(memberId);

        int currentLevel = (g != null && g.getLevel() != null) ? g.getLevel() : nz(m.getLevel());
        int total = g == null ? 0 : nz(g.getGrowthTotal());

        List<LevelRuleView> list = levelConfigMapper.activeList().stream()
                .map(c -> new LevelRuleView(nz(c.getLevel()), c.getName(), nz(c.getGrowthThreshold()),
                        nz(c.getDiscountPercent()), nz(c.getPointRate()), c.getIconUrl(), c.getDescription()))
                .toList();
        return new LevelsView(currentLevel, total, list);
    }

    /* ==================== helpers ==================== */

    private Member requireActiveMember(Long memberId) {
        Member m = memberMapper.selectById(memberId);
        if (m == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "请先登录");
        }
        if (m.getStatus() != null && m.getStatus() == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "会员账户已被冻结，请联系店员");
        }
        return m;
    }

    /** 另一会员主档是否持有任何资产（储值 / 积分 / 可用券 / 有效付费卡） */
    private boolean hasAnyAssets(Long memberId) {
        StoredAccount sa = storedAccountMapper.selectOne(
                new LambdaQueryWrapper<StoredAccount>().eq(StoredAccount::getMemberId, memberId));
        if (sa != null && (nzl(sa.getBalance()) > 0 || nzl(sa.getGiftBalance()) > 0)) {
            return true;
        }
        if (pointService.balance(memberId) > 0) {
            return true;
        }
        return statsMapper.usableCouponCount(memberId) > 0
                || statsMapper.validPaidCardCount(memberId) > 0;
    }

    /** 单行密文损坏不应拖垮整个绑定流程：记日志、当作比对不中 */
    private String decryptQuietly(byte[] packed) {
        if (packed == null || packed.length == 0) {
            return null;
        }
        try {
            return secretCipher.decryptToString(packed);
        } catch (Exception e) {
            log.warn("phone_enc decrypt failed, skip row: {}", e.getMessage());
            return null;
        }
    }

    /** 掩码：138****6299；非 11 位时保守全遮 */
    static String mask(String phone) {
        if (phone == null) {
            return null;
        }
        if (phone.length() == 11) {
            return phone.substring(0, 3) + "****" + phone.substring(7);
        }
        return "****";
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static long nzl(Long v) {
        return v == null ? 0L : v;
    }
}
