package com.dining.saas.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.dining.saas.tenant.TenantContext;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Set;

/**
 * MyBatis-Plus 配置 —— <b>租户隔离的主战场</b>。
 *
 * <p>{@code TenantLineInnerInterceptor} 会自动给 SELECT / UPDATE / DELETE 加上
 * {@code merchant_id = ?}，业务代码不手写租户条件。
 *
 * <p>两类表会被跳过：
 * <ol>
 *   <li>白名单里的表（平台层表、系统字典、租户根表）；</li>
 *   <li>{@code TenantContext.isSkip()} 为 true 时 —— 即 {@code @SkipTenant} 的方法执行期间。</li>
 * </ol>
 */
@Configuration
@MapperScan({"com.dining.saas.module.**.mapper",
        "com.dining.saas.idempotent.mapper",
        "com.dining.saas.message"})
public class MybatisPlusConfig {

    /**
     * 不参与租户隔离的表（与 DDL 头部的白名单一一对应）
     * <p>platform_bill 例外：它的豁免登记在 DDL 建表处（merchant_id 是「被账单商户」，
     * 操作对象语义，同 platform_operation_log）—— 平台层经 @SkipTenant 访问，
     * 这里登记是纵深防御：万一有路径漏挂 @SkipTenant，拦截器给平台表追加
     * {@code merchant_id = ?} 是静默错过滤，比抛错危险。
     */
    private static final Set<String> IGNORE_TABLES = Set.of(
            "platform_user",
            "platform_role",
            "platform_permission",
            "platform_role_permission",
            "platform_user_role",
            "platform_operation_log",
            "platform_bill",
            "admin_permission",
            "saas_package",
            "saas_package_version",
            "merchant"
    );

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();

        interceptor.addInnerInterceptor(new TenantLineInnerInterceptor(new TenantLineHandler() {

            /**
             * 取不到租户就直接抛异常。
             * <b>绝不能返回 null 让 SQL "静默通过"</b> —— 那正是串号的开始。
             */
            @Override
            public Expression getTenantId() {
                return new LongValue(TenantContext.getTenantId());
            }

            @Override
            public String getTenantIdColumn() {
                return "merchant_id";
            }

            @Override
            public boolean ignoreTable(String tableName) {
                return TenantContext.isSkip() || IGNORE_TABLES.contains(tableName.toLowerCase());
            }
        }));

        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
