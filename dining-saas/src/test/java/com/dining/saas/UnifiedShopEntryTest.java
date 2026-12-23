package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.mini.service.*;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.security.ShopScopeResolver;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exact-token JDBC lookup with isolated H2, no Spring server, MySQL or WeChat calls. */
class UnifiedShopEntryTest {
    JdbcTemplate db; ShopEntryService entries; PlatformMiniapp platform;
    @BeforeEach void prepare(){
        db=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        db.execute("CREATE TABLE merchant(id BIGINT PRIMARY KEY,status INT)");
        db.execute("CREATE TABLE shop(id BIGINT PRIMARY KEY,merchant_id BIGINT,status INT,archived_at TIMESTAMP)");
        db.execute("CREATE TABLE dining_table(merchant_id BIGINT,shop_id BIGINT,qr_token VARCHAR(32) UNIQUE,status INT)");
        db.execute("CREATE TABLE shop_entry(merchant_id BIGINT,shop_id BIGINT,entry_token VARCHAR(34) UNIQUE)");
        db.update("INSERT INTO merchant VALUES(1,1),(2,1)");
        db.update("INSERT INTO shop VALUES(11,1,1,NULL),(22,2,1,NULL)");
        db.update("INSERT INTO dining_table VALUES(1,11,'aaaaaaaaaaaaaaaa',0),(2,22,'bbbbbbbbbbbbbbbb',1)");
        db.update("INSERT INTO shop_entry VALUES(1,11,'s_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'),(2,22,'s_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbb')");
        platform=new PlatformMiniapp("wx0123456789abcdef","platform-secret",new SecretCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="));
        entries=new ShopEntryService(db,mock(ShopScopeResolver.class),platform);
    }
    @AfterEach void clear(){TenantContext.clear();}
    @Test void samePlatformAppResolvesIndependentMerchants(){
        var a=entries.resolve("aaaaaaaaaaaaaaaa");var b=entries.resolve("bbbbbbbbbbbbbbbb");
        assertEquals(1,a.merchantId());assertEquals(2,b.merchantId());assertEquals("11",a.shopId());assertEquals("22",b.shopId());
        var resolver=new MiniAppIdResolver(platform);
        var appA=TenantContext.supplyWithTenant(a.merchantId(),()->resolver.requireAuthorizedByAppid("wx0123456789abcdef"));
        var appB=TenantContext.supplyWithTenant(b.merchantId(),()->resolver.requireAuthorizedByAppid("wx0123456789abcdef"));
        assertEquals(appA.getAppid(),appB.getAppid());assertNotEquals(appA.getMerchantId(),appB.getMerchantId());assertNull(TenantContext.peekTenantId());
    }
    @Test void shopLinkDoesNotInventTableContext(){assertEquals("SHOP",entries.resolve("s_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").kind());}
    @Test void missingArbitraryIdsAndInvalidCapabilitiesAreRejected(){
        for(String token:new String[]{"","1","merchantId=2","aaaaaaaaaaaaaaab","AAAAAAAAAAAAAAAA","' OR 1=1 --"})assertThrows(BizException.class,()->entries.resolve(token));
        assertThrows(BizException.class,()->entries.resolve(null));
    }
    @Test void disabledMerchantShopAndTableRejectBeforeIdentityExchange(){
        db.update("UPDATE merchant SET status=0 WHERE id=1");assertThrows(BizException.class,()->entries.resolve("aaaaaaaaaaaaaaaa"));
        db.update("UPDATE shop SET status=0 WHERE id=22");assertThrows(BizException.class,()->entries.resolve("bbbbbbbbbbbbbbbb"));
        db.update("UPDATE shop SET status=1 WHERE id=22");db.update("UPDATE dining_table SET status=3 WHERE merchant_id=2");assertThrows(BizException.class,()->entries.resolve("bbbbbbbbbbbbbbbb"));
    }
    @Test void rotatingOrRemovingEntryRevokesOldLookup(){db.update("DELETE FROM shop_entry WHERE merchant_id=1");assertThrows(BizException.class,()->entries.resolve("s_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"));}
    @Test void mismatchedApplicationAndMissingPlatformConfigFailClosed(){
        assertThrows(BizException.class,()->platform.require("wx1111111111111111",1L));
        assertThrows(BizException.class,()->new PlatformMiniapp("","",mock(SecretCipher.class)).application(1L));
        assertNull(new MiniAppIdResolver(platform).requireAuthorizedByAppid("wx0123456789abcdef").getMerchantId());
    }
}
