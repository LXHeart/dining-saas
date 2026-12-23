package com.dining.saas.module.table.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.table.entity.DiningSession;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 开台会话。 */
@Mapper
public interface DiningSessionMapper extends BaseMapper<DiningSession> {

    @Select("SELECT * FROM dining_session WHERE id = #{id} FOR UPDATE")
    DiningSession lockById(@Param("id") Long id);

    /**
     * 并台终态化（T03）：用餐中 → 已并台，同时写 {@code merged_to} 留痕。
     *
     * <p>带状态条件：源会话已是终态（已结账/已并台）时返回 0 行，
     * 由调用方拒绝 —— 状态机的并发安全不靠"先查再改"。
     */
    @Update("""
            UPDATE dining_session
               SET status = 4, merged_to = #{targetId}, closed_at = NOW(3)
             WHERE id = #{sourceId}
               AND status = 1
            """)
    int markMerged(@Param("sourceId") Long sourceId, @Param("targetId") Long targetId);

    /**
     * 会话终结（T09 结账链路）：用餐中 → 已结账。
     *
     * <p>条件更新（{@code WHERE status=1}）：与「已终结会话再挂新单」的竞态互斥 ——
     * 并发下谁先拿到谁生效，0 行说明已被终结，调用方无害跳过。
     */
    @Update("""
            UPDATE dining_session
               SET status = 2, closed_at = NOW(3)
             WHERE id = #{id}
               AND status = 1
            """)
    int closeIfDining(@Param("id") Long id);

    /**
     * 会话累计消费原子增减（R5 口径：下单计入 / 取消冲正 / 改单差额 / 退款扣减）。
     *
     * <p>数据库端一次加减，不用「读-改-写」—— 并发下单/退款不会互相覆盖。
     * 会话不存在时 0 行，调用方按需忽略。
     */
    @Update("""
            UPDATE dining_session
               SET total_amount = COALESCE(total_amount, 0) + #{delta}
             WHERE id = #{id}
            """)
    int addTotal(@Param("id") Long id, @Param("delta") long delta);

    /**
     * 按会话号加行锁读会话（T07 下单用）。
     *
     * <p>{@code SELECT ... FOR UPDATE} 把「校验 status=1 → 插单」变成原子窗口，
     * 消除与结账终结会话之间的竞态（并发下单挂到刚终结的会话上）。
     * 锁持续到事务结束，由调用方保证在事务内调用。
     */
    @Select("""
            SELECT * FROM dining_session
             WHERE session_no = #{sessionNo}
               FOR UPDATE
            """)
    DiningSession lockBySessionNo(@Param("sessionNo") String sessionNo);
}
