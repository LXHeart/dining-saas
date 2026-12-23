package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.OpeningProfileInput;
import com.dining.saas.module.merchant.service.OpeningProfileService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import static org.junit.jupiter.api.Assertions.*;

/** Direct production bean calls without a launcher must never manufacture deployment authority. */
@SpringBootTest(properties={"dining.opening.profile-enabled=true","dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningProfileDeploymentGateTest extends OpeningWriterW3Fixture {
    @Autowired OpeningProfileService profiles;
    /** "No bootstrap" means no installed session at all: drop the MENU session the parent fixture attached. */
    @org.junit.jupiter.api.BeforeEach void noDeployment(){closeLaunch();}
    @Test void directSaveWithoutBootstrapRefusesBeforeAnyBusinessSql(){
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{
            var error=assertThrows(BizException.class,()->profiles.save(S,new OpeningProfileInput("no-bootstrap","deployment",0,null,"KDS")));
            assertEquals(3013,error.getCode());assertEquals("COV_ENVIRONMENT_UNTRUSTED",error.getMessage());
            assertTrue(OpeningWriterW1aTest.SQL.isEmpty(),OpeningWriterW1aTest.SQL.toString());
        }finally{OpeningWriterW1aTest.tracing=false;}
        assertEquals(before,snapshot());
    }
    @Test void missingHistoricalRequestStillRequiresDeploymentBeforeSql(){
        OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{
            var error=assertThrows(BizException.class,()->profiles.request(S,"PROFILE_SAVE","no-bootstrap"));
            assertEquals(3013,error.getCode());assertEquals("COV_ENVIRONMENT_UNTRUSTED",error.getMessage());assertTrue(OpeningWriterW1aTest.SQL.isEmpty());
        }finally{OpeningWriterW1aTest.tracing=false;}
    }
}
