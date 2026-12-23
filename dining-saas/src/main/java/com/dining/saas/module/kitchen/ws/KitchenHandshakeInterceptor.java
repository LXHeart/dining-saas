package com.dining.saas.module.kitchen.ws;

import com.dining.saas.security.MerchantAccess;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.JwtUtil;
import com.dining.saas.security.TokenType;
import com.dining.saas.tenant.TenantContext;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * K08 握手鉴权 —— WebSocket 通道唯一的安全边界。
 *
 * <p>校验顺序与 {@code AuthInterceptor} 对 {@code /admin/**} 的语义一致：
 * <ol>
 *   <li>token 缺失 / 过期 / 篡改 → <b>HTTP 401，拒绝升级</b>，绝不进入消息循环；</li>
 *   <li>token_type 必须是 ADMIN（impersonate 临时凭证与 AuthInterceptor 同口径放行）——
 *       三套账号体系共用一把签名密钥，会员拿自己的 token 也能通过签名校验，
 *       不验类型就是越权口子；</li>
 *   <li>merchant_id 必须存在（平台账号的 token 没有 mid）；</li>
 *   <li><b>CR25-005（R12 同口径）</b>：回查账号实时状态、令牌版本与商户状态 ——
 *       停用账号 / 退出登录 / 改角色 / 改密 / 商户停服后，签名仍合法的旧 JWT 一律 401。
 *       WS 升级请求不经过 MVC 的 {@code AuthInterceptor}，这一步只能在这里做；</li>
 *   <li>必须持有 {@code kitchen:view} 权限点 → 否则 HTTP 403。</li>
 * </ol>
 *
 * <p>握手参数（清单 K08）：{@code token}（query 优先，兼容 Authorization: Bearer 头）、
 * {@code traceId}（每条推送回带，问题上报凭据）、{@code shopId}（可选，只订阅该门店）。
 *
 * <p>握手通过后把身份与 token 到期时间写进会话属性，{@link KitchenWsRegistry} 在每次投递前
 * 以及定时清扫时用 {@link #verifyLive(CurrentUser)} 复查同一组条件 —— 已连接的会话不能靠
 * 「握手时合法」吃到 token 自然过期。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KitchenHandshakeInterceptor implements HandshakeInterceptor {

    private final JwtUtil jwtUtil;
    private final AdminUserMapper adminUserMapper;
    private final MerchantMapper merchantMapper;
    private final com.dining.saas.security.ShopScopeResolver scopes;
    private final com.dining.saas.module.merchant.mapper.ShopMapper shops;

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String token = resolveToken(request);
        if (token == null) {
            return reject(response, HttpStatus.UNAUTHORIZED, "未登录或登录已失效");
        }

        CurrentUser user;
        Date expiresAt;
        try {
            Claims claims = jwtUtil.parse(token);
            user = jwtUtil.toCurrentUser(claims);
            expiresAt = claims.getExpiration();
        } catch (JwtException | IllegalArgumentException e) {
            log.warn("kds ws handshake rejected: bad token, path={}", request.getURI().getPath());
            return reject(response, HttpStatus.UNAUTHORIZED, "未登录或登录已失效");
        }

        // 凭证类型 / 商户归属 / 账号状态 / 令牌版本 / 商户状态 —— 与投递复查共用同一套判定
        try {
            verifyLive(user);
        } catch (BizException e) {
            log.warn("kds ws handshake rejected: userId={}, type={}, msg={}",
                    user.getUserId(), user.getTokenType(), e.getMessage());
            return reject(response,e.getCode()==ResultCode.FORBIDDEN.getCode()?HttpStatus.FORBIDDEN:HttpStatus.UNAUTHORIZED,e.getMessage());
        }

        if (!user.hasPermission("kitchen:view")) {
            log.warn("kds ws handshake forbidden: userId={}, need=kitchen:view", user.getUserId());
            return reject(response, HttpStatus.FORBIDDEN, "没有该操作权限：kitchen:view");
        }

        Map<String, String> query = queryParams(request);

        // A requested subscription must belong to both the current tenant and the authoritative scope.
        Long shopId = null;
        String shopParam = query.get("shopId");
        if (shopParam != null && !shopParam.isBlank()) {
            try {
                shopId = Long.valueOf(shopParam);
            } catch (NumberFormatException e) {
                return reject(response, HttpStatus.BAD_REQUEST, "参数错误：shopId");
            }
        }

        if(shopId!=null) {
            Long selected=shopId;
            if(!user.getShopScope().allows(selected) || TenantContext.supplyWithTenant(user.getMerchantId(),()->shops.selectById(selected))==null)
                return reject(response,HttpStatus.FORBIDDEN,"无权订阅此门店");
        }

        // traceId 没传就服务端生成（与 TraceIdFilter 对 HTTP 的兜底口径一致）
        String traceId = query.get("traceId");
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }

        attributes.put(KitchenWsRegistry.ATTR_USER, user);
        attributes.put(KitchenWsRegistry.ATTR_MERCHANT_ID, user.getMerchantId());
        attributes.put(KitchenWsRegistry.ATTR_SHOP_ID, shopId);
        attributes.put(KitchenWsRegistry.ATTR_TRACE_ID, traceId);
        // 没有 exp 的 token 按「握手时刻即到期」处理：parse 阶段放行的是签名，到期必须有据可查
        attributes.put(KitchenWsRegistry.ATTR_TOKEN_EXPIRES_AT,
                expiresAt == null ? System.currentTimeMillis() : expiresAt.getTime());
        log.info("kds ws connected: userId={}, merchantId={}, shopId={}, traceId={}",
                user.getUserId(), user.getMerchantId(), shopId, traceId);
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // 握手失败的原因已经在 beforeHandshake 里记录，这里无需处理
    }

    /**
     * 后厨通道的身份实时校验（握手与已连接会话共用）。
     *
     * <p>判定与 {@code AuthInterceptor#verifyTokenState} 对 ADMIN 凭证的口径完全一致：
     * <ol>
     *   <li>凭证类型必须是 ADMIN / ADMIN_IMPERSONATE，且带 merchant_id；</li>
     *   <li>admin_user 存在且 status=1（停用 / 删除即失效）；</li>
     *   <li>token_version 与账号当前值一致（退出、改密、改角色、商户停服都会 bump）；</li>
     *   <li>所属商户 status=1/3（安全停用、待开通及未知状态不能连后厨）。</li>
     * </ol>
     * 账号表是租户表，这里显式按凭证里的 merchant_id 绑定租户上下文再查（WS 握手与投递线程
     * 都没有 MVC 拦截器帮忙设租户）；查询都是主键点查。
     *
     * @throws BizException 任一条件不满足（code=UNAUTHORIZED，msg 为面向用户的原因）
     */
    public void verifyLive(CurrentUser user) {
        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        // ⚠️ 关键：只认商户后台凭证（impersonate 临时凭证与 AuthInterceptor 同口径）
        if (user.getTokenType() != TokenType.ADMIN && user.getTokenType() != TokenType.ADMIN_IMPERSONATE) {
            throw new BizException(ResultCode.TOKEN_TYPE_MISMATCH, "凭证类型与接口不匹配");
        }
        // 商户归属：没有 merchant_id 的凭证（理论上到不了这里，防御性再挡一次）
        Long merchantId = user.getMerchantId();
        if (merchantId == null || user.getUserId() == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }

        AdminUser account = TenantContext.supplyWithTenant(merchantId,
                () -> adminUserMapper.selectById(user.getUserId()));
        if (account == null || !Integer.valueOf(1).equals(account.getStatus())) {
            throw new BizException(ResultCode.UNAUTHORIZED, "账号已停用，请重新登录");
        }
        int currentVersion = account.getTokenVersion() == null ? 0 : account.getTokenVersion();
        if (user.getTokenVersion() != currentVersion) {
            // 版本落后 = 已被停用/改密/降权/退出，旧凭证必须立即失效
            throw new BizException(ResultCode.UNAUTHORIZED, "凭证已失效，请重新登录");
        }

        TenantContext.supplyWithTenant(merchantId,()->scopes.attach(user,account));
        if(!user.hasPermission("kitchen:view")) throw new BizException(ResultCode.FORBIDDEN,"没有该操作权限：kitchen:view");
        if(user.getShopScope().mode()==com.dining.saas.security.ShopScope.Mode.NONE)
            throw new BizException(ResultCode.FORBIDDEN,"当前账号尚未分配可访问的门店");

        // merchant 是租户根表（白名单，不加租户条件）
        Merchant merchant = merchantMapper.selectById(merchantId);
        if (merchant == null || !MerchantAccess.permitsOrdinaryIdentity(merchant.getStatus())) {
            throw new BizException(ResultCode.UNAUTHORIZED, "商户已停服，请重新登录");
        }
    }

    /** query 里的 token 优先（浏览器 WS 客户端发不了自定义头），兼容 Authorization: Bearer */
    private String resolveToken(ServerHttpRequest request) {
        String token = queryParams(request).get("token");
        if (token != null && !token.isBlank()) {
            return token;
        }
        String header = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring(7);
        }
        return null;
    }

    private Map<String, String> queryParams(ServerHttpRequest request) {
        Map<String, String> single = new HashMap<>();
        UriComponentsBuilder.fromUri(request.getURI()).build()
                .getQueryParams()
                .forEach((name, values) -> {
                    List<String> v = values == null ? List.of() : values;
                    if (!v.isEmpty()) {
                        single.put(name, v.get(0));
                    }
                });
        return single;
    }

    private boolean reject(ServerHttpResponse response, HttpStatus status, String msg) {
        response.setStatusCode(status);
        log.info("kds ws handshake rejected: status={}, msg={}", status.value(), msg);
        return false;
    }
}
