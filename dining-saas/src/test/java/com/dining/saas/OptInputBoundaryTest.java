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
import com.dining.saas.security.AdminReplayAuthorization;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** OPT08: production aspect with in-memory persistence boundaries; no database or HTTP server. */
class OptInputBoundaryTest {
    private final IdempotentRecordMapper records = mock(IdempotentRecordMapper.class);
    private final IdempotentCommitMapper commits = mock(IdempotentCommitMapper.class);
    private final IdGenerator ids = mock(IdGenerator.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final AdminReplayAuthorization authorization = mock(AdminReplayAuthorization.class);
    private final ProceedingJoinPoint call = mock(ProceedingJoinPoint.class);
    private final IdempotentAspect aspect = new IdempotentAspect(records, commits, ids,
            new ObjectMapper(), transactions, authorization);
    private Idempotent annotation;

    @BeforeEach
    void setUp() throws Throwable {
        TenantContext.setTenantId(1L);
        user(12L);
        useMethod("create");
        when(call.getArgs()).thenReturn(new Object[]{"payload"});
        when(call.proceed()).thenReturn("created");
        when(transactions.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(mock(TransactionStatus.class));
        when(authorization.authorizedResult(anyString(), anyString())).thenAnswer(c -> c.getArgument(1));
    }

    @AfterEach
    void clearContexts() {
        RequestContextHolder.resetRequestAttributes();
        TenantContext.clear();
        UserContext.clear();
    }

    @Test
    void exactly128CharactersPreserveTheCompleteHistoricalKeyInBothTables() throws Throwable {
        String header = "A".repeat(108); // 17 business + 2 separators + 1 tenant + 108 = 128.
        header(header);
        assertEquals("created", aspect.around(call, annotation));
        assertStoredKey("mini:order:create:1:" + header);
        verify(call).proceed();
    }

    @Test
    void complete129CharacterKeyFailsBeforeAnyPersistenceOrBusiness() throws Throwable {
        header("A".repeat(109));
        assertRejectedBeforeWrites();
    }

    @Test
    void fullBusinessPrefixAndLongTenantConsumeTheKeyBudget() throws Throwable {
        useMethod("settle");
        TenantContext.setTenantId(Long.MAX_VALUE);
        String header = "B".repeat(89); // 18 business + 2 separators + 19 tenant + 89 = 128.
        header(header);
        assertEquals("created", aspect.around(call, annotation));
        assertStoredKey("staff:order:settle:9223372036854775807:" + header);

        clearInvocations(records, commits, ids, transactions, call);
        header(header + "B");
        assertRejectedBeforeWrites();
    }

    @Test
    void supplementaryUnicodeCountsAsOneCharacterAndIsNotTruncated() throws Throwable {
        String header = "中".repeat(107) + "\uD83D\uDE00";
        String key = "mini:order:create:1:" + header;
        assertEquals(129, key.length()); // UTF-16 code units differ from MySQL utf8mb4 characters.
        assertEquals(128, key.codePointCount(0, key.length()));
        header(header);
        assertEquals("created", aspect.around(call, annotation));
        assertStoredKey(key);
    }

    @Test
    void unicode129CharacterKeyFailsBeforeWrites() throws Throwable {
        header("\uD83D\uDE00".repeat(109));
        assertRejectedBeforeWrites();
    }

    @Test
    void combiningMarksRemainSeparateStoredCharacters() throws Throwable {
        header("e\u0301".repeat(54) + "x"); // 109 code points, not 55 visible glyphs.
        assertRejectedBeforeWrites();
    }

    @Test
    void absentEmptyAndBlankHeadersKeepTheHistoricalFallbackKey() throws Throwable {
        for (String value : new String[]{null, "", "   "}) {
            header(value);
            assertEquals("created", aspect.around(call, annotation));
        }
        var inserted = ArgumentCaptor.forClass(IdempotentRecord.class);
        verify(records, times(3)).insert(inserted.capture());
        for (IdempotentRecord record : inserted.getAllValues()) {
            assertEquals("mini:order:create:1:b9981896601ccc450cf8af96d231ab68", record.getIdempotentKey());
        }
    }

    @Test
    void platformFallbackRetainsZeroTenantNamespace() throws Throwable {
        TenantContext.clear();
        header(null);
        assertEquals("created", aspect.around(call, annotation));
        assertStoredKey("mini:order:create:0:b9981896601ccc450cf8af96d231ab68");
    }

    @Test
    void fallbackAlsoChecksTheFinalKeyRatherThanOnlyTheHeader() throws Throwable {
        // Deliberately malformed future annotation: even a generated digest cannot bypass the key guard.
        annotation = mock(Idempotent.class);
        when(annotation.value()).thenReturn("b".repeat(94));
        when(annotation.digestFallback()).thenReturn(true);
        when(annotation.expireHours()).thenReturn(24);
        header(null); // 94 + 2 separators + tenant 1 + digest 32 = 129.
        assertRejectedBeforeWrites();
    }

    @Test
    void noKeyStateGatedEntryStillBypassesIdempotentPersistence() throws Throwable {
        useMethod("open");
        for (String value : new String[]{null, "", "   "}) {
            header(value);
            assertEquals("created", aspect.around(call, annotation));
        }
        verifyNoInteractions(records, commits, ids, transactions);
        verify(call, times(3)).proceed();
    }

    @Test
    void stateGatedEntryStillRejectsOversizedExplicitKey() throws Throwable {
        useMethod("open");
        header("x".repeat(128));
        assertRejectedBeforeWrites();
    }

    @Test
    void requiredKeyStillRejectsMissingAndBlankValues() throws Throwable {
        useMethod("settle");
        for (String value : new String[]{null, "", "   "}) {
            header(value);
            var failure = assertThrows(BizException.class, () -> aspect.around(call, annotation));
            assertEquals(ResultCode.PARAM_MISSING.getCode(), failure.getCode());
        }
        verifyNoInteractions(records, commits, ids, transactions);
        verify(call, never()).proceed();
    }

    @Test
    void legalBoundaryReplayStillBindsUserAndArgumentsAndChecksCurrentAuthorization() throws Throwable {
        header("r".repeat(108));
        assertEquals("created", aspect.around(call, annotation));
        var saved = ArgumentCaptor.forClass(IdempotentRecord.class);
        var committed = ArgumentCaptor.forClass(IdempotentCommit.class);
        verify(records).insert(saved.capture());
        verify(commits).insert(committed.capture());
        String key = saved.getValue().getIdempotentKey();
        when(records.insert(any(IdempotentRecord.class))).thenThrow(new DuplicateKeyException("existing"));
        when(records.selectByKeyRaw(key)).thenReturn(saved.getValue());
        when(commits.selectByKeyRaw(key)).thenReturn(committed.getValue());

        assertEquals("created", aspect.around(call, annotation));
        verify(authorization).authorizedResult("mini:order:create", "\"created\"");
        user(13L);
        var otherUser = assertThrows(BizException.class, () -> aspect.around(call, annotation));
        assertEquals(ResultCode.PARAM_ERROR.getCode(), otherUser.getCode());
        user(12L);
        when(call.getArgs()).thenReturn(new Object[]{"changed"});
        var otherArgs = assertThrows(BizException.class, () -> aspect.around(call, annotation));
        assertEquals(ResultCode.PARAM_ERROR.getCode(), otherArgs.getCode());
        when(call.getArgs()).thenReturn(new Object[]{"payload"});
        when(authorization.authorizedResult("mini:order:create", "\"created\""))
                .thenThrow(new BizException(ResultCode.FORBIDDEN));
        var revoked = assertThrows(BizException.class, () -> aspect.around(call, annotation));
        assertEquals(ResultCode.FORBIDDEN.getCode(), revoked.getCode());
        verify(call, times(1)).proceed();
        verify(commits, times(1)).insert(any(IdempotentCommit.class));
    }

    private void assertRejectedBeforeWrites() throws Throwable {
        var failure = assertThrows(BizException.class, () -> aspect.around(call, annotation));
        assertEquals(ResultCode.PARAM_ERROR.getCode(), failure.getCode());
        assertTrue(failure.getMessage().contains("128"));
        verifyNoInteractions(records, commits, ids, transactions);
        verify(call, never()).proceed();
    }

    private void assertStoredKey(String expected) {
        var record = ArgumentCaptor.forClass(IdempotentRecord.class);
        var commit = ArgumentCaptor.forClass(IdempotentCommit.class);
        verify(records).insert(record.capture());
        verify(commits).insert(commit.capture());
        assertEquals(expected, record.getValue().getIdempotentKey());
        assertEquals(expected, commit.getValue().getIdempotentKey());
    }

    private void useMethod(String name) throws NoSuchMethodException {
        var method = Endpoint.class.getMethod(name, String.class);
        annotation = method.getAnnotation(Idempotent.class);
        var signature = mock(MethodSignature.class);
        when(signature.getMethod()).thenReturn(method);
        when(call.getSignature()).thenReturn(signature);
    }

    private void header(String value) {
        var request = new MockHttpServletRequest();
        if (value != null) request.addHeader("Idempotency-Key", value);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private void user(long id) {
        var actor = new CurrentUser();
        actor.setUserId(id);
        UserContext.set(actor);
    }

    static class Endpoint {
        @Idempotent("mini:order:create") public String create(String value) { return value; }
        @Idempotent(value = "staff:order:settle", requireKey = true)
        public String settle(String value) { return value; }
        @Idempotent(value = "table:open", digestFallback = false)
        public String open(String value) { return value; }
    }
}
