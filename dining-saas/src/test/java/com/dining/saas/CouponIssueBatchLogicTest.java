package com.dining.saas;

import com.dining.saas.id.IdGenerator;
import com.dining.saas.idempotent.Idempotent;
import com.dining.saas.idempotent.IdempotentAspect;
import com.dining.saas.idempotent.entity.IdempotentCommit;
import com.dining.saas.idempotent.entity.IdempotentRecord;
import com.dining.saas.idempotent.mapper.IdempotentCommitMapper;
import com.dining.saas.idempotent.mapper.IdempotentRecordMapper;
import com.dining.saas.module.account.entity.AdminOperationLog;
import com.dining.saas.module.account.mapper.AdminOperationLogMapper;
import com.dining.saas.module.dish.mapper.DishCategoryMapper;
import com.dining.saas.module.dish.mapper.DishMapper;
import com.dining.saas.module.marketing.entity.CouponInstance;
import com.dining.saas.module.marketing.entity.CouponTemplate;
import com.dining.saas.module.marketing.mapper.CouponInstanceMapper;
import com.dining.saas.module.marketing.mapper.CouponPackageMapper;
import com.dining.saas.module.marketing.mapper.CouponTemplateMapper;
import com.dining.saas.module.marketing.mapper.CouponUseRecordMapper;
import com.dining.saas.module.marketing.service.CouponService;
import com.dining.saas.module.order.entity.Member;
import com.dining.saas.module.order.mapper.MemberMapper;
import com.dining.saas.module.order.mapper.OrderMapper;
import com.dining.saas.security.AdminReplayAuthorization;
import com.dining.saas.security.CurrentUser;
import com.dining.saas.security.ShopScope;
import com.dining.saas.security.ShopScopeResolver;
import com.dining.saas.security.TokenType;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doAnswer;

/** Batch read strategy for P04 without Spring, datasource, or external adapters. */
class CouponIssueBatchLogicTest {

    private static final long TEMPLATE_ID = 501L;
    private static final long MEMBER_A = 11L;
    private static final long MEMBER_B = 12L;
    private static final long MEMBER_C = 13L;
    private static final long MISSING_MEMBER = 99L;
    private static final Instant NOW = Instant.parse("2026-12-04T02:00:00Z");

    private CouponTemplateMapper templates;
    private CouponInstanceMapper instances;
    private MemberMapper members;
    private DishMapper dishes;
    private DishCategoryMapper categories;
    private AdminOperationLogMapper auditLogs;
    private IdGenerator ids;
    private CouponService service;

    @BeforeEach
    void setUp() {
        templates = mock(CouponTemplateMapper.class);
        instances = mock(CouponInstanceMapper.class);
        members = mock(MemberMapper.class);
        dishes = mock(DishMapper.class);
        categories = mock(DishCategoryMapper.class);
        auditLogs = mock(AdminOperationLogMapper.class);
        ids = mock(IdGenerator.class);
        when(ids.nextId()).thenReturn(7001L, 7002L, 7003L, 7004L, 7005L, 7006L, 7007L, 7008L);

        CouponTemplate template = new CouponTemplate();
        template.setId(TEMPLATE_ID);
        template.setStatus(1);
        template.setValidType(2);
        template.setValidDays(30);
        template.setReceiveLimit(1);
        template.setIssuedQuantity(4);
        when(templates.lockById(TEMPLATE_ID)).thenReturn(template);

        service = new CouponService(templates, instances, mock(CouponUseRecordMapper.class),
                mock(CouponPackageMapper.class), members, mock(OrderMapper.class), auditLogs, dishes, categories, ids,
                new ObjectMapper(), Clock.fixed(NOW, ZoneId.of("UTC")), mock(ShopScopeResolver.class));

        TenantContext.setTenantId(900L);
        CurrentUser admin = new CurrentUser();
        admin.setUserId(901L);
        admin.setMerchantId(900L);
        admin.setTokenType(TokenType.ADMIN);
        admin.setPermissions(java.util.Set.of("account:manage"));
        admin.setShopScope(new ShopScope(ShopScope.Mode.ALL, java.util.Set.of(), 1));
        UserContext.set(admin);
    }

    @org.junit.jupiter.api.AfterEach
    void clearRequestIdentity() {
        RequestContextHolder.resetRequestAttributes();
        UserContext.clear();
        TenantContext.clear();
    }

    @Test
    void distinctMembersAreBatchReadOnceAndFailuresKeepInputOrderWhileSuccessesAreAudited() throws Exception {
        when(members.selectBatchIds(anyCollection())).thenReturn(List.of(member(MEMBER_A), member(MEMBER_B), member(MEMBER_C)));
        when(instances.countReceivedByMembers(List.of(MEMBER_A, MEMBER_B, MEMBER_C), TEMPLATE_ID))
                .thenReturn(List.of(received(MEMBER_A, 1)));
        when(templates.issueStock(TEMPLATE_ID, 1)).thenReturn(1, 1);
        when(ids.nextId()).thenReturn(7001L, 7002L, 7003L);

        CouponService.IssueResult result = service.issueToMembers(TEMPLATE_ID,
                List.of(MEMBER_A, MEMBER_A, MISSING_MEMBER, MEMBER_B, MEMBER_C));

        assertEquals(2, result.issuedCount());
        assertEquals(2, result.failCount());
        assertEquals(List.of(
                new CouponService.IssueFailure(MEMBER_A, "已达每人限领 1 张的上限"),
                new CouponService.IssueFailure(MISSING_MEMBER, "会员不存在")), result.failures());

        ArgumentCaptor<Collection> batchIds = ArgumentCaptor.forClass(Collection.class);
        verify(members, times(1)).selectBatchIds(batchIds.capture());
        assertEquals(List.of(MEMBER_A, MISSING_MEMBER, MEMBER_B, MEMBER_C), List.copyOf(batchIds.getValue()));
        verify(members, never()).selectById(any());
        verify(instances, times(1)).countReceivedByMembers(List.of(MEMBER_A, MEMBER_B, MEMBER_C), TEMPLATE_ID);
        verify(instances, never()).countReceived(any(), any());

        ArgumentCaptor<CouponInstance> issuedCoupons = ArgumentCaptor.forClass(CouponInstance.class);
        verify(instances, times(2)).insert(issuedCoupons.capture());
        assertEquals(List.of(MEMBER_B, MEMBER_C), issuedCoupons.getAllValues().stream()
                .map(CouponInstance::getMemberId).toList());
        assertTrue(issuedCoupons.getAllValues().stream().allMatch(coupon -> coupon.getStatus() == 0));
        verify(templates, times(2)).issueStock(TEMPLATE_ID, 1);

        ArgumentCaptor<AdminOperationLog> audit = ArgumentCaptor.forClass(AdminOperationLog.class);
        verify(auditLogs).insert(audit.capture());
        AdminOperationLog entry = audit.getValue();
        assertEquals("coupon_issue", entry.getAction());
        assertEquals("coupon_template", entry.getTargetType());
        assertEquals(TEMPLATE_ID, entry.getTargetId());
        assertNull(entry.getBeforeJson());
        assertNull(entry.getAfterJson());
    }

    @Test
    void soldOutStopsFurtherStockUpdatesButRecordsRemainingFailuresInOrder() {
        when(members.selectBatchIds(anyCollection())).thenReturn(List.of(member(MEMBER_B), member(MEMBER_C)));
        when(instances.countReceivedByMembers(List.of(MEMBER_B, MEMBER_C), TEMPLATE_ID))
                .thenReturn(List.of());
        when(templates.issueStock(TEMPLATE_ID, 1)).thenReturn(1, 0);
        when(ids.nextId()).thenReturn(7101L, 7102L);

        CouponService.IssueResult result = service.issueToMembers(TEMPLATE_ID,
                List.of(MEMBER_B, MEMBER_C, MISSING_MEMBER));

        assertEquals(1, result.issuedCount());
        assertEquals(List.of(
                new CouponService.IssueFailure(MEMBER_C, "库存不足，该券已发放完毕"),
                new CouponService.IssueFailure(MISSING_MEMBER, "会员不存在")), result.failures());
        verify(templates, times(2)).issueStock(TEMPLATE_ID, 1);
        verify(instances).insert(any(CouponInstance.class));
        verify(auditLogs).insert(any(AdminOperationLog.class));
        verify(members, never()).selectById(any());
        verify(instances, never()).countReceived(any(), any());
    }

    @Test
    void rawIssueBatchLimitIsCheckedBeforeDeduplication() {
        List<Long> oversizedDuplicates = java.util.Collections.nCopies(1001, MEMBER_A);

        assertEquals(com.dining.saas.common.ResultCode.PARAM_ERROR.getCode(),
                assertThrows(com.dining.saas.common.BizException.class,
                        () -> service.issueToMembers(TEMPLATE_ID, oversizedDuplicates)).getCode());
        verify(templates, never()).lockById(anyLong());
        verify(members, never()).selectBatchIds(anyCollection());
        verify(instances, never()).countReceivedByMembers(any(), any());
        verify(auditLogs, never()).insert(any(AdminOperationLog.class));
    }

    @Test
    void skipsHistoryAggregateWhenNoRequestedMemberExists() {
        when(members.selectBatchIds(anyCollection())).thenReturn(List.of());
        when(ids.nextId()).thenReturn(7201L);

        CouponService.IssueResult result = service.issueToMembers(TEMPLATE_ID,
                List.of(MISSING_MEMBER, MEMBER_A, MISSING_MEMBER));

        assertEquals(0, result.issuedCount());
        assertEquals(List.of(
                new CouponService.IssueFailure(MISSING_MEMBER, "会员不存在"),
                new CouponService.IssueFailure(MEMBER_A, "会员不存在")), result.failures());
        verify(members, times(1)).selectBatchIds(anyCollection());
        verify(instances, never()).countReceivedByMembers(any(), any());
        verify(instances, never()).countReceived(any(), any());
        verify(members, never()).selectById(any());
        verify(templates, never()).issueStock(anyLong(), anyInt());
        verify(instances, never()).insert(any(CouponInstance.class));
        verify(auditLogs).insert(any(AdminOperationLog.class));
        verify(ids).nextId();
        verifyNoMoreInteractions(ids);
    }

    @Test
    void partiallyConfiguredDraftPersistsProvidedFieldsAndMissingSentinels() {
        CouponTemplate request = new CouponTemplate();
        request.setName("部分配置优惠券");
        request.setStatus(0);
        request.setType(2);
        request.setFaceValue(500L);
        request.setThresholdAmount(3000L);
        request.setValidType(2);
        request.setValidDays(30);
        when(ids.nextId()).thenReturn(7301L);

        assertEquals(7301L, service.createTemplate(request));

        ArgumentCaptor<CouponTemplate> saved = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templates).insert(saved.capture());
        CouponTemplate draft = saved.getValue();
        assertEquals(0, draft.getStatus());
        assertEquals(2, draft.getType());
        assertEquals(500L, draft.getFaceValue());
        assertEquals(3000L, draft.getThresholdAmount());
        assertEquals(0, draft.getScopeType());
        assertEquals(2, draft.getValidType());
        assertEquals(30, draft.getValidDays());
        assertEquals(1, draft.getReceiveLimit());
        assertEquals(1, draft.getExcludeCombo());
        assertEquals(0, draft.getStackable());
        assertEquals(-1, draft.getTotalQuantity());
        assertEquals(null, draft.getStartAt());
        assertEquals(null, draft.getEndAt());
        assertEquals(0, draft.getIssuedQuantity());

        CouponTemplate nameOnly = new CouponTemplate();
        nameOnly.setName("名称草稿");
        nameOnly.setStatus(0);
        when(ids.nextId()).thenReturn(7302L);
        assertEquals(7302L, service.createTemplate(nameOnly));
        ArgumentCaptor<CouponTemplate> nameOnlySaved = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templates, times(2)).insert(nameOnlySaved.capture());
        CouponTemplate secondDraft = nameOnlySaved.getAllValues().get(1);
        assertEquals(0, secondDraft.getType());
        assertEquals(-1L, secondDraft.getFaceValue());
        assertEquals(-1L, secondDraft.getThresholdAmount());
        assertEquals(0, secondDraft.getScopeType());
        assertEquals(0, secondDraft.getValidType());
        assertEquals(1, secondDraft.getReceiveLimit());
        assertEquals(1, secondDraft.getExcludeCombo());
        assertEquals(0, secondDraft.getStackable());
    }

    @Test
    void partialDraftEditsMergeStoredValuesAndKeepNewChoices() {
        CouponTemplate draft = unconfiguredDraft();
        draft.setMerchantId(900L);
        draft.setId(TEMPLATE_ID);
        draft.setName("部分配置草稿");
        draft.setType(2);
        draft.setFaceValue(500L);
        draft.setThresholdAmount(3000L);
        draft.setValidType(2);
        draft.setValidDays(30);
        draft.setScopeType(0);
        draft.setTotalQuantity(-1);
        draft.setReceiveLimit(1);
        draft.setExcludeCombo(1);
        draft.setStackable(0);
        CouponTemplate afterBudget = unconfiguredDraft();
        afterBudget.setMerchantId(900L);
        afterBudget.setId(TEMPLATE_ID);
        afterBudget.setType(2);
        afterBudget.setFaceValue(500L);
        afterBudget.setThresholdAmount(3000L);
        afterBudget.setValidType(2);
        afterBudget.setValidDays(30);
        afterBudget.setScopeType(0);
        afterBudget.setTotalQuantity(500);
        afterBudget.setReceiveLimit(1);
        afterBudget.setExcludeCombo(1);
        afterBudget.setStackable(0);
        when(templates.lockById(TEMPLATE_ID)).thenReturn(draft, afterBudget);
        when(templates.clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean())).thenReturn(1);

        CouponTemplate addBudget = new CouponTemplate();
        addBudget.setStatus(0);
        addBudget.setTotalQuantity(500);
        service.updateTemplate(TEMPLATE_ID, addBudget);

        CouponTemplate addScope = new CouponTemplate();
        addScope.setStatus(0);
        addScope.setScopeType(2);
        addScope.setScopeIdsJson("[101]");
        when(dishes.selectScopeIds(List.of(101L), 900L)).thenReturn(List.of(101L));
        service.updateTemplate(TEMPLATE_ID, addScope);

        ArgumentCaptor<CouponTemplate> updates = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templates, times(2)).updateById(updates.capture());
        CouponTemplate first = updates.getAllValues().get(0);
        assertEquals(2, first.getType());
        assertEquals(500L, first.getFaceValue());
        assertEquals(3000L, first.getThresholdAmount());
        assertEquals(30, first.getValidDays());
        assertEquals(500, first.getTotalQuantity());
        assertEquals(0, first.getScopeType());
        assertEquals(0, first.getStatus());

        CouponTemplate second = updates.getAllValues().get(1);
        assertEquals(2, second.getType());
        assertEquals(500L, second.getFaceValue());
        assertEquals(3000L, second.getThresholdAmount());
        assertEquals(30, second.getValidDays());
        assertEquals(500, second.getTotalQuantity());
        assertEquals(2, second.getScopeType());
        assertEquals("[101]", second.getScopeIdsJson());
        assertEquals(0, second.getStatus());
    }

    @Test
    void editingAnIncompleteDraftStripsIntegerBudgetSentinelBeforeValidation() {
        CouponTemplate draft = unconfiguredDraft();
        draft.setMerchantId(900L);
        draft.setId(TEMPLATE_ID);
        draft.setType(2);
        draft.setFaceValue(500L);
        draft.setThresholdAmount(3000L);
        draft.setValidType(2);
        draft.setValidDays(30);
        draft.setScopeType(0);
        draft.setTotalQuantity(-1);
        draft.setReceiveLimit(1);
        draft.setExcludeCombo(1);
        draft.setStackable(0);
        when(templates.lockById(TEMPLATE_ID)).thenReturn(draft);
        when(templates.clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean())).thenReturn(1);

        CouponTemplate edit = new CouponTemplate();
        edit.setName("预算未配置草稿");
        edit.setStatus(0);
        service.updateTemplate(TEMPLATE_ID, edit);

        ArgumentCaptor<CouponTemplate> update = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templates).updateById(update.capture());
        assertEquals(-1, update.getValue().getTotalQuantity());
        assertEquals(0, update.getValue().getStatus());
    }

    @Test
    void pureDraftUpdateCanActivateOnlyWithCompleteExplicitRuleSet() {
        CouponTemplate draft = unconfiguredDraft();
        draft.setMerchantId(900L);
        draft.setId(TEMPLATE_ID);
        when(templates.lockById(TEMPLATE_ID)).thenReturn(draft);
        when(templates.clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean())).thenReturn(1);

        CouponTemplate enableRequest = completeTemplate(1);
        service.updateTemplate(TEMPLATE_ID, enableRequest);

        ArgumentCaptor<CouponTemplate> update = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templates).updateById(update.capture());
        CouponTemplate activated = update.getValue();
        assertEquals(TEMPLATE_ID, activated.getId());
        assertEquals(1, activated.getStatus());
        assertEquals(2, activated.getType());
        assertEquals(500L, activated.getFaceValue());
        assertEquals(3000L, activated.getThresholdAmount());
        assertEquals(2, activated.getValidType());
        assertEquals(30, activated.getValidDays());
        assertEquals(20, activated.getReceiveLimit());
        assertEquals(500, activated.getTotalQuantity());

        clearInvocations(templates);
        CouponTemplate incompleteEnable = new CouponTemplate();
        incompleteEnable.setStatus(1);
        incompleteEnable.setType(2);
        incompleteEnable.setFaceValue(500L);
        incompleteEnable.setThresholdAmount(3000L);
        incompleteEnable.setExcludeCombo(1);
        incompleteEnable.setValidType(2);
        incompleteEnable.setValidDays(30);
        incompleteEnable.setReceiveLimit(1);
        incompleteEnable.setTotalQuantity(500);
        incompleteEnable.setStackable(0);
        // Even the contract's default scopeType=1 is not a choice the server may invent on activation.
        assertEquals(com.dining.saas.common.ResultCode.PARAM_MISSING.getCode(), org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.updateTemplate(TEMPLATE_ID, incompleteEnable)).getCode());
        verify(templates, times(1)).lockById(TEMPLATE_ID);
        verify(templates, never()).updateById(any(CouponTemplate.class));
        verify(templates, never()).clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean());
    }

    @Test
    void completeInactiveTemplateCanBeReenabledWhenCompleteRuleSetIsResubmitted() {
        CouponTemplate inactive = completeTemplate(0);
        inactive.setMerchantId(900L);
        inactive.setId(TEMPLATE_ID);
        inactive.setIssuedQuantity(0);
        when(templates.lockById(TEMPLATE_ID)).thenReturn(inactive);
        when(templates.clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean())).thenReturn(1);

        CouponTemplate enable = completeTemplate(1);
        service.updateTemplate(TEMPLATE_ID, enable);

        ArgumentCaptor<CouponTemplate> update = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templates).updateById(update.capture());
        CouponTemplate enabled = update.getValue();
        assertEquals(1, enabled.getStatus());
        assertEquals(2, enabled.getType());
        assertEquals(500L, enabled.getFaceValue());
        assertEquals(3000L, enabled.getThresholdAmount());
        assertEquals(1, enabled.getScopeType());
        assertEquals(2, enabled.getValidType());
        assertEquals(30, enabled.getValidDays());
        assertEquals(500, enabled.getTotalQuantity());

        clearInvocations(templates);
        CouponTemplate statusOnly = new CouponTemplate();
        statusOnly.setStatus(1);
        assertEquals(com.dining.saas.common.ResultCode.PARAM_MISSING.getCode(),
                assertThrows(com.dining.saas.common.BizException.class,
                        () -> service.updateTemplate(TEMPLATE_ID, statusOnly)).getCode());
        verify(templates, never()).updateById(any(CouponTemplate.class));
        verify(templates, never()).clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean());
    }

    @Test
    void incompleteDraftCannotBeActivatedBySupplyingOnlyItsMissingBusinessChoices() {
        CouponTemplate draft = unconfiguredDraft();
        draft.setMerchantId(900L);
        draft.setId(TEMPLATE_ID);
        draft.setName("部分配置草稿");
        draft.setType(2);
        draft.setFaceValue(500L);
        draft.setThresholdAmount(3000L);
        draft.setValidType(2);
        draft.setValidDays(30);
        draft.setScopeType(0);
        draft.setTotalQuantity(-1);
        draft.setReceiveLimit(1);
        draft.setExcludeCombo(1);
        draft.setStackable(0);
        when(templates.lockById(TEMPLATE_ID)).thenReturn(draft);
        CouponTemplate enable = new CouponTemplate();
        enable.setStatus(1);
        enable.setScopeType(1);
        enable.setTotalQuantity(500);
        assertEquals(com.dining.saas.common.ResultCode.PARAM_MISSING.getCode(),
                assertThrows(com.dining.saas.common.BizException.class,
                        () -> service.updateTemplate(TEMPLATE_ID, enable)).getCode());
        verify(templates, never()).updateById(any(CouponTemplate.class));
        verify(templates, never()).clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean());
    }

    @Test
    void incompleteDraftCannotBeActivatedBySendingOnlyBudgetAndStoredRestrictedScope() {
        CouponTemplate draft = unconfiguredDraft();
        draft.setMerchantId(900L);
        draft.setId(TEMPLATE_ID);
        draft.setName("限制范围但未设预算");
        draft.setType(2);
        draft.setFaceValue(500L);
        draft.setThresholdAmount(3000L);
        draft.setValidType(2);
        draft.setValidDays(30);
        draft.setScopeType(2);
        draft.setScopeIdsJson("[101]");
        draft.setTotalQuantity(-1);
        draft.setReceiveLimit(1);
        draft.setExcludeCombo(1);
        draft.setStackable(0);
        when(templates.lockById(TEMPLATE_ID)).thenReturn(draft);

        CouponTemplate enable = new CouponTemplate();
        enable.setStatus(1);
        enable.setTotalQuantity(500);
        assertEquals(com.dining.saas.common.ResultCode.PARAM_MISSING.getCode(),
                assertThrows(com.dining.saas.common.BizException.class,
                        () -> service.updateTemplate(TEMPLATE_ID, enable)).getCode());
        verify(dishes, never()).selectScopeIds(anyCollection(), anyLong());
        verify(templates, never()).updateById(any(CouponTemplate.class));
        verify(templates, never()).clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean());
    }

    @Test
    void completeCreateCannotRelyOnDefaultScopeWhenActivating() {
        CouponTemplate request = completeTemplate(1);
        request.setScopeType(null);

        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.createTemplate(request)).getMessage().contains("必须明确"));
        verify(templates, never()).insert(any(CouponTemplate.class));
        verify(ids, never()).nextId();
    }

    @Test
    void changingRestrictedScopeTypeRequiresNewIdsAndExistingTenantCatalogObjects() {
        CouponTemplate existing = completeTemplate(1);
        existing.setMerchantId(900L);
        existing.setId(TEMPLATE_ID);
        existing.setScopeType(2);
        existing.setScopeIdsJson("[101]");
        when(templates.lockById(TEMPLATE_ID)).thenReturn(existing);

        CouponTemplate switchWithoutIds = new CouponTemplate();
        switchWithoutIds.setScopeType(3);
        var missing = org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.updateTemplate(TEMPLATE_ID, switchWithoutIds));
        assertTrue(missing.getMessage().contains("必须同时提交"));
        verify(templates, never()).updateById(any(CouponTemplate.class));

        CouponTemplate switchWithForeignOrMissingId = new CouponTemplate();
        switchWithForeignOrMissingId.setScopeType(3);
        switchWithForeignOrMissingId.setScopeIdsJson("[202]");
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.updateTemplate(TEMPLATE_ID, switchWithForeignOrMissingId))
                .getMessage().contains("不存在或不属于当前商户"));
        verify(categories).selectScopeIds(List.of(202L), 900L);

        CouponTemplate validSwitch = new CouponTemplate();
        validSwitch.setScopeType(3);
        validSwitch.setScopeIdsJson("[303]");
        when(categories.selectScopeIds(List.of(303L), 900L)).thenReturn(List.of(303L));
        when(templates.clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean())).thenReturn(1);
        service.updateTemplate(TEMPLATE_ID, validSwitch);
        ArgumentCaptor<CouponTemplate> update = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templates).updateById(update.capture());
        assertEquals(3, update.getValue().getScopeType());
        assertEquals("[303]", update.getValue().getScopeIdsJson());
        verify(templates, times(3)).lockById(TEMPLATE_ID);
        verify(templates).clearUnusedTerms(TEMPLATE_ID, 900L, 3, 2, 2, false);
    }

    @Test
    void existingRestrictedScopeMayReferenceAnotherShopInSameMerchant() {
        CouponTemplate template = completeTemplate(1);
        template.setScopeType(2);
        template.setScopeIdsJson("[404]");
        when(templates.insert(any(CouponTemplate.class))).thenAnswer(invocation -> 1);
        when(dishes.selectScopeIds(List.of(404L), 900L)).thenReturn(List.of(404L));

        service.createTemplate(template);

        verify(dishes).selectScopeIds(List.of(404L), 900L);
    }

    @Test
    void issuedTemplateCannotChangePerMemberReceiveLimit() {
        CouponTemplate existing = completeTemplate(1);
        existing.setMerchantId(900L);
        existing.setId(TEMPLATE_ID);
        existing.setIssuedQuantity(2);
        when(templates.lockById(TEMPLATE_ID)).thenReturn(existing);
        CouponTemplate edit = new CouponTemplate();
        edit.setReceiveLimit(3);

        var error = org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.updateTemplate(TEMPLATE_ID, edit));

        assertTrue(error.getMessage().contains("每人限领"));
        verify(templates, never()).updateById(any(CouponTemplate.class));
        verify(templates, never()).clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean());
    }

    @Test
    void templateCreateAndUpdateWriteAllowlistedBeforeAfterAuditSnapshots() throws Exception {
        CouponTemplate create = completeTemplate(1);
        create.setName("审计券");
        create.setValidDays(99);
        create.setStartAt(java.time.LocalDateTime.parse("2026-01-01T00:00:00"));
        create.setEndAt(java.time.LocalDateTime.parse("2026-12-31T00:00:00"));
        when(ids.nextId()).thenReturn(7301L, 7302L, 7303L);
        service.createTemplate(create);

        ArgumentCaptor<AdminOperationLog> createdLog = ArgumentCaptor.forClass(AdminOperationLog.class);
        verify(auditLogs).insert(createdLog.capture());
        AdminOperationLog createEntry = createdLog.getValue();
        assertEquals(900L, createEntry.getMerchantId());
        assertEquals(901L, createEntry.getUserId());
        assertEquals("marketing", createEntry.getModule());
        assertEquals("coupon_template_create", createEntry.getAction());
        assertEquals(7302L, createEntry.getId());
        assertEquals(7301L, createEntry.getTargetId());
        assertEquals(null, createEntry.getBeforeJson());
        JsonNode created = new ObjectMapper().readTree(createEntry.getAfterJson());
        assertEquals("审计券", created.path("name").asText());
        assertEquals(1, created.path("status").asInt());
        assertFalse(created.has("issuedQuantity"));
        assertFalse(created.has("merchantId"));
        ArgumentCaptor<CouponTemplate> inserted = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(templates).insert(inserted.capture());
        assertEquals(99, inserted.getValue().getValidDays());
        assertNull(inserted.getValue().getStartAt());
        assertNull(inserted.getValue().getEndAt());
        verify(auditLogs, times(1)).insert(any(AdminOperationLog.class));

        CouponTemplate existing = completeTemplate(1);
        existing.setId(502L);
        existing.setMerchantId(900L);
        existing.setIssuedQuantity(0);
        when(templates.lockById(502L)).thenReturn(existing);
        when(templates.clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean())).thenReturn(1);
        when(dishes.selectScopeIds(List.of(101L), 900L)).thenReturn(List.of(101L));
        CouponTemplate update = new CouponTemplate();
        update.setName("审计券编辑");
        update.setScopeType(2);
        update.setScopeIdsJson("[101]");
        service.updateTemplate(502L, update);

        verify(auditLogs, times(2)).insert(any(AdminOperationLog.class));
        var logs = org.mockito.Mockito.mockingDetails(auditLogs).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals("insert"))
                .map(invocation -> (AdminOperationLog) invocation.getArgument(0)).toList();
        AdminOperationLog updateEntry = logs.get(1);
        assertEquals(7303L, updateEntry.getId());
        assertEquals("coupon_template_update", updateEntry.getAction());
        assertEquals(502L, updateEntry.getTargetId());
        JsonNode before = new ObjectMapper().readTree(updateEntry.getBeforeJson());
        JsonNode after = new ObjectMapper().readTree(updateEntry.getAfterJson());
        assertEquals("已配置代金券", before.path("name").asText());
        assertEquals("审计券编辑", after.path("name").asText());
        assertEquals(0, before.path("issuedQuantity").asInt());
        assertFalse(after.has("merchantId"));
        assertFalse(after.has("issuedQuantity"));
    }

    @Test
    void incompleteDraftCannotBeEnabledUntilStackingChoiceIsExplicit() {
        CouponTemplate draft = unconfiguredDraft();
        draft.setId(503L);
        draft.setMerchantId(900L);
        draft.setName("部分规则草稿");
        draft.setType(2);
        draft.setFaceValue(500L);
        draft.setThresholdAmount(0L);
        draft.setScopeType(1);
        draft.setValidType(2);
        draft.setValidDays(7);
        draft.setTotalQuantity(100);
        draft.setReceiveLimit(1);
        draft.setExcludeCombo(1);
        draft.setStackable(-1);
        when(templates.lockById(503L)).thenReturn(draft);

        CouponTemplate statusOnly = new CouponTemplate();
        statusOnly.setStatus(1);
        assertThrows(com.dining.saas.common.BizException.class,
                () -> service.updateTemplate(503L, statusOnly));
        verify(templates, never()).updateById(any(CouponTemplate.class));
        verify(templates, never()).clearUnusedTerms(anyLong(), anyLong(), any(), any(), any(), anyBoolean());
    }

    @Test
    void unsupportedCouponStackingCannotBeActivated() {
        CouponTemplate request = completeTemplate(1);
        request.setStackable(1);
        assertTrue(assertThrows(com.dining.saas.common.BizException.class,
                () -> service.createTemplate(request)).getMessage().contains("每单使用一张"));
        verify(templates, never()).insert(any(CouponTemplate.class));
    }

    @Test
    void activeTemplateRejectsMalformedScopeIdsBeforeTheyCanBecomeZeroAtEvaluation() {
        CouponTemplate malformed = completeTemplate(1);
        malformed.setScopeType(4);
        malformed.setScopeIdsJson("[{\"x\":1}]");
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.createTemplate(malformed)).getMessage().contains("正整数"));
        verify(templates, never()).insert(any(CouponTemplate.class));

        malformed.setScopeIdsJson("[\"not-a-number\"]");
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.createTemplate(malformed)).getMessage().contains("正整数"));
        verify(templates, never()).insert(any(CouponTemplate.class));

        malformed.setScopeType(2);
        malformed.setScopeIdsJson("[101]");
        assertThrows(com.dining.saas.common.BizException.class,
                () -> service.createTemplate(malformed));
        verify(dishes).selectScopeIds(List.of(101L), 900L);
    }

    @Test
    void partialDraftRejectsValuesWithoutAnExplicitChoiceAndMalformedScopeIds() {
        CouponTemplate noType = new CouponTemplate();
        noType.setName("无券类型面额");
        noType.setStatus(0);
        noType.setFaceValue(500L);
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.createTemplate(noType)).getMessage().contains("选择券类型"));

        CouponTemplate noValidity = new CouponTemplate();
        noValidity.setName("无有效期类型");
        noValidity.setStatus(0);
        noValidity.setValidDays(7);
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.createTemplate(noValidity)).getMessage().contains("有效期类型"));

        CouponTemplate malformedScope = new CouponTemplate();
        malformedScope.setName("范围草稿");
        malformedScope.setStatus(0);
        malformedScope.setScopeType(4);
        malformedScope.setScopeIdsJson("[\"abc\"]");
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.createTemplate(malformedScope)).getMessage().contains("正整数"));
        verify(templates, never()).insert(any(CouponTemplate.class));
    }

    @Test
    void p04RejectsFutureFixedStartAtWithoutReadingMembersOrChangingStock() {
        CouponTemplate future = new CouponTemplate();
        future.setId(TEMPLATE_ID);
        future.setStatus(1);
        future.setValidType(1);
        future.setStartAt(java.time.LocalDateTime.now(Clock.fixed(NOW, ZoneId.of("UTC"))).plusDays(1));
        future.setEndAt(java.time.LocalDateTime.now(Clock.fixed(NOW, ZoneId.of("UTC"))).plusDays(10));
        when(templates.lockById(TEMPLATE_ID)).thenReturn(future);

        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.issueToMembers(TEMPLATE_ID, List.of(MEMBER_A)))
                .getMessage().contains("还未开始"));
        verify(members, never()).selectBatchIds(anyCollection());
        verify(instances, never()).countReceivedByMembers(any(), any());
        verify(templates, never()).issueStock(anyLong(), anyInt());
    }

    @Test
    void inactiveDraftCannotBeReceivedIssuedOrUsedForOrderEvaluation() {
        CouponTemplate draft = unconfiguredDraft();
        when(templates.lockById(TEMPLATE_ID)).thenReturn(draft);
        var receive = org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class, () -> service.receive(MEMBER_A, TEMPLATE_ID));
        assertTrue(receive.getMessage().contains("已停用"));

        var issue = org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> service.issueToMembers(TEMPLATE_ID, List.of(MEMBER_A)));
        assertTrue(issue.getMessage().contains("已停用"));

        CouponInstance instance = new CouponInstance();
        instance.setCouponNo("DRAFT-COUPON");
        instance.setTemplateId(TEMPLATE_ID);
        instance.setMemberId(MEMBER_A);
        instance.setStatus(0);
        instance.setExpireAt(java.time.LocalDateTime.now(Clock.fixed(NOW, ZoneId.of("UTC")))
                .plusDays(1));
        when(instances.findByCouponNo("DRAFT-COUPON")).thenReturn(instance);
        when(templates.selectById(TEMPLATE_ID)).thenReturn(draft);
        CouponService.CouponEval evaluation = service.evaluate(MEMBER_A, "DRAFT-COUPON",
                List.of(new CouponService.CouponLine(1L, 2L, 1000L, null, 1, false)));
        assertFalse(evaluation.usable());
        assertTrue(evaluation.reason().contains("模板已停用"));

        verify(instances, never()).countReceivedByMembers(any(), any());
        verify(instances, never()).countReceived(any(), any());
        verify(instances, never()).insert(any(CouponInstance.class));
        verify(templates, never()).issueStock(anyLong(), anyInt());
    }

    @Test
    void activeTemplateWithUnknownScopeTypeFailsClosedDuringEvaluation() {
        CouponInstance instance = new CouponInstance();
        instance.setCouponNo("BAD-SCOPE");
        instance.setTemplateId(TEMPLATE_ID);
        instance.setMemberId(MEMBER_A);
        instance.setStatus(0);
        when(instances.findByCouponNo("BAD-SCOPE")).thenReturn(instance);
        CouponTemplate malformed = completeTemplate(1);
        malformed.setScopeType(9);
        malformed.setScopeIdsJson("[101]");
        when(templates.selectById(TEMPLATE_ID)).thenReturn(malformed);

        CouponService.CouponEval result = service.evaluate(MEMBER_A, "BAD-SCOPE",
                List.of(new CouponService.CouponLine(1L, 101L, 5000L, null, 1, false)));

        assertFalse(result.usable());
        assertTrue(result.reason().contains("范围配置无效"));
    }

    @Test
    void activeTemplateWithMalformedRestrictedScopeFailsClosedDuringEvaluation() {
        CouponInstance instance = new CouponInstance();
        instance.setCouponNo("BAD-SCOPE-JSON");
        instance.setTemplateId(TEMPLATE_ID);
        instance.setMemberId(MEMBER_A);
        instance.setStatus(0);
        when(instances.findByCouponNo("BAD-SCOPE-JSON")).thenReturn(instance);
        CouponTemplate malformed = completeTemplate(1);
        malformed.setScopeType(2);
        malformed.setScopeIdsJson("[\"bad\"]");
        when(templates.selectById(TEMPLATE_ID)).thenReturn(malformed);

        CouponService.CouponEval result = service.evaluate(MEMBER_A, "BAD-SCOPE-JSON",
                List.of(new CouponService.CouponLine(1L, 101L, 5000L, null, 1, false)));

        assertFalse(result.usable());
        assertTrue(result.reason().contains("范围配置无效"));
    }

    @Test
    void createTemplateDeclaresRequiredExplicitIdempotencyKeyAndAspectRejectsMissingKey() throws Throwable {
        var create = CouponService.class.getMethod("createTemplate", CouponTemplate.class);
        Idempotent annotation = create.getAnnotation(Idempotent.class);
        assertEquals("coupon:template:create", annotation.value());
        assertTrue(annotation.requireKey());

        IdempotentRecordMapper records = mock(IdempotentRecordMapper.class);
        IdempotentCommitMapper commits = mock(IdempotentCommitMapper.class);
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        AdminReplayAuthorization replay = mock(AdminReplayAuthorization.class);
        ProceedingJoinPoint call = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(signature.getMethod()).thenReturn(create);
        when(call.getSignature()).thenReturn(signature);
        when(call.getArgs()).thenReturn(new Object[]{new CouponTemplate()});
        IdempotentAspect aspect = new IdempotentAspect(records, commits, ids,
                new ObjectMapper(), tx, replay);
        MockHttpServletRequest request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        var missingKey = org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class, () -> aspect.around(call, annotation));
        assertEquals(com.dining.saas.common.ResultCode.PARAM_MISSING.getCode(), missingKey.getCode());
        verifyNoMoreInteractions(records, commits, tx, ids);
        verify(call, never()).proceed();
    }

    @Test
    void batchIssueDeclaresRequiredExplicitIdempotencyKey() throws Exception {
        var issue = CouponService.class.getMethod("issueToMembers", Long.class, List.class);
        Idempotent annotation = issue.getAnnotation(Idempotent.class);
        assertEquals("coupon:issue", annotation.value());
        assertTrue(annotation.requireKey());
    }

    @Test
    void createTemplateIdempotencyCommitsAndReplaysOnceThroughAtomicPath() throws Throwable {
        var create = CouponService.class.getMethod("createTemplate", CouponTemplate.class);
        Idempotent annotation = create.getAnnotation(Idempotent.class);
        var atomicTypes = IdempotentAspect.class.getDeclaredField("ATOMIC_BIZ_TYPES");
        atomicTypes.setAccessible(true);
        assertTrue(((Set<String>) atomicTypes.get(null)).contains("coupon:template:create"));
        var scopedTypes = IdempotentAspect.class.getDeclaredField("SCOPED_ATOMIC_TYPES");
        scopedTypes.setAccessible(true);
        assertTrue(((Set<String>) scopedTypes.get(null)).contains("coupon:template:create"));

        IdempotentRecordMapper records = mock(IdempotentRecordMapper.class);
        IdempotentCommitMapper commits = mock(IdempotentCommitMapper.class);
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        TransactionStatus txStatus = mock(TransactionStatus.class);
        AdminReplayAuthorization replay = mock(AdminReplayAuthorization.class);
        when(tx.getTransaction(any())).thenReturn(txStatus);
        AtomicReference<IdempotentRecord> storedRecord = new AtomicReference<>();
        AtomicReference<IdempotentCommit> storedCommit = new AtomicReference<>();
        AtomicInteger recordInserts = new AtomicInteger();
        doAnswer(invocation -> {
            if (recordInserts.getAndIncrement() == 0) {
                storedRecord.set(invocation.getArgument(0));
                return 1;
            }
            throw new DuplicateKeyException("duplicate idempotent key");
        }).when(records).insert(any(IdempotentRecord.class));
        doAnswer(invocation -> {
            storedCommit.set(invocation.getArgument(0));
            return 1;
        }).when(commits).insert(any(IdempotentCommit.class));
        when(records.selectByKeyRaw("coupon:template:create:900:create-01"))
                .thenAnswer(invocation -> storedRecord.get());
        when(commits.selectByKeyRaw("coupon:template:create:900:create-01"))
                .thenAnswer(invocation -> storedCommit.get());
        when(replay.authorizedResult("coupon:template:create", "7301")).thenReturn("7301");

        IdempotentAspect aspect = new IdempotentAspect(records, commits, ids,
                new ObjectMapper(), tx, replay);
        CouponTemplate request = completeTemplate(0);
        ProceedingJoinPoint firstCall = idempotentCall(create, request);
        when(firstCall.proceed()).thenReturn(7301L);
        MockHttpServletRequest firstRequest = new MockHttpServletRequest();
        firstRequest.addHeader("Idempotency-Key", "create-01");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(firstRequest));

        assertEquals(7301L, aspect.around(firstCall, annotation));
        assertEquals("coupon:template:create", storedCommit.get().getBizType());
        assertEquals("7301", storedCommit.get().getResultJson());
        verify(tx).commit(txStatus);

        ProceedingJoinPoint retryCall = idempotentCall(create, request);
        when(retryCall.proceed()).thenReturn(9999L);
        MockHttpServletRequest retryRequest = new MockHttpServletRequest();
        retryRequest.addHeader("Idempotency-Key", "create-01");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(retryRequest));

        assertEquals(7301L, aspect.around(retryCall, annotation));
        verify(firstCall, times(1)).proceed();
        verify(retryCall, never()).proceed();
        verify(tx, times(1)).getTransaction(any());
        verify(tx, times(1)).commit(txStatus);
        verify(replay, times(2)).requireEnabled("coupon:template:create");
        verify(replay).authorizedResult("coupon:template:create", "7301");
    }

    @Test
    void createTemplateReplayAuthorizationUsesCurrentAllScopeAndManagePermission() {
        ShopScopeResolver scopeResolver = mock(ShopScopeResolver.class);
        when(scopeResolver.resolve(any(CurrentUser.class))).thenAnswer(invocation ->
                ((CurrentUser) invocation.getArgument(0)).getShopScope());
        AdminReplayAuthorization authorization = new AdminReplayAuthorization(scopeResolver,
                mock(OrderMapper.class), mock(com.dining.saas.module.order.mapper.RefundOrderMapper.class),
                mock(com.dining.saas.module.table.mapper.DiningSessionMapper.class),
                mock(com.dining.saas.module.merchant.mapper.ShopMapper.class), new ObjectMapper(),
                mock(com.dining.saas.module.stored.service.AdminStoredRefundResults.class));
        CurrentUser current = UserContext.get();

        authorization.requireEnabled("coupon:template:create");
        current.setPermissions(java.util.Set.of("report:view"));
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> authorization.requireEnabled("coupon:template:create"))
                .getMessage().contains("授权范围"));
        current.setPermissions(java.util.Set.of("account:manage"));
        current.setShopScope(new ShopScope(ShopScope.Mode.SET, java.util.Set.of(700L), 2));
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(
                com.dining.saas.common.BizException.class,
                () -> authorization.requireEnabled("coupon:template:create"))
                .getMessage().contains("授权范围"));

        verify(scopeResolver, times(3)).resolve(current);
    }

    private static ProceedingJoinPoint idempotentCall(java.lang.reflect.Method method,
                                                        CouponTemplate request) {
        ProceedingJoinPoint call = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(signature.getMethod()).thenReturn(method);
        when(call.getSignature()).thenReturn(signature);
        when(call.getArgs()).thenReturn(new Object[]{request});
        return call;
    }

    private static Member member(long id) {
        Member member = new Member();
        member.setId(id);
        return member;
    }

    private static CouponInstanceMapper.MemberReceivedCount received(long memberId, long count) {
        CouponInstanceMapper.MemberReceivedCount result = new CouponInstanceMapper.MemberReceivedCount();
        result.setMemberId(memberId);
        result.setReceivedCount(count);
        return result;
    }

    private static CouponTemplate unconfiguredDraft() {
        CouponTemplate draft = new CouponTemplate();
        draft.setStatus(0);
        draft.setType(1);
        draft.setFaceValue(0L);
        draft.setThresholdAmount(0L);
        draft.setMaxDiscount(null);
        draft.setScopeType(1);
        draft.setScopeIdsJson(null);
        draft.setExcludeCombo(1);
        draft.setValidType(1);
        draft.setValidDays(null);
        draft.setStartAt(null);
        draft.setEndAt(null);
        return draft;
    }

    private static CouponTemplate completeTemplate(int status) {
        CouponTemplate complete = new CouponTemplate();
        complete.setName("已配置代金券");
        complete.setStatus(status);
        complete.setType(2);
        complete.setFaceValue(500L);
        complete.setThresholdAmount(3000L);
        complete.setScopeType(1);
        complete.setExcludeCombo(1);
        complete.setValidType(2);
        complete.setValidDays(30);
        complete.setReceiveLimit(20);
        complete.setTotalQuantity(500);
        complete.setStackable(0);
        return complete;
    }
}
