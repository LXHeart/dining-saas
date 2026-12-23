package com.dining.saas;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.dining.saas.config.MybatisPlusConfig;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.mapper.MemberLevelConfigMapper;
import com.dining.saas.module.merchant.entity.Merchant;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.MerchantMapper;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.mini.entity.MerchantMiniapp;
import com.dining.saas.module.mini.mapper.MerchantMiniappMapper;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.dining.saas.module.pay.mapper.MerchantPayConfigMapper;
import com.dining.saas.module.platform.entity.PlatformBill;
import com.dining.saas.module.platform.entity.PlatformOperationLog;
import com.dining.saas.module.platform.mapper.*;
import com.dining.saas.module.platform.service.PlatformLogService;
import com.dining.saas.module.report.mapper.AdminReportMapper;
import com.dining.saas.security.*;
import com.dining.saas.tenant.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.h2.jdbcx.JdbcDataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.Mockito.*;

/** Actual production MyBatis SQL, tenant plugin and Spring transactions in private H2; no MySQL or HTTP proof. */
final class AuditPlatformDb implements AutoCloseable {
    final JdbcDataSource dataSource = new JdbcDataSource();
    final JdbcTemplate jdbc;
    final SqlSessionTemplate session;
    final Map<Class<?>, Object> dependencies = new HashMap<>();
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    final Queries queries = new Queries();

    AuditPlatformDb() throws Exception {
        dataSource.setURL("jdbc:h2:mem:auditPlatform" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000");
        jdbc = new JdbcTemplate(dataSource);
        TenantContext.clear(); UserContext.clear(); actor(41L);
        var config = new MybatisConfiguration(); config.setMapUnderscoreToCamelCase(true);
        List<Class<?>> mappers = List.of(MerchantMapper.class, ShopMapper.class, MerchantPayConfigMapper.class,
                MerchantMiniappMapper.class, MemberLevelConfigMapper.class, PlatformBillMapper.class,
                PlatformOperationLogMapper.class, PlatformOnboardingMapper.class, PlatformStatsMapper.class, AdminReportMapper.class);
        mappers.forEach(config::addMapper);
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(dataSource); factory.setConfiguration(config);
        factory.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor(), queries); factory.afterPropertiesSet();
        session = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        mappers.forEach(type -> dependencies.put(type, session.getMapper(type)));
        for (Class<?> entity : List.of(Merchant.class, Shop.class, MerchantPayConfig.class, MerchantMiniapp.class,
                MemberLevelConfig.class, PlatformBill.class, PlatformOperationLog.class)) createTable(entity);
        jdbc.execute("CREATE TABLE `order`(id BIGINT PRIMARY KEY,merchant_id BIGINT,shop_id BIGINT,order_no VARCHAR(64),status INT,pay_amount BIGINT,paid_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE refund_order(id BIGINT PRIMARY KEY,merchant_id BIGINT,order_no VARCHAR(64),status INT,refund_amount BIGINT,refunded_at TIMESTAMP)");
        // These historical SQL/audit tests isolate authorization; OptAuthorityPlatformTest supplies the real access service.
        var access = mock(PlatformActionAccess.class);
        when(access.lock(org.mockito.ArgumentMatchers.anyString())).thenReturn(mock(PlatformActionAccess.Locked.class));
        dependencies.put(PlatformActionAccess.class, access);
        dependencies.put(ObjectMapper.class, json);
        var ids = mock(IdGenerator.class); AtomicLong sequence = new AtomicLong(10000); when(ids.nextId()).thenAnswer(i -> sequence.incrementAndGet());
        dependencies.put(IdGenerator.class, ids);
        dependencies.put(PlatformLogService.class, construct(PlatformLogService.class));
    }
    static void actor(long id) {
        var actor = new CurrentUser(); actor.setUserId(id); actor.setTokenType(TokenType.PLATFORM); actor.setPermissions(Set.of("onboard:view")); UserContext.set(actor);
    }
    <T> T mapper(Class<T> type) { return type.cast(dependencies.get(type)); }
    <T> T construct(Class<T> type) throws Exception {
        var ctor = type.getConstructors()[0];
        Object[] args = Arrays.stream(ctor.getParameterTypes()).map(t -> dependencies.computeIfAbsent(t, org.mockito.Mockito::mock)).toArray();
        return type.cast(ctor.newInstance(args));
    }
    <T> T service(Class<T> type) throws Exception {
        var proxy = new AspectJProxyFactory(construct(type)); proxy.setProxyTargetClass(true); proxy.addAspect(new TenantSkipAspect());
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(dataSource), new AnnotationTransactionAttributeSource()));
        return type.cast(proxy.getProxy());
    }
    void createTable(Class<?> entity) {
        var info = TableInfoHelper.getTableInfo(entity); List<String> columns = new ArrayList<>();
        columns.add(info.getKeyColumn() + " BIGINT PRIMARY KEY");
        for (var field : info.getFieldList()) {
            var type = field.getPropertyType();
            String sqlType = type == Long.class ? "BIGINT" : type == Integer.class ? "INT" : type == LocalDateTime.class ? "TIMESTAMP(6)" : "VARCHAR(10000)";
            columns.add(field.getColumn() + " " + sqlType);
        }
        jdbc.execute("CREATE TABLE " + info.getTableName() + "(" + String.join(",", columns) + ")");
    }
    void merchant(long id) { jdbc.update("INSERT INTO merchant(id,merchant_no,name,status,created_at) VALUES(?,?,?,2,'2026-11-29 00:00:00')",id,"M"+id,"Merchant "+id); }
    void step(long id,int step,String deployed) {
        merchant(id);
        if(step>=3) jdbc.update("INSERT INTO merchant_pay_config(id,merchant_id,channel,status) VALUES(?,?,'wechat',1)", id,id);
        if(step>=4) jdbc.update("INSERT INTO merchant_miniapp(id,merchant_id,auth_status,deployed_version) VALUES(?,?,1,?)",id,id,deployed);
        if(step>=5) jdbc.update("INSERT INTO member_level_config(id,merchant_id,level) VALUES(?,?,1)",id,id);
    }
    long auditCount() { return jdbc.queryForObject("SELECT COUNT(*) FROM platform_operation_log", Long.class); }
    @Override public void close() { jdbc.execute("SHUTDOWN"); UserContext.clear(); TenantContext.clear(); }

    @Intercepts(@Signature(type=Executor.class,method="query",args={MappedStatement.class,Object.class,RowBounds.class,ResultHandler.class}))
    static class Queries implements Interceptor {
        final AtomicInteger count = new AtomicInteger();
        @Override public Object intercept(Invocation invocation) throws Throwable { count.incrementAndGet(); return invocation.proceed(); }
    }
}
