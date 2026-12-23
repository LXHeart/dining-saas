package com.dining.saas.module.order.service;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.module.mini.service.MiniAppIdResolver;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Stateless, versioned quotation commitment. No business expiry and no generated/default key. */
@Component
public final class OrderQuoteProof {
    private static final ObjectMapper CANONICAL = new ObjectMapper();
    private final String configuredKey;
    private final MemberMapper members;
    private final MiniAppIdResolver apps;

    public OrderQuoteProof(@Value("${dining.order.quote-signing-key:}") String configuredKey,
                           MemberMapper members, MiniAppIdResolver apps) {
        this.configuredKey = configuredKey;
        this.members = members;
        this.apps = apps;
    }

    record Context(String tenantId, String appId, String principalKind, String principalId,
                   String memberId, String sessionNo, String sessionId, String shopId, String tableId) { }
    record Verified(String memberId, String quoteHash) { }
    public record QuoteItem(String dishId, String skuId, List<String> specIds, int qty,
                            String dishName, String specText, long unitOriginAmount, Long unitMemberAmount) {
        List<Object> material() { return array(dishId, skuId, specIds, qty, dishName, specText,
                unitOriginAmount, unitMemberAmount); }
    }
    public record Quote(int version, String requestId, String proof, List<QuoteItem> items) { }
    public record Affected(String type, String id) { }
    public record Rejected(String kind, int version, boolean terminal, String outcome,
                           String requestId, String quoteProof, String reason, List<Affected> affected) {
        static Rejected of(String key, String proof, String reason, List<Affected> affected) {
            return new Rejected("ORDER_QUOTE_REJECTED", 1, true, "NOT_ACCEPTED", key, proof, reason,
                    List.copyOf(affected));
        }
    }

    Context context(OrderService.CreateRequest req, Long sessionId, Long shopId, Long tableId) {
        var u = UserContext.get();
        Long tenant = TenantContext.peekTenantId();
        if (u == null || u.getUserId() == null || tenant == null
                || !Objects.equals(tenant, u.getMerchantId())
                || (u.getTokenType() != TokenType.CUSTOMER && u.getTokenType() != TokenType.MEMBER))
            throw new BizException(ResultCode.UNAUTHORIZED);
        String appId = u.getAppid();
        if (u.getTokenType() == TokenType.MEMBER) {
            var member = members.selectById(u.getUserId());
            if (member == null || Integer.valueOf(0).equals(member.getStatus()))
                throw new BizException(ResultCode.UNAUTHORIZED);
            appId = member.getIdentityAppid();
        }
        if (appId == null || appId.isBlank()) throw new BizException(3013, "报价的应用身份暂不可用");
        var app = apps.requireAuthorizedByAppid(appId);
        if (!Objects.equals(tenant, app.getMerchantId()) || !appId.equals(app.getAppid()))
            throw new BizException(ResultCode.FORBIDDEN);
        if (req.sessionNo() == null || req.sessionNo().isBlank()) throw invalid();
        return new Context(id(tenant), appId, u.getTokenType().name(), id(u.getUserId()),
                nullableId(UserContext.optionalMemberId()), req.sessionNo(), id(sessionId), id(shopId), id(tableId));
    }

    void requireAvailable() { key(); }

    static void requireKey(String key) {
        if (key == null || key.isBlank() || key.length() > 64) throw invalid();
    }

    String sign(Context c, String key, String selectionHash, String quoteHash) {
        requireKey(key);
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(canonical(payload(c, key, selectionHash, quoteHash)));
        String body = "q1." + payload;
        String proof = body + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(mac(body));
        if (proof.length() > 4096) throw new BizException(3013, "报价凭证暂不可用");
        return proof;
    }

    Verified verify(String proof, Context c, String key, String selectionHash) {
        requireKey(key);
        if (proof == null || proof.length() > 4096 || !proof.matches("q1\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]{43}"))
            throw invalid();
        String[] parts = proof.split("\\.");
        byte[] payloadBytes;
        byte[] signature;
        try {
            payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
            signature = Base64.getUrlDecoder().decode(parts[2]);
            if (!Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes).equals(parts[1])
                    || !Base64.getUrlEncoder().withoutPadding().encodeToString(signature).equals(parts[2])) throw invalid();
        } catch (IllegalArgumentException e) { throw invalid(); }
        if (!MessageDigest.isEqual(mac("q1." + parts[1]), signature)) throw invalid();
        try {
            JsonNode p = CANONICAL.readTree(payloadBytes);
            if (!p.isArray() || p.size() != 14 || !p.get(1).isIntegralNumber() || p.get(1).intValue() != 1)
                throw invalid();
            String[] expected = {"mini-order-quote", null, c.tenantId(), c.appId(), c.principalKind(),
                    c.principalId(), null, c.sessionNo(), c.sessionId(), c.shopId(), c.tableId(), key, selectionHash};
            for (int i = 0; i < expected.length; i++) {
                if (i == 1 || i == 6) continue;
                if (!p.get(i).isTextual() || !expected[i].equals(p.get(i).textValue())) throw invalid();
            }
            if ((!p.get(6).isNull() && (!p.get(6).isTextual() || !p.get(6).textValue().matches("[1-9][0-9]*")))
                    || !p.get(13).isTextual() || !p.get(13).textValue().matches("[0-9a-f]{64}")) throw invalid();
            return new Verified(p.get(6).isNull() ? null : p.get(6).textValue(), p.get(13).textValue());
        } catch (BizException e) { throw e; }
        catch (Exception e) { throw invalid(); }
    }

    static String selectionHash(OrderService.CreateRequest req, List<OrderService.Line> normalized) {
        var rows = normalized.stream().map(l -> array(id(l.dishId()), nullableId(l.skuId()),
                l.specIds().stream().map(OrderQuoteProof::id).toList(), l.qty())).toList();
        return hash(array(req.sessionNo(), rows, req.usePoint(), req.useStored(), coupon(req.couponNo())));
    }

    static List<OrderService.Line> normalize(List<OrderService.Line> items) {
        if (items == null || items.isEmpty()) throw new BizException(ResultCode.PARAM_MISSING, "缺少必填参数：items");
        Map<String, OrderService.Line> merged = new TreeMap<>();
        for (var l : items) {
            if (l == null || l.qty() == null || l.qty() <= 0) throw invalid();
            id(l.dishId());
            if (l.skuId() != null) id(l.skuId());
            List<Long> specs = l.specIds() == null ? List.of() : l.specIds().stream()
                    .peek(OrderQuoteProof::id).distinct().sorted(Comparator.comparing(String::valueOf)).toList();
            String row = json(array(id(l.dishId()), nullableId(l.skuId()), specs.stream().map(OrderQuoteProof::id).toList()));
            var previous = merged.get(row);
            int qty;
            try { qty = Math.addExact(previous == null ? 0 : previous.qty(), l.qty()); }
            catch (ArithmeticException e) { throw invalid(); }
            merged.put(row, new OrderService.Line(l.dishId(), l.skuId(), specs, qty));
        }
        return merged.values().stream().sorted(Comparator.comparing((OrderService.Line l) -> id(l.dishId()))
                .thenComparing(l -> l.skuId() == null ? "" : id(l.skuId()))
                .thenComparing(l -> json(l.specIds().stream().map(OrderQuoteProof::id).toList()))).toList();
    }

    static String coupon(String no) { return no == null || no.isBlank() ? null : no; }
    static String id(Long id) { if (id == null || id <= 0) throw invalid(); return id.toString(); }
    static String nullableId(Long id) { return id == null ? null : id(id); }
    static List<Object> array(Object... values) { return Arrays.asList(values); }
    static String json(Object value) { return new String(canonical(value), StandardCharsets.UTF_8); }
    static String hash(Object value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical(value))); }
        catch (Exception e) { throw new IllegalStateException("Quotation digest unavailable", e); }
    }
    private static byte[] canonical(Object value) {
        try { return CANONICAL.writeValueAsBytes(value); }
        catch (Exception e) { throw new IllegalStateException("Quotation encoding unavailable", e); }
    }
    private List<Object> payload(Context c, String key, String selection, String quote) {
        return array("mini-order-quote", 1, c.tenantId(), c.appId(), c.principalKind(), c.principalId(),
                c.memberId(), c.sessionNo(), c.sessionId(), c.shopId(), c.tableId(), key, selection, quote);
    }
    private byte[] key() {
        try {
            byte[] key = Base64.getDecoder().decode(configuredKey == null ? "" : configuredKey);
            if (key.length < 32) throw new IllegalArgumentException();
            return key;
        } catch (IllegalArgumentException e) { throw new BizException(3013, "报价签名服务暂不可用"); }
    }
    private byte[] mac(String body) {
        byte[] key = key();
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) { throw new IllegalStateException("Quotation signature unavailable", e); }
        finally { Arrays.fill(key, (byte) 0); }
    }
    private static BizException invalid() { return new BizException(ResultCode.PARAM_ERROR, "报价凭证或结算参数无效，请核对原申请"); }
}
