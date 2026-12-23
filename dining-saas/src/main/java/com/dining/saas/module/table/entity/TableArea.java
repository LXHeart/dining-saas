package com.dining.saas.module.table.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 桌台区域（{@code table_area}）。
 *
 * <p>区域只是展示分组（大厅 / 包间 / 二楼），<b>不含任何业务状态</b> ——
 * 占用状态挂在 {@link DiningTable} 上，别把两张表的状态混着用。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("table_area")
public class TableArea extends BaseEntity {

    private Long shopId;
    private String name;
    private Integer sort;
    /** 1启用 0停用 */
    private Integer status;
}
