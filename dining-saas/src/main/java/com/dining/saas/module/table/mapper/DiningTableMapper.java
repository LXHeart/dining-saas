package com.dining.saas.module.table.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.table.entity.DiningTable;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 桌台。
 *
 * <p>占用 / 释放都写成<b>带状态条件的原子 UPDATE</b>（与
 * {@code StoredAccountMapper.freeze} 同一思路）：
 * 先 SELECT 再 UPDATE 在并发下会把一张桌开给两拨客人，
 * 用 {@code WHERE status = ?} 让数据库来保证状态机不被并发击穿。
 */
@Mapper
public interface DiningTableMapper extends BaseMapper<DiningTable> {

    /**
     * 开台占用（T02 / T04 目标桌 / C 端 M12 扫码绑定）：空闲 → 用餐中。
     *
     * <p>条件同时带 {@code status = 0 AND session_id IS NULL}：
     * 同桌两人同时扫空桌码（或店员与顾客并发），只允许一个 UPDATE 命中，
     * 让数据库保证不双开 —— 先 SELECT 再 UPDATE 在并发下会把一张桌开给两拨客人。
     *
     * @return 影响行数；0 表示桌台不是干净空闲态（并发开台 / 已被占用 / 停用 / 占用标记脏）
     */
    @Update("""
            UPDATE dining_table
               SET status = 1, session_id = #{sessionId}
             WHERE id = #{tableId}
               AND status = 0
               AND session_id IS NULL
            """)
    int occupy(@Param("tableId") Long tableId, @Param("sessionId") Long sessionId);

    /**
     * 清台释放（T05）→ 空闲。
     *
     * <p>会话终态校验在调用方做（用餐中拒绝），这里只负责落状态。
     */
    @Update("""
            UPDATE dining_table
               SET status = 0, session_id = NULL
             WHERE id = #{tableId}
            """)
    int release(@Param("tableId") Long tableId);

    /**
     * 按会话释放（转台旧桌 T04 / 并台源桌 T03）。
     *
     * <p>带 {@code session_id} 条件防误释放：只释放确属该会话占用的桌，
     * 条件不满足返回 0 行 —— 宁可失败也不能把别人占着的桌置空闲。
     */
    @Update("""
            UPDATE dining_table
               SET status = 0, session_id = NULL
             WHERE id = #{tableId}
               AND session_id = #{sessionId}
            """)
    int releaseBySession(@Param("tableId") Long tableId, @Param("sessionId") Long sessionId);

    /**
     * 会话终结联动（T09 收口）：用餐中 → 待清。
     *
     * <p>结完最后一单会话终结时调用。<b>保留 session_id</b>（不清空）——
     * 看板要靠它展示「已结金额 / 几分钟前结账」，清台按钮也以此桌态为前提；
     * 真正释放（置空闲 + 清 session_id）是清台 {@link #release} 的职责。
     * 条件更新：桌已非用餐中（并发终结 / 已转台）返回 0 行，无害跳过。
     */
    @Update("""
            UPDATE dining_table
               SET status = 2
             WHERE session_id = #{sessionId}
               AND status = 1
            """)
    int markPendingClear(@Param("sessionId") Long sessionId);
}
