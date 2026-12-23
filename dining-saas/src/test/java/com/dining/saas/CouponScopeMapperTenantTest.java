package com.dining.saas;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.dining.saas.config.MybatisPlusConfig;
import com.dining.saas.module.dish.mapper.DishCategoryMapper;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.marketing.mapper.CouponTemplateMapper;
import com.dining.saas.tenant.TenantContext;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CouponScopeMapperTenantTest {

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    @Test
    void scopeIdLookupsReturnOnlyCurrentTenantRowsAndAllowOtherShopsOfSameTenant() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:couponScope" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE dish (id BIGINT PRIMARY KEY, merchant_id BIGINT NOT NULL, shop_id BIGINT NOT NULL)");
        jdbc.execute("CREATE TABLE dish_category (id BIGINT PRIMARY KEY, merchant_id BIGINT NOT NULL, shop_id BIGINT NOT NULL)");
        jdbc.update("INSERT INTO dish(id, merchant_id, shop_id) VALUES (101, 1, 11), (102, 1, 22), (201, 2, 33)");
        jdbc.update("INSERT INTO dish_category(id, merchant_id, shop_id) VALUES (301, 1, 11), (302, 1, 22), (401, 2, 33)");

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(DishMapper.class);
        configuration.addMapper(DishCategoryMapper.class);
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setConfiguration(configuration);
        factoryBean.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        var factory = factoryBean.getObject();

        TenantContext.setTenantId(1L);
        try (var session = factory.openSession(true)) {
            assertEquals(Set.of(101L), Set.copyOf(session.getMapper(DishMapper.class).selectScopeIds(List.of(101L, 201L), 1L)));
            assertEquals(Set.of(101L, 102L), Set.copyOf(session.getMapper(DishMapper.class).selectScopeIds(List.of(101L, 102L), 1L)));
            assertEquals(Set.of(301L, 302L), Set.copyOf(session.getMapper(DishCategoryMapper.class).selectScopeIds(List.of(301L, 302L, 401L), 1L)));
            // Defense in depth remains effective if a caller's explicit tenant diverges from context.
            assertEquals(Set.of(), Set.copyOf(session.getMapper(DishMapper.class).selectScopeIds(List.of(101L), 2L)));
            assertEquals(Set.of(), Set.copyOf(session.getMapper(DishCategoryMapper.class).selectScopeIds(List.of(301L), 2L)));
        }
    }

    @Test
    void clearUnusedTemplateTermsPersistNullsAndPreserveCurrentTerms() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:couponTerms" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE coupon_template (
                    id BIGINT PRIMARY KEY, merchant_id BIGINT NOT NULL, issued_quantity INT NOT NULL,
                    scope_ids_json VARCHAR(200), max_discount BIGINT, valid_days INT,
                    start_at TIMESTAMP, end_at TIMESTAMP
                )
                """);
        jdbc.update("INSERT INTO coupon_template(id,merchant_id,issued_quantity,scope_ids_json,max_discount,valid_days,start_at,end_at) " +
                        "VALUES (1,1,0,'[101]',2500,14,TIMESTAMP '2026-12-01 00:00:00',TIMESTAMP '2026-12-31 00:00:00'), " +
                        "(2,2,0,'[201]',3500,30,TIMESTAMP '2026-12-02 00:00:00',TIMESTAMP '2027-01-01 00:00:00'), " +
                        "(3,1,2,'[103]',4500,21,TIMESTAMP '2026-12-03 00:00:00',TIMESTAMP '2027-01-02 00:00:00')");

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(CouponTemplateMapper.class);
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setConfiguration(configuration);
        factoryBean.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        var factory = factoryBean.getObject();

        TenantContext.setTenantId(1L);
        try (var session = factory.openSession(true)) {
            CouponTemplateMapper mapper = session.getMapper(CouponTemplateMapper.class);
            assertEquals(1, mapper.clearUnusedTerms(1L, 1L, 1, 2, 2, true));
            var allScope = jdbc.queryForMap("SELECT scope_ids_json,max_discount,valid_days,start_at,end_at FROM coupon_template WHERE id=1");
            assertNull(allScope.get("SCOPE_IDS_JSON"));
            assertNull(allScope.get("MAX_DISCOUNT"));
            assertEquals(14, ((Number) allScope.get("VALID_DAYS")).intValue());
            assertNull(allScope.get("START_AT"));
            assertNull(allScope.get("END_AT"));

            jdbc.update("UPDATE coupon_template SET scope_ids_json='[101]' WHERE id=1");
            jdbc.update("UPDATE coupon_template SET start_at=TIMESTAMP '2026-12-01 00:00:00', end_at=TIMESTAMP '2026-12-31 00:00:00' WHERE id=1");
            assertEquals(1, mapper.clearUnusedTerms(1L, 1L, 2, 2, 1, false));
            var fixedRange = jdbc.queryForMap("SELECT scope_ids_json,max_discount,valid_days,start_at,end_at FROM coupon_template WHERE id=1");
            assertEquals("[101]", fixedRange.get("SCOPE_IDS_JSON"));
            assertNull(fixedRange.get("MAX_DISCOUNT"));
            assertNull(fixedRange.get("VALID_DAYS"));
            assertEquals(java.sql.Timestamp.valueOf("2026-12-01 00:00:00"), fixedRange.get("START_AT"));
            assertEquals(java.sql.Timestamp.valueOf("2026-12-31 00:00:00"), fixedRange.get("END_AT"));

            assertEquals(0, mapper.clearUnusedTerms(2L, 1L, 1, 2, 1, true), "cross-tenant ID stays untouched");
            assertEquals(0, mapper.clearUnusedTerms(3L, 1L, 1, 2, 1, true), "issued template stays locked");
            var protectedRows = jdbc.queryForList("SELECT scope_ids_json,max_discount,valid_days FROM coupon_template WHERE id IN (2,3)");
            assertEquals("[201]", protectedRows.get(0).get("SCOPE_IDS_JSON"));
            assertEquals(4500L, ((Number) protectedRows.get(1).get("MAX_DISCOUNT")).longValue());
        }
    }
}
