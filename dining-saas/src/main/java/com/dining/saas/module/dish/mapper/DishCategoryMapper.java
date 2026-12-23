package com.dining.saas.module.dish.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.dish.entity.DishCategory;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface DishCategoryMapper extends BaseMapper<DishCategory> {

    /**
     * Resolve a batch of category IDs using both the explicit trusted merchant and the
     * current tenant predicate injected by MyBatis-Plus. Callers must compare the returned
     * IDs with the requested set; missing IDs are either nonexistent or owned by another tenant.
     */
    @Select({
            "<script>",
            "SELECT id FROM dish_category WHERE merchant_id = #{merchantId} AND id IN",
            "<foreach collection='ids' item='id' open='(' separator=',' close=')'>",
            "#{id}",
            "</foreach>",
            "</script>"
    })
    List<Long> selectScopeIds(@Param("ids") Collection<Long> ids,
                              @Param("merchantId") Long merchantId);
}
