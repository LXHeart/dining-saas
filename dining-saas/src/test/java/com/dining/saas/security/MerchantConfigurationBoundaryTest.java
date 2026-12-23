package com.dining.saas.security;

import com.dining.saas.common.*;
import com.dining.saas.config.FillMetaObjectHandler;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.marketing.controller.*;
import com.dining.saas.module.marketing.entity.*;
import com.dining.saas.module.marketing.mapper.*;
import com.dining.saas.module.marketing.service.*;
import com.dining.saas.module.dish.mapper.DishCategoryMapper;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.platform.controller.PlatformMerchantController;
import com.dining.saas.module.platform.service.*;
import com.dining.saas.module.stored.controller.AdminStoredPlanController;
import com.dining.saas.module.stored.entity.StoredRechargePlan;
import com.dining.saas.module.stored.mapper.StoredRechargePlanMapper;
import com.dining.saas.module.stored.service.StoredValueService;
import com.dining.saas.tenant.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.*;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/** Author service and MVC-binding checks only. Mapper doubles do not prove MySQL isolation or live authentication. */
class MerchantConfigurationBoundaryTest {
    private static final long A = 101, B = 202, ID = 909;
    @Mock CouponTemplateMapper templates;
    @Mock com.dining.saas.module.account.mapper.AdminOperationLogMapper operationLogMapper;
    @Mock DishMapper dishes;
    @Mock DishCategoryMapper dishCategories;
    @Mock CouponPackageMapper packages;
    @Mock PaidCardProductMapper products;
    @Mock StoredRechargePlanMapper plans;
    @Mock IdGenerator ids;
    @Spy ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    @InjectMocks CouponService coupons;
    @InjectMocks PaidCardService cards;
    @InjectMocks StoredValueService stored;
    @Mock MerchantMapper merchants;
    @Mock PlatformLogService platformLogs;
    @Mock PlatformActionAccess platformAccess;
    @InjectMocks PlatformMerchantService platform;
    AutoCloseable mocks;
    MockMvc mvc;

    enum Kind {
        TEMPLATE("/admin/coupon/template", "{\"name\":\"coupon\",\"type\":2,\"faceValue\":100,\"thresholdAmount\":0,\"scopeType\":1,\"validType\":2,\"validDays\":7,\"totalQuantity\":100}"),
        PACKAGE("/admin/coupon/package", "{\"name\":\"package\",\"itemsJson\":\"[{\\\"template_id\\\":3,\\\"qty\\\":1}]\"}"),
        CARD("/admin/paidcard/product", "{\"name\":\"card\",\"priceAmount\":100,\"benefitsJson\":\"{\\\"discount_percent\\\":95}\"}"),
        PLAN("/admin/stored/plan", "{\"name\":\"plan\",\"rechargeAmount\":100,\"giftAmount\":0}");
        final String url, body;
        Kind(String url, String body) { this.url = url; this.body = body; }
    }

    @BeforeEach void setup() {
        mocks = MockitoAnnotations.openMocks(this);
        when(ids.nextId()).thenReturn(ID);
        login();
        mvc = MockMvcBuilders.standaloneSetup(new AdminCouponController(coupons),
                new AdminPaidCardController(cards), new AdminStoredPlanController(stored))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }
    @AfterEach void cleanup() throws Exception { UserContext.clear(); TenantContext.clear(); mocks.close(); }

    void login() {
        CurrentUser u = new CurrentUser();
        u.setUserId(11L); u.setMerchantId(A); u.setTokenType(TokenType.ADMIN);
        u.setPermissions(Set.of("account:manage")); u.setShopScope(new ShopScope(ShopScope.Mode.ALL, Set.of(), 1));
        UserContext.set(u); TenantContext.setTenantId(A); TenantContext.setSkip(false);
    }
    BaseEntity request(Kind kind) throws Exception {
        return switch (kind) {
            case TEMPLATE -> json.readValue(kind.body, CouponTemplate.class);
            case PACKAGE -> json.readValue(kind.body, CouponPackage.class);
            case CARD -> json.readValue(kind.body, PaidCardProduct.class);
            case PLAN -> json.readValue(kind.body, StoredRechargePlan.class);
        };
    }
    Long create(Kind kind, BaseEntity request) {
        return switch (kind) {
            case TEMPLATE -> coupons.createTemplate((CouponTemplate)request);
            case PACKAGE -> coupons.createPackage((CouponPackage)request);
            case CARD -> cards.createProduct((PaidCardProduct)request);
            case PLAN -> stored.createPlan((StoredRechargePlan)request);
        };
    }
    void update(Kind kind, BaseEntity request) {
        switch (kind) {
            case TEMPLATE -> coupons.updateTemplate(ID, (CouponTemplate)request);
            case CARD -> cards.updateProduct(ID, (PaidCardProduct)request);
            case PLAN -> stored.updatePlan(ID, (StoredRechargePlan)request);
            default -> throw new AssertionError("No package update route exists");
        }
    }
    BaseEntity capturedCreate(Kind kind) {
        return switch (kind) {
            case TEMPLATE -> { var c = ArgumentCaptor.forClass(CouponTemplate.class); verify(templates).insert(c.capture()); yield c.getValue(); }
            case PACKAGE -> { var c = ArgumentCaptor.forClass(CouponPackage.class); verify(packages).insert(c.capture()); yield c.getValue(); }
            case CARD -> { var c = ArgumentCaptor.forClass(PaidCardProduct.class); verify(products).insert(c.capture()); yield c.getValue(); }
            case PLAN -> { var c = ArgumentCaptor.forClass(StoredRechargePlan.class); verify(plans).insert(c.capture()); yield c.getValue(); }
        };
    }
    BaseEntity capturedUpdate(Kind kind) {
        return switch (kind) {
            case TEMPLATE -> { var c = ArgumentCaptor.forClass(CouponTemplate.class); verify(templates).updateById(c.capture()); yield c.getValue(); }
            case CARD -> { var c = ArgumentCaptor.forClass(PaidCardProduct.class); verify(products).updateById(c.capture()); yield c.getValue(); }
            case PLAN -> { var c = ArgumentCaptor.forClass(StoredRechargePlan.class); verify(plans).updateById(c.capture()); yield c.getValue(); }
            default -> throw new AssertionError();
        };
    }
    void existing(Kind kind, long tenant) throws Exception {
        BaseEntity entity = request(kind); entity.setId(ID); entity.setMerchantId(tenant);
        switch (kind) {
            case TEMPLATE -> { ((CouponTemplate)entity).setIssuedQuantity(0); when(templates.lockById(ID)).thenReturn((CouponTemplate)entity); when(templates.clearUnusedTerms(eq(ID),eq(tenant),any(),any(),any(),anyBoolean())).thenReturn(1); }
            case CARD -> when(products.selectById(ID)).thenReturn((PaidCardProduct)entity);
            case PLAN -> when(plans.selectById(ID)).thenReturn((StoredRechargePlan)entity);
            default -> throw new AssertionError();
        }
    }
    void noMapperAccess() { verifyNoInteractions(templates, packages, products, plans); }

    @ParameterizedTest @EnumSource(Kind.class)
    void validControllerCreatesUnderAuthenticatedMerchant(Kind kind) throws Exception {
        mvc.perform(post(kind.url).contentType(MediaType.APPLICATION_JSON).content(kind.body))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data").value(ID));
        BaseEntity saved = capturedCreate(kind);
        assertEquals(A, saved.getMerchantId()); assertEquals(ID, saved.getId());
        assertNull(saved.getCreatedAt()); assertNull(saved.getUpdatedAt());
        switch(kind) {
            case TEMPLATE -> { assertEquals(0, ((CouponTemplate)saved).getIssuedQuantity()); assertEquals(1, ((CouponTemplate)saved).getStatus()); }
            case PACKAGE -> assertEquals(1, ((CouponPackage)saved).getStatus());
            case CARD -> assertEquals(0, ((PaidCardProduct)saved).getStatus());
            case PLAN -> { assertEquals(1, ((StoredRechargePlan)saved).getStatus()); assertEquals(0L, ((StoredRechargePlan)saved).getGiftAmount()); }
        }
    }

    @ParameterizedTest @EnumSource(Kind.class)
    void mvcRejectsSystemAndUnknownFieldsBeforeService(Kind kind) throws Exception {
        for (String field : List.of("merchantId", "id", "createdAt", "updatedAt", "issuedQuantity", "unexpected")) {
            String body = kind.body.substring(0,kind.body.length()-1) + ",\"" + field + "\":202}";
            mvc.perform(post(kind.url).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(jsonPath("$.code").value(1000));
            if (kind != Kind.PACKAGE) {
                mvc.perform(put(kind.url + "/" + ID).contentType(MediaType.APPLICATION_JSON).content(body))
                        .andExpect(jsonPath("$.code").value(1000));
            }
        }
        noMapperAccess();
    }

    @ParameterizedTest @EnumSource(Kind.class)
    void directServiceRejectsForgedTenantBeforeAnyMapper(Kind kind) throws Exception {
        BaseEntity input = request(kind); input.setMerchantId(B);
        assertEquals(3010, assertThrows(BizException.class, () -> create(kind,input)).getCode());
        if (kind != Kind.PACKAGE) assertEquals(3010, assertThrows(BizException.class, () -> update(kind,input)).getCode());
        noMapperAccess();
    }

    @ParameterizedTest @EnumSource(Kind.class)
    void noIdentityCannotCreateOrUpdateEvenWithTenantContext(Kind kind) throws Exception {
        UserContext.clear(); BaseEntity input = request(kind);
        assertEquals(2001, assertThrows(BizException.class, () -> create(kind,input)).getCode());
        if (kind != Kind.PACKAGE) assertEquals(2001, assertThrows(BizException.class, () -> update(kind,input)).getCode());
        noMapperAccess();
    }

    @ParameterizedTest @EnumSource(Kind.class)
    void identityTypeScopePermissionAndContextAreMandatory(Kind kind) throws Exception {
        BaseEntity input = request(kind);
        for (TokenType type : List.of(TokenType.MEMBER, TokenType.CUSTOMER, TokenType.PLATFORM, TokenType.ADMIN_IMPERSONATE)) {
            login(); UserContext.get().setTokenType(type);
            assertEquals(2001, assertThrows(BizException.class, () -> create(kind,input)).getCode());
        }
        login(); TenantContext.setTenantId(B);
        assertEquals(2001, assertThrows(BizException.class, () -> create(kind,input)).getCode());
        login(); TenantContext.setSkip(true);
        assertEquals(2003, assertThrows(BizException.class, () -> create(kind,input)).getCode());
        login(); UserContext.get().setPermissions(Set.of());
        assertEquals(2003, assertThrows(BizException.class, () -> create(kind,input)).getCode());
        for (ShopScope.Mode mode : List.of(ShopScope.Mode.SET, ShopScope.Mode.NONE)) {
            login(); UserContext.get().setShopScope(new ShopScope(mode, Set.of(99L), 1));
            assertEquals(2003, assertThrows(BizException.class, () -> create(kind,input)).getCode());
        }
        noMapperAccess();
    }

    @ParameterizedTest @EnumSource(Kind.class)
    void serviceRejectsPrimaryKeyAndAuditInjection(Kind kind) throws Exception {
        for (String field : List.of("id", "createdAt", "updatedAt")) {
            BaseEntity input = request(kind);
            switch(field) { case "id" -> input.setId(123L); case "createdAt" -> input.setCreatedAt(LocalDateTime.now()); default -> input.setUpdatedAt(LocalDateTime.now()); }
            assertEquals(1000, assertThrows(BizException.class, () -> create(kind,input)).getCode());
            if (kind != Kind.PACKAGE) assertEquals(1000, assertThrows(BizException.class, () -> update(kind,input)).getCode());
        }
        noMapperAccess();
    }

    @ParameterizedTest @EnumSource(value=Kind.class, names={"TEMPLATE","CARD","PLAN"})
    void legitimateUpdateUsesPathIdAndOnlyBusinessFields(Kind kind) throws Exception {
        existing(kind,A);
        mvc.perform(put(kind.url + "/" + ID).contentType(MediaType.APPLICATION_JSON).content(kind.body))
                .andExpect(jsonPath("$.code").value(0));
        BaseEntity saved = capturedUpdate(kind);
        assertEquals(ID,saved.getId());
        assertTrue(saved.getMerchantId() == null || saved.getMerchantId().equals(A));
        assertNull(saved.getCreatedAt()); assertNull(saved.getUpdatedAt());
        if(kind == Kind.TEMPLATE) assertNull(((CouponTemplate)saved).getIssuedQuantity());
    }

    @ParameterizedTest @EnumSource(value=Kind.class, names={"TEMPLATE","CARD","PLAN"})
    void updateRejectsOtherMerchantsObjectEvenIfMapperReturnsIt(Kind kind) throws Exception {
        existing(kind,B); BaseEntity input = request(kind);
        assertEquals(3010, assertThrows(BizException.class, () -> update(kind,input)).getCode());
        verify(templates, never()).updateById(any(CouponTemplate.class));
        verify(products, never()).updateById(any(PaidCardProduct.class));
        verify(plans, never()).updateById(any(StoredRechargePlan.class));
    }

    @Test void issuedCounterAndBenefitsRemainProtected() throws Exception {
        CouponTemplate req = (CouponTemplate)request(Kind.TEMPLATE); req.setIssuedQuantity(0);
        assertEquals(1000, assertThrows(BizException.class, () -> coupons.createTemplate(req)).getCode());
        assertEquals(1000, assertThrows(BizException.class, () -> coupons.updateTemplate(ID,req)).getCode());
        noMapperAccess();
        CouponTemplate existing = (CouponTemplate)request(Kind.TEMPLATE);
        existing.setId(ID); existing.setMerchantId(A); existing.setIssuedQuantity(7);
        when(templates.lockById(ID)).thenReturn(existing);
        CouponTemplate edit = new CouponTemplate(); edit.setName("renamed"); edit.setStatus(0); edit.setTotalQuantity(20);
        coupons.updateTemplate(ID,edit);
        CouponTemplate saved = (CouponTemplate)capturedUpdate(Kind.TEMPLATE);
        assertNull(saved.getIssuedQuantity()); assertNull(saved.getFaceValue()); assertEquals(0,saved.getStatus());
        edit.setFaceValue(999L);
        assertEquals(3000, assertThrows(BizException.class, () -> coupons.updateTemplate(ID,edit)).getCode());
        verify(templates,times(1)).updateById(any(CouponTemplate.class));
    }

    @Test void invalidStatusesCannotBypassExistingBusinessRules() throws Exception {
        CouponTemplate t = (CouponTemplate)request(Kind.TEMPLATE); t.setStatus(9);
        CouponPackage p = (CouponPackage)request(Kind.PACKAGE); p.setStatus(-1);
        StoredRechargePlan r = (StoredRechargePlan)request(Kind.PLAN); r.setStatus(2);
        PaidCardProduct c = (PaidCardProduct)request(Kind.CARD); c.setStatus(1);
        assertEquals(1000, assertThrows(BizException.class, () -> coupons.createTemplate(t)).getCode());
        assertEquals(1000, assertThrows(BizException.class, () -> coupons.createPackage(p)).getCode());
        assertEquals(1000, assertThrows(BizException.class, () -> stored.createPlan(r)).getCode());
        assertEquals(3007, assertThrows(BizException.class, () -> cards.createProduct(c)).getCode());
        noMapperAccess();
    }

    @Test void authorizedPlatformEditRetainsExplicitTargetAndRestoresSkipContext() throws Exception {
        CurrentUser u = new CurrentUser(); u.setUserId(77L); u.setTokenType(TokenType.PLATFORM);
        u.setPermissions(Set.of("merchant:edit")); UserContext.set(u); TenantContext.clear();
        Merchant merchant = new Merchant(); merchant.setId(B); merchant.setName("before");
        when(merchants.selectOne(any())).thenAnswer(inv -> { assertTrue(TenantContext.isSkip()); return merchant; });
        when(merchants.selectById(B)).thenAnswer(inv -> { assertTrue(TenantContext.isSkip()); return merchant; });
        when(platformLogs.json(any())).thenAnswer(inv -> json.writeValueAsString(inv.getArgument(0)));
        when(merchants.updateById(any(Merchant.class))).thenAnswer(inv -> {
            assertTrue(TenantContext.isSkip()); Merchant written = inv.getArgument(0);
            assertEquals(B,written.getId()); assertEquals("after",written.getName()); return 1;
        });
        when(platformAccess.lock("merchant:edit")).thenReturn(mock(PlatformActionAccess.Locked.class));
        doAnswer(invocation -> {
            if (!UserContext.get().hasPermission(invocation.getArgument(0))) throw new BizException(ResultCode.FORBIDDEN);
            return null;
        }).when(platformAccess).read(anyString());
        PlatformMerchantService service = proxy(platform,new TenantSkipAspect());
        PlatformMerchantController controller = proxy(new PlatformMerchantController(service,null,null,null), new PermissionAspect(platformAccess));
        Merchant edit = new Merchant(); edit.setName("after");
        controller.edit(B,edit,new MockHttpServletRequest());
        assertFalse(TenantContext.isSkip()); assertNull(TenantContext.peekTenantId());
        verify(platformLogs).record(eq(77L),eq("merchant"),eq("edit"),eq("merchant"),eq(B),eq(B),eq(false),anyString(),anyString(),anyString(),isNull());
        u.setPermissions(Set.of());
        assertEquals(2003,assertThrows(BizException.class, () -> controller.edit(B,edit,new MockHttpServletRequest())).getCode());
        verify(merchants,times(1)).updateById(any(Merchant.class));
    }

    @Test void unchangedFillerPreservesTrustedExplicitTenantForInternalWriters() {
        TenantContext.setTenantId(A); TenantContext.setSkip(true);
        AdminUser internal = new AdminUser(); internal.setId(88L); internal.setMerchantId(B);
        new FillMetaObjectHandler(ids).insertFill(SystemMetaObject.forObject(internal));
        assertEquals(88L,internal.getId()); assertEquals(B,internal.getMerchantId());
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(T target,Object aspect) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.setProxyTargetClass(true); factory.addAspect(aspect); return (T)factory.getProxy();
    }
}
