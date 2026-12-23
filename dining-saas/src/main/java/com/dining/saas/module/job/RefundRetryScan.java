package com.dining.saas.module.job;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.*;
import lombok.extern.slf4j.Slf4j;

/** Per-tenant fixed-pass keyset. Own one instance per refund type. No database lock spans a call. */
@Slf4j
public final class RefundRetryScan<T> {
    public record Pass(long afterId, long upperId, LocalDateTime before) {}
    private final Map<Long, Pass> passes = new HashMap<>();
    private final String type;
    private final int pageSize;

    public RefundRetryScan(String type, int pageSize) { this.type = type; this.pageSize = pageSize; }

    /** Also protects direct recovery callers from overwriting a running cursor. */
    public synchronized void tick(Long tenant, LocalDateTime before, Function<LocalDateTime, Long> upper,
                                  Function<Pass, List<T>> page, ToLongFunction<T> id, Consumer<T> attempt) {
        Objects.requireNonNull(tenant, "retry requires a trusted tenant");
        Pass pass = passes.get(tenant);
        if (pass == null) {
            Long upperId = upper.apply(before);
            if (upperId == null) { passes.remove(tenant); return; }
            pass = new Pass(0, upperId, before);
            passes.put(tenant, pass);
            log.info("refund scan start: tenant={}, type={}, upperId={}, before={}", tenant, type, upperId, before);
        }
        // A failed query preserves the same pass and cursor for the next tick.
        List<T> rows = page.apply(pass);
        if (rows.size() > pageSize) throw new IllegalStateException("refund page exceeds bounded limit");
        for (T row : rows) {
            long rowId = id.applyAsLong(row);
            if (rowId <= pass.afterId() || rowId > pass.upperId()) throw new IllegalStateException("invalid refund keyset page");
            try { attempt.accept(row); }
            catch (Exception e) { log.warn("refund scan attempt failed: tenant={}, type={}, id={}", tenant, type, rowId, e); }
            finally {
                pass = new Pass(rowId, pass.upperId(), pass.before());
                passes.put(tenant, pass);
            }
        }
        boolean ended = rows.isEmpty() || rows.size() < pageSize || pass.afterId() >= pass.upperId();
        log.info("refund scan progress: tenant={}, type={}, afterId={}, upperId={}, before={}, ended={}",
                tenant, type, pass.afterId(), pass.upperId(), pass.before(), ended);
        if (ended) passes.remove(tenant);
    }

    public synchronized void retainTenants(Collection<Long> active) { passes.keySet().retainAll(active); }
}
