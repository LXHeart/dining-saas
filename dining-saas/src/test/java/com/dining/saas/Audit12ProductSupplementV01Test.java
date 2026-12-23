package com.dining.saas;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.mapper.MemberLevelConfigMapper;
import com.dining.saas.module.member.service.MemberLevelConfigService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class Audit12ProductSupplementV01Test {
 @Test void actualServiceMustPropagateAuditMapperFailure(){
  var levels=mock(MemberLevelConfigMapper.class);var audit=mock(AdminOperationLogMapper.class);var ids=mock(IdGenerator.class);var level=new MemberLevelConfig();level.setLevel(1);level.setName(" PS12 normalized ");level.setGrowthThreshold(0);level.setDiscountPercent(100);level.setPointRate(100);level.setStatus(1);
  when(levels.selectList(any())).thenReturn(List.of(level));var observed=new java.util.concurrent.atomic.AtomicBoolean();doAnswer(call->{observed.set(true);throw new DataIntegrityViolationException("PS12-exact-audit-mapper-fault");}).when(audit).insert(any(AdminOperationLog.class));
  TenantContext.setTenantId(898612010020L);var user=new CurrentUser();user.setUserId(898612010021L);UserContext.set(user);
  try{var service=new MemberLevelConfigService(levels,audit,ids,new ObjectMapper());
   // The assertion is outside the real service catch. Old service returning normally must fail here.
   var failure=assertThrows(DataIntegrityViolationException.class,()->service.save(new MemberLevelConfigService.SaveRequest(List.of(level))),"Audit mapper failure must not return savedCount success");assertEquals("PS12-exact-audit-mapper-fault",failure.getMessage());assertTrue(observed.get());verify(levels).upsert(any(MemberLevelConfig.class));verify(audit).insert(any(AdminOperationLog.class));
  }finally{UserContext.clear();TenantContext.clear();}
 }
}
