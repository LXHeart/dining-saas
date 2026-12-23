package com.dining.saas;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Long → String 序列化（R14）—— 雪花 ID 超过 JS Number 安全整数（2^53），
 * 前端拿到数字会静默丢精度（两个不同会员变成同一个 id）。
 *
 * <p>规则（JacksonConfig 的 BeanSerializerModifier）：
 * <ul>
 *   <li>字段名是 {@code id} 或以 {@code Id} 结尾，且类型为 Long/long → 字符串；</li>
 *   <li><b>金额、数量等业务数值保持数字</b> —— 只救 ID，不把所有 Long 都字符串化，
 *       否则前端的算术全得改。</li>
 * </ul>
 */
@SpringBootTest
@DisplayName("Long→String 序列化（ID 出字符串，金额保持数字）")
class JacksonLongIdTest {

    @Autowired
    private ObjectMapper objectMapper;

    /** 模拟典型响应结构：ID 类字段 + 金额字段混排 */
    public record Sample(Long id,
                         Long orderId,
                         Long memberId,
                         long payAmount,
                         Long refundAmount,
                         int qty) {
    }

    @Test
    @DisplayName("id / *Id 字段序列化为字符串，金额与数量保持数字")
    void idFieldsSerializedAsString() throws Exception {
        JsonNode node = objectMapper.readTree(objectMapper.writeValueAsString(
                new Sample(1234567890123456789L, 8765432109876543210L, 555L,
                        12000L, 3500L, 3)));

        assertTrue(node.get("id").isTextual(), "id 必须是字符串");
        assertEquals("1234567890123456789", node.get("id").asText());
        assertTrue(node.get("orderId").isTextual(), "以 Id 结尾的字段都要转");
        assertTrue(node.get("memberId").isTextual());
        assertTrue(node.get("payAmount").isNumber(), "金额是数值，前端还要拿它做算术");
        assertTrue(node.get("refundAmount").isNumber(), "退款金额同上");
        assertTrue(node.get("qty").isNumber());
    }

    @Test
    @DisplayName("字符串 ID 可无损往返（反序列化回 Long 不丢精度）")
    void stringIdRoundTrips() throws Exception {
        long big = 9007199254740993L; // 2^53 + 1，数字精度必丢的第一个值
        String json = objectMapper.writeValueAsString(new Sample(big, big, big, 1L, 1L, 1));
        Sample back = objectMapper.readValue(json, Sample.class);
        assertEquals(big, back.id(), "字符串形式往返不丢精度");
    }

    @Test
    @DisplayName("雪花量级 ID（2^63 内）字符串化后不丢精度")
    void snowflakeScaleIdSurvives() throws Exception {
        long snowflake = 1234567890123456789L;
        String json = objectMapper.writeValueAsString(
                new Sample(snowflake, snowflake, snowflake, 9900L, 0L, 2));
        assertEquals("\"" + snowflake + "\"",
                objectMapper.readTree(json).get("id").toString(),
                "序列化形态就是完整数字的字符串");
    }
}
