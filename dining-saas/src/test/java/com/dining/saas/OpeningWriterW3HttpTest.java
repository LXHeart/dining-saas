package com.dining.saas;

import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual servlet routes, including both legacy combo aliases; no mocked controllers. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w3-enabled=true"})
@Import(OpeningWriterW1aTest.Observation.class)
class OpeningWriterW3HttpTest extends OpeningWriterW3Fixture {
    enum Route {CATEGORY_CREATE,CATEGORY_UPDATE,CATEGORY_DELETE,DISH_CREATE,DISH_UPDATE,STATUS,SOLD_OUT,PRICE,
        SPEC_CREATE,SPEC_UPDATE,SPEC_DELETE,COMBO_CREATE,COMBO_UPDATE,COMBO_ADD,COMBO_UPSERT,COMBO_REMOVE,
        ALIAS_ADD,ALIAS_REMOVE,KITCHEN_SOLD_OUT,KITCHEN_AVAILABLE}
    record Request(HttpMethod method,String path,Object body){}
    @Autowired TestRestTemplate http;
    @Autowired JwtUtil jwt;
    String token(){return jwt.generate(A,TokenType.ADMIN,M,true,Set.of(),false,0,0);}
    Request request(Route op){return switch(op){
        case CATEGORY_CREATE -> new Request(HttpMethod.POST,"/admin/dish/category",Map.of("shopId",S,"name","HTTP category"));
        case CATEGORY_UPDATE -> new Request(HttpMethod.PUT,"/admin/dish/category/"+CATEGORY,Map.of("name","HTTP category"));
        case CATEGORY_DELETE -> new Request(HttpMethod.DELETE,"/admin/dish/category/"+EMPTY_CATEGORY,null);
        case DISH_CREATE -> new Request(HttpMethod.POST,"/admin/dish",Map.of("shopId",S,"categoryId",CATEGORY,"name","HTTP dish","price",200));
        case DISH_UPDATE -> new Request(HttpMethod.PUT,"/admin/dish/"+DISH,Map.of("id",COMBO,"name","HTTP dish"));
        case STATUS -> new Request(HttpMethod.POST,"/admin/dish/"+DISH+"/status",Map.of("status",0));
        case SOLD_OUT -> new Request(HttpMethod.POST,"/admin/dish/"+DISH+"/sold-out",null);
        case PRICE -> new Request(HttpMethod.PUT,"/admin/dish/"+DISH+"/price",Map.of("price",200));
        case SPEC_CREATE -> new Request(HttpMethod.POST,"/admin/dish/"+DISH+"/spec",Map.of("specGroup","Size","specValue","HTTP spec"));
        case SPEC_UPDATE -> new Request(HttpMethod.PUT,"/admin/dish/spec/"+SPEC,Map.of("specValue","HTTP spec"));
        case SPEC_DELETE -> new Request(HttpMethod.DELETE,"/admin/dish/spec/"+SPEC,null);
        case COMBO_CREATE -> new Request(HttpMethod.POST,"/admin/combo",Map.of("shopId",S,"categoryId",CATEGORY,"name","HTTP combo","price",200,"type",1));
        case COMBO_UPDATE -> new Request(HttpMethod.PUT,"/admin/combo/"+COMBO,Map.of("name","HTTP combo"));
        case COMBO_ADD,COMBO_UPSERT -> new Request(HttpMethod.POST,"/admin/combo/"+COMBO+"/items",Map.of("dishId",DISH,"qty",op==Route.COMBO_ADD?2:3));
        case COMBO_REMOVE -> new Request(HttpMethod.DELETE,"/admin/combo/"+COMBO+"/item/"+ITEM,null);
        case ALIAS_ADD -> new Request(HttpMethod.POST,"/admin/dish/combo/"+COMBO+"/items",Map.of("dishId",DISH,"qty",0));
        case ALIAS_REMOVE -> new Request(HttpMethod.DELETE,"/admin/dish/combo/item/"+ITEM,null);
        case KITCHEN_SOLD_OUT,KITCHEN_AVAILABLE -> new Request(HttpMethod.POST,"/admin/kitchen/dish/sold-out",Map.of("dishId",DISH,"soldOut",op==Route.KITCHEN_SOLD_OUT));
    };}
    JsonNode call(Request req){var h=new HttpHeaders();h.setBearerAuth(token());h.setContentType(MediaType.APPLICATION_JSON);var response=http.exchange(req.path,req.method,new HttpEntity<>(req.body,h),JsonNode.class);assertEquals(HttpStatus.OK,response.getStatusCode());assertNotNull(response.getBody());return response.getBody();}
    void prepare(Route op){if(op==Route.COMBO_ADD||op==Route.ALIAS_ADD)jdbc.update("DELETE FROM combo_item WHERE id=?",ITEM);if(op==Route.KITCHEN_AVAILABLE)jdbc.update("UPDATE dish SET sold_out=1,sold_out_at=NOW(3) WHERE id=?",DISH);}
    @ParameterizedTest @EnumSource(Route.class)
    void everyHttpWriteHasOneMenuIncrementAndItsOriginalResponse(Route op){
        prepare(op);var result=call(request(op));assertEquals(0,result.path("code").asInt(),result.toString());
        assertEquals(Map.of("SHOP:"+S+":MENU",1L),sources());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_revision WHERE merchant_id=?",Integer.class,OTHER));
        switch(op){
            case CATEGORY_CREATE -> assertEquals(S,jdbc.queryForObject("SELECT shop_id FROM dish_category WHERE id=?",Long.class,result.path("data").asLong()));
            case CATEGORY_UPDATE -> assertEquals("HTTP category",jdbc.queryForObject("SELECT name FROM dish_category WHERE id=?",String.class,CATEGORY));
            case CATEGORY_DELETE -> assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dish_category WHERE id=?",Integer.class,EMPTY_CATEGORY));
            case DISH_CREATE,COMBO_CREATE -> assertEquals(op==Route.DISH_CREATE?1:2,jdbc.queryForObject("SELECT type FROM dish WHERE merchant_id=? AND shop_id=? AND id=?",Integer.class,M,S,result.path("data").asLong()));
            case DISH_UPDATE -> {assertEquals("HTTP dish",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,DISH));assertEquals("Combo",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,COMBO));}
            case COMBO_UPDATE -> assertEquals("HTTP combo",jdbc.queryForObject("SELECT name FROM dish WHERE id=?",String.class,COMBO));
            case STATUS -> assertEquals(0,jdbc.queryForObject("SELECT status FROM dish WHERE id=?",Integer.class,DISH));
            case PRICE -> assertEquals(200L,jdbc.queryForObject("SELECT price FROM dish WHERE id=?",Long.class,DISH));
            case SOLD_OUT,KITCHEN_SOLD_OUT -> {assertEquals(1,jdbc.queryForObject("SELECT sold_out FROM dish WHERE id=?",Integer.class,DISH));assertNotNull(jdbc.queryForObject("SELECT sold_out_at FROM dish WHERE id=?",java.sql.Timestamp.class,DISH));}
            case KITCHEN_AVAILABLE -> {assertEquals(0,jdbc.queryForObject("SELECT sold_out FROM dish WHERE id=?",Integer.class,DISH));assertNull(jdbc.queryForObject("SELECT sold_out_at FROM dish WHERE id=?",java.sql.Timestamp.class,DISH));}
            case SPEC_CREATE -> assertEquals(DISH,jdbc.queryForObject("SELECT dish_id FROM dish_spec WHERE id=?",Long.class,result.path("data").asLong()));
            case SPEC_UPDATE -> assertEquals("HTTP spec",jdbc.queryForObject("SELECT spec_value FROM dish_spec WHERE id=?",String.class,SPEC));
            case SPEC_DELETE -> assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM dish_spec WHERE id=?",Integer.class,SPEC));
            case COMBO_ADD,COMBO_UPSERT,ALIAS_ADD -> assertEquals(op==Route.COMBO_ADD?2:op==Route.COMBO_UPSERT?3:1,jdbc.queryForObject("SELECT qty FROM combo_item WHERE combo_id=? AND dish_id=?",Integer.class,COMBO,DISH));
            case COMBO_REMOVE,ALIAS_REMOVE -> assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM combo_item WHERE id=?",Integer.class,ITEM));
        }
    }
    @ParameterizedTest @EnumSource(Route.class)
    void signedSuperClaimCannotReplaceCurrentWritePermission(Route op){
        prepare(op);jdbc.update("UPDATE admin_user SET is_super=0 WHERE id=?",A);var before=snapshot();
        assertEquals(2003,call(request(op)).path("code").asInt());assertEquals(before,snapshot());
    }
    @Test void mismatchedSpecAndComboPathsRejectBeforeWriting(){
        var before=snapshot();assertEquals(1000,call(new Request(HttpMethod.POST,"/admin/dish/"+DISH+"/spec",Map.of("dishId",COMBO,"specGroup","Size","specValue","bad"))).path("code").asInt());
        assertEquals(2003,call(new Request(HttpMethod.DELETE,"/admin/combo/"+DISH+"/item/"+ITEM,null)).path("code").asInt());assertEquals(before,snapshot());
    }
}

/** Run the explicitly selected catalog scope checks with the new writer enabled. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w3-enabled=true"})
class OpeningWriterW3ScopeTest extends CatalogShopScopeCases {
    @Override void clear(){jdbc.update("DELETE FROM opening_source_revision WHERE merchant_id IN (?,?)",M,OTHER);super.clear();}
}
