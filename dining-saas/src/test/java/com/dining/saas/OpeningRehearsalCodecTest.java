package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.service.*;
import com.dining.saas.module.merchant.dto.OpeningRehearsalInput;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningRehearsalMachine.*;
import static com.dining.saas.module.merchant.service.OpeningRehearsalCodec.*;
import static org.junit.jupiter.api.Assertions.*;


class OpeningRehearsalCodecTest {
    Trial sample(){
        var sources=OpeningRehearsalInput.DOMAINS.stream().map(key->{var p=key.split("\\.");return new ShopOpeningService.SourceVersion(p[0],p[0].equals("SHOP")?"21":"11",p[1],"3","INCOMPLETE");}).toList();
        return new Trial("TRIAL-71","21","1","SIMULATION",true,Stage.AWAITING_SIM_PAYMENT,Scenario.BOTH_UNKNOWN_ONCE,"opening-local-v1","41","2",sources,
                new Item("51","52","测试菜品","默认",1,4800,4800),new Table("61","A01"),"KDS",false,false,"31",1794268800000L,1794268800000L);
    }
    @Test void canonicalRoundTripPreservesFrozenValueAndStringIds(){var t=sample();assertEquals(t,decode(1,tree(t).toString(),11,21));assertThrows(UnsupportedOperationException.class,()->t.sourceVersions().clear());assertEquals(64,hash(t).length());assertNotEquals(hash(t),definitionHash(t));}
    @Test void definitionsIgnoreOnlyMutableState(){var t=sample();var n=tree(t).put("version","2").put("stage","SIM_PAYMENT_UNKNOWN").put("updatedAt",t.updatedAt()+1);var next=decode(1,n.toString(),11,21);assertEquals(definitionHash(t),definitionHash(next));assertNotEquals(hash(t),hash(next));((ObjectNode)n.get("item")).put("dishName","已改名");assertNotEquals(definitionHash(t),definitionHash(decode(1,n.toString(),11,21)));}
    @ParameterizedTest @ValueSource(strings={"orderNo","paymentNo","refundNo","kitchenId","merchantId","requestId","resultHash"})
    void formalOrUndeclaredFieldsAreRejected(String field){assertCorrupt(tree(sample()).put(field,"1"));}
    @ParameterizedTest @ValueSource(strings={"simulationOnly","simulatedPaid","simulatedRefunded","version","createdAt","item","table","sourceVersions","createdBy"})
    void missingFieldsCannotBeDefaulted(String field){var n=tree(sample());n.remove(field);assertCorrupt(n);}
    @ParameterizedTest @ValueSource(strings={"environment","stage","scenario","checkerVersion","fulfillmentMode"})
    void unknownEnumerationsAreRejected(String field){assertCorrupt(tree(sample()).put(field,"unknown"));}
    @Test void moneyAndQuantityCannotBeCoercedOrInflated(){
        for(String field:List.of("unitAmount","totalAmount","quantity")){var n=tree(sample());((ObjectNode)n.get("item")).put(field,"1");assertCorrupt(n);}
        var n=tree(sample());((ObjectNode)n.get("item")).put("quantity",2);assertCorrupt(n);
        n=tree(sample());((ObjectNode)n.get("item")).put("unitAmount",-1).put("totalAmount",-1);assertCorrupt(n);
        n=tree(sample());((ObjectNode)n.get("item")).put("totalAmount",4801);assertCorrupt(n);
        n=tree(sample());((ObjectNode)n.get("item")).put("unitAmount",9007199254740992L).put("totalAmount",9007199254740992L);assertCorrupt(n);
    }
    @Test void rejectsInconsistentStateAndTimeAndCrossScope(){
        assertCorrupt(tree(sample()).put("simulationOnly",false));assertCorrupt(tree(sample()).put("simulatedPaid",true));assertCorrupt(tree(sample()).put("simulatedRefunded",true));
        assertCorrupt(tree(sample()).put("updatedAt",sample().createdAt()-1));assertCorrupt(tree(sample()).put("updatedAt",sample().createdAt()+1));assertCorrupt(tree(sample()).put("createdAt",0));
        assertCorrupt(tree(sample()).put("shopId","22"));assertCorrupt(tree(sample()).put("version","01"));
        var n=tree(sample());((ObjectNode)n.get("sourceVersions").get(0)).put("scopeId","22");assertCorrupt(n);
        assertThrows(BizException.class,()->decode(1,tree(sample()).toString(),12,21));
    }
    @Test void rejectsUnknownContractDuplicateKeysAndTrailingJson(){String raw=tree(sample()).toString();assertThrows(BizException.class,()->decode(2,raw,11,21));assertThrows(BizException.class,()->decode(1,raw+" {}",11,21));assertThrows(BizException.class,()->decode(1,raw.substring(0,raw.length()-1)+",\"version\":\"1\"}",11,21));}
    @Test void featureOffMakesNoDatabaseCallsAndWriteFlagAlwaysFails(){
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var ds=new org.springframework.jdbc.datasource.AbstractDataSource(){
            public java.sql.Connection getConnection(){calls.incrementAndGet();throw new AssertionError("Unexpected C0 database access");}
            public java.sql.Connection getConnection(String user,String password){return getConnection();}
        };
        var jdbc=new JdbcTemplate(ds);assertFalse(new OpeningRehearsalStore(jdbc,false,false).enabled());
        assertThrows(IllegalStateException.class,()->new OpeningRehearsalStore(jdbc,false,true));
        assertThrows(IllegalStateException.class,()->new OpeningRehearsalStore(jdbc,true,true));assertEquals(0,calls.get());
    }

    void assertCorrupt(ObjectNode n){var ex=assertThrows(BizException.class,()->decode(1,n.toString(),11,21));assertEquals(3013,ex.getCode());}
}
