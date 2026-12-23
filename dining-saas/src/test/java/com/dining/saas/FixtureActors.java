package com.dining.saas;

import com.dining.saas.module.order.service.RefundService;
import com.dining.saas.module.kitchen.service.KitchenService;
import com.dining.saas.module.pay.service.PaymentService;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Legitimate identities for historical direct-service fixtures; no production security bypass. */
final class FixtureActors {
    private FixtureActors() {}

    static void admin(JdbcTemplate jdbc,Long tenant,long id) {
        jdbc.update("INSERT IGNORE INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,?,'fixture-password-not-used',1,1,'ALL')",id,tenant,"qa-service-"+id);
        if(!Objects.equals(tenant,jdbc.queryForObject("SELECT merchant_id FROM admin_user WHERE id=?",Long.class,id))) throw new AssertionError("Fixture actor collision");
        CurrentUser u=new CurrentUser();u.setUserId(id);u.setMerchantId(tenant);u.setTokenType(TokenType.ADMIN);u.setSuperAdmin(true);
        u.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,id));
        u.setPermissions(Set.of("account:manage", "order:refund", "kitchen:view"));
        u.setShopScope(new com.dining.saas.security.ShopScope(com.dining.saas.security.ShopScope.Mode.ALL, Set.of(), 0));
        TenantContext.setTenantId(tenant);UserContext.set(u);
    }
    /** Local rotation fixture; real service, encrypted DB credentials and unchanged original callback key. */
    static void rotatePaymentConfigTwice(JdbcTemplate jdbc, com.dining.saas.module.pay.service.MerchantPayConfigService service,
                                         String appid,String mchId) throws Exception {
        Long tenant=TenantContext.getTenantId();CurrentUser before=UserContext.get();
        long actor=8_800_000_000_000L+tenant;admin(jdbc,tenant,actor);
        String password="Rotation-local-2026!";
        jdbc.update("UPDATE admin_user SET password_hash=? WHERE id=?",new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(password),actor);
        jdbc.update("UPDATE merchant_pay_config SET version=1,active_version=1 WHERE merchant_id=? AND version=0 AND status=1",tenant);
        var generator=java.security.KeyPairGenerator.getInstance("RSA");generator.initialize(2048);
        String pem="-----BEGIN PRIVATE KEY-----\n"+java.util.Base64.getMimeEncoder(64,new byte[]{10}).encodeToString(generator.generateKeyPair().getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----";
        try {
            for(int i=1;i<=2;i++){
                String key=i==1?"1123456789abcdef0123456789abcdef":"2123456789abcdef0123456789abcdef";
                var result=service.saveConfig(new com.dining.saas.module.pay.service.MerchantPayConfigService.SaveRequest(appid,mchId,key,pem,"ROTATED"+i,password,"rotation"+i,service.getConfig().version()));
                if(!"SUCCEEDED".equals(result.operation().state()))throw new AssertionError("Real rotation service failed: "+result.operation());
            }
        } finally {restore(before);}
    }

    static <T> T withAdmin(JdbcTemplate jdbc,java.util.function.Supplier<T> action) {
        CurrentUser before=UserContext.get();admin(jdbc,TenantContext.getTenantId(),8_900_000_000_000L+TenantContext.getTenantId());
        try{return action.get();}finally{restore(before);}
    }

    static void asAdmin(JdbcTemplate jdbc, Runnable action) {
        withAdmin(jdbc, () -> { action.run(); return null; });
    }

    static com.dining.saas.security.ReportScope reportScope(Long tenant, Long shop) {
        return new com.dining.saas.security.ReportScope(tenant,
                new com.dining.saas.security.ShopScope(shop == null ? com.dining.saas.security.ShopScope.Mode.ALL : com.dining.saas.security.ShopScope.Mode.SET,
                        shop == null ? Set.of() : Set.of(shop), 0), null, 0, TokenType.ADMIN);
    }

    static void bindMember(JdbcTemplate jdbc,Long tenant,String sessionNo,Long member) {
        Long session=jdbc.queryForObject("SELECT id FROM dining_session WHERE merchant_id=? AND session_no=?",Long.class,tenant,sessionNo);
        jdbc.update("INSERT INTO dining_session_participant(id,merchant_id,session_id,principal_type,principal_id) VALUES(?,?,?,'MEMBER',?)",
                java.util.UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE,tenant,session,member);
    }

    static PaymentService.PrepayResult prepay(JdbcTemplate jdbc, PaymentService service, String orderNo) {
        Long tenant = Objects.requireNonNull(TenantContext.getTenantId());
        Long member = jdbc.queryForObject("SELECT member_id FROM `order` WHERE merchant_id=? AND order_no=?", Long.class, tenant, orderNo);
        Objects.requireNonNull(member, "A member-owned payment fixture is required");
        CurrentUser before = UserContext.get();
        CurrentUser actor = new CurrentUser();
        actor.setUserId(member); actor.setMerchantId(tenant); actor.setTokenType(TokenType.MEMBER);
        actor.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM member WHERE id=? AND merchant_id=?",Integer.class,member,tenant));
        UserContext.set(actor);
        try { return service.prepay(orderNo); }
        finally { restore(before); }
    }

    static RefundService.RefundResult apply(JdbcTemplate jdbc, RefundService service, RefundService.RefundRequest request) {
        return apply(jdbc, service, request, "qa-service-" + UUID.randomUUID());
    }

    static RefundService.RefundResult apply(JdbcTemplate jdbc, RefundService service, RefundService.RefundRequest request, String key) {
        CurrentUser before = UserContext.get();
        refundAdmin(jdbc);
        try { return service.apply(request, key); }
        finally { restore(before); }
    }

    static void refundAdmin(JdbcTemplate jdbc) {
        long tenant = Objects.requireNonNull(TenantContext.getTenantId());
        CurrentUser before = UserContext.get();
        long adminId = before != null && before.getTokenType() == TokenType.ADMIN
                && Objects.equals(before.getMerchantId(), tenant) && before.getUserId() != null
                ? before.getUserId() : 8_900_000_000_000L + tenant;
        jdbc.update("INSERT IGNORE INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(?,?,'qa-service-refund','fixture-password-not-used',1,1,'ALL')", adminId, tenant);
        CurrentUser actor = new CurrentUser();
        actor.setUserId(adminId); actor.setMerchantId(tenant); actor.setTokenType(TokenType.ADMIN);
        actor.setTokenVersion(jdbc.queryForObject("SELECT token_version FROM admin_user WHERE id=?",Integer.class,adminId));
        actor.setSuperAdmin(true); actor.setPermissions(Set.of("order:refund", "kitchen:view"));
        UserContext.set(actor);
    }

    /** Explicit QUERY success fixture for assertions about completed financial effects. APPLY stays pending. */
    static RefundService.RefundResult applyAndConfirmSuccess(JdbcTemplate jdbc, RefundService service,
            RefundService.RefundRequest request) {
        CurrentUser before = UserContext.get();
        refundAdmin(jdbc);
        try {
            var accepted = service.apply(request, "qa-confirmed-" + UUID.randomUUID());
            org.junit.jupiter.api.Assertions.assertEquals(0, accepted.status(), "External APPLY is only acceptance");
            org.junit.jupiter.api.Assertions.assertEquals(1,
                    service.observeChannel(accepted.refundNo(), FixtureRefunds.order(jdbc, accepted.refundNo(), "SUCCESS")).processStatus());
            var completed = service.getPlan(accepted.refundNo());
            org.junit.jupiter.api.Assertions.assertEquals("COMPLETED", completed.executionPhase());
            org.junit.jupiter.api.Assertions.assertNotNull(completed.result());
            return completed.result();
        } finally { restore(before); }
    }

    static KitchenService.RefundItemResult refundKitchen(JdbcTemplate jdbc, KitchenService kitchen,
            RefundService refunds, Long itemId, Integer qty, String reason) {
        CurrentUser before = UserContext.get();
        refundAdmin(jdbc);
        try {
            var plan = kitchen.refundItem(itemId, qty, reason, "qa-kitchen-" + UUID.randomUUID());
            if (plan.cashAmount() != 0) throw new AssertionError("Historical kitchen fixture must be cash-free");
            var completed = refunds.confirmPlan(plan.refundNo(), plan.planVersion(), 0L, false);
            if (!"COMPLETED".equals(completed.executionPhase())) throw new AssertionError("Kitchen plan did not complete");
            return new KitchenService.RefundItemResult(completed.refundNo(), completed.refundAmount(), completed.touchedItemIds());
        } finally { restore(before); }
    }

    static void cleanup(JdbcTemplate jdbc, Long tenant) {
        if (tenant != null) jdbc.update("DELETE FROM admin_user WHERE merchant_id=? AND username LIKE 'qa-service-%'", tenant);
    }

    private static void restore(CurrentUser before) {
        if (before == null) UserContext.clear(); else UserContext.set(before);
    }
}
