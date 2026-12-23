package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.member.dto.*;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.mapper.MemberLevelConfigMapper;
import com.dining.saas.module.member.service.MemberLevelConfigService;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Input and serialization-method boundaries only; no MySQL atomicity claim. */
class Audit12MemberInputTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void adjustmentInputsKeepAuthoritiesAndIntegerUnitsSeparate()throws Exception{
        for(String body:List.of("{\"kind\":\"GROWTH\",\"delta\":1}","{\"kind\":\"POINT\",\"delta\":1.1}","{\"kind\":\"POINT\",\"delta\":-9223372036854775808}","{\"kind\":\"POINT\",\"delta\":1,\"approverId\":3}"))assertThrows(BizException.class,()->AssetAdjustmentInput.preview(json.readTree(body)));
        var input=json.readTree("{\"kind\":\"POINT\",\"delta\":7,\"reason\":\" checked \",\"relatedBizNo\":\"source\",\"evidenceRefs\":[\"internal explanation\"]}");
        assertEquals(7,AssetAdjustmentInput.preview(input).delta());assertEquals("checked",AssetAdjustmentInput.preview(input).reason());
        assertThrows(BizException.class,()->AssetAdjustmentInput.preview(json.readTree(input.toString().replace("internal explanation","https://outside.invalid/x"))));
        assertEquals("resume-v3",AssetAdjustmentInput.action(json.readTree("{\"expectedVersion\":3}"),"resume").requestId());
    }
    @Test void levelInputRejectsNullAndSystemFieldsWithoutMutatingLegitimateBusinessShape()throws Exception{
        var normal="{\"levels\":[{\"level\":1,\"name\":\"Normal\",\"growthThreshold\":0,\"discountPercent\":100,\"pointRate\":100,\"status\":1,\"iconUrl\":null,\"description\":\"Policy\"}]}";
        assertEquals("Policy",MemberLevelSaveInput.parse(json.readTree(normal)).levels().get(0).getDescription());
        for(String field:List.of("id","merchantId","operatorId","createdAt","updatedAt","tenantId"))assertThrows(BizException.class,()->MemberLevelSaveInput.parse(json.readTree(normal.replace("\"level\":1","\""+field+"\":1,\"level\":1"))));
        assertThrows(BizException.class,()->MemberLevelSaveInput.parse(json.readTree("{\"levels\":[null]}")));
    }
    @Test void auditSerializationFailurePropagatesInsteadOfReportingSaveSuccess()throws Exception{
        var mapper=mock(MemberLevelConfigMapper.class);var audit=mock(AdminOperationLogMapper.class);var ids=mock(IdGenerator.class);var jsonFailure=mock(ObjectMapper.class);
        var level=new MemberLevelConfig();level.setLevel(1);level.setName("Normal");level.setGrowthThreshold(0);level.setDiscountPercent(100);level.setPointRate(100);level.setStatus(1);
        when(mapper.selectList(any())).thenReturn(List.of(level));when(jsonFailure.writeValueAsString(any())).thenThrow(new com.fasterxml.jackson.core.JsonProcessingException("controlled method failure"){});
        var user=new CurrentUser();user.setUserId(1L);UserContext.set(user);TenantContext.setTenantId(2L);
        try{var service=new MemberLevelConfigService(mapper,audit,ids,jsonFailure);assertThrows(BizException.class,()->service.save(new MemberLevelConfigService.SaveRequest(List.of(level))));verify(audit,never()).insert(any(com.dining.saas.module.account.entity.AdminOperationLog.class));
            assertThrows(BizException.class,()->service.save(new MemberLevelConfigService.SaveRequest(Arrays.asList((MemberLevelConfig)null))));
        }finally{UserContext.clear();TenantContext.clear();}
    }
}
