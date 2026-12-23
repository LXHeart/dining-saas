package com.dining.saas.idempotent;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.idempotent.entity.IdempotentCommit;
import com.dining.saas.idempotent.entity.IdempotentRecord;
import com.dining.saas.idempotent.mapper.IdempotentCommitMapper;
import com.dining.saas.idempotent.mapper.IdempotentRecordMapper;
import com.dining.saas.security.UserContext;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Set;

/**
 * 幂等切面。
 *
 * <p>流程：插入占位（唯一键 + 请求摘要）→ 首次执行 → 冲突时分流：
 * 已提交（提交凭证 / 占位结果）回放首次结果；处理中<b>拒绝</b>；
 * 只有超过租约、且没有任何已提交凭证的占位才允许接管重执行。
 *
 * <p>R06 的三条修复约束：
 * <ol>
 *   <li><b>处理中的占位绝不能删了重执行</b>——首请求可能还在跑，删占位重插
 *       会让业务执行两次。租约内一律按「处理中」拒绝；占位创建超过
 *       {@link #LEASE_SECONDS} 秒仍无结果的，按「持有者已崩溃」接管重执行；</li>
 *   <li><b>键绑定主体与参数摘要</b>——同键必须同主体同参数，
 *       同键不同参数/不同用户一律拒绝，防止拿别人的键回放不是自己的结果；</li>
 *   <li><b>业务失败删占位（不变）</b>——失败不是结果，重试必须真的重执行。</li>
 * </ol>
 *
 * <p><b>CR25-003：结果保存与业务提交原子化 + 提交凭证（执行栅栏）</b>
 *
 * <p>旧实现把 {@code result_json} 写在业务事务提交<b>之后</b>：事务已提交而结果
 * 丢失（进程中断 / 写入失败 / 结果被清空）时，占位超时被当成「未执行」删除重建，
 * 同一幂等键重复建单。修复分三层：
 * <ol>
 *   <li><b>原子化</b>：对「单事务单元」的幂等方法（见 {@link #atomicResult}），
 *       业务执行与结果落库放进<b>同一个事务</b>——该键首次终局结果提交 ⇔
 *       提交凭证（{@code idempotent_commit}，含首次结果）存在。结果写不进去，
 *       业务一起回滚，调用方拿到明确失败，不再出现「已成功却不可恢复」；</li>
 *   <li><b>接管前核对业务结果</b>：任何重执行（租约接管 / 占位丢失重建）之前
 *       先查提交凭证——凭证在，说明该键已有终局结果（成功或普通返回的报价拒绝），直接回放其结果，<b>永不重执行</b>；
 *       凭证不在，说明业务未提交（提交是原子的），接管才是安全的；</li>
 *   <li><b>执行栅栏</b>：{@code idempotent_commit} 上的唯一键保证同键只有一个
 *       执行者能提交。首执行超过租约、并发双方都跑到提交点时，后到者提交凭证
 *       撞唯一键、业务整体回滚，回放先到者的结果——不再依赖业务自带幂等闸门
 *       兜「超租约并发」的极端情况。</li>
 * </ol>
 *
 * <p><b>刻意保留三段式方法的非原子路径</b>（见 {@link #ATOMIC_BIZ_TYPES} 注释）：
 * 微信退款受理（事务→外呼→事务）、平台批量出账等自带阶段性提交与幂等闸门的
 * 方法，不能用外层事务包裹——外呼会被拖进事务、中间提交会被推迟，重新引入
 * RISK-A（微信已退款而本地零记录）。它们沿用旧路径，由业务自身的幂等闸门兜底。
 *
 * <p><b>注意</b>：本类的 DB 查询与 {@code idempotent_record} 同样处理——
 * 幂等键本身已带租户命名空间（uk 全局唯一），幂等判定发生在业务之前。
 */
@Slf4j
@Aspect
@Order(2)
@Component
@RequiredArgsConstructor
public class IdempotentAspect {

    /** idempotent_record / idempotent_commit.idempotent_key 均为 VARCHAR(128)。 */
    private static final int MAX_KEY_CHARACTERS = 128;

    /**
     * 占位租约（秒）：创建后这么久仍无结果，才认定持有者已崩溃、允许接管。
     * 超过租约的屏障并发（首请求被人为挂起超过 60 秒）由提交凭证（执行栅栏）兜底。
     */
    static final int LEASE_SECONDS = 60;

    /**
     * 登记「单事务单元」的幂等入口：整体<b>只委托一个 {@code @Transactional} 服务方法</b>
     * （已逐一核对），业务事务与结果落库可以安全合并为一个事务：
     * <ul>
     *   <li>mini:order:create / mini:order:add-dish → OrderService.create / addDish；</li>
     *   <li>staff:order:create / staff:order:settle → StaffOrderService.create / settle；</li>
     *   <li>table:open → TableService.open；coupon:verify → CouponService.verify；</li>
     *   <li>coupon:template:create → CouponService.createTemplate；</li>
     *   <li>coupon:issue → CouponService.issueToMembers（单事务批次；部分成功作为正常回执提交）；</li>
     *   <li>shift:handover 保留历史登记，但 requireEnabled 在读旧成功回执前拒绝。</li>
     * </ul>
     * <b>不得</b>登记的方法（保持非原子路径，业务自带幂等闸门）：
     * refund:apply / stored:refund（三段式：事务A→外呼微信→事务B，包进外层事务
     * 会让受理单晚于外呼落库，重新引入 RISK-A）；platform:bill:generate
     * （逐商户独立出账、单户失败不回滚整批）。
     * 服务层自身 {@code @Transactional} 的幂等方法（coupon:receive / paidcard:buy /
     * stored:recharge / stored:adjust / point:rule / member:level-config）技术上同样
     * 可原子化，但暂不登记：既有用例（如 StoredValueFlowTest 两笔真实充值）依赖
     * 「清占位后同参重试必须真实重执行」的口径，纳入前须同步调整其夹具——
     * 本登记表就是启用开关，逐个登记、逐个回归。
     */
    private static final Set<String> ATOMIC_BIZ_TYPES = Set.of(
            "mini:order:create",
            "mini:order:add-dish",
            "staff:order:create",
            "staff:order:settle",
            "table:open",
            "coupon:verify",
            "coupon:template:create",
            "coupon:issue",
            "shift:handover");

    /** 原子化事务定义：REQUIRED——业务方法的 {@code @Transactional} 直接并入 */
    private static final TransactionDefinition ATOMIC_TX = buildAtomicTx(false);
    private static final TransactionDefinition SCOPED_ATOMIC_TX = buildAtomicTx(true);
    private static final Set<String> SCOPED_ATOMIC_TYPES = Set.of("mini:order:create", "mini:order:add-dish", "staff:order:create", "staff:order:settle", "table:open", "coupon:verify", "coupon:template:create", "coupon:issue", "shift:handover");

    private final IdempotentRecordMapper mapper;
    private final IdempotentCommitMapper commitMapper;
    private final IdGenerator idGenerator;
    private final ObjectMapper objectMapper;
    private final PlatformTransactionManager txManager;
    private final com.dining.saas.security.AdminReplayAuthorization replayAuthorization;

    private static TransactionDefinition buildAtomicTx(boolean scoped) {
        DefaultTransactionDefinition def = new DefaultTransactionDefinition();
        def.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        if (scoped) def.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        def.setName("idempotent-atomic");
        return def;
    }

    @Around("@annotation(idem)")
    public Object around(ProceedingJoinPoint pjp, Idempotent idem) throws Throwable {
        replayAuthorization.requireEnabled(idem.value());
        Long merchantId = TenantContext.peekTenantId();
        // 平台级填 0，不允许 NULL
        long tenant = merchantId == null ? 0L : merchantId;
        // 高危接口必须显式幂等键（见 Idempotent#requireKey）
        if (idem.requireKey()) {
            String header = resolveHeaderKey();
            if (header == null || header.isBlank()) {
                throw new BizException(ResultCode.PARAM_MISSING,
                        "高危操作必须携带 Idempotency-Key 请求头（每次操作一个新键）");
            }
        }
        // 无键直通（digestFallback=false，仅限业务自带状态闸门的有状态入口，见 Idempotent#digestFallback）：
        // 不做参数摘要幂等，直接执行业务；携带键的请求仍走下方显式键幂等
        String headerKey = resolveHeaderKey();
        if (!idem.digestFallback() && (headerKey == null || headerKey.isBlank())) return pjp.proceed();
        // 幂等键带租户命名空间（uk_idempotent_key 是全局唯一）——
        // 不拼租户时两个商户选了相同的 Idempotency-Key 会互相顶替
        String key = buildKey(pjp, idem, tenant);
        // MySQL utf8mb4 VARCHAR 的长度按字符计；补充字符在 Java 中占两个 UTF-16 单元。
        // 校验最终入库字符串（含业务、租户、显式键或摘要），在占位/业务执行前拒绝，不截断旧键。
        if (key.codePointCount(0, key.length()) > MAX_KEY_CHARACTERS) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "幂等键（含业务与租户前缀）不能超过 128 个字符");
        }
        // 请求摘要：主体 + 全部参数，与占位一起落库（R06）
        String requestHash = requestHash(pjp);

        IdempotentRecord record = newRecord(key, tenant, idem, requestHash);
        if (tryInsert(record)) {
            // 占位插入成功也要核对提交凭证：占位可能曾被清理/删除而业务早已提交，
            // 同键再来必须回放，不能把已提交的业务再执行一遍（CR25-003）
            IdempotentCommit committed = commitMapper.selectByKeyRaw(key);
            if (committed != null) {
                return replayCommitted(pjp, key, requestHash, committed, record);
            }
        } else {
            RecordAndAction ra = resolveDuplicate(key, tenant, requestHash, idem, pjp);
            if (ra.replayJson() != null) {
                return deserialize(key, replayAuthorization.authorizedResult(idem.value(), ra.replayJson()), returnType(pjp));
            }
            record = ra.record();
        }

        return atomicResult(idem)
                ? executeAtomically(pjp, idem, key, tenant, requestHash, record)
                : executeDetached(pjp, key, record);
    }

    /* ==================== 执行路径 ==================== */

    /**
     * 原子路径：业务执行 + 提交凭证 + 占位回填在同一事务。
     *
     * <p>任何一步失败（业务异常 / 结果序列化失败 / 凭证写入失败）整体回滚并删占位；
     * 凭证撞唯一键 = 执行栅栏命中（同键已有提交者），回滚本次业务、回放已提交结果。
     */
    private Object executeAtomically(ProceedingJoinPoint pjp, Idempotent idem, String key,
                                     long tenant, String requestHash,
                                     IdempotentRecord record) throws Throwable {
        TransactionStatus tx = txManager.getTransaction(SCOPED_ATOMIC_TYPES.contains(idem.value()) ? SCOPED_ATOMIC_TX : ATOMIC_TX);
        Object result;
        boolean fenced = false;
        try {
            result = pjp.proceed();
            String json = serializeOrAbort(key, result);
            try {
                commitMapper.insert(newCommit(key, tenant, idem, requestHash, json));
            } catch (DuplicateKeyException e) {
                fenced = true;
            }
            if (fenced) {
                txManager.rollback(tx);
            } else {
                record.setResultJson(json);
                mapper.updateById(record);
                txManager.commit(tx);
            }
        } catch (Throwable t) {
            rollbackQuietly(key, tx);
            deletePlaceholderQuietly(key, record);
            throw t;
        }
        if (fenced) {
            log.warn("idempotent commit fence hit, business rolled back,"
                    + " replay committed result: key={}", key);
            IdempotentCommit committed = commitMapper.selectByKeyRaw(key);
            if (committed == null) {
                // 撞了唯一键却查不到凭证（极端：刚被并发清理）——不能当成功，让调用方重试
                deletePlaceholderQuietly(key, record);
                throw processing();
            }
            return replayCommitted(pjp, key, requestHash, committed, record);
        }
        return result;
    }

    /**
     * 非原子路径（三段式 / 逐条自提交方法，见类注释）：与旧实现完全一致。
     * 结果落库在业务事务之外、尽力而为；重放兜底靠业务自身的幂等闸门。
     */
    private Object executeDetached(ProceedingJoinPoint pjp, String key,
                                   IdempotentRecord record) throws Throwable {
        Object result;
        try {
            result = pjp.proceed();
        } catch (Throwable t) {
            // 业务失败要删掉占位，否则重试会被判成"重复请求"
            mapper.deleteById(record.getId());
            throw t;
        }
        try {
            record.setResultJson(objectMapper.writeValueAsString(result));
            mapper.updateById(record);
        } catch (Exception e) {
            // 结果序列化失败不影响业务成功，只是下次重复请求会走占位租约分支
            log.warn("save idempotent result failed: {}", key, e);
        }
        return result;
    }

    /**
     * 是否按「单事务单元」原子化执行：只看显式登记表 {@link #ATOMIC_BIZ_TYPES}
     * （判据与排除项见其注释）——不按 {@code @Transactional} 自动探测，
     * 自动探测会把三段式等服务层方法一并卷进外层事务。
     */
    private boolean atomicResult(Idempotent idem) {
        return ATOMIC_BIZ_TYPES.contains(idem.value());
    }

    /* ==================== 冲突分流 ==================== */

    /** 插入占位；唯一键冲突返回 false */
    private boolean tryInsert(IdempotentRecord record) {
        try {
            mapper.insert(record);
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    private IdempotentRecord newRecord(String key, long tenant, Idempotent idem, String requestHash) {
        IdempotentRecord record = new IdempotentRecord();
        record.setId(idGenerator.nextId());
        record.setIdempotentKey(key);
        record.setMerchantId(tenant);
        record.setBizType(idem.value());
        record.setRequestHash(requestHash);
        record.setExpireAt(LocalDateTime.now().plusHours(idem.expireHours()));
        return record;
    }

    private IdempotentCommit newCommit(String key, long tenant, Idempotent idem,
                                       String requestHash, String json) {
        IdempotentCommit commit = new IdempotentCommit();
        commit.setId(idGenerator.nextId());
        commit.setIdempotentKey(key);
        commit.setMerchantId(tenant);
        commit.setBizType(idem.value());
        commit.setRequestHash(requestHash);
        commit.setResultJson(json);
        commit.setExpireAt(LocalDateTime.now().plusHours(idem.expireHours()));
        return commit;
    }

    private record RecordAndAction(IdempotentRecord record, String replayJson) {
    }

    /**
     * 键冲突的分流：已提交（提交凭证优先，其次占位自带结果——校验摘要后回放）、
     * 租约内处理中（拒绝）、租约已过且无任何提交凭证的占位（持有者崩溃，接管重执行）。
     *
     * @return replayJson 非空 → 回放；否则返回接管后要用的占位记录
     */
    private RecordAndAction resolveDuplicate(String key, long tenant, String requestHash,
                                             Idempotent idem, ProceedingJoinPoint pjp) {
        IdempotentRecord exist = mapper.selectByKeyRaw(key);
        if (exist == null) {
            // 占位并发被删又未可见：按处理中拒绝，下次重试
            throw processing();
        }
        if (exist.getMerchantId() == null || exist.getMerchantId() != tenant) {
            // 键已含租户，理论上不会走到 —— 纵深防御：绝不回放他商户的结果
            log.error("idempotent key tenant mismatch, refuse to replay: key={}"
                    + " recordTenant={} currentTenant={}", key, exist.getMerchantId(), tenant);
            throw new BizException(ResultCode.OVER_PERMISSION, "幂等记录不属于当前商户");
        }
        String placeholderHash = exist.getRequestHash();
        if (placeholderHash != null && !placeholderHash.isEmpty()) {
            verifyStoredHash(key, requestHash, placeholderHash);
        }
        // 1) 提交凭证：业务已提交（提交与凭证原子落库），占位结果丢了也不能重执行（CR25-003）
        IdempotentCommit committed = commitMapper.selectByKeyRaw(key);
        if (committed != null) {
            verifyStoredHash(key, requestHash, committed.getRequestHash());
            log.info("idempotent repeat by commit record, return first result: {}", key);
            backfillRecordResult(key, exist, committed.getResultJson());
            return new RecordAndAction(exist, committed.getResultJson());
        }
        // 无提交凭证时，占位本身必须能证明核销请求的归属，才能回放或接管。
        requireCouponBinding(key, placeholderHash);
        // 2) 占位自带结果：原子化之前写入的历史记录 / 非原子路径的结果
        if (exist.getResultJson() != null) {
            log.info("idempotent repeat, return first result: {}", key);
            return new RecordAndAction(exist, exist.getResultJson());
        }
        if (!isLeaseExpired(exist)) {
            // 首请求仍在处理中（或刚崩、租约未过）：拒绝，绝不删占位重执行
            throw processing();
        }
        // 3) 租约已过、无结果、无提交凭证：持有者已崩溃且业务未提交（提交是原子的），
        // 拒绝重试会让操作人拿不回首次结果、误以为资金操作失败 —— 接管重执行；
        // 超租约的并发双执行由提交凭证的唯一键（执行栅栏）兜底
        log.warn("idempotent lease expired, take over: key={} createdAt={}",
                key, exist.getCreatedAt());
        mapper.deleteById(exist.getId());
        IdempotentRecord mine = newRecord(key, tenant, idem, requestHash);
        if (!tryInsert(mine)) {
            // 并发接管：别人先插上了，按处理中拒绝
            throw processing();
        }
        return new RecordAndAction(mine, null);
    }

    /**
     * 回放提交凭证里的首次结果（接管核对命中 / 执行栅栏命中 / 占位重建后核对命中），
     * 并把结果回填到占位，让后续重试直接走快速回放。
     */
    private Object replayCommitted(ProceedingJoinPoint pjp, String key, String requestHash,
                                   IdempotentCommit committed, IdempotentRecord record) throws Throwable {
        try {
            verifyStoredHash(key, requestHash, committed.getRequestHash());
        } catch (BizException e) {
            // 占位是本次请求刚插的：不同参请求不能把它的摘要留在占位上，
            // 否则同键合法重试会被误判「参数不同」——删掉自己插的占位再拒绝
            deletePlaceholderQuietly(key, record);
            throw e;
        }
        backfillRecordResult(key, record, committed.getResultJson());
        return deserialize(key, replayAuthorization.authorizedResult(committed.getBizType(), committed.getResultJson()), returnType(pjp));
    }

    private void requireCouponBinding(String key, String storedHash) {
        if (key.startsWith("coupon:verify:") && (storedHash == null || storedHash.isEmpty())) {
            throw new BizException(ResultCode.PARAM_ERROR, "原核销记录缺少请求归属，请先核对券的使用记录");
        }
    }

    private void verifyStoredHash(String key, String requestHash, String storedHash) {
        requireCouponBinding(key, storedHash);
        if (storedHash != null && !storedHash.isEmpty() && !storedHash.equals(requestHash)) {
            log.error("idempotent request hash mismatch, refuse to replay: key={}", key);
            throw new BizException(ResultCode.PARAM_ERROR,
                    key.startsWith("stored:refund:")
                        ? "原退款请求内容或主体不一致，请保留原键查询原单并等待系统核对，勿新建退款"
                        : "幂等键已被使用且请求内容不同，请更换幂等键后重试");
        }
    }

    /** 把已提交结果回填进占位（best-effort）：治好 result_json 丢失 / 未回填的占位 */
    private void backfillRecordResult(String key, IdempotentRecord record, String json) {
        if (json == null || json.equals(record.getResultJson())) {
            return;
        }
        try {
            record.setResultJson(json);
            mapper.updateById(record);
        } catch (Exception e) {
            log.warn("backfill idempotent result failed (replay still works via commit record)"
                    + ": {}", key, e);
        }
    }

    private BizException processing() {
        return new BizException(ResultCode.IDEMPOTENT_REPEAT,
                "上一次请求还在处理中，请勿重复提交");
    }

    private boolean isLeaseExpired(IdempotentRecord exist) {
        LocalDateTime created = exist.getCreatedAt();
        return created == null
                || created.isBefore(LocalDateTime.now().minusSeconds(LEASE_SECONDS));
    }

    /**
     * 原子路径的结果序列化：失败必须中止（业务回滚）——
     * 「业务提交成功但结果不可恢复」正是 CR25-003 的坑，宁可这次失败让调用方重试。
     */
    private String serializeOrAbort(String key, Object result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (Exception e) {
            log.error("idempotent result serialize failed, abort and rollback business: {}", key, e);
            throw new BizException(ResultCode.SYSTEM_ERROR,
                    "幂等结果无法保存，本次操作已整体回滚，请重试");
        }
    }

    private void rollbackQuietly(String key, TransactionStatus tx) {
        try {
            txManager.rollback(tx);
        } catch (Exception e) {
            log.warn("idempotent tx rollback failed: {}", key, e);
        }
    }

    private void deletePlaceholderQuietly(String key, IdempotentRecord record) {
        try {
            mapper.deleteById(record.getId());
        } catch (Exception e) {
            log.warn("idempotent placeholder cleanup failed (lease takeover will handle it)"
                    + ": {}", key, e);
        }
    }

    /** 幂等命中时反序列化的目标类型：方法的泛型返回类型（record / PageResult&lt;T&gt; 均正确还原） */
    private JavaType returnType(ProceedingJoinPoint pjp) {
        MethodSignature signature = (MethodSignature) pjp.getSignature();
        return objectMapper.getTypeFactory()
                .constructType(signature.getMethod().getGenericReturnType());
    }

    private Object deserialize(String key, String json, JavaType type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            log.error("idempotent result deserialize failed: {}", key, e);
            throw new BizException(ResultCode.SYSTEM_ERROR, "幂等结果恢复失败，请稍后重试");
        }
    }

    /**
     * 优先取请求头 {@code Idempotency-Key}（前端/回调方显式指定），
     * 否则用「业务前缀 + 参数摘要」—— 相同参数视为同一次操作。
     * 两条路径都拼进租户命名空间。
     */
    private String buildKey(ProceedingJoinPoint pjp, Idempotent idem, long tenant) {
        String header = resolveHeaderKey();
        if (header != null && !header.isBlank()) {
            return idem.value() + ":" + tenant + ":" + header;
        }
        return idem.value() + ":" + tenant + ":" + sha256(idem.value() + ";" + argsString(pjp));
    }

    /** 主体 + 参数摘要：同键必须同主体同参数（R06） */
    private String requestHash(ProceedingJoinPoint pjp) {
        Long uid = UserContext.getUserId();
        return sha256("u=" + (uid == null ? 0 : uid) + ";" + argsString(pjp));
    }

    private String argsString(ProceedingJoinPoint pjp) {
        StringBuilder sb = new StringBuilder();
        for (Object arg : pjp.getArgs()) {
            if (arg == null) {
                sb.append(":null");
            } else if (arg instanceof Number || arg instanceof String || arg instanceof Boolean) {
                sb.append(':').append(arg);
            } else {
                try {
                    sb.append(':').append(objectMapper.writeValueAsString(arg));
                } catch (Exception e) {
                    sb.append(':').append(arg.getClass().getSimpleName());
                }
            }
        }
        return sb.toString();
    }

    private String resolveHeaderKey() {
        try {
            ServletRequestAttributes attrs =
                    (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                return attrs.getRequest().getHeader("Idempotency-Key");
            }
        } catch (Exception ignored) {
            // 非 Web 线程（MQ / 定时任务）没有请求上下文，走参数摘要
        }
        return null;
    }

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                sb.append(String.format("%02x", bytes[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(input.hashCode());
        }
    }
}
