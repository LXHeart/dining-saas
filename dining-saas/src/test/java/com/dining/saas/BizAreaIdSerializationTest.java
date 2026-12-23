package com.dining.saas;

import com.dining.saas.config.JacksonConfig;
import com.dining.saas.module.table.controller.TableConfigController;
import com.dining.saas.module.table.entity.TableArea;
import com.dining.saas.module.table.service.TableConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Production Spring Jackson and actual MVC serialization; only service persistence is substituted. */
class BizAreaIdSerializationTest {
    private static final ApplicationContextRunner CONTEXT = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
            .withUserConfiguration(JacksonConfig.class);

    @ParameterizedTest @ValueSource(longs = {33L, 9007199254740993L, Long.MAX_VALUE})
    void createAreaWritesExactStringIntoRawJson(long areaId) {
        CONTEXT.run(context -> {
            ObjectMapper json = context.getBean(ObjectMapper.class);
            assertTrue(json.getRegisteredModuleIds().contains("long-id-as-string"));
            var service = mock(TableConfigService.class);
            when(service.createArea(any())).thenReturn(areaId);
            var mvc = MockMvcBuilders.standaloneSetup(new TableConfigController(service))
                    .setMessageConverters(new MappingJackson2HttpMessageConverter(json)).build();
            String raw = mvc.perform(post("/admin/table-area").contentType("application/json")
                            .content("{\"shopId\":\"11\",\"name\":\"二楼\"}"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            var result = json.readTree(raw);
            assertEquals(0, result.path("code").asInt()); assertTrue(result.path("data").isTextual());
            assertEquals(Long.toString(areaId), result.path("data").textValue());
            assertTrue(raw.contains("\"data\":\"" + areaId + "\""));
            assertTrue(result.path("ts").isIntegralNumber());
            verify(service).createArea(argThat(area -> area.getShopId().equals(11L) && area.getName().equals("二楼")));
            System.out.println("BIZ_S06_RAW=" + raw);
        });
    }

    @Test void relatedIdFieldsStayExactWhileSeatsAndStatusStayNumeric() {
        CONTEXT.run(context -> {
            ObjectMapper json = context.getBean(ObjectMapper.class);
            var service = mock(TableConfigService.class);
            long id = 9007199254740993L;
            var area = new TableArea(); area.setId(id); area.setMerchantId(id + 1); area.setShopId(11L); area.setName("二楼");
            when(service.areas(11L)).thenReturn(List.of(area));
            when(service.createTable(any())).thenReturn(new TableConfigService.CreateTableResult(id + 2, "A01", "existing-contract-token"));
            when(service.tables(11L)).thenReturn(List.of(new TableConfigService.TableConfigView(id + 2, 11L, id, "A01", 6, 0)));
            var mvc = MockMvcBuilders.standaloneSetup(new TableConfigController(service))
                    .setMessageConverters(new MappingJackson2HttpMessageConverter(json)).build();
            String areas = mvc.perform(get("/admin/table-area/list").param("shopId", "11")).andReturn().getResponse().getContentAsString();
            assertEquals("9007199254740993", json.readTree(areas).path("data").get(0).path("id").textValue());
            String created = mvc.perform(post("/admin/table").contentType("application/json")
                    .content("{\"shopId\":\"11\",\"areaId\":\"9007199254740993\",\"tableNo\":\"A01\",\"seats\":6}"))
                    .andReturn().getResponse().getContentAsString();
            assertEquals("9007199254740995", json.readTree(created).path("data").path("tableId").textValue());
            assertEquals("existing-contract-token", json.readTree(created).path("data").path("qrToken").textValue());
            verify(service).createTable(argThat(table -> table.getAreaId().equals(id)));
            String listed = mvc.perform(get("/admin/table/config/list").param("shopId", "11")).andReturn().getResponse().getContentAsString();
            var row = json.readTree(listed).path("data").get(0);
            assertEquals(6, row.size()); assertEquals("9007199254740993", row.path("areaId").textValue());
            assertEquals("9007199254740995", row.path("tableId").textValue());
            assertEquals("11", row.path("shopId").textValue());
            assertTrue(row.path("seats").isIntegralNumber()); assertEquals(6, row.path("seats").intValue());
            assertTrue(row.path("status").isIntegralNumber()); assertFalse(row.has("qrToken"));
            System.out.println("BIZ_S05_RAW=" + areas); System.out.println("BIZ_S07_RAW=" + created);
            System.out.println("BIZ_S05A_RAW=" + listed);
        });
    }
}
