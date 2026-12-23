package com.dining.saas;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;

/** Real HTTP/SQL: tracked creation cannot acquire a plan without a verified creation launch. */
abstract class OpeningShopCreationGateCases extends OpeningWriterW1aFixture {
    @Override boolean useSyntheticCreationLaunch(){return false;}
    @Test void trackedCreateWithoutLaunchRejectsBeforeFirstBusinessWrite(){
        var before=snapshot();SQL.clear();tracing=true;
        var result=send("CREATE",body("CREATE","no-creation-launch"));tracing=false;
        assertAll(()->assertEquals(3013,result.path("code").asInt(),result.toString()),
                ()->assertEquals(before,snapshot()),
                ()->assertTrue(SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),SQL.toString()));
    }
}

class OpeningShopCreationGateTest extends OpeningShopCreationGateCases {}

abstract class OpeningTenantCreationGateCases extends OpeningWriterW2Fixture {
    @Override boolean useSyntheticCreationLaunch(){return false;}
    @Test void trackedCreateWithoutLaunchRejectsBeforeFirstBusinessWrite(){
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var result=send("ONBOARD");OpeningWriterW1aTest.tracing=false;
        assertAll(()->assertEquals(3013,result.path("code").asInt(),result.toString()),
                ()->assertEquals(before,snapshot()),
                ()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),OpeningWriterW1aTest.SQL.toString()));
    }
}

class OpeningTenantCreationGateTest extends OpeningTenantCreationGateCases {}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false",
        "dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
class OpeningLegacyShopCreationGateTest extends OpeningShopCreationGateCases {
    @Test void disabledWriterStillRequiresLaunchBeforeBusinessWrite(){trackedCreateWithoutLaunchRejectsBeforeFirstBusinessWrite();}
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=false","dining.opening.writer-w1b-enabled=false",
        "dining.opening.writer-w1c-enabled=false","dining.opening.writer-w2-enabled=false","dining.opening.writer-w3-enabled=false"})
class OpeningLegacyTenantCreationGateTest extends OpeningTenantCreationGateCases {
    @Test void disabledWriterStillRequiresLaunchBeforeBusinessWrite(){trackedCreateWithoutLaunchRejectsBeforeFirstBusinessWrite();}
}

/** W1A-TEST-001 (T-RESUME-W1A-20261112 independent QA): explicit tracked w1a=true variant of the shop creation gate.
 * Adds only an annotated variant; assertions are inherited verbatim from OpeningShopCreationGateTest. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dining.opening.writer-w1a-enabled=true","dining.opening.profile-enabled=true","dining.opening.check-material-enabled=true"})
class OpeningTrackedShopCreationGateTest extends OpeningShopCreationGateCases {}
