package com.dining.saas;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.dining.saas.common.*;
import com.dining.saas.config.MybatisPlusConfig;
import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.dish.mapper.*;
import com.dining.saas.module.dish.service.*;
import com.dining.saas.module.marketing.entity.*;
import com.dining.saas.module.marketing.mapper.*;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.module.order.mapper.*;
import com.dining.saas.module.order.service.OrderService;
import com.dining.saas.module.order.controller.MiniOrderController;
import com.dining.saas.module.marketing.controller.MiniCouponController;
import com.dining.saas.module.dish.controller.DishController;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.apache.ibatis.session.SqlSession;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/** Real production MyBatis tenant/pagination interceptors against private in-memory H2.
 * Scope resolution is supplied; this is not live authentication or MySQL deployment evidence. */
class AuditListQueryTest {
    Db db;
    @BeforeEach void setup() throws Exception { db = new Db(); }
    @AfterEach void cleanup() { db.close(); }

    @ParameterizedTest
    @CsvSource({"all,7", "pending,1", "ongoing,2", "completed,1", "refund,2"})
    void statusGroupsUseBackendStatesBeforeCountAndPage(String group, long expected) throws Exception {
        for (int state = 0; state <= 6; state++) db.order(10 + state, 1, 10L, null, null, state);
        var service = db.service(OrderService.class);
        var result = service.myList(10L, 1, 20, null, group);
        assertEquals(expected, result.getTotal());
        Set<Integer> states = new HashSet<>(result.getRecords().stream().map(OrderService.OrderSummary::status).toList());
        assertEquals(switch (group) {
            case "all" -> Set.of(0, 1, 2, 3, 4, 5, 6);
            case "pending" -> Set.of(0);
            case "ongoing" -> Set.of(1, 2);
            case "completed" -> Set.of(3);
            default -> Set.of(5, 6);
        }, states);
    }

    @Test void matchingOrdersBeyondFirstPageHaveFilteredTotalsAndStableTieOrdering() throws Exception {
        for (int i = 1; i <= 25; i++) db.order(i, 1, 10L, null, null, 3);
        for (int i = 101; i <= 125; i++) db.order(i, 1, 10L, null, null, 0);
        db.order(900, 1, 11L, null, null, 3);
        db.order(901, 2, 10L, null, null, 3);
        var service = db.service(OrderService.class);
        var first = service.myList(10L, 1, 20, null, "completed");
        var second = service.myList(10L, 2, 20, null, "completed");
        assertEquals(25, first.getTotal()); assertEquals(25, second.getTotal());
        assertEquals(20, first.getRecords().size()); assertEquals(5, second.getRecords().size());
        assertEquals("O25", first.getRecords().get(0).orderNo());
        assertEquals(List.of("O5", "O4", "O3", "O2", "O1"), second.getRecords().stream().map(OrderService.OrderSummary::orderNo).toList());
        assertEquals(2, second.getPage()); assertEquals(20, second.getPageSize());
    }

    @Test void customerGuestAndLinkedLegacyMemberBranchesStayInsideTenant() throws Exception {
        db.order(1, 1, null, 90L, null, 5);
        db.order(2, 1, 10L, null, null, 6);
        db.order(3, 1, 10L, null, 88L, 6);
        db.order(4, 1, 10L, 91L, null, 6);
        db.order(5, 2, null, 90L, null, 6);
        CurrentUser u = new CurrentUser(); u.setUserId(90L); u.setTokenType(TokenType.CUSTOMER); u.setMerchantId(1L);
        UserContext.set(u);
        var service = db.service(OrderService.class);
        assertEquals(1, service.myList(null, 1, 20, null, "refund").getTotal());
        u.setMemberId(10L);
        assertEquals(List.of("O2", "O1"), service.myList(10L, 1, 20, null, "refund").getRecords().stream().map(OrderService.OrderSummary::orderNo).toList());
    }

    @Test void exactStatusCompatibilityAndInvalidQueryValues() throws Exception {
        db.order(1, 1, 10L, null, null, 4);
        var service = db.service(OrderService.class);
        assertEquals(1, service.myList(10L, 1, 20, 4).getTotal());
        for (String group : List.of("", "unknown", "COMPLETED")) paramError(() -> service.myList(10L, 1, 20, null, group));
        paramError(() -> service.myList(10L, 1, 20, 0, "all"));
        paramError(() -> service.myList(10L, 1, 20, -1, null));
        paramError(() -> service.myList(10L, 1, 20, 7, null));
        paramError(() -> service.myList(10L, 0, 20, null));
        paramError(() -> service.myList(10L, 1, 101, null));
    }

    @Test void dishesFilterBeforePaginationAndUseStableSortWithinAuthorizedShop() throws Exception {
        for (int id = 1; id <= 105; id++) db.dish(id, 1, 1, "Regular", 1, 0);
        db.dish(106, 1, 1, "Needle", 0, 0);
        db.dish(107, 1, 1, "Needle", 1, 1);
        db.dish(108, 1, 1, "Needle", 0, 1);
        db.dish(109, 1, 2, "Needle", 0, 0);
        db.dish(110, 2, 3, "Needle", 0, 0);
        var service = db.service(DishService.class);
        var page = service.list(1L, null, null, "on_sale", 2, 100);
        assertEquals(105, page.getTotal());
        assertEquals(List.of(101L, 102L, 103L, 104L, 105L), page.getRecords().stream().map(Dish::getId).toList());
        assertEquals(List.of(106L), service.list(null, null, " Needle ", "off_sale", 1, 20).getRecords().stream().map(Dish::getId).toList());
        assertEquals(List.of(107L, 108L), service.list(null, null, "Needle", "sold_out", 1, 20).getRecords().stream().map(Dish::getId).toList());
        assertEquals(108, service.list(null, null, "", "", 1, 20).getTotal());
    }

    @Test void categoryAndScopeAreNotBypassedByKeywordAndListValidation() throws Exception {
        db.jdbc.update("INSERT INTO dish_category(id,merchant_id,shop_id,name) VALUES(1,1,2,'foreign scope')");
        var service = db.service(DishService.class);
        assertEquals(ResultCode.FORBIDDEN.getCode(), assertThrows(BizException.class, () -> service.list(null, 1L, "x", "on_sale", 1, 20)).getCode());
        assertThrows(BizException.class, () -> service.list(2L, null, "x", null, 1, 20));
        paramError(() -> service.list(1L, null, "x", "bad", 1, 20));
        paramError(() -> service.list(1L, null, null, null, 0, 20));
        paramError(() -> service.list(1L, null, null, null, 1, 101));
        when(db.scopes.requested(null)).thenReturn(new ShopScope(ShopScope.Mode.NONE, Set.of(), 1));
        assertEquals(0, service.list(null, null, null, null, 1, 20).getTotal());
    }

    @Test void twentyFirstCouponIsReachableWithMemberTenantAndStatusFiltering() throws Exception {
        for (int i = 1; i <= 21; i++) db.coupon(i, 1, 10, 0);
        db.coupon(40, 1, 11, 0); db.coupon(41, 2, 10, 0); db.coupon(42, 1, 10, 1);
        var service = db.service(CouponService.class);
        var first = service.myCoupons(10L, 0, 1, 20);
        var second = service.myCoupons(10L, 0, 2, 20);
        assertEquals(21, first.getTotal()); assertEquals(21, second.getTotal());
        assertEquals("C21", first.getRecords().get(0).couponNo());
        assertEquals(List.of("C1"), second.getRecords().stream().map(CouponService.CouponView::couponNo).toList());
        assertEquals(2, second.getPage()); assertEquals(20, second.getPageSize());
        assertEquals(1, service.myCoupons(10L, 1, 1, 20).getTotal());
    }

    @Test void invalidCouponPageDoesNotTriggerLazyExpiry() throws Exception {
        db.coupon(1, 1, 10, 0);
        db.jdbc.update("UPDATE coupon_instance SET expire_at='2000-01-01 00:00:00'");
        var service = db.service(CouponService.class);
        paramError(() -> service.myCoupons(10L, 0, 0, 20));
        paramError(() -> service.myCoupons(10L, 0, 1, 0));
        paramError(() -> service.myCoupons(10L, 0, 1, 101));
        assertEquals(0, db.jdbc.queryForObject("SELECT status FROM coupon_instance WHERE id=1", Integer.class));
    }

    @Test void mvcListParametersReachTheirRealServicesAndKeepPageEnvelope() throws Exception {
        CurrentUser user = new CurrentUser(); user.setUserId(10L); user.setMerchantId(1L); user.setTokenType(TokenType.MEMBER);
        UserContext.set(user);
        db.order(1, 1, 10L, null, null, 6); db.order(2, 1, 10L, null, null, 0);
        db.coupon(1, 1, 10, 0); db.coupon(2, 1, 10, 0);
        db.dish(1, 1, 1, "Needle", 0, 1); db.dish(2, 1, 1, "Other", 1, 0);
        var mvc = MockMvcBuilders.standaloneSetup(new MiniOrderController(db.service(OrderService.class), null),
                        new MiniCouponController(db.service(CouponService.class)), new DishController(db.service(DishService.class), mock(ComboService.class), mock(com.dining.saas.module.dish.service.CatalogPublicationService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/mini/order/list").param("statusGroup", "refund").param("pageSize", "1"))
                .andExpect(jsonPath("$.data.total").value(1)).andExpect(jsonPath("$.data.records[0].status").value(6));
        mvc.perform(get("/mini/coupon/list").param("page", "2").param("pageSize", "1").param("status", "0"))
                .andExpect(jsonPath("$.data.page").value(2)).andExpect(jsonPath("$.data.pageSize").value(1))
                .andExpect(jsonPath("$.data.total").value(2)).andExpect(jsonPath("$.data.records[0].couponNo").value("C1"));
        mvc.perform(get("/admin/dish/list").param("keyword", "Needle").param("saleState", "sold_out").param("shopId", "1"))
                .andExpect(jsonPath("$.data.total").value(1)).andExpect(jsonPath("$.data.records[0].id").value(1));
        mvc.perform(get("/mini/order/list").param("status", "1").param("statusGroup", "all"))
                .andExpect(jsonPath("$.code").value(ResultCode.PARAM_ERROR.getCode()));
        mvc.perform(get("/mini/order/list").param("status", "invalid"))
                .andExpect(jsonPath("$.code").value(ResultCode.PARAM_ERROR.getCode()));
        UserContext.clear();
        mvc.perform(get("/mini/order/list").param("statusGroup", "all"))
                .andExpect(jsonPath("$.code").value(ResultCode.UNAUTHORIZED.getCode()));
        mvc.perform(get("/mini/coupon/list"))
                .andExpect(jsonPath("$.code").value(ResultCode.UNAUTHORIZED.getCode()));
    }

    static void paramError(org.junit.jupiter.api.function.Executable action) {
        assertEquals(ResultCode.PARAM_ERROR.getCode(), assertThrows(BizException.class, action).getCode());
    }

    static final class Db implements AutoCloseable {
        final JdbcDataSource ds = new JdbcDataSource();
        final JdbcTemplate jdbc;
        final SqlSession session;
        final Map<Class<?>, Object> dependencies = new HashMap<>();
        final ShopScopeResolver scopes = mock(ShopScopeResolver.class);
        Db() throws Exception {
            TenantContext.setTenantId(1L); TenantContext.setSkip(false); UserContext.clear();
            ds.setURL("jdbc:h2:mem:auditLists" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
            jdbc = new JdbcTemplate(ds);
            var config = new MybatisConfiguration(); config.setMapUnderscoreToCamelCase(true);
            List<Class<?>> mapperTypes = List.of(OrderMapper.class, DishMapper.class, DishCategoryMapper.class, ShopMapper.class, CouponInstanceMapper.class, CouponTemplateMapper.class);
            mapperTypes.forEach(config::addMapper);
            var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(ds); factory.setConfiguration(config);
            factory.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor()); factory.afterPropertiesSet();
            session = Objects.requireNonNull(factory.getObject()).openSession(true);
            mapperTypes.forEach(type -> dependencies.put(type, session.getMapper(type)));
            for (Class<?> entity : List.of(Order.class, Dish.class, DishCategory.class, Shop.class, CouponInstance.class, CouponTemplate.class)) createTable(entity);
            jdbc.update("INSERT INTO shop(id,merchant_id,name) VALUES(1,1,'allowed'),(2,1,'outside scope'),(3,2,'other tenant')");
            ShopScope scope = new ShopScope(ShopScope.Mode.SET, Set.of(1L), 1);
            when(scopes.requested(any())).thenAnswer(i -> scope.narrow(i.getArgument(0)));
            when(scopes.current()).thenReturn(scope); when(scopes.requireWrite("dish:price:edit")).thenReturn(scope);
            dependencies.put(ShopScopeResolver.class, scopes);
            dependencies.put(CatalogAccess.class, new CatalogAccess(mapper(ShopMapper.class), mapper(DishMapper.class), mapper(DishCategoryMapper.class), scopes));
            var items = mock(OrderItemMapper.class); when(items.selectList(any())).thenReturn(List.of()); dependencies.put(OrderItemMapper.class, items);
        }
        <T> T mapper(Class<T> type) { return type.cast(dependencies.get(type)); }
        <T> T service(Class<T> type) throws Exception {
            var ctor = type.getConstructors()[0];
            Object[] args = Arrays.stream(ctor.getParameterTypes()).map(t -> dependencies.computeIfAbsent(t, org.mockito.Mockito::mock)).toArray();
            return type.cast(ctor.newInstance(args));
        }
        void createTable(Class<?> entity) {
            var info = TableInfoHelper.getTableInfo(entity);
            List<String> columns = new ArrayList<>(); columns.add(info.getKeyColumn() + " BIGINT PRIMARY KEY");
            for (var field : info.getFieldList()) {
                Class<?> type = field.getPropertyType();
                String sqlType = type == Long.class ? "BIGINT" : type == Integer.class ? "INT" : type == LocalDateTime.class ? "TIMESTAMP" : "VARCHAR(10000)";
                columns.add(field.getColumn() + " " + sqlType);
            }
            jdbc.execute("CREATE TABLE " + info.getTableName() + "(" + String.join(",", columns) + ")");
        }
        void order(long id, long tenant, Long member, Long customer, Long creator, int status) {
            jdbc.update("INSERT INTO `order`(id,merchant_id,member_id,customer_id,created_by,order_no,status,created_at) VALUES(?,?,?,?,?,?,?,'2026-11-29 10:00:00')", id, tenant, member, customer, creator, "O" + id, status);
        }
        void dish(long id, long tenant, long shop, String name, int status, int soldOut) {
            jdbc.update("INSERT INTO dish(id,merchant_id,shop_id,name,status,sold_out,sort) VALUES(?,?,?,?,?,?,0)", id, tenant, shop, name, status, soldOut);
        }
        void coupon(long id, long tenant, long member, int status) {
            jdbc.update("INSERT INTO coupon_instance(id,merchant_id,member_id,template_id,coupon_no,status,expire_at) VALUES(?,?,?,1,?,?,'2099-01-01 00:00:00')", id, tenant, member, "C" + id, status);
        }
        public void close() { session.close(); jdbc.execute("SHUTDOWN"); UserContext.clear(); TenantContext.clear(); }
    }
}
