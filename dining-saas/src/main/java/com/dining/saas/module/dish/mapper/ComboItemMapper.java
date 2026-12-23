package com.dining.saas.module.dish.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.dish.entity.ComboItem;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 套餐构成。 */
@Mapper
public interface ComboItemMapper extends BaseMapper<ComboItem> {

    /**
     * D19「添加 / 更新子菜品」：同一子菜品重复提交时更新数量与可换标记。
     *
     * <p><b>必须是 upsert 不能是 insert</b>：{@code uk_combo_dish} 上，
     * 运营把"米饭 x1"改成"米饭 x2"就是再次提交同一条 ——
     * 纯 insert 会撞唯一键，表现是"改套餐构成必报错"。
     */
    @Insert("""
            INSERT INTO combo_item
              (id, merchant_id, combo_id, dish_id, qty, replaceable, sort, created_at, updated_at)
            VALUES
              (#{id}, #{merchantId}, #{comboId}, #{dishId}, #{qty}, #{replaceable}, #{sort}, NOW(3), NOW(3))
            ON DUPLICATE KEY UPDATE
              qty = VALUES(qty),
              replaceable = VALUES(replaceable),
              sort = VALUES(sort),
              updated_at = NOW(3)
            """)
    int upsert(@Param("id") Long id, @Param("merchantId") Long merchantId,
               @Param("comboId") Long comboId, @Param("dishId") Long dishId,
               @Param("qty") Integer qty, @Param("replaceable") Integer replaceable,
               @Param("sort") Integer sort);
}
