package com.dining.saas.security;

import java.lang.annotation.*;

/**
 * 权限点校验。
 *
 * <p><b>前端 v-if 隐藏菜单只是体验优化，服务端这个注解才是安全边界。</b>
 * 每个写操作接口都要标，尤其是敏感操作（改价、退款、储值调整、账号管理）。
 *
 * <p>示例：{@code @RequirePermission("dish:price:edit")}
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequirePermission {

    /** 权限点 code，必须存在于 admin_permission / platform_permission 字典表 */
    String value();
}
