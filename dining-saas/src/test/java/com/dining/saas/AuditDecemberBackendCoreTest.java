package com.dining.saas;

import com.dining.saas.common.*;
import com.dining.saas.id.*;
import com.dining.saas.idempotent.*;
import com.dining.saas.idempotent.mapper.*;
import com.dining.saas.module.marketing.entity.*;
import com.dining.saas.module.marketing.mapper.*;
import com.dining.saas.module.marketing.service.*;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.account.mapper.*;
import com.dining.saas.module.member.entity.*;
import com.dining.saas.module.member.mapper.*;
import com.dining.saas.module.member.service.*;
import com.dining.saas.module.mini.service.*;
import com.dining.saas.module.mini.mapper.*;
import com.dining.saas.module.mini.gateway.*;
import com.dining.saas.module.pay.crypto.*;
import com.dining.saas.module.report.service.*;
import com.dining.saas.module.report.mapper.*;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Author logic checks only: mapper mocks do not establish SQL, HTTP, AOP transactions or tenant isolation. */
class AuditDecemberBackendCoreTest {
    static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    static final ObjectMapper JSON = new ObjectMapper();
    static final class Coupons {
        final CouponTemplateMapper templates = mock(CouponTemplateMapper.class);
        final CouponInstanceMapper instances = mock(CouponInstanceMapper.class);
        final CouponUseRecordMapper records = mock(CouponUseRecordMapper.class);
        final OrderMapper orders = mock(OrderMapper.class);
        final CouponTemplate template = new CouponTemplate();
        final CouponInstance instance = new CouponInstance();
        final ShopScopeResolver scopes = mock(ShopScopeResolver.class);
        final CouponService service;
        Coupons(Instant now) {
            template.setId(30L); template.setType(3); template.setName("兑换券"); template.setStatus(1);
            template.setFaceValue(500L); template.setExcludeCombo(0); template.setScopeType(1);
            instance.setCouponNo("A12"); instance.setTemplateId(30L); instance.setMemberId(7L); instance.setStatus(0);
            when(templates.selectById(30L)).thenReturn(template);
            when(instances.findByCouponNo("A12")).thenReturn(instance);
            when(instances.markUsed(eq("A12"),any(),any())).thenReturn(1);
            // Existing service-only examples assume authorized ALL; keep authorization outside their scope.
            when(scopes.requireWrite("table:operate")).thenReturn(new ShopScope(ShopScope.Mode.ALL,Set.of(),0));
            service = new CouponService(templates,instances,records,mock(CouponPackageMapper.class),
                    mock(MemberMapper.class),orders,mock(AdminOperationLogMapper.class),
                    mock(com.dining.saas.module.dish.mapper.DishMapper.class),
                    mock(com.dining.saas.module.dish.mapper.DishCategoryMapper.class),mock(IdGenerator.class),
                    JSON,Clock.fixed(now, SHANGHAI),scopes);
        }
        void noWrite() { verify(instances,never()).markUsed(any(),any(),any()); verifyNoInteractions(records); }
    }
    @Test
    void couponWriteDenialStopsBeforeReadingOrUpdatingCoupon() {
        Coupons c = new Coupons(Instant.EPOCH);
        when(c.scopes.requireWrite("table:operate")).thenThrow(new BizException(ResultCode.FORBIDDEN));
        BizException error = assertThrows(BizException.class,
                () -> c.service.verify(new CouponService.VerifyRequest("A12", null)));
        assertEquals(ResultCode.FORBIDDEN.getCode(), error.getCode());
        verifyNoInteractions(c.instances, c.templates, c.records, c.orders);
    }

    @Test
    void couponVerifyRequiresAllShopsEvenWhenActionIsGranted() {
        for (ShopScope scope : List.of(new ShopScope(ShopScope.Mode.SET, Set.of(1L), 1),
                new ShopScope(ShopScope.Mode.NONE, Set.of(), 1))) {
            Coupons c = new Coupons(Instant.EPOCH);
            when(c.scopes.requireWrite("table:operate")).thenReturn(scope);
            BizException error = assertThrows(BizException.class,
                    () -> c.service.verify(new CouponService.VerifyRequest("A12", null)));
            assertEquals(ResultCode.FORBIDDEN.getCode(), error.getCode());
            verifyNoInteractions(c.instances, c.templates, c.records, c.orders);
        }
    }

    @Test void verifyRequiresExistingExchangeTemplateBeforeAnyWrite() {
        for (int type : new int[]{1,2,0}) {
            Coupons c = new Coupons(Instant.parse("2026-12-01T04:00:00Z")); c.template.setType(type);
            BizException e=assertThrows(BizException.class,()->c.service.verify(new CouponService.VerifyRequest("A12",null)));
            assertEquals(3004,e.getCode()); c.noWrite();
        }
        Coupons missing = new Coupons(Instant.parse("2026-12-01T04:00:00Z"));
        when(missing.templates.selectById(30L)).thenReturn(null);
        assertEquals(3004,assertThrows(BizException.class,()->missing.service.verify(new CouponService.VerifyRequest("A12",null))).getCode());
        missing.noWrite();
        Coupons good = new Coupons(Instant.parse("2026-12-01T04:00:00Z"));
        assertEquals(1,good.service.verify(new CouponService.VerifyRequest("A12",null)).status());
        var capture=ArgumentCaptor.forClass(CouponUseRecord.class);verify(good.records).insert(capture.capture());
        assertEquals(0L,capture.getValue().getDiscountAmount()); verify(good.templates,times(1)).selectById(30L);
        when(good.instances.markUsed(eq("A12"),any(),any())).thenReturn(0);
        assertEquals(3004,assertThrows(BizException.class,()->good.service.verify(new CouponService.VerifyRequest("A12",null))).getCode());
        verify(good.records,times(1)).insert(any(CouponUseRecord.class));
    }
    static JsonNode cases() throws Exception {
        Path p=Path.of("dining-saas/test-support/overall-audit-20261201/tests/fixtures/coupon-cases.json");
        if(!Files.exists(p))p=Path.of("..").resolve(p);
        return JSON.readTree(p.toFile());
    }
    static LocalDateTime expiry(JsonNode n) {
        if(n.isNull())return null;
        String v=n.asText().replace(' ','T');
        if(v.endsWith("Z")||v.matches(".*[+-]\\d\\d:\\d\\d$"))return OffsetDateTime.parse(v).atZoneSameInstant(SHANGHAI).toLocalDateTime();
        return LocalDateTime.parse(v);
    }
    @Test void sharedExpiryCasesReachEvaluateVerifyAndMarkUsed() throws Exception {
        for(JsonNode x:cases().get("expiryCases")) {
            Instant now=OffsetDateTime.parse(x.get("now").asText()).toInstant();
            Coupons c=new Coupons(now); c.instance.setExpireAt(expiry(x.get("expireAt")));c.template.setType(2);
            var line=new CouponService.CouponLine(1L,10L,1000,null,1,false);
            assertEquals(!x.get("expired").asBoolean(),c.service.evaluate(7L,"A12",List.of(line)).usable(),x.get("id").asText());
            c.template.setType(3);
            if(x.get("expired").asBoolean()) {
                assertEquals(3004,assertThrows(BizException.class,()->c.service.verify(new CouponService.VerifyRequest("A12",null))).getCode());
                assertEquals(3004,assertThrows(BizException.class,()->c.service.markUsed("A12","O1",500)).getCode()); c.noWrite();
            } else {
                assertEquals(1,c.service.verify(new CouponService.VerifyRequest("A12",null)).status());
                c.service.markUsed("A12","O1",500);
            }
        }
    }
    @Test void sharedDiscountCasesReachActualEvaluator() throws Exception {
        for(JsonNode x:cases().get("discountCases")) {
            Coupons c=new Coupons(Instant.parse("2026-12-01T04:00:00Z"));
            c.template.setType(x.get("backendType").asInt());c.template.setFaceValue(x.get("faceValue").asLong());
            c.template.setMaxDiscount(x.get("maxDiscount").isNull()?null:x.get("maxDiscount").asLong());
            c.template.setThresholdAmount(x.get("thresholdAmount").asLong());c.template.setExcludeCombo(x.get("excludeCombo").asInt());
            c.template.setScopeType(x.get("scopeType").asInt());c.template.setScopeIdsJson(x.get("scopeIds").toString());
            List<CouponService.CouponLine> lines=new ArrayList<>();
            for(JsonNode l:x.get("lines"))lines.add(new CouponService.CouponLine(l.get("dishId").asLong(),l.get("categoryId").asLong(),l.get("unitPrice").asLong(),l.get("vipPrice").isNull()?null:l.get("vipPrice").asLong(),l.get("qty").asInt(),l.get("combo").asBoolean()));
            var result=c.service.evaluate(7L,"A12",lines);
            assertEquals(x.get("usable").asBoolean(),result.usable(),x.get("id").asText());
            assertEquals(x.get("discountAmount").asLong(),result.discountAmount(),x.get("id").asText());
        }
    }
    @Test void profileAndLevelsReadAuthoritativeGrowthIncludingZeroAndFallback() {
        var members=mock(MemberMapper.class);var growth=mock(MemberGrowthMapper.class);var config=mock(MemberLevelConfigMapper.class);
        Member m=new Member();m.setId(7L);m.setStatus(1);m.setLevel(1);when(members.selectById(7L)).thenReturn(m);
        MemberGrowth g=new MemberGrowth();g.setGrowthTotal(600);g.setGrowthValue(600);g.setLevel(2);when(growth.findByMember(7L)).thenReturn(g);
        var lv=new MemberLevelConfig();lv.setLevel(2);lv.setName("银卡");lv.setGrowthThreshold(500);when(config.activeList()).thenReturn(List.of(lv));
        var s=new MiniMemberService(members,growth,config,mock(StoredAccountMapper.class),mock(PointService.class),mock(MiniMemberStatsMapper.class),mock(SecretCipher.class),mock(WxLoginGateway.class),mock(MiniAppIdResolver.class));
        assertEquals(2,s.profile(7L).level().level());assertEquals("银卡",s.profile(7L).level().name());assertEquals(2,s.levels(7L).currentLevel());
        g.setLevel(0);assertEquals(0,s.profile(7L).level().level());assertNull(s.profile(7L).level().name());assertEquals(0,s.levels(7L).currentLevel());
        g.setLevel(null);assertEquals(1,s.profile(7L).level().level());assertEquals(1,s.levels(7L).currentLevel());
        when(growth.findByMember(7L)).thenReturn(null);assertEquals(1,s.profile(7L).level().level());assertEquals(0,s.profile(7L).growth().total());
        verify(members,never()).updateById(any(Member.class));
    }
    @Test void disabledShiftStopsServiceAndIdempotencyBeforeHistoricalResultLookup() throws Throwable {
        var shifts=mock(ShiftMapper.class);var logs=mock(AdminOperationLogMapper.class);
        var service=new ShiftService(shifts,mock(ReportAccess.class),logs,mock(IdGenerator.class));
        CurrentUser user=new CurrentUser();user.setUserId(9L);UserContext.set(user);
        try {assertEquals(3000,assertThrows(BizException.class,()->service.handover(new ShiftService.HandoverRequest(20L,null))).getCode());}
        finally {UserContext.clear();}
        verifyNoInteractions(shifts,logs);
        var auth=new AdminReplayAuthorization(null,null,null,null,null,JSON,null);
        var records=mock(IdempotentRecordMapper.class);var commits=mock(IdempotentCommitMapper.class);
        var aspect=new IdempotentAspect(records,commits,mock(IdGenerator.class),JSON,mock(org.springframework.transaction.PlatformTransactionManager.class),auth);
        var join=mock(org.aspectj.lang.ProceedingJoinPoint.class);
        var annotation=com.dining.saas.module.report.controller.AdminShiftController.class.getMethod("handover",ShiftService.HandoverRequest.class).getAnnotation(Idempotent.class);
        assertEquals(3000,assertThrows(BizException.class,()->aspect.around(join,annotation)).getCode());
        verifyNoInteractions(records,commits,join);
    }
}
