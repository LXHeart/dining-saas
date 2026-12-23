package com.dining.saas.module.table.entity;
import com.baomidou.mybatisplus.annotation.TableName;
import com.dining.saas.common.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
@Data
@EqualsAndHashCode(callSuper=true)
@TableName("dining_session_participant")
public class SessionParticipant extends BaseEntity {
    private Long sessionId;
    private String principalType;
    private Long principalId;
}
