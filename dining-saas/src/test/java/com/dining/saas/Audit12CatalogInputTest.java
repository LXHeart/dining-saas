package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.dish.dto.CatalogCommandInput;
import com.dining.saas.module.store.dto.HomePublicationInput;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Audit12CatalogInputTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void strictSystemFieldsAndMoneyAndIntentIdentity() throws Exception{
        var b=(ObjectNode)json.readTree("{\"requestId\":\"one\",\"shopId\":\"1\",\"categoryId\":\"2\",\"name\":\" 菜 \",\"price\":1800,\"unit\":\"份\",\"sort\":0,\"status\":1}");
        assertEquals("菜",CatalogCommandInput.publish(b,"one").name());
        assertThrows(BizException.class,()->CatalogCommandInput.publish(b,"two"));
        b.put("merchantId",99);assertThrows(BizException.class,()->CatalogCommandInput.publish(b,"one"));b.remove("merchantId");
        b.put("price",1.5);assertThrows(BizException.class,()->CatalogCommandInput.publish(b,"one"));
        b.put("price",-1);assertThrows(BizException.class,()->CatalogCommandInput.publish(b,"one"));
        b.put("price",0);b.put("status",0);assertEquals(0L,CatalogCommandInput.publish(b,"one").price());
        b.put("vipPrice",0);assertThrows(BizException.class,()->CatalogCommandInput.publish(b,"one"));b.putNull("vipPrice");
        b.put("imageUrl","javascript:alert(1)");assertThrows(BizException.class,()->CatalogCommandInput.publish(b,"one"));
        b.put("imageUrl","https://cdn.example.test/image.png");assertNotNull(CatalogCommandInput.publish(b,"one"));
        b.put("dishId","3");assertThrows(BizException.class,()->CatalogCommandInput.publish(b,"one"));b.put("expectedRevision","a".repeat(64));assertNotNull(CatalogCommandInput.publish(b,"one"));
    }
    @Test void homeWindowOffsetAndClosedRefs() throws Exception{
        var b=(ObjectNode)json.readTree("{\"shopId\":\"1\",\"title\":\"推荐\",\"sort\":0,\"status\":1,\"startAt\":\"2026-12-01T04:00:00Z\",\"endAt\":\"2026-12-01T12:01:00+08:00\",\"items\":[{\"dishId\":\"2\"}]}");
        assertEquals(12,HomePublicationInput.parse(b,null,false).startAt().getHour());
        b.put("startAt","2026-12-01T04:00:00.123Z");assertEquals(123_000_000,HomePublicationInput.parse(b,null,false).startAt().getNano());
        b.put("startAt","2026-12-01T04:00:00.1234Z");assertThrows(BizException.class,()->HomePublicationInput.parse(b,null,false));b.put("startAt","2026-12-01T04:00:00Z");
        b.put("endAt","2026-12-01T12:00:00+08:00");assertThrows(BizException.class,()->HomePublicationInput.parse(b,null,false));
        b.put("endAt","2026-12-01T12:01:00");assertThrows(BizException.class,()->HomePublicationInput.parse(b,null,false));
        b.putNull("endAt");((ObjectNode)b.path("items").get(0)).put("refType",2);assertThrows(BizException.class,()->HomePublicationInput.parse(b,null,false));
        ((ObjectNode)b.path("items").get(0)).remove("refType");((com.fasterxml.jackson.databind.node.ArrayNode)b.path("items")).addObject().put("dishId","2");assertThrows(BizException.class,()->HomePublicationInput.parse(b,null,false));
    }
    @Test void publicHomeWindowIncludesStartAndExcludesExactMillisecondEnd(){
        var bm=org.mockito.Mockito.mock(com.dining.saas.module.store.mapper.HomeBlockMapper.class);
        var im=org.mockito.Mockito.mock(com.dining.saas.module.store.mapper.HomeBlockItemMapper.class);
        var dm=org.mockito.Mockito.mock(com.dining.saas.module.dish.mapper.DishMapper.class);
        var shop=org.mockito.Mockito.mock(com.dining.saas.module.store.service.ShopViewService.class);
        var block=new com.dining.saas.module.store.entity.HomeBlock();block.setId(9L);block.setMerchantId(1L);block.setShopId(2L);block.setStatus(1);
        block.setStartAt(java.time.LocalDateTime.parse("2026-12-01T12:00:00.123"));block.setEndAt(block.getStartAt().plusSeconds(1));
        org.mockito.Mockito.when(bm.selectById(9L)).thenReturn(block);
        org.mockito.Mockito.when(im.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(java.util.List.of());
        com.dining.saas.tenant.TenantContext.setTenantId(1L);
        try {
            for(var pair:java.util.List.of(java.util.Map.entry("2026-12-01T04:00:00.122Z",false),java.util.Map.entry("2026-12-01T04:00:00.123Z",true),java.util.Map.entry("2026-12-01T04:00:01.122Z",true),java.util.Map.entry("2026-12-01T04:00:01.123Z",false))){
                var clock=java.time.Clock.fixed(java.time.Instant.parse(pair.getKey()),java.time.ZoneOffset.UTC);
                var service=new com.dining.saas.module.store.service.HomeBlockService(clock,bm,im,dm,shop);
                if(pair.getValue())assertTrue(service.items(9L).isEmpty());else assertThrows(BizException.class,()->service.items(9L),pair.getKey());
            }
        } finally { com.dining.saas.tenant.TenantContext.clear(); }
    }

}
