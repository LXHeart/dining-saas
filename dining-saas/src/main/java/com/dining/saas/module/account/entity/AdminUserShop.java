package com.dining.saas.module.account.entity;
import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
@Data @EqualsAndHashCode(callSuper=true) @TableName("admin_user_shop")
public class AdminUserShop extends BaseEntity {
    private Long userId;
    private Long shopId;
}
