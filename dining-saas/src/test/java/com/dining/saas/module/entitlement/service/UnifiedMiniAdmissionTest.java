package com.dining.saas.module.entitlement.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.mini.service.PlatformMiniapp;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/** Actual identity SQL without any legacy merchant_miniapp table; no HTTP or external channel. */
class UnifiedMiniAdmissionTest {
    JdbcTemplate db; MiniAdmissionIdentity gate; CurrentUser user;
    @BeforeEach void setup(){
        db=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        db.execute("CREATE TABLE merchant(id BIGINT PRIMARY KEY,status INT)");
        db.execute("CREATE TABLE customer_identity(id BIGINT,merchant_id BIGINT,appid VARCHAR(32),status INT,token_version INT,member_id BIGINT)");
        db.execute("CREATE TABLE member(id BIGINT,merchant_id BIGINT,status INT,token_version INT)");
        db.update("INSERT INTO merchant VALUES(1,1),(2,1)");
        db.update("INSERT INTO customer_identity VALUES(11,1,'wx0123456789abcdef',1,0,NULL),(22,2,'wx0123456789abcdef',1,0,NULL)");
        gate=new MiniAdmissionIdentity(db,new PlatformMiniapp("wx0123456789abcdef","synthetic",new SecretCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")));
        user=new CurrentUser();user.setTokenType(TokenType.CUSTOMER);user.setMerchantId(1L);user.setUserId(11L);user.setAppid("wx0123456789abcdef");user.setTokenVersion(0);UserContext.set(user);TenantContext.setTenantId(1L);
    }
    @AfterEach void cleanup(){db.execute("DROP ALL OBJECTS");UserContext.clear();TenantContext.clear();}
    @Test void unifiedCustomerAllowedWithoutMerchantApplicationRow(){assertDoesNotThrow(gate::verify);user.setMerchantId(2L);user.setUserId(22L);TenantContext.setTenantId(2L);assertDoesNotThrow(gate::verify);}
    @Test void differentTenantAndRevokedCustomerStillRejected(){user.setUserId(22L);assertThrows(BizException.class,gate::verify);user.setUserId(11L);db.update("UPDATE customer_identity SET token_version=1 WHERE id=11");assertThrows(BizException.class,gate::verify);}
    @Test void disabledMerchantAndLinkedMemberStillRejected(){db.update("UPDATE merchant SET status=0 WHERE id=1");assertThrows(BizException.class,gate::verify);db.update("UPDATE merchant SET status=1 WHERE id=1");db.update("INSERT INTO member VALUES(33,1,0,0)");db.update("UPDATE customer_identity SET member_id=33 WHERE id=11");user.setMemberId(33L);assertThrows(BizException.class,gate::verify);}
    @Test void matchingCustomerRowCannotAuthorizeForeignApplication(){user.setAppid("wx1111111111111111");db.update("UPDATE customer_identity SET appid='wx1111111111111111' WHERE id=11");assertThrows(BizException.class,gate::verify);gate=new MiniAdmissionIdentity(db,new PlatformMiniapp("","",new SecretCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")));assertThrows(BizException.class,gate::verify);}
}
