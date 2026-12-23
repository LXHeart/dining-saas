package com.dining.saas.module.table.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.NumberDeserializers;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 桌台（{@code dining_table}）。
 *
 * <p>{@code qr_token} 是桌码机密：<b>对外只用它，绝不暴露桌台 id</b>。
 * C 端扫桌码 → 反查桌台 → 建会话，整条链路只认 token；泄露/被盗印靠 T06 重置止血。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("dining_table")
public class DiningTable extends BaseEntity {

    private Long shopId;
    private Long areaId;
    /** 桌号（如 A01） */
    private String tableNo;
    /** 座位数：字段级严格绑定 —— JSON 浮点数值（如 2.5）拒绝，不做静默截断
     *  （D-FIX-04a 补充批 / E2E-BUG-OPEN-03）；绑定失败走既有 HttpMessageNotReadableException
     *  → 1000 链，不动 ObjectMapper 全局配置、不加 @ExceptionHandler。显式 ≤0 仍由
     *  createTableWork/updateTableWork 归 1001。 */
    @JsonDeserialize(using = DiningTable.StrictSeats.class)
    private Integer seats;
    /** 桌码随机串（对外标识，uk_qr_token 唯一） */
    private String qrToken;
    /** 0空闲 1用餐中 2待清理 3停用 */
    private Integer status;
    /** 当前占用会话 dining_session.id */
    private Long sessionId;

    /**
     * 仅 {@code seats} 使用的严格反序列化：只拦截 JSON 浮点数值 token，
     * 其余 token（整数数字 / 数字字符串强转 / null / 缺省）逐字节委托默认
     * Integer 反序列化，除浮点拒绝外行为与修复前完全一致。
     */
    public static class StrictSeats extends JsonDeserializer<Integer> {

        private static final NumberDeserializers.IntegerDeserializer DEFAULT =
                new NumberDeserializers.IntegerDeserializer(Integer.class, null);

        @Override
        public Integer deserialize(JsonParser p, DeserializationContext ctxt) throws java.io.IOException {
            if (p.getCurrentToken() == com.fasterxml.jackson.core.JsonToken.VALUE_NUMBER_FLOAT) {
                throw InvalidFormatException.from(p, "座位数必须为整数",
                        p.getDecimalValue(), Integer.class);
            }
            return DEFAULT.deserialize(p, ctxt);
        }
    }
}
