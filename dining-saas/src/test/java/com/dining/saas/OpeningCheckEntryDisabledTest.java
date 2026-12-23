package com.dining.saas;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import static org.junit.jupiter.api.Assertions.*;

/**
 * T-RESUME-CHECK-20261111. Both switches closed: the deployment gate still comes first, and with a valid permit
 * the existing closed answers stay exactly as before without touching the receipt, check/material or rehearsal tables.
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.profile-enabled=true","dining.opening.check-material-enabled=false","dining.opening.rehearsal-schema-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningCheckEntryDisabledTest extends OpeningCheckEntryFixture {
    static String closed(String entry){return rehearsal(entry)?TRIAL_CLOSED:CHECK_CLOSED;}

    @ParameterizedTest @MethodSource("entries")
    void noDeploymentPrecedesTheDisabledBranchWithoutAnySql(String entry){
        var before=snapshot();
        var command=direct(entry,"closed-no-deployment");OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{untrusted(command);assertTrue(OpeningWriterW1aTest.SQL.isEmpty(),OpeningWriterW1aTest.SQL.toString());}
        finally{OpeningWriterW1aTest.tracing=false;}
        assertEquals(before,snapshot());
        var http=request(entry,"closed-no-deployment-http");OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;JsonNode response;
        try{response=http.get();}finally{OpeningWriterW1aTest.tracing=false;}
        untrusted(response);for(String sql:OpeningWriterW1aTest.SQL)assertFalse(opening(sql),sql);
        assertEquals(before,snapshot());
    }

    @ParameterizedTest @MethodSource("entries")
    void validPermitKeepsTheClosedAnswerWithoutTouchingReceiptOrNewTables(String entry){
        valid();var before=snapshot();
        var command=direct(entry,"closed-valid");OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        try{refused(3013,closed(entry),command);}finally{OpeningWriterW1aTest.tracing=false;}
        assertFalse(OpeningWriterW1aTest.SQL.isEmpty());for(String sql:OpeningWriterW1aTest.SQL)assertFalse(opening(sql),sql);
        assertEquals(before,snapshot());
        refused(3013,closed(entry),request(entry,"closed-valid-http").get());assertEquals(before,snapshot());
    }

    @Test void currentScopeFailurePrecedesTheClosedAnswer(){
        valid();var check=input("CHECK_RUN","closed-scope");var trial=trial(true,"closed-scope");
        jdbc.update("UPDATE admin_user SET scope_mode='NONE' WHERE id=?",A);var before=snapshot();
        code(2003,()->checks.save(S,check));code(2003,()->checks.request(S,"MATERIAL_ADD","closed-scope"));
        code(2003,()->rehearsals.save(S,trial));code(2003,()->rehearsals.request(S,"TRIAL_STEP","closed-scope"));
        assertEquals(before,snapshot());
    }

    @Test void ordinaryReadsKeepTheirClosedAnswersWithoutADeployment(){
        var before=snapshot();
        for(String suffix:java.util.List.of("/checks","/materials","/checks/1"))refused(3013,CHECK_CLOSED,call(HttpMethod.GET,suffix,null));
        for(String suffix:java.util.List.of("/rehearsals","/rehearsals/TRIAL-1"))refused(3013,TRIAL_CLOSED,call(HttpMethod.GET,suffix,null));
        assertEquals(15,ok(call(HttpMethod.GET,"",null)).path("items").size());
        assertEquals(before,snapshot());
    }
}
