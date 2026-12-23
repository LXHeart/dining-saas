package com.dining.saas.module.mini.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * C 端会员档案的只读统计（M03 概览 / M05 手机号冲突检测）。
 *
 * <p>全部走原生 {@code @Select}，租户条件由拦截器注入，业务代码不手写
 * {@code merchant_id}。只查、绝不写。
 */
@Mapper
public interface MiniMemberStatsMapper {

    /** 可用券数：coupon_instance.status=0 未使用 且未过期（清单 1.1 M03 口径） */
    @Select("""
            SELECT COUNT(*) FROM coupon_instance
             WHERE member_id = #{memberId}
               AND status = 0
               AND (expire_at IS NULL OR expire_at > NOW(3))
            """)
    long usableCouponCount(@Param("memberId") Long memberId);

    /** 有效付费卡数：member_paid_card.status=1 有效 且未过 end_at（清单 1.1 M03 口径） */
    @Select("""
            SELECT COUNT(*) FROM member_paid_card
             WHERE member_id = #{memberId}
               AND status = 1
               AND end_at > NOW(3)
            """)
    long validPaidCardCount(@Param("memberId") Long memberId);

    /**
     * 当前商户下所有<b>绑过手机号</b>的会员（仅 id + 密文，轻量行）。
     *
     * <p>为什么是全量扫描：{@code member.phone_enc} 是 AES-GCM 随机 IV 加密，
     * <b>同一手机号每次密文都不同，数据库层做不了等值查询</b>；DDL 也没有
     * phone_hash 之类的确定性索引列。冲突检测只能在应用层解密比对。
     * 只取 phone_enc 非空的行，规模 = 已绑号会员数（商户会员池的一个小子集）。
     * 若将来 DDL 增加确定性索引列，应第一时间改回数据库等值查询。
     */
    @Select("SELECT id, phone_enc FROM member WHERE phone_enc IS NOT NULL")
    List<BoundPhone> boundPhones();

    /** 绑定手机的轻量行（phone_enc → phoneEnc 由驼峰映射完成） */
    class BoundPhone {
        private Long id;
        private byte[] phoneEnc;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public byte[] getPhoneEnc() {
            return phoneEnc;
        }

        public void setPhoneEnc(byte[] phoneEnc) {
            this.phoneEnc = phoneEnc;
        }
    }
}
