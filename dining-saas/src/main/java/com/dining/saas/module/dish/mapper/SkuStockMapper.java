package com.dining.saas.module.dish.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.dish.entity.SkuStock;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;

/**
 * SKU 日限量库存（D15）。
 *
 * <p>写入口都写成<b>带条件的原子语句</b>：商户改限量（D15）与顾客下单扣减并发时，
 * 后提交的一方拿到 0 行，由调用方决定重试或拒绝 —— 不能"先查再改"，那会把对方的改动盖掉。
 */
@Mapper
public interface SkuStockMapper extends BaseMapper<SkuStock> {

    /**
     * D15 首次设置日限量：记录不存在则插入。
     *
     * <p>用 {@code INSERT ... ON DUPLICATE KEY UPDATE}（吃 {@code uk_sku_date}）：
     * 两个店员同时给同一天<b>首次</b>设限量，后者走 UPDATE 分支而不是撞唯一键报错。
     * 只在"当前无记录"时调用（调用方已 select 确认），带 version 校验的修改走
     * {@link #updateTotalWithVersion}。
     * {@code sold_qty} 永远不在设置接口里改 —— 已售数字只能随订单增长。
     */
    @Insert("""
            INSERT INTO sku_stock
              (id, merchant_id, sku_id, stock_date, total_qty, sold_qty, version, created_at, updated_at)
            VALUES
              (#{id}, #{merchantId}, #{skuId}, #{stockDate}, #{totalQty}, 0, 0, NOW(3), NOW(3))
            ON DUPLICATE KEY UPDATE
              total_qty = VALUES(total_qty),
              version = version + 1,
              updated_at = NOW(3)
            """)
    int insertTotal(@Param("id") Long id, @Param("merchantId") Long merchantId,
                    @Param("skuId") Long skuId, @Param("stockDate") LocalDate stockDate,
                    @Param("totalQty") Integer totalQty);

    /**
     * D15 修改已有日限量（乐观锁）。
     *
     * <p>{@code WHERE version = ?}：前端读详情时拿到 version，提交时带回；
     * 两个店员同时改同一天的限量，后提交的拿 0 行 —— 由调用方提示"数据已过期，请刷新"。
     * 把限量调低到已售以下是允许的（已卖出的收不回来，当天立刻售罄）。
     *
     * @return 影响行数；0 表示 version 不匹配（并发修改）或记录已被删
     */
    @Update("""
            UPDATE sku_stock
               SET total_qty = #{totalQty},
                   version = version + 1,
                   updated_at = NOW(3)
             WHERE sku_id = #{skuId}
               AND stock_date = #{stockDate}
               AND version = #{expectVersion}
            """)
    int updateTotalWithVersion(@Param("skuId") Long skuId, @Param("stockDate") LocalDate stockDate,
                               @Param("totalQty") Integer totalQty,
                               @Param("expectVersion") int expectVersion);

    /**
     * 下单扣减：sold_qty + qty，且不得超过当日总量。
     *
     * <p>条件 {@code sold_qty + qty <= total_qty} 把"超卖判断"放进同一条 UPDATE ——
     * 拆成先查后改，两个并发请求都会看到"还剩 1 份"，然后都成功。
     * 供订单链路在 sku 配了日限时调用。
     *
     * @return 影响行数；0 表示当日限量已不够（调用方按售罄拒绝）
     */
    @Update("""
            UPDATE sku_stock
               SET sold_qty = sold_qty + #{qty},
                   version = version + 1,
                   updated_at = NOW(3)
             WHERE sku_id = #{skuId}
               AND stock_date = #{stockDate}
               AND sold_qty + #{qty} <= total_qty
            """)
    int sell(@Param("skuId") Long skuId, @Param("stockDate") LocalDate stockDate,
             @Param("qty") int qty);

    /**
     * 退菜 / 整单退款回补库存。
     *
     * <p>不检查上限：卖出去的份额退回来，{@code sold_qty} 减回去总是合法的。
     * 供退款链路调用。
     */
    @Update("""
            UPDATE sku_stock
               SET sold_qty = sold_qty - #{qty},
                   version = version + 1,
                   updated_at = NOW(3)
             WHERE sku_id = #{skuId}
               AND stock_date = #{stockDate}
               AND sold_qty >= #{qty}
            """)
    int restock(@Param("skuId") Long skuId, @Param("stockDate") LocalDate stockDate,
                @Param("qty") int qty);
}
