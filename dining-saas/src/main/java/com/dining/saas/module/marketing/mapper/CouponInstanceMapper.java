package com.dining.saas.module.marketing.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.marketing.entity.CouponInstance;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.time.LocalDateTime;

/**
 * 券实例。状态迁移全部带前置状态条件 —— 并发下只有一方能改成功，这就是幂等。
 */
@Mapper
public interface CouponInstanceMapper extends BaseMapper<CouponInstance> {

    /** 该会员对该模板已领取的券数（限领校验用；租户条件由拦截器注入） */
    @Select("SELECT COUNT(*) FROM coupon_instance WHERE member_id = #{memberId} AND template_id = #{templateId}")
    long countReceived(@Param("memberId") Long memberId, @Param("templateId") Long templateId);

    /** 已有成员对模板的历史领取数一次聚合读取；租户条件仍由拦截器注入。 */
    @Select({
            "<script>",
            "SELECT member_id, COUNT(*) AS received_count",
            "FROM coupon_instance",
            "WHERE template_id = #{templateId}",
            "AND member_id IN",
            "<foreach collection='memberIds' item='memberId' open='(' separator=',' close=')'>",
            "#{memberId}",
            "</foreach>",
            "GROUP BY member_id",
            "</script>"
    })
    @Results(id = "couponReceivedCountByMember", value = {
            @Result(column = "member_id", property = "memberId", id = true),
            @Result(column = "received_count", property = "receivedCount")
    })
    List<MemberReceivedCount> countReceivedByMembers(@Param("memberIds") List<Long> memberIds,
                                                      @Param("templateId") Long templateId);

    /** Mapper 只读聚合结果，不对应持久化实体或数据模型。 */
    class MemberReceivedCount {
        private Long memberId;
        private Long receivedCount;

        public Long getMemberId() {
            return memberId;
        }

        public void setMemberId(Long memberId) {
            this.memberId = memberId;
        }

        public Long getReceivedCount() {
            return receivedCount;
        }

        public void setReceivedCount(Long receivedCount) {
            this.receivedCount = receivedCount;
        }
    }

    @Select("SELECT * FROM coupon_instance WHERE coupon_no = #{couponNo}")
    CouponInstance findByCouponNo(@Param("couponNo") String couponNo);

    /**
     * 惰性过期：未使用且已过期的券置 status=2。
     * <p>命中 {@code idx_expire(expire_at, status)}，查询"我的券"前顺带执行，
     * 不依赖必须跑起来的定时任务。
     */
    @Update("""
            UPDATE coupon_instance
               SET status = 2
             WHERE member_id = #{memberId} AND status = 0 AND expire_at <= NOW(3)
            """)
    int expireOutdated(@Param("memberId") Long memberId);

    /**
     * 核销（0→1）。带 status=0 条件：重复核销 / 过期后核销都返回 0。
     */
    @Update("""
            UPDATE coupon_instance
               SET status = 1, used_at = #{usedAt}, used_order_no = #{orderNo}
             WHERE coupon_no = #{couponNo} AND status = 0
               AND (expire_at IS NULL OR expire_at > #{usedAt})
            """)
    int markUsed(@Param("couponNo") String couponNo,
                 @Param("orderNo") String orderNo,
                 @Param("usedAt") LocalDateTime usedAt);

    /**
     * 取消订单释放券（1→0，R08）：只认本订单占用的那张。
     * 下单即占用（markUsed），取消/超时把券还给会员；并发释放由
     * {@code used_order_no} 条件兜底，重复释放 0 行。
     */
    @Update("""
            UPDATE coupon_instance
               SET status = 0, used_at = NULL, used_order_no = NULL
             WHERE coupon_no = #{couponNo} AND used_order_no = #{orderNo} AND status = 1
            """)
    int releaseUsed(@Param("couponNo") String couponNo,
                    @Param("orderNo") String orderNo);

    /**
     * 全额退款收回券（1→3，状态机「退款收回」）：券已消费但整单退回，权益一并收回。
     */
    @Update("""
            UPDATE coupon_instance
               SET status = 3
             WHERE coupon_no = #{couponNo} AND used_order_no = #{orderNo} AND status = 1
            """)
    int voidUsed(@Param("couponNo") String couponNo,
                 @Param("orderNo") String orderNo);

    /**
     * 退款失败冲正还原券（3→1，R13）：退款被微信退回失败时，整单退款连同
     * 券收回一起回滚 —— 券恢复「已使用」而不是变回可用（钱毕竟收过）。
     */
    @Update("""
            UPDATE coupon_instance
               SET status = 1
             WHERE coupon_no = #{couponNo} AND used_order_no = #{orderNo} AND status = 3
            """)
    int restoreVoided(@Param("couponNo") String couponNo,
                      @Param("orderNo") String orderNo);
}
