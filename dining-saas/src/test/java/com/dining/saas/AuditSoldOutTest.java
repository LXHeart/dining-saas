package com.dining.saas;

import com.dining.saas.common.*;
import com.dining.saas.module.dish.controller.DishController;
import com.dining.saas.module.dish.dto.*;
import com.dining.saas.module.dish.service.*;
import com.dining.saas.module.kitchen.controller.AdminKitchenController;
import com.dining.saas.module.kitchen.service.KitchenService;
import com.dining.saas.module.merchant.service.OpeningMenuWriterTx;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.sql.Timestamp;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real MVC body conversion and legacy service/SQL behavior; writer delegate is stubbed.
 * Deployment credentials, tracked transaction protection and cross-connection races need MySQL QA. */
class AuditSoldOutTest {
    AuditListQueryTest.Db db;
    OpeningMenuWriterTx writer;
    DishService dishes;
    KitchenService kitchen;
    MockMvc mvc;

    @BeforeEach void setup() throws Exception {
        db = new AuditListQueryTest.Db();
        db.dish(1, 1, 1, "Current", 0, 0);
        db.dish(2, 1, 2, "Other shop", 1, 0);
        db.dish(3, 2, 3, "Other tenant", 1, 0);
        writer = mock(OpeningMenuWriterTx.class);
        when(writer.setSoldOut(anyLong(), anyInt(), any())).thenAnswer(i -> i.<Supplier<SoldOutResult>>getArgument(2).get());
        doAnswer(i -> { i.<Runnable>getArgument(2).run(); return null; }).when(writer).kitchenSoldOut(anyLong(), anyBoolean(), any());
        db.dependencies.put(OpeningMenuWriterTx.class, writer);
        dishes = db.service(DishService.class); kitchen = db.service(KitchenService.class);
        mvc = MockMvcBuilders.standaloneSetup(new DishController(dishes, mock(ComboService.class), mock(com.dining.saas.module.dish.service.CatalogPublicationService.class)), new AdminKitchenController(kitchen))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }
    @AfterEach void cleanup() { db.close(); }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "{}", "{\"soldOut\":null}", "{\"soldOut\":2}", "{\"soldOut\":-1}",
            "{\"soldOut\":1.0}", "{\"soldOut\":\"1\"}", "{\"soldOut\":true}", "{\"soldOut\":1,\"status\":1}", "[]"})
    void invalidOrMissingTargetCannotReachWriter(String body) throws Exception {
        mvc.perform(post("/admin/dish/1/sold-out").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(ResultCode.PARAM_ERROR.getCode()));
        verifyNoInteractions(writer);
        assertEquals(0, db.jdbc.queryForObject("SELECT sold_out FROM dish WHERE id=1", Integer.class));
    }

    @Test void retryAfterLostResponseKeepsAbsoluteTargetAndFirstTimestamp() throws Exception {
        dishes.setSoldOut(1L, 1); // commit reply is intentionally not applied by the caller
        Timestamp first = timestamp(); assertNotNull(first);
        mvc.perform(post("/admin/dish/1/sold-out").contentType(MediaType.APPLICATION_JSON).content("{\"soldOut\":1}"))
                .andExpect(jsonPath("$.data.dishId").value(1))
                .andExpect(jsonPath("$.data.soldOut").value(1))
                .andExpect(jsonPath("$.data.status").value(0));
        assertEquals(first, timestamp());
        assertEquals(1, db.jdbc.queryForObject("SELECT sold_out FROM dish WHERE id=1", Integer.class));
        var result = dishes.setSoldOut(1L, 0);
        assertEquals(new SoldOutResult(1L, 0, 0), result); assertNull(timestamp());
        assertEquals(result, dishes.setSoldOut(1L, 0)); assertNull(timestamp());
    }

    @Test void alreadyAvailableWithHistoricalTimestampIsExplicitlyCleared() {
        db.jdbc.update("UPDATE dish SET sold_out_at='2026-11-20 10:00:00' WHERE id=1");
        assertEquals(0, dishes.setSoldOut(1L, 0).soldOut());
        assertNull(timestamp());
    }

    @Test void kitchenUsesTheSameTimestampAndClearSemantics() {
        kitchen.setSoldOut(1L, true); Timestamp first = timestamp(); assertNotNull(first);
        kitchen.setSoldOut(1L, true); assertEquals(first, timestamp());
        dishes.setSoldOut(1L, 1); assertEquals(first, timestamp());
        kitchen.setSoldOut(1L, false); assertNull(timestamp());
        assertEquals(0, db.jdbc.queryForObject("SELECT sold_out FROM dish WHERE id=1", Integer.class));
    }

    @Test void targetsOutsideScopeOrTenantAndRevokedWritePermissionStayDenied() {
        assertEquals(ResultCode.FORBIDDEN.getCode(), assertThrows(BizException.class, () -> dishes.setSoldOut(2L, 1)).getCode());
        assertEquals(ResultCode.FORBIDDEN.getCode(), assertThrows(BizException.class, () -> dishes.setSoldOut(3L, 1)).getCode());
        when(db.scopes.requireWrite("dish:price:edit")).thenThrow(new BizException(ResultCode.FORBIDDEN));
        assertThrows(BizException.class, () -> dishes.setSoldOut(1L, 1));
        assertEquals(0, db.jdbc.queryForObject("SELECT SUM(sold_out) FROM dish", Integer.class));
    }

    @Test void kitchenMissingTargetCannotImplicitlyRestoreAvailable() throws Exception {
        dishes.setSoldOut(1L, 1); clearInvocations(writer);
        for (String body : new String[]{"{}", "{\"dishId\":1}", "{\"dishId\":1,\"soldOut\":null}"}) {
            mvc.perform(post("/admin/kitchen/dish/sold-out").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(jsonPath("$.code").value(ResultCode.PARAM_ERROR.getCode()));
        }
        verifyNoInteractions(writer);
        assertEquals(1, db.jdbc.queryForObject("SELECT sold_out FROM dish WHERE id=1", Integer.class));
    }

    private Timestamp timestamp() { return db.jdbc.queryForObject("SELECT sold_out_at FROM dish WHERE id=1", Timestamp.class); }
}
