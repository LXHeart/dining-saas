package com.dining.saas;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.dining.saas.common.GlobalExceptionHandler;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.AdminUser;
import com.dining.saas.module.account.entity.AdminUserShop;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.module.account.mapper.AdminUserShopMapper;
import com.dining.saas.module.account.service.AdminPermissionService;
import com.dining.saas.module.dish.controller.SkuController;
import com.dining.saas.module.dish.service.SkuStockService;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.merchant.service.OpeningTableWriterTx;
import com.dining.saas.module.mini.mapper.CustomerIdentityMapper;
import com.dining.saas.module.mini.service.CustomerIdentityService;
import com.dining.saas.module.mini.service.MiniAppIdResolver;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.platform.mapper.PlatformUserMapper;
import com.dining.saas.module.table.controller.AdminTableController;
import com.dining.saas.module.table.controller.TableConfigController;
import com.dining.saas.module.table.entity.DiningTable;
import com.dining.saas.module.table.mapper.DiningSessionMapper;
import com.dining.saas.module.table.mapper.DiningTableMapper;
import com.dining.saas.module.table.mapper.TableAreaMapper;
import com.dining.saas.module.table.service.SessionPeopleService;
import com.dining.saas.module.table.service.TableConfigService;
import com.dining.saas.module.table.service.TableQrMaterialService;
import com.dining.saas.module.table.service.TableService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real local JWT/interceptor/scope/AOP/dispatch; substituted mappers, no server, JDBC or network. */
class BizConfigurationRouteRepairTest {
    private final AdminUserMapper accounts = mock(AdminUserMapper.class);
    private final AdminUserShopMapper links = mock(AdminUserShopMapper.class);
    private final ShopMapper shops = mock(ShopMapper.class);
    private final AdminPermissionService permissions = mock(AdminPermissionService.class);
    private final MerchantMapper merchants = mock(MerchantMapper.class);
    private final DiningTableMapper tables = mock(DiningTableMapper.class);
    private final OpeningTableWriterTx writer = mock(OpeningTableWriterTx.class);
    private final TableService operations = mock(TableService.class);
    private final SkuStockService stock = mock(SkuStockService.class);
    private final ObjectMapper json = new ObjectMapper();
    private final JwtUtil jwt = new JwtUtil();
    private final AdminUser account = new AdminUser();
    private AuthInterceptor auth;
    private MockMvc mvc;
    private final com.dining.saas.module.store.service.ShopDesignService designs=mock(com.dining.saas.module.store.service.ShopDesignService.class);
    private final com.dining.saas.module.pay.service.PartnerOnboardingService onboarding=mock(com.dining.saas.module.pay.service.PartnerOnboardingService.class);

    @BeforeEach void setup() {
        var builder = new MapperBuilderAssistant(new MybatisConfiguration(), "biz-config-route-repair");
        for (Class<?> type : List.of(AdminUser.class, AdminUserShop.class, Shop.class, DiningTable.class))
            TableInfoHelper.initTableInfo(builder, type);
        ReflectionTestUtils.setField(jwt, "secret", "biz-route-repair-local-test-signing-material-at-least-32-bytes");
        jwt.init();
        account.setId(9L); account.setMerchantId(7L); account.setStatus(1); account.setTokenVersion(0);
        account.setIsSuper(0); account.setScopeMode("SET");
        when(accounts.selectById(9L)).thenReturn(account);
        var link = new AdminUserShop(); link.setUserId(9L); link.setShopId(11L); link.setMerchantId(7L);
        when(links.selectList(any())).thenReturn(List.of(link));
        var shop = new Shop(); shop.setId(11L); shop.setMerchantId(7L);
        when(shops.selectList(any())).thenReturn(List.of(shop));
        when(shops.selectById(11L)).thenReturn(shop);
        var merchant = new Merchant(); merchant.setId(7L); merchant.setStatus(1);
        when(merchants.selectById(7L)).thenReturn(merchant);
        var row = new DiningTable(); row.setId(101L); row.setMerchantId(7L); row.setShopId(11L);
        row.setAreaId(21L); row.setTableNo("A01"); row.setSeats(6); row.setStatus(0);
        row.setQrToken("must-not-leak"); row.setSessionId(99L);
        when(tables.selectList(any())).thenReturn(List.of(row));
        var scopes = new ShopScopeResolver(accounts, links, shops, permissions);
        auth = new AuthInterceptor(jwt, scopes, mock(CustomerIdentityMapper.class),
                mock(CustomerIdentityService.class), mock(MiniAppIdResolver.class), accounts,
                mock(MemberMapper.class), mock(PlatformUserMapper.class), merchants, json);
        var service = new TableConfigService(mock(TableAreaMapper.class), tables,
                mock(DiningSessionMapper.class), shops, scopes, mock(IdGenerator.class), writer);
        mvc = MockMvcBuilders.standaloneSetup(
                        permitted(new com.dining.saas.module.store.controller.ShopDesignController(designs)),
                        permitted(new com.dining.saas.module.pay.controller.PartnerOnboardingController(onboarding)),
                        permitted(new TableConfigController(service)),
                        permitted(new AdminTableController(operations, mock(SessionPeopleService.class), mock(TableQrMaterialService.class))),
                        permitted(new SkuController(stock,java.time.Clock.systemUTC())))
                .addInterceptors(auth).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach void clear() { UserContext.clear(); TenantContext.clear(); }

    private <T> T permitted(T controller) {
        var factory = new AspectJProxyFactory(controller);
        factory.setProxyTargetClass(true);
        factory.addAspect(new PermissionAspect(mock(PlatformActionAccess.class)));
        return factory.getProxy();
    }

    private String token(String permission) {
        when(permissions.loadPermissionCodes(9L, 7L, false, false)).thenReturn(Set.of(permission));
        return "Bearer " + jwt.generate(9L, TokenType.ADMIN, 7L, false, Set.of(permission), false, 10, 0);
    }

    @Test void setConfigurationActorReachesActualGetWithSafeProjection() throws Exception {
        var response = mvc.perform(get("/admin/table/config/list").param("shopId", "11")
                        .header("Authorization", token("account:manage")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].tableNo").value("A01"))
                .andExpect(jsonPath("$.data[0].seats").value(6)).andReturn().getResponse();
        var row = json.readTree(response.getContentAsString()).path("data").get(0);
        assertEquals(6, row.size()); assertFalse(row.has("qrToken")); assertFalse(row.has("sessionId"));
        verify(tables).selectList(any()); verifyNoInteractions(writer, operations);
        assertNull(UserContext.get()); assertNull(TenantContext.peekTenantId());
    }

    @Test void configurationPermissionDoesNotGrantOperationalReadOrOpen() throws Exception {
        String token = token("account:manage");
        mvc.perform(get("/admin/table/list").param("shopId", "11").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(2003))
                .andExpect(jsonPath("$.msg").value("没有该操作权限：table:operate"));
        mvc.perform(post("/admin/table/open").header("Authorization", token)
                        .contentType("application/json").content("{\"tableId\":101,\"peopleCount\":2}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(2003));
        verifyNoInteractions(operations, writer, tables);
    }

    @Test void operationalPermissionDoesNotGrantConfigurationRead() throws Exception {
        String token = token("table:operate");
        mvc.perform(get("/admin/table/list").param("shopId", "11").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        verify(operations).list(11L);
        mvc.perform(get("/admin/table/config/list").param("shopId", "11").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(2003))
                .andExpect(jsonPath("$.msg").value("没有该操作权限：account:manage"));
        verifyNoInteractions(tables, writer);
    }

    @ParameterizedTest @ValueSource(strings = {"SET", "NONE"})
    void routeCoverageDoesNotGrantUnauthorizedShop(String mode) throws Exception {
        account.setScopeMode(mode);
        mvc.perform(get("/admin/table/config/list").param("shopId", "SET".equals(mode) ? "12" : "11")
                        .header("Authorization", token("account:manage")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(2003))
                .andExpect(jsonPath("$.msg").value("无权访问此门店"));
        verifyNoInteractions(tables, writer);
    }

    @Test void livePermissionRevocationStillBlocksSignedConfigurationGrant() throws Exception {
        String token = token("account:manage");
        when(permissions.loadPermissionCodes(9L, 7L, false, false)).thenReturn(Set.of());
        mvc.perform(get("/admin/table/config/list").param("shopId", "11").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(2003));
        verifyNoInteractions(tables, writer);
    }

    @Test void missingCredentialsCannotReadConfiguration() throws Exception {
        mvc.perform(get("/admin/table/config/list").param("shopId", "11"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(2001));
        verifyNoInteractions(tables, writer, accounts);
    }

    @Test void existingSkuRouteSupportsReadWithoutGrantingStockWrite() throws Exception {
        String token = token("dish:view");
        mvc.perform(get("/admin/sku/30/stock").param("stockDate", "2026-12-04").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        verify(stock).view(30L, LocalDate.of(2026, 12, 4));
        mvc.perform(put("/admin/sku/30/stock").param("stockDate", "2026-12-04")
                        .header("Authorization", token).contentType("application/json").content("{\"totalQty\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(2003));
        verify(stock, never()).setTotal(anyLong(), any(), any(), any());
    }

    @Test void exactCoverageKeepsSiblingAndDescendantPathsClosed() throws Exception {
        String token = token("account:manage");
        for (String path : List.of("/admin/table/config", "/admin/table/config/list/all",
                "/admin/table/config/list-other", "/admin/table/export", "/admin/sku/abc/stock",
                "/admin/sku/30/stock/all")) {
            var request = new MockHttpServletRequest("GET", path); request.addHeader("Authorization", token);
            var response = new MockHttpServletResponse();
            assertFalse(auth.preHandle(request, response, new Object()), path);
            assertEquals(403, response.getStatus(), path);
            assertEquals(2003, json.readTree(response.getContentAsString()).path("code").asInt(), path);
            assertNull(UserContext.get()); assertNull(TenantContext.peekTenantId());
        }
        verifyNoInteractions(tables, operations, stock, writer);
    }

    @Test void scopedStaffReachesDecorationAndOnboardingWithLivePermissions() throws Exception {
        when(designs.read(11L)).thenReturn(java.util.Map.of("version",1));
        mvc.perform(get("/admin/shop-design").param("shopId","11").header("Authorization",token("home:config")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        verify(designs).read(11L);
        clearInvocations(designs);
        mvc.perform(get("/admin/shop-design").param("shopId","11").header("Authorization",token("table:operate")))
            .andExpect(jsonPath("$.code").value(2003));
        verifyNoInteractions(designs);
        var pending=new Merchant();pending.setId(7L);pending.setStatus(2);when(merchants.selectById(7L)).thenReturn(pending);
        when(onboarding.read()).thenReturn(java.util.Map.of("state","DRAFT"));
        mvc.perform(get("/admin/pay/onboarding").header("Authorization",token("pay:config")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("DRAFT"));
        verify(onboarding).read();
        mvc.perform(get("/admin/shop-design").param("shopId","11").header("Authorization",token("home:config")))
            .andExpect(status().isForbidden());
    }
}
