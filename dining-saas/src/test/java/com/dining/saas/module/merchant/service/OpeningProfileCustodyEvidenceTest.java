package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;
import static com.dining.saas.module.merchant.service.OpeningProfileCustodyEvidence.*;

/** SYNTHETIC_TEST_ONLY: private origin construction and non-executable package; no real custody is granted. */
class OpeningProfileCustodyEvidenceTest {
    @TempDir Path temporary;OpeningProfilePackageEvidenceTest fixture;VerifiedProfilePackage approved;
    OpeningLocalOwnedOrigin origin;Body body;AccountPreparation account;
    static final String SESSION="12345678-1234-1234-1234-123456789abc";
    final String prefix="custody/"+SESSION+"/";
    final SortedSet<String> tables=new TreeSet<>();
    OpeningCoverageDiagnosticOwner.Target originTarget;LocalHost host;
    ArtifactRef put(String path,Object value)throws Exception{return fixture.put(path,encode(value),"CUSTODY");}
    ArtifactRef event(String path,String label,String db,String sql,String out,long start)throws Exception{
        return put(prefix+path,new OpeningLocalOwnedOrigin.Event(label,start,start+1,db,sql,0,out,""));
    }
    @BeforeEach void prepare()throws Exception{
        fixture=new OpeningProfilePackageEvidenceTest();fixture.temporary=temporary;fixture.fixture();
        tables.addAll(List.of("merchant","shop","admin_user"));for(int i=0;i<89;i++)tables.add("t"+String.format(Locale.ROOT,"%02d",i));
        var a=fixture.approval;var t=a.target();originTarget=new OpeningCoverageDiagnosticOwner.Target(t.serverUuid(),t.port(),t.socket(),t.dataDirectory(),DATABASE,"root@localhost");
        host=new LocalHost(a.localHost().hostRecordId(),a.ownerUid(),a.localHost().cycleRoot(),a.localHost().serverPid(),1);
        var coordinator=fixture.put(COORDINATOR,"SYNTHETIC_TEST_ONLY\n","CUSTODY");var originFiles=new LinkedHashMap<String,OpeningLocalBootstrapFiles.ReadFile>();
        var batch=fixture.verification.batches().get(0);var testInputs=new TreeMap<>(inputManifest(Files.readString(temporary.resolve(batch.sourceInputs().relativePath()))));
        testInputs.put("dining-saas/scripts/opening-profile-coordinator.py",coordinator.sha256());
        fixture.updateVerification(new Verification(1,"PROFILE_VERIFICATION_V1",CYCLE,List.of(fixture.rewriteTestInputs(batch,testInputs,"PACKAGE"))));
        fixture.approval=exact(Files.readString(temporary.resolve(APPROVAL)),Approval.class);a=fixture.approval;
        var states=new TreeMap<String,OpeningLocalOwnedOrigin.TableState>();
        for(String table:tables){states.put(table,new OpeningLocalOwnedOrigin.TableState(table.equals("merchant")?1:0,hash(initialRows(table).stripTrailing())));
            var ref=put("synthetic-origin/schema/"+table+".json",new OpeningLocalOwnedOrigin.Schema(table,schema(table)));
            originFiles.put("schema/"+table+".json",OpeningLocalBootstrapFiles.read(temporary.toRealPath(),ref,a.ownerUid()));}
        var col=event("origin-columns.json","all-columns",DATABASE,COLUMNS,columns(),120);
        originFiles.put("events/0001.json",OpeningLocalBootstrapFiles.read(temporary.toRealPath(),col,a.ownerUid()));
        var oa=new OpeningLocalOwnedOrigin.Approval(1,DATABASE,SESSION,a.originManifestHash(),coordinator.sha256(),"a".repeat(64),"b".repeat(64),"c".repeat(64),92,1,200);
        var om=new OpeningLocalOwnedOrigin.Manifest(1,originTarget,coordinator.sha256(),"a".repeat(64),"b".repeat(64),Map.of());
        var server=new OpeningLocalOwnedOrigin.ServerProcess(host.serverPid(),"1",1,"/local/mysqld");
        var oi=new OpeningLocalOwnedOrigin.Intent(1,"OWNED_NEW_DATABASE_INTENT",CYCLE,SESSION,originTarget,a.ownerUid(),server,110,coordinator.sha256(),"b".repeat(64),"c".repeat(64),"D-SAAS-DEV-001");
        var result=new OpeningLocalOwnedOrigin.Result(1,"OWNED_NEW_DATABASE_RESULT",CYCLE,SESSION,originTarget,110,200,92,1,List.of(),"SYNTHETIC_TEST_ONLY");
        var constructor=OpeningLocalOwnedOrigin.class.getDeclaredConstructor(OpeningLocalOwnedOrigin.Approval.class,OpeningLocalOwnedOrigin.Manifest.class,OpeningLocalOwnedOrigin.Intent.class,OpeningLocalOwnedOrigin.Result.class,Map.class,Map.class);
        constructor.setAccessible(true);origin=constructor.newInstance(oa,om,oi,result,states,originFiles);
        var before=snapshot("before",300,false);var after=snapshot("after",1000,true);var last=snapshot("final",2000,true);
        var seed=event("seed.json","profile-seed",DATABASE,SEED_SQL,"",900);
        String credential="a".repeat(48);fixture.put("private/profile-owned005-password",credential,"CUSTODY");
        String inputHash=hash(ACCOUNT_TEMPLATE.replace("<private-generated-password>","'"+credential+"'"));
        var execution=put(prefix+"account-execution.json",new AccountExecution(1,"PROFILE_ACCOUNT_EXECUTION_V1",List.of("/opt/homebrew/Cellar/mysql/9.3.0/bin/mysql","--no-defaults","--socket="+CYCLE_ROOT+"/mysql.sock","-uroot","-N","-B","--raw","--binary-mode"),hash(ACCOUNT_TEMPLATE),hash(credential),inputHash,1700,1750,0,hash(""),hash("")));
        account=new AccountPreparation(1,"PROFILE_ACCOUNT_PREPARATION_V1",hash(ACCOUNT_TEMPLATE),inputHash,1700,1750,0,execution,inventory("before-account",1600,false),inventory("after-account",1800,true));
        var connections=event("connections.json","all-connections",null,PROCESS_SQL,"",2600);
        var transactions=event("transactions.json","all-transactions",null,TRANSACTIONS_SQL,"",2602);
        var process=new OpeningLocalOwnedOrigin.ServerProcess("456","1",50,OpeningLocalLauncherIdentity.INTERPRETER.toString());
        var operating=put(prefix+"os-processes.json",new OperatingSystem(1,"PROFILE_OS_PROCESSES_V1",List.of("/bin/ps","-wwaxo","pid=,ppid=,comm="),2610,2620,0,"456 1 "+process.executable()+"\n"+server.pid()+" 1 "+server.executable()+"\n",hash("")));
        var processes=put(prefix+"processes.json",new Processes(1,"PROFILE_PROCESS_INVENTORY_V1",2650,connections,transactions,operating,List.of(process,server),List.of()));
        body=new Body(1,"OWNED_PROFILE_CUSTODY_V1",CYCLE,a.originManifestHash(),t,host,coordinator.sha256(),SESSION,process,
                new LockIdentity("1","2","1","3",198),100,200,2700,before,seed,after,put(prefix+"account.json",account),last,processes);
        var changed=(ObjectNode)JSON.valueToTree(a);changed.set("localHost",JSON.valueToTree(host));changed.put("coordinatorHash",coordinator.sha256());
        changed.set("custodyEvidence",JSON.valueToTree(put(prefix+"custody.json",body)));fixture.put(APPROVAL,encode(changed),"AUTHORIZATION");approved=fixture.readFixture();
    }
    String schema(String table){return table+"\tCREATE TABLE `"+table+"` (`id` bigint)";}
    List<String> names(String table){return switch(table){
        case "merchant"->List.of("id","merchant_no","name","status");
        case "shop"->List.of("id","merchant_id","name","status","business_status");
        case "admin_user"->List.of("id","merchant_id","username","password_hash","is_super","status","scope_mode","token_version","authorization_version");
        default->List.of("id");};}
    String hex(long value){return Long.toHexString(value).toUpperCase(Locale.ROOT);}
    String hex(String value){return HexFormat.of().withUpperCase().formatHex(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    String initialRows(String table){return table.equals("merchant")?encode(List.of(hex(1),hex("M00000001"),hex("original merchant"),hex(1)))+"\n":"";}
    String seededRow(String table){return switch(table){
        case "merchant"->encode(List.of(hex(MERCHANT),hex("OWNED_PROFILE005"),hex("Profile local verification"),hex(1)))+"\n";
        case "shop"->encode(List.of(hex(SHOP),hex(MERCHANT),hex("Profile local shop"),hex(1),hex(0)))+"\n";
        case "admin_user"->encode(List.of(hex(ADMIN),hex(MERCHANT),hex("profile-local"),hex("launch-only-no-password"),hex(1),hex(1),hex("ALL"),hex(0),hex(0)))+"\n";
        default->"";};}
    String columns(){var out=new StringBuilder();for(String table:tables)for(String column:names(table))out.append(table).append("\t").append(column).append("\n");return out.toString();}
    ArtifactRef snapshot(String label,long start,boolean seeded)throws Exception{
        var refs=new ArrayList<ArtifactRef>();long next=start;
        refs.add(event(label+"/columns.json","all-columns",DATABASE,COLUMNS,columns(),next));next+=2;
        for(String table:tables){refs.add(event(label+"/schema-"+table+".json","schema-"+table,DATABASE,"SHOW CREATE TABLE `"+table+"`",schema(table)+"\n",next));next+=2;
            String rows=initialRows(table)+(seeded?seededRow(table):"");
            refs.add(event(label+"/rows-"+table+".json","rows-"+table,DATABASE,"SELECT JSON_ARRAY("+String.join(",",names(table).stream().map(c->"HEX(`"+c+"`)").toList())+") FROM `"+table+"`",rows,next));next+=2;}
        for(String name:new TreeSet<>(EMPTY_METADATA.keySet())){refs.add(event(label+"/"+name+".json",name,DATABASE,EMPTY_METADATA.get(name),"",next));next+=2;}
        refs.add(event(label+"/scheduler.json","scheduler",null,"SELECT @@event_scheduler","OFF\n",next));next+=2;
        return put(prefix+label+"/snapshot.json",new Snapshot(1,"PROFILE_DATABASE_SNAPSHOT_V1",originTarget,start,next,refs));
    }
    ArtifactRef inventory(String label,long start,boolean after)throws Exception{
        var queries=new TreeMap<String,ArtifactRef>();
        for(var entry:INVENTORY.entrySet()){
            var rows=new ArrayList<List<String>>();
            if(entry.getKey().equals("users"))rows.add(List.of("root","localhost","caching_sha2_password","N","N"));
            if(entry.getKey().equals("global"))rows.add(List.of("'root'@'localhost'","UPDATE","YES"));
            if(after)switch(entry.getKey()){
                case "users"->rows.add(List.of(ACCOUNT,HOST,"caching_sha2_password","N","N"));
                case "global"->rows.add(List.of(GRANTEE,"USAGE","NO"));case "schema"->{for(String privilege:List.of("SELECT","LOCK TABLES"))rows.add(List.of(GRANTEE,GRANT_DATABASE,privilege,"NO"));}
                case "table"->{for(String table:List.of("opening_request","shop_opening_profile","opening_source_revision","admin_operation_log"))rows.add(List.of(GRANTEE,DATABASE,table,"INSERT","NO"));for(String table:List.of("shop_opening_profile","opening_source_revision"))rows.add(List.of(GRANTEE,DATABASE,table,"UPDATE","NO"));}
            }
            queries.put(entry.getKey(),event(label+"/"+entry.getKey()+".json",entry.getKey(),null,entry.getValue(),rows.stream().map(OpeningCoverageCodec::encode).reduce("",(x,y)->x+y+"\n"),start));
        }
        return put(prefix+label+"/inventory.json",new Inventory(1,"PROFILE_ACCOUNT_INVENTORY_V1",start,start+10,queries));
    }
    VerifiedProfileCustody readFixture()throws Exception{
        var m=OpeningProfileCustodyEvidence.class.getDeclaredMethod("readAt",VerifiedProfilePackage.class,OpeningLocalOwnedOrigin.class,long.class);m.setAccessible(true);
        try{return (VerifiedProfileCustody)m.invoke(null,approved,origin,3500L);}catch(java.lang.reflect.InvocationTargetException e){if(e.getCause() instanceof RuntimeException r)throw r;throw e;}
    }
    void approveBody(Object changed)throws Exception{
        var ref=put(prefix+"custody.json",changed);var a=(ObjectNode)JSON.valueToTree(approved.approval);a.set("custodyEvidence",JSON.valueToTree(ref));fixture.put(APPROVAL,encode(a),"AUTHORIZATION");approved=fixture.readFixture();
    }
    @Test void completeSyntheticChainDoesNotManufactureSessionAndFreezesAllInputs()throws Exception{
        var verified=readFixture();assertEquals(body,verified.body);assertTrue(verified.unchanged());
        fixture.put(COORDINATOR,"changed","CUSTODY");assertFalse(verified.unchanged());assertThrows(BizException.class,this::readFixture);
    }
    @ParameterizedTest @ValueSource(strings={"origin","account","coordinator","fd","gap","future","session","target","unknown"})
    void rejectsDifferentOriginScopeProcessOrUncoveredIntervals(String fault)throws Exception{
        var b=(ObjectNode)JSON.valueToTree(body);switch(fault){
            case "origin"->b.put("originManifestHash","f".repeat(64));case "account"->((ObjectNode)b.get("target")).put("account","root@localhost");
            case "coordinator"->b.put("coordinatorHash","f".repeat(64));case "fd"->((ObjectNode)b.get("lock")).put("descriptor",197);
            case "gap"->b.put("acquiredAt",111);case "future"->b.put("intervalEnd",3001);case "session"->b.put("maintenanceSessionId","12345678-1234-1234-1234-123456789abd");
            case "target"->((ObjectNode)b.get("target")).put("database","other");default->b.put("continuityApproved",true);
        }
        approveBody(b);assertThrows(BizException.class,this::readFixture);
    }
    @Test void processInventoryCannotHideRootWithAnotherOrNoDefaultDatabase()throws Exception{
        for(String db:List.of("","other")){
            var processes=exact(Files.readString(temporary.resolve(body.processInventory().relativePath())),Processes.class);
            var connection=event("changed-connections.json","all-connections",null,PROCESS_SQL,encode(List.of("333","root","localhost",db,"Sleep"))+"\n",2600);
            var changed=new Processes(1,"PROFILE_PROCESS_INVENTORY_V1",2650,connection,processes.transactions(),processes.operatingSystem(),processes.relevantProcesses(),processes.otherProcesses());
            var b=(ObjectNode)JSON.valueToTree(body);b.set("processInventory",JSON.valueToTree(put(prefix+"changed-processes.json",changed)));approveBody(b);
            assertThrows(BizException.class,this::readFixture);
        }
    }
    @Test void unchangedRowsCannotReplaceMissingOperationEvidence()throws Exception{
        var b=(ObjectNode)JSON.valueToTree(body);b.set("seedEvent",JSON.valueToTree(event("empty-operation.json","profile-seed",DATABASE,"SELECT 1","",900)));approveBody(b);assertThrows(BizException.class,this::readFixture);
    }
    @Test void accountPreparationCannotReuseOrImportAnExistingAccount()throws Exception{
        var changed=new AccountPreparation(1,"PROFILE_ACCOUNT_PREPARATION_V1",hash(ACCOUNT_TEMPLATE),account.actualInputHash(),1700,1750,0,account.execution(),inventory("existing-account",1600,true),account.afterInventory());
        var b=(ObjectNode)JSON.valueToTree(body);b.set("accountPreparation",JSON.valueToTree(put(prefix+"changed-account.json",changed)));approveBody(b);assertThrows(BizException.class,this::readFixture);
    }
    @ParameterizedTest @ValueSource(strings={"missing-lock","global-lock","parent-update","unescaped-schema","wildcard-schema","grant-option"})
    void accountInventoryRejectsMissingLockOrBroaderPrivileges(String fault)throws Exception{
        assertNotNull(readFixture());
        var inventory=exact(Files.readString(temporary.resolve(account.afterInventory().relativePath())),Inventory.class);
        var refs=new TreeMap<>(inventory.queries());
        String label=fault.equals("global-lock")?"global":fault.equals("parent-update")?"table":"schema";
        var original=exact(Files.readString(temporary.resolve(refs.get(label).relativePath())),OpeningLocalOwnedOrigin.Event.class);
        var rows=new ArrayList<String>(original.stdout().lines().toList());
        String lock=encode(List.of(GRANTEE,GRANT_DATABASE,"LOCK TABLES","NO"));
        switch(fault){
            case "missing-lock"->assertTrue(rows.remove(lock));
            case "global-lock"->rows.add(encode(List.of(GRANTEE,"LOCK TABLES","NO")));
            case "parent-update"->rows.add(encode(List.of(GRANTEE,DATABASE,"merchant","UPDATE","NO")));
            default->{
                assertTrue(rows.remove(lock));
                rows.add(encode(List.of(GRANTEE,fault.equals("unescaped-schema")?DATABASE:fault.equals("wildcard-schema")?"%":GRANT_DATABASE,
                        "LOCK TABLES",fault.equals("grant-option")?"YES":"NO")));
            }
        }
        refs.put(label,event("changed-privileges.json",label,null,INVENTORY.get(label),String.join("\n",rows)+"\n",original.startedAt()));
        var after=put(prefix+"changed-inventory.json",new Inventory(inventory.version(),inventory.evidenceType(),inventory.startedAt(),inventory.completedAt(),refs));
        var changed=new AccountPreparation(account.version(),account.evidenceType(),account.templateHash(),account.actualInputHash(),account.startedAt(),
                account.completedAt(),account.exitCode(),account.execution(),account.beforeInventory(),after);
        var b=(ObjectNode)JSON.valueToTree(body);b.set("accountPreparation",JSON.valueToTree(put(prefix+"changed-account.json",changed)));approveBody(b);
        assertThrows(BizException.class,this::readFixture);
    }
    @Test void productionOriginCannotBeChosenByCaller(){
        for(var method:OpeningProfileCustodyEvidence.class.getDeclaredMethods())if(method.getName().equals("readAt"))assertTrue(java.lang.reflect.Modifier.isPrivate(method.getModifiers()));
        assertThrows(BizException.class,()->OpeningProfileCustodyEvidence.read(approved,3500));
    }
    @Test void claimedSuccessfulAccountHashMustMatchActualExecutionAndPrivateInput()throws Exception{
        var altered=new AccountPreparation(1,"PROFILE_ACCOUNT_PREPARATION_V1",hash(ACCOUNT_TEMPLATE),"f".repeat(64),1700,1750,0,account.execution(),account.beforeInventory(),account.afterInventory());
        var b=(ObjectNode)JSON.valueToTree(body);b.set("accountPreparation",JSON.valueToTree(put(prefix+"changed-account.json",altered)));approveBody(b);assertThrows(BizException.class,this::readFixture);
    }
    @Test void consistentAccountSummariesCannotReplaceActualTemplateAndCredentialHash()throws Exception{
        var execution=exact(Files.readString(temporary.resolve(account.execution().relativePath())),AccountExecution.class);
        var changed=new AccountExecution(execution.version(),execution.evidenceType(),execution.command(),execution.templateHash(),execution.credentialHash(),"f".repeat(64),execution.startedAt(),execution.completedAt(),execution.exitCode(),execution.stdoutHash(),execution.stderrHash());
        var altered=new AccountPreparation(1,"PROFILE_ACCOUNT_PREPARATION_V1",hash(ACCOUNT_TEMPLATE),"f".repeat(64),1700,1750,0,put(prefix+"changed-execution.json",changed),account.beforeInventory(),account.afterInventory());
        var b=(ObjectNode)JSON.valueToTree(body);b.set("accountPreparation",JSON.valueToTree(put(prefix+"changed-account.json",altered)));approveBody(b);assertThrows(BizException.class,this::readFixture);
    }
    @Test void operatingSystemInventoryCannotOmitUnreviewedJavaProcessFromRelatedList()throws Exception{
        var p=exact(Files.readString(temporary.resolve(body.processInventory().relativePath())),Processes.class);
        var os=exact(Files.readString(temporary.resolve(p.operatingSystem().relativePath())),OperatingSystem.class);
        var added=new OperatingSystem(os.version(),os.evidenceType(),os.command(),os.startedAt(),os.completedAt(),os.exitCode(),os.stdout()+"789 1 /other/java\n",os.stderrHash());
        var ref=put(prefix+"changed-os.json",added);var processRef=put(prefix+"changed-processes.json",new Processes(p.version(),p.evidenceType(),p.capturedAt(),p.connections(),p.transactions(),ref,p.relevantProcesses(),p.otherProcesses()));
        var b=(ObjectNode)JSON.valueToTree(body);b.set("processInventory",JSON.valueToTree(processRef));approveBody(b);assertThrows(BizException.class,this::readFixture);
        var a=(ObjectNode)JSON.valueToTree(approved.approval);a.set("allowedOtherProcesses",JSON.valueToTree(Map.of("789","/other/java")));fixture.put(APPROVAL,encode(a),"AUTHORIZATION");approved=fixture.readFixture();
        assertThrows(BizException.class,this::readFixture);
        approveProcesses(p,added,List.of(new OpeningLocalOwnedOrigin.ServerProcess("789","1",50,"/other/java")));
        assertNotNull(readFixture());
    }
    void approveProcesses(Processes p,OperatingSystem os,List<OpeningLocalOwnedOrigin.ServerProcess> others)throws Exception{
        var ref=put(prefix+"changed-os.json",os);
        var changed=new Processes(p.version(),p.evidenceType(),p.capturedAt(),p.connections(),p.transactions(),ref,p.relevantProcesses(),others);
        var b=(ObjectNode)JSON.valueToTree(body);b.set("processInventory",JSON.valueToTree(put(prefix+"changed-processes.json",changed)));approveBody(b);
    }
    @ParameterizedTest @ValueSource(strings={"short","absolute","symlink"})
    void actualIdentityMatchesRawCommandWithoutRequiringAbsolutePsOutput(String form)throws Exception{
        var p=exact(Files.readString(temporary.resolve(body.processInventory().relativePath())),Processes.class);
        var os=exact(Files.readString(temporary.resolve(p.operatingSystem().relativePath())),OperatingSystem.class);
        Path binary=Files.createDirectories(temporary.resolve("runtime")).resolve("java");Files.writeString(binary,"synthetic executable identity");
        String actual=binary.toRealPath().toString(),observed=actual;
        if(form.equals("short"))observed="java";
        if(form.equals("symlink"))observed=Files.createSymbolicLink(temporary.resolve("java"),binary).toString();
        var changed=new OperatingSystem(os.version(),os.evidenceType(),os.command(),os.startedAt(),os.completedAt(),os.exitCode(),
                os.stdout().replace(body.coordinatorProcess().executable(),"Python").replace("/local/mysqld","mysqld")+"789 1 "+observed+"\n",os.stderrHash());
        var a=(ObjectNode)JSON.valueToTree(approved.approval);a.set("allowedOtherProcesses",JSON.valueToTree(Map.of("789",actual)));fixture.put(APPROVAL,encode(a),"AUTHORIZATION");approved=fixture.readFixture();
        approveProcesses(p,changed,List.of(new OpeningLocalOwnedOrigin.ServerProcess("789","1",50,actual)));
        assertNotNull(readFixture());
    }
    @ParameterizedTest @ValueSource(strings={"parent","start","path","missing","extra","duplicate","known","short-path","relative-path","unapproved"})
    void approvedPidStillRequiresExactCompleteObservedIdentity(String fault)throws Exception{
        var p=exact(Files.readString(temporary.resolve(body.processInventory().relativePath())),Processes.class);
        var os=exact(Files.readString(temporary.resolve(p.operatingSystem().relativePath())),OperatingSystem.class);
        var actual=new OpeningLocalOwnedOrigin.ServerProcess("789","1",50,"/other/java");
        String raw="java";var others=new ArrayList<>(List.of(actual));
        switch(fault){
            case "parent"->others.set(0,new OpeningLocalOwnedOrigin.ServerProcess("789","2",50,"/other/java"));
            case "start"->others.set(0,new OpeningLocalOwnedOrigin.ServerProcess("789","1",os.startedAt()+1,"/other/java"));
            case "path"->others.set(0,new OpeningLocalOwnedOrigin.ServerProcess("789","1",50,"/different/java"));
            case "missing"->others.clear();
            case "extra"->others.add(new OpeningLocalOwnedOrigin.ServerProcess("790","1",50,"/other/java"));
            case "duplicate"->others.add(actual);
            case "known"->others.add(body.coordinatorProcess());
            case "short-path"->raw="python";
            case "relative-path"->raw="bin/java";
        }
        var a=(ObjectNode)JSON.valueToTree(approved.approval);
        if(!fault.equals("unapproved"))a.set("allowedOtherProcesses",JSON.valueToTree(Map.of("789",actual.executable())));
        fixture.put(APPROVAL,encode(a),"AUTHORIZATION");approved=fixture.readFixture();
        var changed=new OperatingSystem(os.version(),os.evidenceType(),os.command(),os.startedAt(),os.completedAt(),os.exitCode(),os.stdout()+"789 1 "+raw+"\n",os.stderrHash());
        approveProcesses(p,changed,others);assertThrows(BizException.class,this::readFixture);
    }
    @Test void absoluteAliasMustResolveToTheActualExecutable()throws Exception{
        Path one=Files.writeString(temporary.resolve("one"),"one"),two=Files.writeString(temporary.resolve("two"),"two");
        Path alias=Files.createSymbolicLink(temporary.resolve("java"),one);
        assertDoesNotThrow(()->processCommand(one.toRealPath().toString(),alias.toString()));
        assertThrows(BizException.class,()->processCommand(two.toRealPath().toString(),alias.toString()));
        assertThrows(BizException.class,()->processCommand(one.toRealPath().toString(),temporary.resolve("missing/java").toString()));
    }
    @ParameterizedTest @ValueSource(strings={"old-connections","old-transactions","unknown-process","wrong-server-path"})
    void currentSummaryCannotAdoptOldCollectionOrUnexplainedProcess(String fault)throws Exception{
        var p=exact(Files.readString(temporary.resolve(body.processInventory().relativePath())),Processes.class);
        var connections=p.connections();var transactions=p.transactions();var processes=new ArrayList<>(p.relevantProcesses());
        switch(fault){
            case "old-connections"->connections=event("stale-connections.json","all-connections",null,PROCESS_SQL,"",100);
            case "old-transactions"->transactions=event("stale-transactions.json","all-transactions",null,TRANSACTIONS_SQL,"",100);
            case "unknown-process"->processes.add(new OpeningLocalOwnedOrigin.ServerProcess("789","1",50,"/other/java"));
            default->{var server=processes.get(1);processes.set(1,new OpeningLocalOwnedOrigin.ServerProcess(server.pid(),server.parentPid(),server.startedAt(),"/other/mysqld"));}
        }
        var b=(ObjectNode)JSON.valueToTree(body);b.set("processInventory",JSON.valueToTree(put(prefix+"changed-processes.json",new Processes(1,"PROFILE_PROCESS_INVENTORY_V1",p.capturedAt(),connections,transactions,p.operatingSystem(),processes,p.otherProcesses()))));approveBody(b);assertThrows(BizException.class,this::readFixture);
    }
    ArtifactRef changedSnapshot(ArtifactRef original,String table,String replacement,String label)throws Exception{
        var s=exact(Files.readString(temporary.resolve(original.relativePath())),Snapshot.class);var refs=new ArrayList<>(s.events());
        for(int i=0;i<refs.size();i++){
            var e=exact(Files.readString(temporary.resolve(refs.get(i).relativePath())),OpeningLocalOwnedOrigin.Event.class);
            if(e.label().equals("rows-"+table))refs.set(i,event(label+".json",e.label(),e.database(),e.sql(),replacement,e.startedAt()));
        }
        return put(prefix+label+"-snapshot.json",new Snapshot(s.version(),s.evidenceType(),s.target(),s.startedAt(),s.completedAt(),refs));
    }
    @ParameterizedTest @ValueSource(strings={"foreign-id","foreign-parent","changed-original"})
    void seedMustPreserveOriginalMerchantAndInsertTheExactRelatedRecords(String fault)throws Exception{
        String table=fault.equals("foreign-parent")?"shop":"merchant";
        String rows=initialRows(table)+seededRow(table);
        if(fault.equals("foreign-id"))rows=rows.replace(hex(MERCHANT),hex(MERCHANT+99));
        else if(fault.equals("foreign-parent"))rows=rows.replace(hex(MERCHANT),hex(MERCHANT+99));
        else rows=rows.replace(hex("original merchant"),hex("altered merchant"));
        var b=(ObjectNode)JSON.valueToTree(body);b.set("afterSeed",JSON.valueToTree(changedSnapshot(body.afterSeed(),table,rows,"changed-after")));
        b.set("finalSnapshot",JSON.valueToTree(changedSnapshot(body.finalSnapshot(),table,rows,"changed-final")));approveBody(b);assertThrows(BizException.class,this::readFixture);
    }
}
