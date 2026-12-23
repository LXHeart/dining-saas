package com.dining.saas;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.dining.saas.config.MybatisPlusConfig;
import com.dining.saas.module.merchant.service.OpeningProductionTestSupport;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.module.order.mapper.RefundOrderMapper;
import com.dining.saas.module.stored.mapper.StoredRefundSegmentMapper;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class AuditIntegrationMigrationReadTest {
 @Test void frozenNewApplicationMappersReadBothMigratedSchemas()throws Exception{
  var results=new ArrayList<Object>();
  for(String schema:List.of("iq_audit_20261129_full","iq_audit_20261129_partial")){
   String url=OpeningProductionTestSupport.jdbcUrl().replace("/dining_saas?","/"+schema+"?");
   var ds=new DriverManagerDataSource(url,OpeningProductionTestSupport.required("DINING_TEST_DB_USERNAME"),OpeningProductionTestSupport.required("DINING_TEST_DB_PASSWORD"));ds.setConnectionProperties(OpeningProductionTestSupport.tlsProperties());var j=new JdbcTemplate(ds);
   var identity=j.queryForMap("SELECT DATABASE() db,@@port port,@@server_uuid uuid");assertEquals(schema,identity.get("db"));assertEquals(3467,((Number)identity.get("port")).intValue());assertEquals("fc538732-eb8a-11f1-8f21-9045aa859a76",identity.get("uuid"));
   var facts=j.queryForMap("SELECT (SELECT balance FROM stored_account WHERE id=204) stored_balance,(SELECT balance FROM point_account WHERE id=205) points,(SELECT COUNT(*) FROM point_flow) flows,(SELECT refunded_at FROM refund_order WHERE id=202) refunded_at");
   var config=new MybatisConfiguration();config.setMapUnderscoreToCamelCase(true);config.addMapper(OrderMapper.class);config.addMapper(RefundOrderMapper.class);config.addMapper(StoredRefundSegmentMapper.class);
   var bean=new MybatisSqlSessionFactoryBean();bean.setDataSource(ds);bean.setConfiguration(config);bean.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());var factory=bean.getObject();TenantContext.setTenantId(101L);
   try(var session=factory.openSession()){
    var order=session.getMapper(OrderMapper.class).selectById(201L);assertNotNull(order);assertNull(order.getRewardSnapshotJson());assertEquals(6,order.getStatus());
    var refund=session.getMapper(RefundOrderMapper.class).findByRefundNo("R-IQ-MIGRATION");assertEquals(1,refund.getStatus());assertNull(refund.getChannelStatus());assertNull(refund.getChannelResultJson());assertNull(refund.getChannelConfirmedAt());assertNull(refund.getPointEarnDue());assertNull(refund.getPointRecoveryState());assertNull(refund.getPointRecoveryJson());assertEquals(10,refund.getPointEarnBack());
    var segment=session.getMapper(StoredRefundSegmentMapper.class).findByRefundNoAndSeq("SR-IQ-MIGRATION",1);assertNotNull(segment);assertNull(segment.getStatus());assertNull(segment.getChannelStatus());assertNull(segment.getChannelResultJson());assertNull(segment.getChannelConfirmedAt());assertEquals("WX-OLD-ACCEPTANCE",segment.getWxRefundId());
    results.add(Map.of("identity",identity,"order",order,"refund",refund,"segment",segment,"oldAssetsFlows",facts,"result","PASS"));
   }finally{TenantContext.clear();}
   assertEquals(facts,j.queryForMap("SELECT (SELECT balance FROM stored_account WHERE id=204) stored_balance,(SELECT balance FROM point_account WHERE id=205) points,(SELECT COUNT(*) FROM point_flow) flows,(SELECT refunded_at FROM refund_order WHERE id=202) refunded_at"));
  }
  AuditIntegrationAccessTest.save("migration-application-read",Map.of("results",results,"boundary","current production Mapper and entity code against actual migrated MySQL; read only, no old-success reconciliation invoked"));
 }
}
