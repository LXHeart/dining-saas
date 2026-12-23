package com.dining.saas.module.table.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.table.entity.*;
import com.dining.saas.module.table.mapper.SessionParticipantMapper;
import com.dining.saas.module.account.mapper.AdminUserMapper;
import com.dining.saas.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SessionAccessService {
    private final SessionParticipantMapper participants;
    private final ShopScopeResolver scopes;
    public CurrentUser principal() {
        CurrentUser u=UserContext.get();
        if (u==null || u.getUserId()==null) throw new BizException(ResultCode.UNAUTHORIZED);
        return u;
    }
    public void bind(Long sessionId) {
        CurrentUser u=principal();
        if (u.getTokenType()!=TokenType.CUSTOMER && u.getTokenType()!=TokenType.MEMBER)
            throw new BizException(ResultCode.FORBIDDEN);
        if (participants.selectCount(query(sessionId,u))==0) {
            SessionParticipant p=new SessionParticipant();p.setSessionId(sessionId);
            p.setPrincipalType(u.getTokenType().name());p.setPrincipalId(u.getUserId());participants.insert(p);
        }
    }
    public void requireBound(Long sessionId) {
        CurrentUser u=principal();
        if ((u.getTokenType()!=TokenType.CUSTOMER && u.getTokenType()!=TokenType.MEMBER)
                || participants.selectCount(query(sessionId,u))==0)
            throw new BizException(ResultCode.FORBIDDEN,"请先扫描当前桌码，不能访问其他用餐会话");
    }
    public void requireStaffShop(Long shopId) {
        CurrentUser u=principal();
        if (u.getTokenType()!=TokenType.ADMIN && u.getTokenType()!=TokenType.ADMIN_IMPERSONATE)
            throw new BizException(ResultCode.FORBIDDEN);
        scopes.current().require(shopId);
    }
    private LambdaQueryWrapper<SessionParticipant> query(Long sid,CurrentUser u) {
        return new LambdaQueryWrapper<SessionParticipant>().eq(SessionParticipant::getSessionId,sid)
                .eq(SessionParticipant::getPrincipalType,u.getTokenType().name()).eq(SessionParticipant::getPrincipalId,u.getUserId());
    }
}
