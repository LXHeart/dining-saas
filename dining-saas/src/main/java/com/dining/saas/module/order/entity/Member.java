package com.dining.saas.module.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 会员（{@code member}）。
 *
 * <p><b>会员池是商户级</b>，不带 shop_id：顾客在 A 店充的值要能在 B 店用（连锁刚需）。
 * 会员唯一键是 {@code (merchant_id, openid)} —— 两个字段缺一不可。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("member")
public class Member extends BaseEntity {

    private String openid;
    /** Verified source AppID; legacy rows remain null until a controlled identity migration. */
    private String identityAppid;
    private String unionid;

    /**
     * 手机号（AES-GCM 加密后入库，VARBINARY(64)）。
     * 随机 IV 加密 ⇒ 同号密文每次不同，<b>数据库层做不了等值查询</b>，
     * 任何接口不回明文，展示一律掩码（清单 1.1 说明）。
     */
    private byte[] phoneEnc;

    private String nickname;

    /** 头像 URL（微信昵称头像需用户授权，首登可空） */
    private String avatarUrl;

    /** 生日（yyyy-MM-dd） */
    private LocalDate birthday;

    /** 等级快照，用于列表展示；权威数据看等级规则与成长值 */
    private Integer level;

    /** 注册来源门店（不用于隔离） */
    private Long registerShopId;

    private LocalDateTime levelExpireAt;

    /** 1正常 0冻结 */
    private Integer status;

    /** 令牌版本：冻结/退出时 +1，旧 JWT 立即失效（R12） */
    private Integer tokenVersion;
}
