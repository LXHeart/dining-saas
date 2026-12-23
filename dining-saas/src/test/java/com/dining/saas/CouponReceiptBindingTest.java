package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.idempotent.IdempotentAspect;
import com.dining.saas.idempotent.entity.IdempotentCommit;
import com.dining.saas.idempotent.entity.IdempotentRecord;
import com.dining.saas.idempotent.mapper.IdempotentCommitMapper;
import com.dining.saas.idempotent.mapper.IdempotentRecordMapper;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.security.AdminReplayAuthorization;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CouponReceiptBindingTest {
    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
        TenantContext.clear();
        UserContext.clear();
    }

    enum Digest { ABSENT_ROW, EMPTY, MATCH, DIFFERENT }

    @ParameterizedTest(name = "stored placeholder={0}, commit={1}, returns receipt={2}")
    @CsvSource({
            "EMPTY, ABSENT_ROW, false",
            "EMPTY, EMPTY, false",
            "ABSENT_ROW, EMPTY, false",
            "MATCH, EMPTY, false",
            "DIFFERENT, MATCH, false",
            "MATCH, DIFFERENT, false",
            "EMPTY, MATCH, true",
            "ABSENT_ROW, MATCH, true",
            "MATCH, ABSENT_ROW, true"
    })
    void validatesOwnershipBeforeReturningStoredResult(Digest placeholder, Digest commit, boolean allowed)
            throws Throwable {
        var records = mock(IdempotentRecordMapper.class);
        var commits = mock(IdempotentCommitMapper.class);
        var authorization = mock(AdminReplayAuthorization.class);
        var aspect = new IdempotentAspect(records, commits, mock(IdGenerator.class),
                new ObjectMapper(), mock(PlatformTransactionManager.class), authorization);
        var actor = new CurrentUser();
        actor.setUserId(12L);
        UserContext.set(actor);
        TenantContext.setTenantId(1L);
        var request = new MockHttpServletRequest();
        request.addHeader("Idempotency-Key", "binding-example");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        var join = mock(ProceedingJoinPoint.class);
        when(join.getArgs()).thenReturn(new Object[]{new CouponService.VerifyRequest("TEST", null)});
        var method = CouponService.class.getMethod("verify", CouponService.VerifyRequest.class);
        var signature = mock(MethodSignature.class);
        when(join.getSignature()).thenReturn(signature);
        when(signature.getMethod()).thenReturn(method);
        Idempotent annotation = method.getAnnotation(Idempotent.class);
        var json = new ObjectMapper().writeValueAsString(
                new CouponService.VerifyResult("TEST", "兑换券", 3, 0L, null, 1));

        when(records.insert(any(IdempotentRecord.class))).thenAnswer(call -> {
            IdempotentRecord candidate = call.getArgument(0);
            var stored = new IdempotentRecord();
            stored.setMerchantId(1L);
            stored.setResultJson(json);
            stored.setRequestHash(storedHash(placeholder, candidate.getRequestHash()));
            when(records.selectByKeyRaw(candidate.getIdempotentKey())).thenReturn(stored);
            if (commit != Digest.ABSENT_ROW) {
                var receipt = new IdempotentCommit();
                receipt.setBizType(annotation.value());
                receipt.setRequestHash(storedHash(commit, candidate.getRequestHash()));
                receipt.setResultJson(json);
                when(commits.selectByKeyRaw(candidate.getIdempotentKey())).thenReturn(receipt);
            }
            if (placeholder != Digest.ABSENT_ROW) throw new DuplicateKeyException("existing receipt");
            return 1;
        });
        when(authorization.authorizedResult(annotation.value(), json)).thenReturn(json);
        if (allowed) {
            assertInstanceOf(method.getReturnType(), aspect.around(join, annotation));
            verify(authorization).authorizedResult(annotation.value(), json);
        } else {
            var error = assertThrows(BizException.class, () -> aspect.around(join, annotation));
            assertEquals(ResultCode.PARAM_ERROR.getCode(), error.getCode());
            verify(authorization, never()).authorizedResult(anyString(), anyString());
        }
        verify(join, never()).proceed();
    }

    private static String storedHash(Digest kind, String current) {
        return switch (kind) {
            case MATCH -> current;
            case DIFFERENT -> "different-digest";
            case EMPTY, ABSENT_ROW -> "";
        };
    }
}
