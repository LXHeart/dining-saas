package com.dining.saas.common;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 业务表公共字段。
 *
 * <p>{@code id} 用 INPUT（应用层雪花），<b>不用 AUTO_INCREMENT</b> ——
 * 自增 ID 对外暴露会泄露业务规模（方案 9.1 第 7 条）。
 */
@Data
public abstract class BaseEntity {

    /**
     * 主键。标了 {@code fill = INSERT} 才会被 {@code MetaObjectHandler} 填充 ——
     * MP 的严格填充会跳过没有 fill 声明的字段。
     */
    @TableId(type = IdType.INPUT)
    @TableField(fill = FieldFill.INSERT)
    private Long id;

    /** 租户。NOT NULL、无默认值，由拦截器与自动填充保证（方案 9.1 第 2 条） */
    @TableField(fill = FieldFill.INSERT)
    private Long merchantId;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
