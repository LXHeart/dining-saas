package com.dining.saas.config;

import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * JSON 序列化策略（R14）：把 Long 类型的 <b>ID 字段</b>序列化为字符串。
 *
 * <p>雪花 ID 已超过 JavaScript {@code Number.MAX_SAFE_INTEGER}（2^53-1），
 * 直接输出 JSON number 会被前端 {@code JSON.parse} 静默丢精度 ——
 * 回传后按错误的主键定位资源。约定：
 * <ul>
 *   <li>属性名为 {@code id} 或以 {@code Id} 结尾、类型为 Long/long → 字符串；</li>
 *   <li><b>金额字段（amount/price/…，单位分）保持数字</b> —— 与 ID 分开处理，
 *       前端对金额做算术、对 ID 只做透传；</li>
 *   <li>反序列化方向无需配置：Jackson 默认可把 {@code "123"} 强转为 Long。</li>
 * </ul>
 *
 * <p>作用于全局 Spring ObjectMapper（HTTP 响应、幂等切面结果快照、WS 推送同源）。
 */
@Configuration
public class JacksonConfig {

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer longIdAsStringCustomizer() {
        return builder -> builder.postConfigurer(mapper -> {
            IdAsStringModule module = new IdAsStringModule();
            mapper.registerModule(module);
        });
    }

    static final class IdAsStringModule extends com.fasterxml.jackson.databind.module.SimpleModule {

        IdAsStringModule() {
            super("long-id-as-string");
            setSerializerModifier(new BeanSerializerModifier() {
                @Override
                public List<BeanPropertyWriter> changeProperties(SerializationConfig config,
                                                                  BeanDescription beanDesc,
                                                                  List<BeanPropertyWriter> properties) {
                    for (BeanPropertyWriter writer : properties) {
                        if (!isIdProperty(writer.getName())) {
                            continue;
                        }
                        Class<?> raw = writer.getType() == null ? null : writer.getType().getRawClass();
                        if (raw == Long.class || raw == Long.TYPE) {
                            writer.assignSerializer(ToStringSerializer.instance);
                        }
                    }
                    return properties;
                }
            });
        }

        /** id / xxxId 命中；xxxIds（列表）当前不存在，出现时按需扩展 */
        private static boolean isIdProperty(String name) {
            return name != null && (name.equals("id") || name.endsWith("Id"));
        }
    }
}
