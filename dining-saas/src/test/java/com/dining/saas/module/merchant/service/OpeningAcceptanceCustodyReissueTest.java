package com.dining.saas.module.merchant.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;
import static com.dining.saas.module.merchant.service.OpeningProfileCustodyEvidence.*;

/** §5.2/§3⑨ reissue custody branch (AD-02): a pure-verification reissue session over the existing origin. */
class OpeningAcceptanceCustodyReissueTest {
    static final String DB=OpeningAcceptanceCustodyOriginTest.DB;
    static String hex(long value){return OpeningAcceptanceCustodyOriginTest.hex(value);}
    static String hex(String value){return OpeningAcceptanceCustodyOriginTest.hex(value);}
    static final String SESSION2="77889900-1234-1234-1234-123456789abc";
    static final String REISSUE_COLLECTOR="SYNTHETIC_REISSUE_COLLECTOR\n";
    final OpeningAcceptanceCustodyOriginTest outer=new OpeningAcceptanceCustodyOriginTest();
    final OpeningAcceptanceCustodyOriginTest.Custody custody=outer.new Custody();
    @TempDir Path temporary;
    Body body;ArtifactRef reissueCustodyRef;
    String collectorSha;long originCompleted;

    private String prefix(){return "custody/"+SESSION2+"/";}
    private ArtifactRef put2(String path,String text)throws Exception{return custody.fixture.put(path,text,"CUSTODY");}
    private ArtifactRef event2(String path,String label,String db,String sql,String out,long start)throws Exception{
        return put2(path,encode(new OpeningLocalOwnedOrigin.Event(label,start,start+1,db,sql,0,out,"")));}

    @BeforeEach void prepare()throws Exception{
        custody.temporary=temporary;custody.prepare();
        originCompleted=custody.origin.result.completedAt();
        var collector=put2(ACCEPTANCE_REISSUE_COORDINATOR,REISSUE_COLLECTOR);collectorSha=collector.sha256();
        // §5.2 reissue reuses the same-bytes JAR and build untouched; only the verification coordinator slot,
        // the package body hash chain and the approval refs re-pin onto the reissue collector.
        custody.rewriteVerification(collectorSha);
        // rewriteVerification rewrites the approval from the stale pre-prepare record — re-apply the
        // prepare-time patches on the rewritten file (origin binding + maintenance host), as prepare does.
        var n=(ObjectNode)JSON.valueToTree(exact(Files.readString(custody.root.resolve(ACCEPTANCE_APPROVAL)),Approval.class));
        n.put("originManifestHash",custody.originApproval.manifestHash());
        n.set("localHost",JSON.valueToTree(custody.host));
        custody.fixture.put(ACCEPTANCE_APPROVAL,encode(n),"AUTHORIZATION");
    }
    /** Reissue snapshot: full rows for the four seed tables, one count+aggregate line for the other 93. */
    private ArtifactRef reissueSnapshot(String label,long start,String aggregateFault)throws Exception{
        var refs=new ArrayList<ArtifactRef>();long next=start;
        refs.add(event2(label+"/columns.json","all-columns",DB,OpeningAcceptanceCustodyOriginTest.COLUMNS_SQL,
                OpeningAcceptanceCustodyOriginTest.columnsOut(OpeningAcceptanceCustodyOriginTest.TABLES),next));next+=2;
        for(String table:OpeningAcceptanceCustodyOriginTest.TABLES){
            refs.add(event2(label+"/schema-"+table+".json","schema-"+table,DB,"SHOW CREATE TABLE `"+table+"`",
                    OpeningAcceptanceCustodyOriginTest.schema(table)+"\n",next));next+=2;
            if(ACCEPTANCE_SEED_TABLES.contains(table)){
                refs.add(event2(label+"/rows-"+table+".json","rows-"+table,DB,
                        "SELECT JSON_ARRAY("+String.join(",",OpeningAcceptanceCustodyOriginTest.columns(table).stream().map(c->"HEX(`"+c+"`)").toList())+") FROM `"+table+"`",
                        OpeningAcceptanceCustodyOriginTest.rowsOut(table,true,null),next));next+=2;
            }else{
                var line=aggregateFault!=null&&table.equals("shop_opening_evidence")?"9|777\n":"7|4021\n";
                refs.add(event2(label+"/rows-"+table+".json","rows-"+table,DB,
                        aggregateSql(table,OpeningAcceptanceCustodyOriginTest.columns(table)),line,next));next+=2;
            }
        }
        for(String name:new java.util.TreeSet<>(EMPTY_METADATA.keySet()))
            refs.add(event2(label+"/"+name+".json",name,DB,EMPTY_METADATA.get(name),"",next++));
        refs.add(event2(label+"/scheduler.json","scheduler",null,"SELECT @@event_scheduler","OFF\n",next));next+=1;
        return put2(prefix()+label+"/snapshot.json",encode(new Snapshot(1,ACCEPTANCE_REISSUE_SNAPSHOT,custody.originTarget,start,next,refs)));
    }
    private void buildReissueFixture(String seedFault,boolean afterAggregateFault)throws Exception{
        var before=reissueSnapshot("before",700,null);
        var seedOut=seedFault==null?acceptanceReissueSeedExpectation()
                :acceptanceReissueSeedExpectation().replace("merchant|"+hex(ACCEPTANCE_MERCHANT)+"|"+hex("OWNED_ACCEPTANCE901")+"|",
                        "merchant|"+hex(ACCEPTANCE_MERCHANT)+"|"+hex("OWNED_ACCEPTANCE901")+"|"+hex("Drifted name")+"|");
        var seed=event2(prefix()+"seed-verification.json","acceptance-reissue-seed-verification",DB,ACCEPTANCE_REISSUE_SEED_SQL,seedOut,1100);
        var after=reissueSnapshot("after",1300,afterAggregateFault?"drift":null);
        var last=reissueSnapshot("final",2100,null);
        String credential="a".repeat(48);put2(ACCEPTANCE_CREDENTIAL,credential);
        var execution=put2(prefix()+"account-execution.json",encode(new AccountExecution(1,ACCEPTANCE_REISSUE_EXECUTION,
                List.of("/opt/homebrew/Cellar/mysql/9.3.0/bin/mysql","--no-defaults","--socket="+ACCEPTANCE_ROOT+"/mysql.sock","-uroot","-N","-B","--raw","--binary-mode"),
                hash(ACCEPTANCE_ACCOUNT_TEMPLATE),hash(credential),hash(ACCEPTANCE_REISSUE_ACCOUNT_SQL),1900,1950,0,hash("x\n"),hash(""))));
        var account=put2(prefix()+"account.json",encode(new AccountPreparation(1,ACCEPTANCE_REISSUE_PREPARATION,hash(ACCEPTANCE_ACCOUNT_TEMPLATE),
                hash(ACCEPTANCE_REISSUE_ACCOUNT_SQL),1900,1950,0,execution,custody.inventory("before-account",1800,true,null),
                custody.inventory("after-account",2000,true,null))));
        var connections=event2(prefix()+"connections.json","all-connections",null,PROCESS_SQL,"",2530);
        var transactions=event2(prefix()+"transactions.json","all-transactions",null,TRANSACTIONS_SQL,"",2532);
        var coordinatorProcess=new OpeningLocalOwnedOrigin.ServerProcess("456","1",50,OpeningLocalLauncherIdentity.INTERPRETER.toString());
        var serverProcess=new OpeningLocalOwnedOrigin.ServerProcess(custody.host.serverPid(),"1",1,"/local/mysqld");
        var operating=put2(prefix()+"os-processes.json",encode(new OperatingSystem(1,ACCEPTANCE_OS,List.of("/bin/ps","-wwaxo","pid=,ppid=,comm="),2540,2550,0,
                "456 1 "+coordinatorProcess.executable()+"\n"+serverProcess.pid()+" 1 "+serverProcess.executable()+"\n",hash(""))));
        var processes=put2(prefix()+"processes.json",encode(new Processes(1,ACCEPTANCE_PROCESSES,2600,connections,transactions,operating,List.of(coordinatorProcess,serverProcess),List.of())));
        body=new Body(1,ACCEPTANCE_REISSUE_BODY,ACCEPTANCE_CYCLE,custody.originApproval.manifestHash(),
                custody.approvalTarget,custody.host,collectorSha,SESSION2,coordinatorProcess,new LockIdentity("1","2","1","3",198),
                120,originCompleted,2700,before,seed,after,account,last,processes);
        reissueCustodyRef=put2(prefix()+"custody.json",encode(body));
    }
    /** Patch the rewritten approval file (never the stale fixture record), mirroring the real reissue builder. */
    private void approveReissue()throws Exception{
        var a=(ObjectNode)JSON.valueToTree(exact(Files.readString(custody.root.resolve(ACCEPTANCE_APPROVAL)),Approval.class));
        a.put("coordinatorHash",collectorSha);
        a.set("custodyEvidence",JSON.valueToTree(reissueCustodyRef));
        custody.fixture.put(ACCEPTANCE_APPROVAL,encode(a),"AUTHORIZATION");
        custody.approved=custody.fixture.readAcceptanceFixture();
    }
    private VerifiedProfileCustody readFixture()throws Exception{
        var m=OpeningProfileCustodyEvidence.class.getDeclaredMethod("readAt",VerifiedProfilePackage.class,OpeningLocalOwnedOrigin.class,long.class);m.setAccessible(true);
        try{return (VerifiedProfileCustody)m.invoke(null,custody.approved,custody.origin,3500L);}
        catch(java.lang.reflect.InvocationTargetException e){if(e.getCause() instanceof RuntimeException r)throw r;throw e;}
    }

    @Test void reissueCustodyLoadsAgainstTheExistingOriginWithZeroMutationShape()throws Exception{
        buildReissueFixture(null,false);approveReissue();
        var verified=readFixture();
        assertEquals(ACCEPTANCE_REISSUE_BODY,verified.body.evidenceType());
        assertEquals(ACCEPTANCE_CYCLE,verified.body.cycleId());assertTrue(verified.unchanged());
        assertEquals(originCompleted,verified.body.intervalStart());
    }
    @Test void firstIssueBodyTypeInsideReissueSessionIsRejected()throws Exception{
        buildReissueFixture(null,false);
        body=new Body(1,ACCEPTANCE_BODY,body.cycleId(),body.originManifestHash(),body.target(),body.localHost(),body.coordinatorHash(),
                body.maintenanceSessionId(),body.coordinatorProcess(),body.lock(),body.acquiredAt(),body.intervalStart(),body.intervalEnd(),
                body.beforeSeed(),body.seedEvent(),body.afterSeed(),body.accountPreparation(),body.finalSnapshot(),body.processInventory());
        put2(prefix()+"custody.json",encode(body));
        approveReissue();
        assertThrows(RuntimeException.class,this::readFixture);
    }
    @Test void driftedSeedRowLiteralIsRejected()throws Exception{
        buildReissueFixture("drift",false);approveReissue();
        assertThrows(RuntimeException.class,this::readFixture);
    }
    @Test void nonSeedTableWindowMutationIsRejected()throws Exception{
        buildReissueFixture(null,true);approveReissue();
        assertThrows(RuntimeException.class,this::readFixture);
    }
    @Test void profileShapedApprovalCannotDispatchTheReissueBranch()throws Exception{
        buildReissueFixture(null,false);approveReissue();
        var patched=(ObjectNode)JSON.valueToTree(custody.approved.approval);
        patched.put("evidenceType","PROFILE_ROOT_APPROVAL_V1");patched.put("cycleId","DEV-SAAS-20261108-01");
        var field=VerifiedProfilePackage.class.getDeclaredField("approval");field.setAccessible(true);
        field.set(custody.approved,JSON.treeToValue(patched,Approval.class));
        assertThrows(RuntimeException.class,this::readFixture);
    }
}
