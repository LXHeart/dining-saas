package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import org.springframework.jdbc.core.JdbcTemplate;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.VerifiedCoverageEvidence.Permit;

/** Pure SELECT reader, never owns locks, transactions, identifiers, events or control writes. */
final class OpeningCoverageReader {
    record Entry(KeyJson key,String state,String trust,SourceRow source,CoverageRow control) {}
    record Snapshot(String schemaVersion,String readerVersion,String policyVersion,String policyFingerprint,String environmentId,String environmentEpoch,String mode,List<Entry> entries) {
        Snapshot {entries=List.copyOf(entries);}
    }
    private final JdbcTemplate jdbc;
    OpeningCoverageReader(JdbcTemplate jdbc){this.jdbc=jdbc;}
    Snapshot read(OpeningCoverageDiagnosticOwner.Context context,List<KeyJson> keys) {
        try {context.enter();return checkedRead(context,keys);}
        catch(BizException e){context.fail();throw e;}
        catch(org.springframework.dao.DataAccessException|org.springframework.transaction.TransactionException e){context.check();context.fail();throw new BizException(5000,"COV_STORAGE_UNAVAILABLE");}
        catch(RuntimeException e){context.fail();throw corrupt();}
    }
    private Snapshot checkedRead(OpeningCoverageDiagnosticOwner.Context context,List<KeyJson> keys) {
        context.check();context.validate(keys);
        if("LEGACY_UNREGISTERED".equals(context.permit.mode()))return snapshot(context,"DISABLED",keys.stream().map(k->new Entry(k,"DISABLED","INCOMPLETE",null,null)).toList());
        if(!"PREPARE_READONLY".equals(context.permit.mode()))throw OpeningCoveragePolicy.error("COV_ACTIVATION_NOT_IMPLEMENTED");
        try{OpeningCoverageSchema.verify(jdbc,context.schema);}catch(IllegalStateException e){throw OpeningCoveragePolicy.error("COV_SCHEMA_INCOMPATIBLE");}
        context.check();
        var current=readCurrent(context);
        var chains=new TreeMap<KeyJson,List<After>>();
        var steps=new TreeMap<KeyJson,List<Before>>();
        var commands=readCommands(context);
        for(Change c:commands){
            VerifiedCoverageEvidence.check(context.evidence,context.permit,c);
            for(int n=0;n<c.input().targets().size();n++){
                Before b=c.input().targets().get(n);After a=c.result().targets().get(n);
                chains.computeIfAbsent(b.key(),k->new ArrayList<>()).add(a);steps.computeIfAbsent(b.key(),k->new ArrayList<>()).add(b);
            }
        }
        checkEnvironment(context);
        require(chains.keySet().equals(current.keySet()));
        for(var entry:chains.entrySet()) {
            KeyJson key=entry.getKey();List<After> unsorted=entry.getValue();List<Before> before=steps.get(key);
            var indexes=new ArrayList<Integer>();for(int n=0;n<unsorted.size();n++)indexes.add(n);
            indexes.sort(Comparator.comparingLong(n->number(unsorted.get(n).afterCoverage().generation())));
            After prior=null;
            for(int n:indexes){After next=unsorted.get(n);Before b=before.get(n);
                if(prior==null)require(b.beforeCoverage()==null&&"1".equals(next.afterCoverage().generation()));
                else {
                    require(prior.afterCoverage().equals(b.beforeCoverage())&&number(next.afterCoverage().generation())==number(prior.afterCoverage().generation())+1);
                    require(b.beforeSource()!=null&&number(b.beforeSource().revision())>=number(prior.afterSource().revision()));
                    if(b.beforeSource().revision().equals(prior.afterSource().revision()))require(b.beforeSource().updatedAt()==prior.afterSource().updatedAt());
                }
                prior=next;
            }
            CoverageRow row=current.get(key);require(row.equals(prior.afterCoverage()));
            VerifiedCoverageEvidence.require(row.environmentId().equals(context.permit.environmentId())&&row.protocolFingerprint().equals(context.permit.protocolFingerprint()));
            SourceRow source=source(context,key);require(source!=null&&number(source.revision())>=number(row.sourceFloor())&&number(source.revision())>=number(prior.afterSource().revision()));
            if(source.revision().equals(prior.afterSource().revision()))require(source.updatedAt()==prior.afterSource().updatedAt());
            if("ACTIVE".equals(row.state()))throw OpeningCoveragePolicy.error("COV_ACTIVATION_NOT_IMPLEMENTED");
        }
        var out=new ArrayList<Entry>();
        for(KeyJson key:keys){CoverageRow c=current.get(key);SourceRow s=source(context,key);out.add(new Entry(key,c==null?"ABSENT":c.state(),"INCOMPLETE",s,c));}
        context.check();return snapshot(context,"PREPARE_READONLY",out);
    }
    private Snapshot snapshot(OpeningCoverageDiagnosticOwner.Context c,String mode,List<Entry> entries){return new Snapshot(OpeningCoveragePolicy.SCHEMA_VERSION,OpeningCoveragePolicy.READER_VERSION,OpeningCoveragePolicy.POLICY_VERSION,OpeningCoveragePolicy.POLICY_HASH,c.permit.environmentId(),c.permit.environmentEpoch(),mode,entries);}
    private void checkEnvironment(OpeningCoverageDiagnosticOwner.Context c) {
        var anchors=jdbc.query("SELECT singleton_id,environment_id,lineage_id,environment_epoch,registration_hash,registered_at FROM opening_coverage_environment",(r,n)->new Object[]{r.getInt(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),epoch(r,6)});c.check();
        if(anchors.isEmpty()){
            require(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM opening_source_coverage) OR EXISTS(SELECT 1 FROM opening_coverage_change)",Integer.class)==0);c.check();
            VerifiedCoverageEvidence.require(c.permit.registrationHash()==null);return;
        }
        require(anchors.size()==1);var a=anchors.get(0);require(Integer.valueOf(1).equals(a[0]));uuid((String)a[1]);uuid((String)a[2]);number((String)a[3]);sha((String)a[4]);time((Long)a[5]);
        if(c.evidence==null)throw OpeningCoveragePolicy.error("COV_EVIDENCE_VERIFIER_UNAVAILABLE");
        var reg=c.evidence.registration((String)a[4]);VerifiedCoverageEvidence.registrationValid(reg);
        VerifiedCoverageEvidence.require(reg.registrationHash().equals(a[4])&&reg.environmentId().equals(a[1])&&reg.lineageId().equals(a[2])&&reg.environmentEpoch().equals(a[3]));
        Permit p=c.permit;VerifiedCoverageEvidence.require(p.registrationHash().equals(a[4])&&p.environmentId().equals(a[1])&&p.lineageId().equals(a[2])&&p.environmentEpoch().equals(a[3])&&p.targetIdentityHash().equals(reg.targetIdentityHash())&&p.protocolFingerprint().equals(reg.protocolFingerprint()));
    }
    private Map<KeyJson,CoverageRow> readCurrent(OpeningCoverageDiagnosticOwner.Context c) {
        // A rejects every current ACTIVE row, even one outside the diagnostic tenant.
        if(jdbc.queryForObject("SELECT COUNT(*) FROM opening_source_coverage WHERE state='ACTIVE'",Long.class)!=0)throw OpeningCoveragePolicy.error("COV_ACTIVATION_NOT_IMPLEMENTED");c.check();
        var rows=jdbc.query("SELECT merchant_id,scope_type,scope_id,domain,policy_version,state,generation,environment_id,protocol_fingerprint,proof_hash,activation_revision,source_floor,last_command_id,created_at,updated_at FROM opening_source_coverage WHERE merchant_id=? ORDER BY scope_type,scope_id,domain LIMIT 20001",(r,n)->new CoverageRow(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getString(9),r.getString(10),r.getString(11),r.getString(12),r.getString(13),epoch(r,14),epoch(r,15)),c.tenant);c.check();
        if(rows.size()>20000)throw OpeningCoveragePolicy.error("COV_VALIDATION_LIMIT");
        var out=new TreeMap<KeyJson,CoverageRow>();for(CoverageRow row:rows){validateCoverage(row);c.parent(row.key());require(out.put(row.key(),row)==null);}return out;
    }
    private List<Change> readCommands(OpeningCoverageDiagnosticOwner.Context c) {
        var all=new ArrayList<Change>();String env=null,id=null;
        while(true){
            String boundary=env==null?"":" AND (environment_id>? OR (environment_id=? AND command_id>?))";
            Object[] arguments=env==null?new Object[]{c.tenant}:new Object[]{c.tenant,env,env,id};
            var page=jdbc.query("SELECT environment_id,command_id,batch_id,batch_index,merchant_id,operation,mode,policy_version,protocol_fingerprint,proof_hash,plan_hash,input_hash,input_json,result_json,result_hash,operator_id,authorization_hash,prepared_at,completed_at FROM opening_coverage_change WHERE merchant_id=?"+boundary+" ORDER BY environment_id,command_id LIMIT 100",(r,n)->{
                Change v=change(r.getString(13),r.getString(14),r.getString(12),r.getString(15));Input i=v.input();Result a=v.result();
                require(i.environmentId().equals(r.getString(1))&&i.commandId().equals(r.getString(2))&&i.batchId().equals(r.getString(3))&&i.batchIndex()==r.getInt(4)&&i.merchantId().equals(r.getString(5))&&i.operation().equals(r.getString(6))&&i.mode().equals(r.getString(7))&&i.policyVersion().equals(r.getString(8))&&i.protocolFingerprint().equals(r.getString(9))&&i.proofHash().equals(r.getString(10))&&i.planHash().equals(r.getString(11))&&i.operatorId().equals(r.getString(16))&&i.authorizationHash().equals(r.getString(17))&&i.preparedAt()==epoch(r,18)&&a.completedAt()==epoch(r,19));
                for(Before b:i.targets())c.parent(b.key());return v;
            },arguments);c.check();
            all.addAll(page);if(all.size()>20000)throw OpeningCoveragePolicy.error("COV_VALIDATION_LIMIT");
            if(page.size()<100)break;Input last=page.get(page.size()-1).input();env=last.environmentId();id=last.commandId();
        }
        return all;
    }
    private SourceRow source(OpeningCoverageDiagnosticOwner.Context c,KeyJson key){
        var values=jdbc.query("SELECT revision,updated_at FROM opening_source_revision WHERE merchant_id=? AND scope_type=? AND scope_id=? AND domain=?",(r,n)->new SourceRow(r.getString(1),epoch(r,2)),c.tenant,key.scopeType(),number(key.scopeId()),key.domain());c.check();require(values.size()<=1);SourceRow s=values.isEmpty()?null:values.get(0);validateSource(s);return s;
    }
    private static long epoch(ResultSet r,int n)throws SQLException {LocalDateTime at=r.getObject(n,LocalDateTime.class);require(at!=null);return OpeningProfileStore.epoch(at);}
}
