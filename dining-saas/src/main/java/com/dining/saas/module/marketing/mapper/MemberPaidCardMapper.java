package com.dining.saas.module.marketing.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dining.saas.module.marketing.entity.MemberPaidCard;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 会员持有的付费卡。 */
@Mapper
public interface MemberPaidCardMapper extends BaseMapper<MemberPaidCard> {

    /**
     * 惰性过期：有效卡过了 end_at 置 status=0。
     * <p>命中 {@code idx_end(end_at, status)}，查"我的卡"前顺带执行；
     * 前端展示前也应比较 endAt 与当前时间兜底。
     */
    @Update("""
            UPDATE member_paid_card
               SET status = 0
             WHERE member_id = #{memberId} AND status = 1 AND end_at < NOW(3)
            """)
    int expireOutdated(@Param("memberId") Long memberId);
}
