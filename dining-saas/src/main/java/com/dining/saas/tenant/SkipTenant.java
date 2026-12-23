package com.dining.saas.tenant;

import java.lang.annotation.*;

/**
 * 显式声明"本次查询不注入租户条件"。
 *
 * <p><b>唯一合法的使用场景：平台层的跨商户查询（/platform/**）。</b>
 *
 * <p>三条约束：
 * <ol>
 *   <li>只允许标注在 {@code platform} 包下的 Service 方法上；</li>
 *   <li><b>CI 必须检查</b>：非 platform 包出现本注解直接构建失败（方案 3.2）；</li>
 *   <li>调用必须留痕 —— 通常配合 {@code platform_operation_log}。</li>
 * </ol>
 *
 * <p>⚠️ 它不是"绕过安全检查的开关"，而是"我知道我在跨商户，且我有平台权限"的声明。
 * 商户侧 Service 出现这个注解 = 串号事故预定。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface SkipTenant {
    /** 留一句为什么，方便 review */
    String value() default "";
}
