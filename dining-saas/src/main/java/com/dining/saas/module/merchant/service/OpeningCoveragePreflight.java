package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** A only: empty storage diagnostic. Nonempty data needs the future trusted evidence provider. */
@Component
public final class OpeningCoveragePreflight {
    private final boolean enabled;
    public OpeningCoveragePreflight(JdbcTemplate jdbc,PlatformTransactionManager manager,
            @Value("${dining.opening.coverage-schema-enabled:false}") boolean enabled) {
        this.enabled=enabled;
        if(!enabled)return; // No metadata or new-table probe in legacy mode.
        var ownManager=new OpeningCoverageReadTransaction(java.util.Objects.requireNonNull(jdbc.getDataSource()));
        TransactionTemplate tx=new TransactionTemplate(ownManager);
        tx.setReadOnly(true);tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);tx.setTimeout(10);
        tx.execute(status->{empty(jdbc);status.setRollbackOnly();return null;});
    }
    public boolean enabled(){return enabled;}
    static String empty(JdbcTemplate jdbc){
        OpeningCoveragePolicy.verify();
        OpeningCoverageSchema.diagnosticPrivileges(jdbc);
        try{OpeningCoverageSchema.verify(jdbc,OpeningCoveragePolicy.schema());}
        catch(IllegalStateException e){throw OpeningCoveragePolicy.error("COV_SCHEMA_INCOMPATIBLE");}
        if(jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_coverage WHERE state='ACTIVE'",Long.class)!=0)
            throw OpeningCoveragePolicy.error("COV_ACTIVATION_NOT_IMPLEMENTED");
        for(String table:java.util.List.of("opening_coverage_environment","opening_source_coverage","opening_coverage_change"))
            if(jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Long.class)!=0)throw OpeningCoveragePolicy.error("COV_EVIDENCE_VERIFIER_UNAVAILABLE");
        return "VALID_EMPTY_NO_DDL";
    }
}
