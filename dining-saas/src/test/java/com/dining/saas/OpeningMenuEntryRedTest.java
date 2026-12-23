package com.dining.saas;

import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Initial red examples on the earliest observable point PUT /admin/dish/{id}/price, both writer modes, real HTTP.
 *  MENU-AD006: Observation is imported so OpeningWriterW1aTest.SQL is actually captured;
 *  without it the "no DML"/"no source SQL" stream assertions were tautologically true
 *  (empty list). Same configuration as OpeningWriterW3HttpTest (same fixture, real HTTP). */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningMenuTrackedEntryRedTest extends OpeningWriterW3Fixture {
    @Autowired TestRestTemplate http;
    @Autowired JwtUtil jwt;
    String token(){return jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0);}
    JsonNode call(HttpMethod method,String path,Object body){
        var h=new HttpHeaders();h.setBearerAuth(token());h.setContentType(MediaType.APPLICATION_JSON);
        var response=http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class);assertNotNull(response.getBody());return response.getBody();
    }
    @ParameterizedTest @ValueSource(strings={"MISSING","VALID"})
    void priceChangeRequiresDeploymentAndPersistsOnlyWithPermit(String mode){
        if(mode.equals("MISSING"))closeLaunch();
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var result=call(HttpMethod.PUT,"/admin/dish/"+DISH+"/price",Map.of("price",200));OpeningWriterW1aTest.tracing=false;
        if(mode.equals("MISSING"))assertAll(()->assertEquals(3013,result.path("code").asInt(),result.toString()),
                ()->assertEquals(before,snapshot()),
                ()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),"missing deployment must precede DML"));
        else {assertEquals(0,result.path("code").asInt(),result.toString());
            assertEquals(200L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
            assertEquals(Map.of("SHOP:"+S+":MENU",1L),sources());}
    }
}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w3-enabled=false"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningMenuLegacyEntryRedTest extends OpeningWriterW3Fixture {
    @Autowired TestRestTemplate http;
    @Autowired JwtUtil jwt;
    String token(){return jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0);}
    JsonNode call(HttpMethod method,String path,Object body){
        var h=new HttpHeaders();h.setBearerAuth(token());h.setContentType(MediaType.APPLICATION_JSON);
        var response=http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class);assertNotNull(response.getBody());return response.getBody();
    }
    @ParameterizedTest @ValueSource(strings={"MISSING","VALID"})
    void legacyPriceChangeAlsoRequiresDeploymentAndKeepsZeroSourceSql(String mode){
        if(mode.equals("MISSING"))closeLaunch();
        var before=snapshot();OpeningWriterW1aTest.SQL.clear();OpeningWriterW1aTest.tracing=true;
        var result=call(HttpMethod.PUT,"/admin/dish/"+DISH+"/price",Map.of("price",200));OpeningWriterW1aTest.tracing=false;
        if(mode.equals("MISSING"))assertAll(()->assertEquals(3013,result.path("code").asInt(),result.toString()),
                ()->assertEquals(before,snapshot()),
                ()->assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.startsWith("INSERT ")||q.startsWith("UPDATE ")||q.startsWith("DELETE ")),"missing deployment must precede DML"));
        else {assertEquals(0,result.path("code").asInt(),result.toString());
            assertEquals(200L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
            assertTrue(sources().isEmpty());
            assertTrue(OpeningWriterW1aTest.SQL.stream().noneMatch(q->q.toLowerCase(Locale.ROOT).contains("opening_source_revision")||q.toLowerCase(Locale.ROOT).contains("opening_source_coverage")));}
    }
}
