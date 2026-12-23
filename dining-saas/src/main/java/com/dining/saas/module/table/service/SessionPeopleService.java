package com.dining.saas.module.table.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.common.*;
import com.dining.saas.module.table.entity.*;
import com.dining.saas.module.table.mapper.*;
import com.dining.saas.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class SessionPeopleService {
    private final DiningTableMapper tables;
    private final DiningSessionMapper sessions;
    private final SessionPeopleRequestMapper requests;
    private final SessionAccessService access;
    private final ShopScopeResolver scopes;
    public record Request(@com.fasterxml.jackson.databind.annotation.JsonDeserialize(using=StrictPeopleInteger.class) Integer peopleCount,Long expectedVersion,String requestId) {}
    public record View(String sessionNo,Integer peopleCount,long peopleVersion,long updatedAt,
                       String updatedByType,String amountScope,boolean sessionActive) {}

    @Transactional(rollbackFor=Exception.class, isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public View update(String sessionNo,Request req,boolean staff) {
        if (req==null || req.peopleCount()==null || req.peopleCount()<1 || req.peopleCount()>99
                || req.expectedVersion()==null || req.expectedVersion()<0 || req.requestId()==null
                || !req.requestId().matches("[A-Za-z0-9_-]{1,64}"))
            throw new BizException(ResultCode.PARAM_ERROR,"人数须为1–99整数，需带当前版本及请求号");
        if(staff) scopes.requireWrite("table:operate");
        DiningSession observed=find(sessionNo);
        if (staff) access.requireStaffShop(observed.getShopId()); else access.requireBound(observed.getId());
        // Same lock order as table open/close/transfer. Recheck linkage after acquiring both locks.
        DiningTable table=tables.selectOne(new LambdaQueryWrapper<DiningTable>().eq(DiningTable::getId,observed.getTableId()).last("FOR UPDATE"));
        DiningSession s=sessions.lockById(observed.getId());
        if (s==null) throw new BizException(3015,"用餐会话已失效，请重新扫码");
        if (staff) access.requireStaffShop(s.getShopId()); else access.requireBound(s.getId());
        SessionPeopleRequest old=requests.selectOne(requestQuery(req.requestId()));
        if (old!=null) {
            if (!old.getSessionId().equals(s.getId()) || !old.getPeopleCount().equals(req.peopleCount())
                    || !old.getExpectedVersion().equals(req.expectedVersion()))
                throw new BizException(ResultCode.PARAM_ERROR,"请求号已用于不同的修改，请勿重复提交");
            return result(s,old);
        }
        if (table==null || !Objects.equals(table.getShopId(),s.getShopId()) || !Integer.valueOf(1).equals(s.getStatus())
                || !Objects.equals(table.getSessionId(),s.getId()) || !Objects.equals(table.getId(),s.getTableId()))
            throw new BizException(3015,"用餐会话已结束或桌台已变化，请重新查看");
        long version=s.getPeopleVersion()==null?0:s.getPeopleVersion();
        if (version!=req.expectedVersion()) throw new BizException(3014,"人数已被其他人修改，请查看最新人数后重新确认");
        LocalDateTime now=LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
        CurrentUser u=access.principal();
        s.setPeopleCount(req.peopleCount());s.setPeopleVersion(version+1);
        s.setPeopleUpdatedByType(u.getTokenType().name());s.setPeopleUpdatedBy(u.getUserId());s.setPeopleUpdatedAt(now);
        sessions.updateById(s);
        SessionPeopleRequest receipt=new SessionPeopleRequest();receipt.setSessionId(s.getId());
        receipt.setPrincipalType(u.getTokenType().name());receipt.setPrincipalId(u.getUserId());receipt.setRequestId(req.requestId());
        receipt.setPeopleCount(req.peopleCount());receipt.setExpectedVersion(version);receipt.setResultVersion(version+1);receipt.setResultAt(now);
        requests.insert(receipt);
        return result(s,receipt);
    }
    public View receipt(String sessionNo,String requestId) {
        DiningSession s=find(sessionNo);access.requireBound(s.getId());
        SessionPeopleRequest r=requests.selectOne(requestQuery(requestId));
        if (r==null || !r.getSessionId().equals(s.getId())) throw new BizException(ResultCode.BIZ_ERROR,"此请求尚无已保存结果");
        return result(s,r);
    }
    private DiningSession find(String no) {
        DiningSession s=sessions.selectOne(new LambdaQueryWrapper<DiningSession>().eq(DiningSession::getSessionNo,no));
        if (s==null) throw new BizException(ResultCode.FORBIDDEN,"会话不存在或不可访问");return s;
    }
    private LambdaQueryWrapper<SessionPeopleRequest> requestQuery(String id) {
        CurrentUser u=access.principal();
        return new LambdaQueryWrapper<SessionPeopleRequest>().eq(SessionPeopleRequest::getPrincipalType,u.getTokenType().name())
                .eq(SessionPeopleRequest::getPrincipalId,u.getUserId()).eq(SessionPeopleRequest::getRequestId,id);
    }
    private View result(DiningSession s,SessionPeopleRequest r) {
        return new View(s.getSessionNo(),r.getPeopleCount(),r.getResultVersion(),r.getResultAt().atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli(),
                r.getPrincipalType(),"SELF",Integer.valueOf(1).equals(s.getStatus()));
    }
}
