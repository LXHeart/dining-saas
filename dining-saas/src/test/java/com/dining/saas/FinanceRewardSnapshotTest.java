package com.dining.saas;

import com.dining.saas.module.member.service.*;
import com.dining.saas.module.member.entity.*;
import com.dining.saas.module.member.mapper.*;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.tenant.TenantContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.*;
import org.mockito.quality.Strictness;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class) @MockitoSettings(strictness=Strictness.LENIENT)
class FinanceRewardSnapshotTest {
    @Mock PointAccountMapper accounts; @Mock PointFlowMapper flows; @Mock PointRuleConfigMapper rules;
    @Mock MemberGrowthMapper growth; @Mock MemberLevelConfigMapper levels; @Mock IdGenerator ids;
    @InjectMocks PointService service;
    Order order; PointRuleConfig rule;
    @BeforeEach void setup() {
        TenantContext.setTenantId(2L);order=new Order();order.setOrderNo("O");order.setMemberId(3L);
        order.setWxpayAmount(600L);order.setCashAmount(0L);order.setPayAmount(1000L);
        rule=new PointRuleConfig();rule.setId(7L);rule.setBaseType(1);rule.setPointPerYuan(2);
        when(rules.active(2L)).thenReturn(rule);when(ids.nextId()).thenReturn(9L);
        var account=new PointAccount();account.setBalance(12L);when(accounts.findByMember(3L)).thenReturn(account);
        when(accounts.earn(anyLong(),anyLong(),anyLong())).thenReturn(1);
    }
    @AfterEach void clear(){TenantContext.clear();}
    @Test void singleRuleReadAndOriginalLevelRateAreSnapshotted() {
        var g=new MemberGrowth();g.setLevel(2);when(growth.findByMember(3L)).thenReturn(g);
        var level=new MemberLevelConfig();level.setPointRate(150);when(levels.selectOne(any())).thenReturn(level);
        var r=service.earnSnapshotForOrder(order);
        assertEquals(600,r.baseAmount());assertEquals(18,r.awardedPoints());assertEquals(150,r.pointRate());
        assertEquals(9,r.earnedFlowId());verify(rules,times(1)).active(2L);
        order.setRewardSnapshotJson(r.toJson());rule.setBaseType(2);rule.setPointPerYuan(8);
        assertEquals(r,service.earnSnapshotForOrder(order));verify(accounts,times(1)).earn(2L,3L,18L);
    }
    @Test void zeroAwardIsExplicitSnapshotNotMissingHistory() {
        order.setWxpayAmount(0L);var r=service.earnSnapshotForOrder(order);
        assertEquals(0,r.awardedPoints());assertEquals(0,r.baseAmount());assertNull(r.earnedFlowId());
        assertEquals(r,OrderRewardSnapshot.read(r.toJson()));verify(accounts,never()).earn(anyLong(),anyLong(),anyLong());
    }
}
