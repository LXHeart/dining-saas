package com.dining.saas.module.mini.service;

import com.dining.saas.security.MerchantAccess;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.mini.entity.MerchantMiniapp;
import com.dining.saas.module.mini.gateway.WxLoginGateway;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.Set;

/** Customer identity belongs to the merchant resolved from a verified entry; AppID belongs to the platform. */
@Slf4j
@Service
@RequiredArgsConstructor
public class MiniAuthService {

    /** refreshToken 的前缀标记，同时也是"不是访问凭证"的第一道防线 */
    public static final String REFRESH_TOKEN_PREFIX = "rt_";

    private static final String TOKEN_TYPE_MEMBER = "member";

    private final MiniAppIdResolver appIdResolver;
    private final ShopEntryService entries;
    private final WxLoginGateway wxLoginGateway;
    private final MemberMapper memberMapper;
    private final com.dining.saas.module.mini.mapper.CustomerIdentityMapper customerMapper;
    private final CustomerIdentityService customerIdentityService;
    private final MerchantMapper merchantMapper;
    private final JwtUtil jwtUtil;
    private final com.dining.saas.security.TokenRevocationService tokenRevocation;

    /** 与 JwtUtil 读同一个配置项；JwtUtil 的字段是私有的，这里为回显 expiresIn 再读一次 */
    @Value("${dining.jwt.expire-minutes:1440}")
    private long accessExpireMinutes;

    /** 刷新凭证有效期（分），默认 30 天；缺配置走默认值，不动 application.yml */
    @Value("${dining.mini.refresh-expire-minutes:43200}")
    private long refreshExpireMinutes;

    /* ==================== 响应视图 ==================== */

    public record MemberView(String nickname, String avatarUrl, int level, boolean phoneBound) {
    }

    public record LoginView(String token, String tokenType, long expiresIn, String refreshToken,
                            String memberId, boolean isNew, MemberView member, String customerId, String identityType, String merchantId, String shopId, String entryKind) {
    }

    public record RefreshView(String token, String tokenType, long expiresIn, String refreshToken) {
    }

    /* ==================== M01 登录 ==================== */

    /**
     * wx.login 的 code 换可信顾客 token；首次仅识别顾客，入会必须主动核验。
     *
     * <p>注册即会员池（商户级）：按 {@code (merchant_id, openid)} 唯一键落库，
     * 命中即老会员 —— 同一商户多家门店共用一个小程序，会员跨店通用。
     * openid 不下发前端；unionid 若返回则入库，多商户下不做跨商户互通。
     */
    @Transactional(rollbackFor = Exception.class)
    public LoginView login(String appIdHeader, String code, String channel) {
        return login(appIdHeader,code,channel,null);
    }

    @Transactional(rollbackFor = Exception.class)
    public LoginView login(String appIdHeader, String code, String channel, String entryToken) {
        if (appIdHeader == null || appIdHeader.isBlank() || code == null || code.isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "请重新进入小程序再试");
        }
        String ch = (channel == null || channel.isBlank()) ? "wechat" : channel.trim();
        if ("alipay".equals(ch)) {
            // 架构 3.5：渠道参数化而非新开接口编号；本期未开通
            throw new BizException(ResultCode.BIZ_ERROR, "支付宝渠道暂未开通，请使用微信登录");
        }
        if (!"wechat".equals(ch)) {
            throw new BizException(ResultCode.PARAM_ERROR, "不支持的登录渠道");
        }

        ShopEntryService.Entry entry = entries.resolve(entryToken);
        MerchantMiniapp app = TenantContext.supplyWithTenant(entry.merchantId(), () -> appIdResolver.requireAuthorizedByAppid(appIdHeader));

        Merchant merchant = merchantMapper.selectById(app.getMerchantId());
        if (merchant == null || !MerchantAccess.permitsOrdinaryIdentity(merchant.getStatus())) {
            throw new BizException(ResultCode.BIZ_ERROR, "该商户已停用，请联系平台");
        }

        WxLoginGateway.Session session;
        try {
            session = wxLoginGateway.code2Session(WxLoginGateway.AppCredential.of(
                    app.getAppid(), app.getAppSecretEnc()), code);
        } catch (WxLoginGateway.WxLoginException e) {
            // code 无效 / 已被使用（如 40029 / 40163），对用户统一话术
            log.warn("code2Session rejected: appid={}, wxCode={}, msg={}",
                    app.getAppid(), e.getCode(), e.getMessage());
            throw new BizException(ResultCode.BIZ_ERROR, "登录凭证已失效，请重新进入小程序");
        } catch (Exception e) {
            log.error("code2Session failed: appid={}", app.getAppid(), e);
            throw new BizException(ResultCode.SYSTEM_ERROR, "网络开小差了，请稍后再试");
        }

        return TenantContext.supplyWithTenant(app.getMerchantId(), () -> doLogin(app, session, entry));
    }

    private LoginView doLogin(MerchantMiniapp app, WxLoginGateway.Session session, ShopEntryService.Entry entry) {
        if (session == null || session.openid() == null || session.openid().isBlank())
            throw new BizException(ResultCode.UNAUTHORIZED,"微信身份未核验成功");
        var prior = customerMapper.selectOne(new LambdaQueryWrapper<com.dining.saas.module.mini.entity.CustomerIdentity>()
                .eq(com.dining.saas.module.mini.entity.CustomerIdentity::getAppid,app.getAppid())
                .eq(com.dining.saas.module.mini.entity.CustomerIdentity::getOpenid,session.openid()));
        var c=customerIdentityService.identify(app,session);
        Member m=c.getMemberId()==null?null:memberMapper.selectById(c.getMemberId());
        var tokens=customerTokens(c);
        return new LoginView(tokens.token(),"customer",tokens.expiresIn(),tokens.refreshToken(),
                m==null?null:String.valueOf(m.getId()),prior==null,
                m==null?null:new MemberView(m.getNickname(),m.getAvatarUrl(),m.getLevel()==null?1:m.getLevel(),m.getPhoneEnc()!=null),
                String.valueOf(c.getId()),m==null?"GUEST":"MEMBER",String.valueOf(entry.merchantId()),entry.shopId(),entry.kind());
    }

    private RefreshView customerTokens(com.dining.saas.module.mini.entity.CustomerIdentity c) {
        String token=jwtUtil.generate(c.getId(),TokenType.CUSTOMER,c.getMerchantId(),false,Set.of(),false,
                0,c.getTokenVersion(),JwtUtil.Purpose.ACCESS,c.getAppid());
        String refresh=REFRESH_TOKEN_PREFIX+jwtUtil.generate(c.getId(),TokenType.CUSTOMER,c.getMerchantId(),false,Set.of(),false,
                refreshExpireMinutes,c.getTokenVersion(),JwtUtil.Purpose.REFRESH,c.getAppid());
        return new RefreshView(token,"customer",accessExpireMinutes*60,refresh);
    }

    /* ==================== M02 刷新 ==================== */

    /**
     * 刷新 token：滚动签发新 accessToken + 新 refreshToken。
     *
     * <p>刷新时<b>重查会员与商户状态</b>：冻结会员、停服商户在此被踢下线（2001）。
     *
     * <p>CR25-001：刷新凭证必须以 {@code pur=refresh} 用途签发（签名内区分，不靠 rt_ 前缀），
     * 且凭证内 token_version 必须与会员当前版本一致 —— 退出 / 冻结等任何 bump 之后，
     * 旧 refreshToken 换不出新 token。
     */
    public RefreshView refresh(String appIdHeader, String refreshToken) {
        if (appIdHeader == null || appIdHeader.isBlank() || refreshToken == null || refreshToken.isBlank()) {
            throw new BizException(ResultCode.PARAM_MISSING, "请重新登录");
        }
        if (!refreshToken.startsWith(REFRESH_TOKEN_PREFIX)) {
            throw unauthorized();
        }
        CurrentUser u;
        try {
            // toRefreshUser：只认用途为 REFRESH 的凭证 —— accessToken 拼上 rt_ 前缀也不行
            u = jwtUtil.toRefreshUser(jwtUtil.parse(refreshToken.substring(REFRESH_TOKEN_PREFIX.length())));
        } catch (Exception e) {
            throw unauthorized();
        }
        if ((u.getTokenType() != TokenType.MEMBER && u.getTokenType() != TokenType.CUSTOMER)
                || u.getMerchantId() == null) {
            // X-AppId 定位到的商户与凭证租户不一致：按失效处理，不给对端撞库的口子
            throw unauthorized();
        }

        return TenantContext.supplyWithTenant(u.getMerchantId(), () -> {
            MerchantMiniapp app = appIdResolver.requireAuthorizedByAppid(appIdHeader);
            if (u.getTokenType()==TokenType.CUSTOMER) {
                if (!app.getAppid().equals(u.getAppid())) throw unauthorized();
                Merchant merchant=merchantMapper.selectById(app.getMerchantId());
                if (merchant==null || !MerchantAccess.permitsOrdinaryIdentity(merchant.getStatus())) throw unauthorized();
                var c=customerIdentityService.validate(customerMapper.selectById(u.getUserId()),app.getAppid(),u.getTokenVersion());
                return customerTokens(c);
            }
            Member m = memberMapper.selectById(u.getUserId());
            if (m == null || (m.getStatus() != null && m.getStatus() == 0)) {
                throw unauthorized(); // 冻结会员：刷新边界踢下线
            }
            Merchant merchant = merchantMapper.selectById(app.getMerchantId());
            if (merchant == null || !MerchantAccess.permitsOrdinaryIdentity(merchant.getStatus())) {
                throw unauthorized(); // 商户停服：刷新边界踢下线
            }
            int ver = m.getTokenVersion() == null ? 0 : m.getTokenVersion();
            if (u.getTokenVersion() != ver) {
                // CR25-001：版本落后 = 已退出/被撤销，旧刷新凭证立即失效，
                // 也不能以数据库当前版本签发新 token 让已撤销凭证复活
                throw unauthorized();
            }

            String token = jwtUtil.generate(m.getId(), TokenType.MEMBER,
                    app.getMerchantId(), false, Set.of(), false, 0, ver);
            String rt = REFRESH_TOKEN_PREFIX + jwtUtil.generate(m.getId(), TokenType.MEMBER,
                    app.getMerchantId(), false, Set.of(), false, refreshExpireMinutes, ver,
                    JwtUtil.Purpose.REFRESH);
            return new RefreshView(token, TOKEN_TYPE_MEMBER, accessExpireMinutes * 60, rt);
        });
    }

    private BizException unauthorized() {
        return new BizException(ResultCode.UNAUTHORIZED, "登录已失效，请重新进入小程序");
    }

    /**
     * M02b 退出登录（R12）：bump 令牌版本，当前 accessToken / refreshToken 立即失效。
     */
    public void logout() {
        CurrentUser cu = com.dining.saas.security.UserContext.get();
        if (cu == null || cu.getUserId() == null) {
            return;
        }
        if (cu.getTokenType()==TokenType.CUSTOMER) tokenRevocation.revokeCustomer(cu.getUserId());
        else tokenRevocation.revokeMember(cu.getUserId());
        log.info("member logout: merchant={}, member={}", cu.getMerchantId(), cu.getUserId());
    }
}
