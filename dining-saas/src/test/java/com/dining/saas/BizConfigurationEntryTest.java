package com.dining.saas;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.dish.controller.SkuController;
import com.dining.saas.module.dish.entity.*;
import com.dining.saas.module.dish.mapper.*;
import com.dining.saas.module.dish.service.*;
import com.dining.saas.module.merchant.entity.Shop;
import com.dining.saas.module.merchant.mapper.ShopMapper;
import com.dining.saas.module.merchant.service.OpeningTableWriterTx;
import com.dining.saas.module.table.controller.TableConfigController;
import com.dining.saas.module.table.entity.*;
import com.dining.saas.module.table.mapper.*;
import com.dining.saas.module.table.service.TableConfigService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Service/controller entry checks with resolved authorization, mapper and writer boundaries substituted. */
class BizConfigurationEntryTest {
    static final ShopScope ALL=new ShopScope(ShopScope.Mode.ALL,Set.of(),1);
    @BeforeEach void tenant() {
        TenantContext.setTenantId(7L);
        var actor=new CurrentUser(); actor.setMerchantId(7L); actor.setUserId(9L); actor.setTokenType(TokenType.ADMIN); UserContext.set(actor);
        var builder=new MapperBuilderAssistant(new MybatisConfiguration(),"biz-config-test");
        for(Class<?> type:List.of(DiningTable.class,Sku.class,SkuStock.class)) TableInfoHelper.initTableInfo(builder,type);
    }
    @AfterEach void clear() {TenantContext.clear();UserContext.clear();}
    static final class Tables {
        final TableAreaMapper areas=mock(TableAreaMapper.class);
        final DiningTableMapper rows=mock(DiningTableMapper.class);
        final ShopMapper shops=mock(ShopMapper.class);
        final ShopScopeResolver scopes=mock(ShopScopeResolver.class);
        final IdGenerator ids=mock(IdGenerator.class);
        final OpeningTableWriterTx writer=mock(OpeningTableWriterTx.class);
        final TableConfigService service=new TableConfigService(areas,rows,mock(DiningSessionMapper.class),shops,scopes,ids,writer);
        DiningTable planned;
        Tables() {
            when(scopes.current()).thenReturn(ALL);when(scopes.requireWrite("account:manage")).thenReturn(ALL);
            var shop=new Shop(); shop.setId(11L);shop.setMerchantId(7L);when(shops.selectById(11L)).thenReturn(shop);
            when(ids.nextId()).thenReturn(101L);
            when(writer.createTable(any(),any())).thenAnswer(call->{
                planned=call.getArgument(0);Function<DiningTable,TableConfigService.CreateTableResult> work=call.getArgument(1);
                return work.apply(planned);
            });
            doAnswer(call->{planned=call.getArgument(1);Consumer<DiningTable> work=call.getArgument(2);work.accept(planned);return null;})
                    .when(writer).update(anyLong(),any(),any());
        }
        DiningTable input(String number,Integer seats) {
            var input=new DiningTable();input.setShopId(11L);input.setTableNo(number);input.setSeats(seats);return input;
        }
        DiningTable existing() {
            var row=input("A01",4);row.setId(101L);row.setMerchantId(7L);row.setStatus(0);
            when(rows.selectOne(any())).thenReturn(row);return row;
        }
    }
    static final class Stock {
        final SkuMapper skus=mock(SkuMapper.class);
        final SkuStockMapper rows=mock(SkuStockMapper.class);
        final CatalogAccess access=mock(CatalogAccess.class);
        final ShopScopeResolver scopes=mock(ShopScopeResolver.class);
        final SkuStockService service=new SkuStockService(skus,rows,mock(IdGenerator.class),access,scopes);
        Stock() {
            var sku=new Sku();sku.setId(30L);sku.setMerchantId(7L);sku.setDishId(20L);
            when(skus.selectById(30L)).thenReturn(sku);when(skus.selectOne(any())).thenReturn(sku);
            when(scopes.requireWrite("dish:price:edit")).thenReturn(ALL);
        }
        SkuStock row(int total,int consumed,int version) {
            var s=new SkuStock();s.setSkuId(30L);s.setStockDate(LocalDate.of(2026,12,4));s.setTotalQty(total);s.setSoldQty(consumed);s.setVersion(version);return s;
        }
    }

    @Test void configurationReadIsSixFieldProjectionAndNeverExposesQrOrSession() {
        Tables h=new Tables();var row=h.existing();row.setAreaId(21L);row.setQrToken("secret-token");row.setSessionId(99L);
        when(h.rows.selectList(any())).thenReturn(List.of(row));
        var result=new TableConfigController(h.service).tables(11L).getData();
        var json=new ObjectMapper().valueToTree(result.get(0));var fields=new HashSet<String>();json.fieldNames().forEachRemaining(fields::add);
        assertEquals(Set.of("tableId","shopId","areaId","tableNo","seats","status"),fields);
        assertEquals("A01",json.path("tableNo").asText());
        verifyNoInteractions(h.writer);
    }

    @Test void tableListRequiresAnAuthorizedConcreteShopBeforeReadingRows() {
        Tables h=new Tables();when(h.scopes.current()).thenReturn(new ShopScope(ShopScope.Mode.SET,Set.of(11L),1));
        assertThrows(BizException.class,()->h.service.tables(12L));
        assertEquals(1001,assertThrows(BizException.class,()->h.service.tables(null)).getCode());
        verifyNoInteractions(h.rows);
    }

    @Test void createNormalizesBeforeWriterPlanAndPreservesDefaultSeats() {
        Tables h=new Tables();var input=h.input("  A02  ",null);
        var result=h.service.createTable(input);
        assertEquals("A02",h.planned.getTableNo());assertEquals("  A02  ",input.getTableNo());
        var captured=ArgumentCaptor.forClass(DiningTable.class);verify(h.rows).insert(captured.capture());
        assertEquals("A02",captured.getValue().getTableNo());assertEquals(4,captured.getValue().getSeats());
        assertEquals("A02",result.tableNo());
    }

    @Test void blankAndInvalidCapacityStopBeforeWriterPlanning() {
        for(var bad:List.of("", "   ", "A".repeat(33))) {
            Tables h=new Tables();assertThrows(BizException.class,()->h.service.createTable(h.input(bad,4)));
            assertThrows(BizException.class,()->h.service.updateTable(101L,h.input(bad,4)));verifyNoInteractions(h.writer,h.rows);
        }
        for(int seats:new int[]{0,-1}) {
            Tables h=new Tables();assertEquals(1001,assertThrows(BizException.class,()->h.service.createTable(h.input("A01",seats))).getCode());
            verifyNoInteractions(h.writer,h.rows);
        }
    }

    @Test void updateNormalizesBeforePlanRejectsShopMoveAndRetainsPartialUpdateSemantics() {
        Tables h=new Tables();h.existing();h.service.updateTable(101L,h.input(" A02 ",6));
        assertEquals("A02",h.planned.getTableNo());var changed=ArgumentCaptor.forClass(DiningTable.class);verify(h.rows).updateById(changed.capture());
        assertEquals("A02",changed.getValue().getTableNo());assertEquals(6,changed.getValue().getSeats());assertNull(changed.getValue().getQrToken());
        Tables partial=new Tables();partial.existing();partial.service.updateTable(101L,partial.input(null,null));assertNull(partial.planned.getTableNo());
        Tables moved=new Tables();moved.existing();var input=moved.input("A03",4);input.setShopId(12L);
        assertEquals(2003,assertThrows(BizException.class,()->moved.service.updateTable(101L,input)).getCode());
        verify(moved.rows,never()).updateById(any(DiningTable.class));
    }

    @Test void crossShopAreaAndDuplicateNumberIncludingConcurrentConflictAreReadableFailures() {
        Tables foreign=new Tables();var area=new TableArea();area.setId(21L);area.setShopId(12L);when(foreign.areas.selectById(21L)).thenReturn(area);
        var input=foreign.input("A02",4);input.setAreaId(21L);
        assertEquals(2003,assertThrows(BizException.class,()->foreign.service.createTable(input)).getCode());
        verify(foreign.rows,never()).insert(any(DiningTable.class));
        Tables duplicate=new Tables();when(duplicate.rows.selectCount(any())).thenReturn(1L);
        assertEquals("桌号已存在：A01",assertThrows(BizException.class,()->duplicate.service.createTable(duplicate.input(" A01 ",4))).getMessage());
        Tables race=new Tables();when(race.rows.insert(any(DiningTable.class))).thenThrow(new DuplicateKeyException("Duplicate entry for key dining_table.uk_merchant_shop_table"));
        assertEquals("桌号已存在：A01",assertThrows(BizException.class,()->race.service.createTable(race.input("A01",4))).getMessage());
        Tables edit=new Tables();edit.existing();when(edit.rows.updateById(any(DiningTable.class))).thenThrow(new DuplicateKeyException("Duplicate entry for key uk_merchant_shop_table"));
        assertEquals("桌号已存在：A02",assertThrows(BizException.class,()->edit.service.updateTable(101L,edit.input("A02",4))).getMessage());
    }

    @Test void stockViewDistinguishesUnsetZeroAndConsumedWithoutWriting() {
        Stock h=new Stock();var day=LocalDate.of(2026,12,4);
        assertEquals(new SkuStockService.StockView(30L,day,null,0,null),h.service.view(30L,day));
        when(h.rows.selectOne(any())).thenReturn(h.row(0,0,0));
        assertEquals(new SkuStockService.StockView(30L,day,0,0,0),h.service.view(30L,day));
        when(h.rows.selectOne(any())).thenReturn(h.row(2,5,3));
        assertEquals(new SkuStockService.StockView(30L,day,2,5,3),h.service.view(30L,day));
        verify(h.rows,never()).insertTotal(anyLong(),anyLong(),anyLong(),any(),any());
        verify(h.scopes,never()).requireWrite(any());verify(h.access,times(3)).dish(20L);
    }

    @Test void stockObjectScopeFailureStopsBeforeStockRead() {
        Stock h=new Stock();when(h.access.dish(20L)).thenThrow(CatalogAccess.denied());
        assertEquals(2003,assertThrows(BizException.class,()->h.service.view(30L,LocalDate.of(2026,12,4))).getCode());
        verifyNoInteractions(h.rows);
    }

    @Test void stockVersionConflictNeverOverwritesAndLowerTotalRetainsConsumption() {
        Stock h=new Stock();var day=LocalDate.of(2026,12,4);when(h.rows.selectOne(any())).thenReturn(h.row(10,5,3));
        assertThrows(BizException.class,()->h.service.setTotal(30L,day,2,2));
        assertThrows(BizException.class,()->h.service.setTotal(30L,day,2,null));
        verify(h.rows,never()).updateTotalWithVersion(anyLong(),any(),any(),anyInt());
        when(h.rows.updateTotalWithVersion(30L,day,2,3)).thenReturn(1);
        when(h.rows.selectOne(any())).thenReturn(h.row(10,5,3),h.row(2,5,4));
        assertEquals(new SkuStockService.StockView(30L,day,2,5,4),h.service.setTotal(30L,day,2,3));
        verify(h.rows).updateTotalWithVersion(30L,day,2,3);
    }

    @Test void stockControllerUsesShanghaiDateAndExplicitDateUnchanged() {
        var service=mock(SkuStockService.class);var controller=new SkuController(service,java.time.Clock.systemUTC());
        var today=LocalDate.now(ZoneId.of("Asia/Shanghai"));controller.stock(30L,null);
        var date=ArgumentCaptor.forClass(LocalDate.class);verify(service).view(eq(30L),date.capture());
        assertTrue(date.getValue().equals(today)||date.getValue().equals(LocalDate.now(ZoneId.of("Asia/Shanghai"))));
        var explicit=LocalDate.of(2026,1,1);controller.stock(30L,explicit);verify(service).view(30L,explicit);
        controller.setStock(30L,explicit,new SkuController.StockRequest(0,null));verify(service).setTotal(30L,explicit,0,null);
    }

    @Test void controllerPermissionsKeepConfigurationAndOperationsSeparate() throws Exception {
        assertEquals("account:manage",TableConfigController.class.getMethod("tables",Long.class).getAnnotation(RequirePermission.class).value());
        assertEquals("dish:view",SkuController.class.getMethod("stock",Long.class,LocalDate.class).getAnnotation(RequirePermission.class).value());
        assertEquals("dish:price:edit",SkuController.class.getMethod("setStock",Long.class,LocalDate.class,SkuController.StockRequest.class).getAnnotation(RequirePermission.class).value());
    }

    @Test void actualJsonBindingRejectsFractionalStockAndVersionsWithoutChangingIntegerCompatibility() throws Exception {
        var json=new ObjectMapper();
        for(String input:List.of("{\"totalQty\":2.5}","{\"totalQty\":3,\"version\":1.5}","{\"totalQty\":\"abc\"}","{\"totalQty\":3,\"version\":\"1.5\"}"))
            assertThrows(com.fasterxml.jackson.core.JsonProcessingException.class,()->json.readValue(input,SkuController.StockRequest.class));
        assertEquals(new SkuController.StockRequest(3,0),json.readValue("{\"totalQty\":3,\"version\":0}",SkuController.StockRequest.class));
        assertEquals(new SkuController.StockRequest(3,0),json.readValue("{\"totalQty\":\"3\",\"version\":\"0\"}",SkuController.StockRequest.class));
        assertEquals(new SkuController.StockRequest(3,null),json.readValue("{\"totalQty\":3,\"version\":null}",SkuController.StockRequest.class));
        assertEquals(new SkuController.StockRequest(null,null),json.readValue("{}",SkuController.StockRequest.class));
        var stock=mock(SkuStockService.class);assertThrows(BizException.class,()->new SkuController(stock,java.time.Clock.systemUTC()).setStock(30L,null,null));
        verifyNoInteractions(stock);
    }
}
