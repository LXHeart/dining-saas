package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;
import static com.dining.saas.module.merchant.service.OpeningProfileCustodyEvidence.*;

/** SYNTHETIC_TEST_ONLY env-trust-20261119 §3⑧⑨ acceptance origin and custody verification.
 * All materials live in a private temporary control root; no lane, lease, database or real custody. */
class OpeningAcceptanceCustodyOriginTest {
    static final String DB=ACCEPTANCE_DATABASE,SESSION="12345678-1234-1234-1234-123456789abc",ORIGIN_ID="a9010000-0000-4000-8000-000000009011";
    @org.junit.jupiter.api.io.TempDir Path outerTemporary;

    /** The shipped resource pins the §2 acceptance origin constants; the PROFILE resource stays untouched. */
    @Test void shippedAcceptanceOriginResourceKeepsFrozenConstantsAndProfileStaysUntouched()throws Exception{
        var acceptance=OpeningLocalOwnedOrigin.approvedAcceptance();
        assertEquals(1,acceptance.version());assertEquals(DB,acceptance.database());assertEquals(97,acceptance.tableCount());
        uuid(acceptance.originId());for(String h:List.of(acceptance.manifestHash(),acceptance.collectorHash(),acceptance.processProbeHash(),acceptance.sourceDdlHash(),acceptance.appliedDdlHash()))sha(h);
        timestamp(acceptance.completedAt());assertTrue(acceptance.rowCount()>=0);
        var profile=OpeningLocalOwnedOrigin.approved();
        assertEquals("dining_saas_opening_owned005",profile.database());assertEquals(92,profile.tableCount());
        assertNotEquals(acceptance.manifestHash(),profile.manifestHash());assertNotEquals(acceptance.originId(),profile.originId());
        var root=outerTemporary.toRealPath();Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));
        var uid=uid(root);
        assertThrows(BizException.class,()->OpeningLocalOwnedOrigin.readAcceptance(root,profile.database(),uid,acceptance));
    }
    static final String PROBE_PATH="probe/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java";
    /** The origin collector IS the coordinator script: one frozen hash anchors both the origin and the custody. */
    static final String COORDINATOR_CONTENT="SYNTHETIC_TEST_ONLY\n";
    static final Set<String> NEVER_TABLES=Set.of("shop_rehearsal","shop_rehearsal_event","opening_coverage_environment","opening_source_coverage","opening_coverage_change");
    static final String COLUMNS_SQL="SELECT table_name,column_name FROM information_schema.columns WHERE table_schema=DATABASE() ORDER BY table_name,ordinal_position";
    /** 97 sorted tables: the DDL v4 full set including the five PROFILE-never tables, present and empty. */
    static final List<String> TABLES=List.of(
            "admin_operation_log",
            "admin_role",
            "admin_role_permission",
            "admin_shop_scope",
            "admin_user",
            "combo",
            "combo_item",
            "coupon",
            "customer_session",
            "dining_table",
            "dish",
            "dish_category",
            "dish_sku",
            "dish_spec",
            "kitchen_ticket",
            "member",
            "member_asset",
            "member_session",
            "merchant",
            "merchant_entitlement_guard",
            "merchant_miniapp",
            "merchant_subscription_revision",
            "opening_coverage_change",
            "opening_coverage_environment",
            "opening_request",
            "opening_source_coverage",
            "opening_source_revision",
            "order_item",
            "order_payment",
            "pay_config",
            "platform_bill",
            "platform_role",
            "platform_user",
            "prepaid_card_product",
            "saas_package_version",
            "shift",
            "shop",
            "shop_calendar",
            "shop_calendar_rule",
            "shop_opening_evidence",
            "shop_opening_profile",
            "shop_order",
            "shop_rehearsal",
            "shop_rehearsal_event",
            "stored_card_product",
            "t000",
            "t001",
            "t002",
            "t003",
            "t004",
            "t005",
            "t006",
            "t007",
            "t008",
            "t009",
            "t010",
            "t011",
            "t012",
            "t013",
            "t014",
            "t015",
            "t016",
            "t017",
            "t018",
            "t019",
            "t020",
            "t021",
            "t022",
            "t023",
            "t024",
            "t025",
            "t026",
            "t027",
            "t028",
            "t029",
            "t030",
            "t031",
            "t032",
            "t033",
            "t034",
            "t035",
            "t036",
            "t037",
            "t038",
            "t039",
            "t040",
            "t041",
            "t042",
            "t043",
            "t044",
            "t045",
            "t046",
            "t047",
            "t048",
            "t049",
            "t050",
            "table_area");
    static List<String> columns(String table){return switch(table){
        case "merchant"->List.of("id","merchant_no","name","status");
        case "shop"->List.of("id","merchant_id","name","status","business_status");
        case "admin_user"->List.of("id","merchant_id","username","password_hash","is_super","status","scope_mode","token_version","authorization_version");
        case "platform_user"->List.of("id","username","password_hash","real_name","status","token_version");
        default->List.of("id");};}
    static String schema(String table){return table+"\tCREATE TABLE `"+table+"` (`id` bigint)";}
    static String hex(long value){return Long.toHexString(value).toUpperCase(Locale.ROOT);}
    static String hex(String value){return HexFormat.of().withUpperCase().formatHex(value.getBytes(StandardCharsets.UTF_8));}
    static String line(Object... cells){return encode(Arrays.asList(cells));}
    static String initialRows(String table){return table.equals("merchant")?line(hex(1),hex("M00000001"),hex("original merchant"),hex(1))+"\n":"";}
    static String seedLines(String table,String fault){
        String id=hex(ACCEPTANCE_MERCHANT);
        if(fault!=null&&fault.equals("foreign-id")&&table.equals("merchant"))id=hex(ACCEPTANCE_MERCHANT+99);
        return switch(table){
            case "merchant"->line(id,hex("OWNED_ACCEPTANCE901"),hex("Acceptance lane verification"),hex(1))+"\n";
            case "shop"->line(hex(ACCEPTANCE_SHOP),hex(ACCEPTANCE_MERCHANT),hex("Acceptance lane shop"),hex(1),hex(0))+"\n";
            case "admin_user"->line(hex(ACCEPTANCE_ADMIN),hex(ACCEPTANCE_MERCHANT),hex("acceptance-local"),hex("launch-only-no-password"),hex(1),hex(1),hex("ALL"),hex(0),hex(0))+"\n";
            case "platform_user"->line(hex(ACCEPTANCE_PLATFORM),hex("acceptance-platform"),hex("launch-only-no-password"),hex("Acceptance lane platform operator"),hex(1),hex(0))+"\n";
            default->"";};}
    static String rowsOut(String table,boolean seeded,String fault){
        var lines=new ArrayList<String>();String initial=initialRows(table);if(!initial.isEmpty())lines.add(initial.stripTrailing());
        if(seeded){String seededLine=seedLines(table,fault);if(!seededLine.isEmpty())lines.add(seededLine.stripTrailing());}
        if(fault!=null&&fault.equals("non-seed")&&table.equals("dish"))lines.add(line(hex(1)));
        return lines.stream().reduce("",(a,b)->a+b+"\n");}
    static String columnsOut(List<String> tables){var out=new StringBuilder();for(String table:tables)for(String column:columns(table))out.append(table).append("\t").append(column).append("\n");return out.toString();}
    /** Synthetic §3⑧ creation evidence: the full origin file set with one fault knob; hashes stay internally consistent. */
    record OriginMaterial(OpeningLocalOwnedOrigin.Approval approval,TreeMap<String,String> files){}
    static OriginMaterial originMaterial(String uid,String fault)throws Exception{
        var target=new OpeningCoverageDiagnosticOwner.Target(ID,3418,ACCEPTANCE_ROOT+"/mysql.sock",ACCEPTANCE_ROOT+"/mysql-data",DB,"root@localhost");
        String collector=COORDINATOR_CONTENT,probe="SYNTHETIC_TEST_ONLY process probe\n",
                sourceDdl="-- acceptance source ddl v4\n",appliedDdl="-- acceptance applied ddl v4 frozen\n";
        String appliedName="applied-v4.sql",appliedLabel="apply-frozen-v4",identityRoot=ACCEPTANCE_ROOT,intentCycle=ACCEPTANCE_CYCLE,
                resultCycle=ACCEPTANCE_CYCLE,decision="D-ENV-01",intentType="OWNED_NEW_DATABASE_INTENT",ownerUid=uid;
        int resultTables=97;List<String> never=List.of();
        if(fault!=null)switch(fault){
            case "intent-cycle"->intentCycle=CYCLE;case "result-cycle"->resultCycle=CYCLE;
            case "evidence-type"->intentType="OWNED_NEW_DATABASE_INTENT_V2";case "decision"->decision="D-SAAS-DEV-001";
            case "tables"->resultTables=96;case "never"->never=List.of("shop_rehearsal");
            case "identity-pin"->identityRoot=CYCLE_ROOT;case "applied-name"->appliedName="applied-v421.sql";
            case "wrong-uid"->ownerUid=uid.equals("0")?"1":"0";default->{}}
        String identity=target.serverUuid()+"\t3418\t"+target.socket()+"\t"+target.dataDirectory()+"\troot@localhost\t"+identityRoot+"/mysql.pid\n";
        var server=new OpeningLocalOwnedOrigin.ServerProcess("123","1",1,"/local/mysqld");
        var intent=new OpeningLocalOwnedOrigin.Intent(1,intentType,intentCycle,ORIGIN_ID,target,ownerUid,server,110,hash(collector),hash(sourceDdl),hash(appliedDdl),decision);
        var result=new OpeningLocalOwnedOrigin.Result(1,"OWNED_NEW_DATABASE_RESULT",resultCycle,ORIGIN_ID,target,110,600,resultTables,1,never,"SYNTHETIC_TEST_ONLY");
        var empty=new OpeningLocalOwnedOrigin.Empty(false,true,List.of(),550);
        var events=new ArrayList<OpeningLocalOwnedOrigin.Event>();long t=5;
        events.add(new OpeningLocalOwnedOrigin.Event("server-identity",t,t+1,null,"",0,identity,""));t=120;
        events.add(new OpeningLocalOwnedOrigin.Event("before-existence",t,t+1,null,"SELECT schema_name FROM information_schema.schemata WHERE schema_name='"+DB+"'",0,"",""));t+=2;
        events.add(new OpeningLocalOwnedOrigin.Event("before-writers",t,t+1,null,"SELECT ID FROM information_schema.processlist WHERE DB='"+DB+"'",0,"",""));t+=2;
        events.add(new OpeningLocalOwnedOrigin.Event("create-database",t,t+1,null,"CREATE DATABASE `"+DB+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci",0,"",""));t+=2;
        events.add(new OpeningLocalOwnedOrigin.Event("new-empty-schema",t,t+1,DB,"SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() ORDER BY table_name",0,"",""));t+=2;
        events.add(new OpeningLocalOwnedOrigin.Event(appliedLabel,t,t+1,DB,appliedDdl,0,"",""));t+=2;
        events.add(new OpeningLocalOwnedOrigin.Event("all-columns",t,t+1,DB,COLUMNS_SQL,0,columnsOut(TABLES),""));t+=2;
        for(String table:TABLES){
            events.add(new OpeningLocalOwnedOrigin.Event("schema-"+table,t,t+1,DB,"SHOW CREATE TABLE `"+table+"`",0,schema(table)+"\n",""));t+=2;
            events.add(new OpeningLocalOwnedOrigin.Event("rows-"+table,t,t+1,DB,"SELECT JSON_ARRAY("+String.join(",",columns(table).stream().map(c->"HEX(`"+c+"`)").toList())+") FROM `"+table+"`",0,initialRows(table),""));t+=2;}
        events.add(new OpeningLocalOwnedOrigin.Event("after-trigger-count",t,t+1,DB,"SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE()",0,"0\n",""));t+=2;
        events.add(new OpeningLocalOwnedOrigin.Event("after-routine-count",t,t+1,DB,"SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema=DATABASE()",0,"0\n",""));t+=2;
        events.add(new OpeningLocalOwnedOrigin.Event("after-writers",t,t+1,DB,"SELECT ID FROM information_schema.processlist WHERE DB='"+DB+"' AND ID<>CONNECTION_ID()",0,"",""));
        var files=new TreeMap<String,String>();int sequence=0;var index=new StringBuilder();
        for(var event:events){sequence++;String path=String.format(Locale.ROOT,"events/%04d.json",sequence);String content=encode(event);
            files.put(path,content);index.append(encode(new OpeningLocalOwnedOrigin.IndexLine(sequence,path,hash(content),content.getBytes(StandardCharsets.UTF_8).length,event.label(),0))).append("\n");}
        files.put("execution.jsonl",index.toString());
        files.put("collector.py",collector);files.put(PROBE_PATH,probe);files.put("source-ddl.sql",sourceDdl);files.put(appliedName,appliedDdl);
        for(String table:TABLES)files.put("schema/"+table+".json",encode(new OpeningLocalOwnedOrigin.Schema(table,schema(table))));
        files.put("creation-intent.json",encode(intent));files.put("result.json",encode(result));files.put("empty-schema.json",encode(empty));
        var snapshotMap=new LinkedHashMap<String,OpeningLocalOwnedOrigin.TableState>();
        for(String table:TABLES){var raw=initialRows(table).stripTrailing();
            snapshotMap.put(table,raw.isEmpty()?new OpeningLocalOwnedOrigin.TableState(0,hash("")):new OpeningLocalOwnedOrigin.TableState(1,hash(raw)));}
        files.put("after-snapshot.json",encode(snapshotMap));
        var manifestFiles=new LinkedHashMap<String,String>();for(var entry:files.entrySet())manifestFiles.put(entry.getKey(),hash(entry.getValue()));
        var manifest=new OpeningLocalOwnedOrigin.Manifest(1,target,hash(collector),hash(probe),hash(sourceDdl),manifestFiles);
        String manifestJson=encode(manifest);
        var approval=new OpeningLocalOwnedOrigin.Approval(1,DB,ORIGIN_ID,hash(manifestJson),hash(collector),hash(probe),hash(sourceDdl),hash(appliedDdl),97,1,600);
        files.put("manifest.json",manifestJson);
        return new OriginMaterial(approval,files);
    }
    static void writeOriginFiles(Path root,OriginMaterial material)throws Exception{
        String prefix="origins/"+DB+"/";Files.createDirectories(root.resolve(prefix));Files.setPosixFilePermissions(root.resolve(prefix),PosixFilePermissions.fromString("rwx------"));
        for(var entry:material.files.entrySet()){
            Path path=root.resolve(prefix+entry.getKey());Files.createDirectories(path.getParent());
            for(var parent=path.getParent();parent.startsWith(root);parent=parent.getParent())Files.setPosixFilePermissions(parent,PosixFilePermissions.fromString("rwx------"));
            Files.writeString(path,entry.getValue());Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));}
    }
    static String uid(Path root)throws Exception{return String.valueOf(Files.getAttribute(root,"unix:uid"));}
    /** The PROFILE-shaped twin: same database name, but cycle/decision/applied-v421/root-pin and the NEVER list. */
    static OriginMaterial profileShapedMaterial(String uid)throws Exception{
        var standard=originMaterial(uid,null);var files=new TreeMap<>(standard.files);
        var target=new OpeningCoverageDiagnosticOwner.Target(ID,3418,ACCEPTANCE_ROOT+"/mysql.sock",ACCEPTANCE_ROOT+"/mysql-data",DB,"root@localhost");
        String collector=COORDINATOR_CONTENT,probe="SYNTHETIC_TEST_ONLY process probe\n",sourceDdl="-- acceptance source ddl v4\n",appliedDdl="-- PROFILE applied ddl v421 frozen\n";
        var intent=new OpeningLocalOwnedOrigin.Intent(1,"OWNED_NEW_DATABASE_INTENT",CYCLE,ORIGIN_ID,target,uid,new OpeningLocalOwnedOrigin.ServerProcess("123","1",1,"/local/mysqld"),110,hash(collector),hash(sourceDdl),hash(appliedDdl),"D-SAAS-DEV-001");
        var result=new OpeningLocalOwnedOrigin.Result(1,"OWNED_NEW_DATABASE_RESULT",CYCLE,ORIGIN_ID,target,110,600,97,1,List.copyOf(NEVER_TABLES).stream().sorted().toList(),"SYNTHETIC_TEST_ONLY");
        files.put("creation-intent.json",encode(intent));files.put("result.json",encode(result));files.put("applied-v421.sql",appliedDdl);
        files.remove("applied-v4.sql");files.put("events/0006.json",encode(new OpeningLocalOwnedOrigin.Event("apply-frozen-v421",128,129,DB,appliedDdl,0,"","")));
        var rebuilt=new TreeMap<String,String>();var index=new StringBuilder();int sequence=0;
        for(var entry:files.entrySet())if(entry.getKey().startsWith("events/")){
            sequence++;String path=String.format(Locale.ROOT,"events/%04d.json",sequence);String content=entry.getValue();
            var event=(OpeningLocalOwnedOrigin.Event)JSON.treeToValue(com.dining.saas.module.merchant.dto.ShopResourceInput.strict(content),OpeningLocalOwnedOrigin.Event.class);
            rebuilt.put(path,content);index.append(encode(new OpeningLocalOwnedOrigin.IndexLine(sequence,path,hash(content),content.getBytes(StandardCharsets.UTF_8).length,event.label(),0))).append("\n");}
        rebuilt.put("execution.jsonl",index.toString());
        rebuilt.put("collector.py",collector);rebuilt.put(PROBE_PATH,probe);rebuilt.put("source-ddl.sql",sourceDdl);
        for(String table:TABLES)rebuilt.put("schema/"+table+".json",encode(new OpeningLocalOwnedOrigin.Schema(table,schema(table))));
        rebuilt.put("creation-intent.json",files.get("creation-intent.json"));rebuilt.put("result.json",files.get("result.json"));
        rebuilt.put("empty-schema.json",files.get("empty-schema.json"));rebuilt.put("after-snapshot.json",files.get("after-snapshot.json"));
        var manifestFiles=new LinkedHashMap<String,String>();for(var entry:rebuilt.entrySet())manifestFiles.put(entry.getKey(),hash(entry.getValue()));
        var manifest=new OpeningLocalOwnedOrigin.Manifest(1,target,hash(collector),hash(probe),hash(sourceDdl),manifestFiles);
        String manifestJson=encode(manifest);rebuilt.put("manifest.json",manifestJson);
        var approval=new OpeningLocalOwnedOrigin.Approval(1,DB,ORIGIN_ID,hash(manifestJson),hash(collector),hash(probe),hash(sourceDdl),hash(appliedDdl),97,1,600);
        return new OriginMaterial(approval,rebuilt);
    }

    // ---------------------------------------------------------------- ⑧ acceptance owned origin
    @Nested class Origin {
        @TempDir Path temporary;Path root;String uid;

        @BeforeEach void prepare()throws Exception{root=temporary.toRealPath();Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));uid=uid(root);}

        @Test void acceptanceOriginReadsTheSyntheticCreationEvidence()throws Exception{
            var material=originMaterial(uid,null);writeOriginFiles(root,material);
            var origin=OpeningLocalOwnedOrigin.readAcceptance(root,DB,uid,material.approval());
            assertEquals(97,origin.snapshot.size());assertEquals(1,origin.snapshot.values().stream().mapToLong(OpeningLocalOwnedOrigin.TableState::rows).sum());
            assertEquals(311,origin.files.size());assertEquals(DB,origin.manifest.target().database());
            assertEquals(ACCEPTANCE_CYCLE,origin.intent.cycleId());assertEquals(ACCEPTANCE_CYCLE,origin.result.cycleId());
            assertEquals("D-ENV-01",origin.intent.decisionId());assertTrue(origin.result.neverInstalledTables().isEmpty());
            for(String table:NEVER_TABLES){assertTrue(origin.snapshot.containsKey(table));assertEquals(0,origin.snapshot.get(table).rows());}
            assertTrue(origin.unchanged(uid));
            assertThrows(UnsupportedOperationException.class,()->origin.snapshot.clear());
            assertThrows(UnsupportedOperationException.class,()->origin.files.clear());
            // The shipped-resource path stays fail-closed until T-ENV-04 re-pins the real creation hashes.
            assertThrows(BizException.class,()->OpeningLocalOwnedOrigin.readAcceptance(root,DB,uid));
        }
        @Test void profileShapedCreationEvidenceNeverValidatesOnTheAcceptanceBranch()throws Exception{
            var material=profileShapedMaterial(uid);writeOriginFiles(root,material);
            assertThrows(BizException.class,()->OpeningLocalOwnedOrigin.readAcceptance(root,DB,uid,material.approval()));
            // Converse dispatch guard: the PROFILE read keeps its own resource and rejects the acceptance database.
            assertThrows(BizException.class,()->OpeningLocalOwnedOrigin.read(root,DB,uid));
            var standard=originMaterial(uid,null);writeOriginFiles(root,standard);
            assertThrows(BizException.class,()->OpeningLocalOwnedOrigin.read(root,DB,uid));
            assertDoesNotThrow(()->OpeningLocalOwnedOrigin.readAcceptance(root,DB,uid,standard.approval()));
        }
        @ParameterizedTest @ValueSource(strings={"intent-cycle","result-cycle","evidence-type","decision","tables","never","identity-pin","applied-name","wrong-uid"})
        void acceptanceOriginRejectsEveryDeviationFromTheFrozenCreationFacts(String fault)throws Exception{
            var material=originMaterial(uid,fault);writeOriginFiles(root,material);
            assertThrows(BizException.class,()->OpeningLocalOwnedOrigin.readAcceptance(root,DB,uid,material.approval()),fault);
        }
        @Test void tamperedOrMissingOriginBytesAreRejectedAndUnfrozen()throws Exception{
            var material=originMaterial(uid,null);writeOriginFiles(root,material);
            var origin=OpeningLocalOwnedOrigin.readAcceptance(root,DB,uid,material.approval());
            Files.writeString(root.resolve("origins/"+DB+"/result.json")," ",StandardOpenOption.APPEND);
            assertFalse(origin.unchanged(uid));
            assertThrows(BizException.class,()->OpeningLocalOwnedOrigin.readAcceptance(root,DB,uid,material.approval()));
            Files.delete(root.resolve("origins/"+DB+"/creation-intent.json"));
            assertThrows(BizException.class,()->OpeningLocalOwnedOrigin.readAcceptance(root,DB,uid,material.approval()));
        }
    }

    // ---------------------------------------------------------------- ⑨ acceptance custody chain
    @Nested class Custody {
        @TempDir Path temporary;Path root;String uid;OpeningAcceptancePackageEvidenceTest fixture;VerifiedProfilePackage approved;
        OpeningLocalOwnedOrigin origin;OpeningLocalOwnedOrigin.Approval originApproval;OpeningCoverageDiagnosticOwner.Target originTarget,approvalTarget;
        LocalHost host;Body body;AccountPreparation account;ArtifactRef before,seed,after,last;
        final String prefix="custody/"+SESSION+"/";

        ArtifactRef put(String path,String text)throws Exception{return fixture.put(path,text,"CUSTODY");}
        ArtifactRef event(String path,String label,String db,String sql,String out,long start)throws Exception{
            return put(prefix+path,encode(new OpeningLocalOwnedOrigin.Event(label,start,start+1,db,sql,0,out,"")));}
        @BeforeEach void prepare()throws Exception{
            fixture=new OpeningAcceptancePackageEvidenceTest();fixture.temporary=temporary;fixture.buildFixture(true);
            root=temporary.toRealPath();Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));uid=uid(root);
            var coordinator=fixture.put("bin/opening-acceptance-coordinator.py",COORDINATOR_CONTENT,"CUSTODY");rewriteVerification(coordinator.sha256());
            var material=originMaterial(uid,null);writeOriginFiles(root,material);originApproval=material.approval();
            var a=fixture.approval;approvalTarget=a.target();
            originTarget=new OpeningCoverageDiagnosticOwner.Target(a.target().serverUuid(),a.target().port(),a.target().socket(),a.target().dataDirectory(),DB,"root@localhost");
            host=new LocalHost(a.localHost().hostRecordId(),uid,a.localHost().cycleRoot(),a.localHost().serverPid(),1);
            before=snapshot("before",700,false,ACCEPTANCE_SNAPSHOT,null);
            after=snapshot("after",1300,true,ACCEPTANCE_SNAPSHOT,null);last=snapshot("final",1800,true,ACCEPTANCE_SNAPSHOT,null);
            seed=event("seed.json","acceptance-seed",DB,ACCEPTANCE_SEED_SQL,"",1100);
            String credential="a".repeat(48);fixture.put(ACCEPTANCE_CREDENTIAL,credential,"CUSTODY");
            String inputHash=hash(ACCEPTANCE_ACCOUNT_TEMPLATE.replace("<private-generated-password>","'"+credential+"'"));
            var execution=put(prefix+"account-execution.json",encode(new AccountExecution(1,ACCEPTANCE_EXECUTION,
                    List.of("/opt/homebrew/Cellar/mysql/9.3.0/bin/mysql","--no-defaults","--socket="+ACCEPTANCE_ROOT+"/mysql.sock","-uroot","-N","-B","--raw","--binary-mode"),
                    hash(ACCEPTANCE_ACCOUNT_TEMPLATE),hash(credential),inputHash,1720,1770,0,hash(""),hash(""))));
            account=new AccountPreparation(1,ACCEPTANCE_PREPARATION,hash(ACCEPTANCE_ACCOUNT_TEMPLATE),inputHash,1720,1770,0,execution,inventory("before-account",1700,false,null),inventory("after-account",1780,true,null));
            var connections=event("connections.json","all-connections",null,PROCESS_SQL,"",2600);
            var transactions=event("transactions.json","all-transactions",null,TRANSACTIONS_SQL,"",2602);
            var coordinatorProcess=new OpeningLocalOwnedOrigin.ServerProcess("456","1",50,OpeningLocalLauncherIdentity.INTERPRETER.toString());
            var serverProcess=new OpeningLocalOwnedOrigin.ServerProcess(host.serverPid(),"1",1,"/local/mysqld");
            var operating=put(prefix+"os-processes.json",encode(new OperatingSystem(1,ACCEPTANCE_OS,List.of("/bin/ps","-wwaxo","pid=,ppid=,comm="),2610,2620,0,
                    "456 1 "+coordinatorProcess.executable()+"\n"+serverProcess.pid()+" 1 "+serverProcess.executable()+"\n",hash(""))));
            var processes=put(prefix+"processes.json",encode(new Processes(1,ACCEPTANCE_PROCESSES,2650,connections,transactions,operating,List.of(coordinatorProcess,serverProcess),List.of())));
            body=new Body(1,ACCEPTANCE_BODY,ACCEPTANCE_CYCLE,originApproval.manifestHash(),approvalTarget,host,coordinator.sha256(),SESSION,coordinatorProcess,
                    new LockIdentity("1","2","1","3",198),100,600,2700,before,seed,after,put(prefix+"account.json",encode(account)),last,processes);
            // Patch on top of the rewritten approval file, never the stale pre-rewrite record.
            var changed=(ObjectNode)JSON.valueToTree(exact(Files.readString(root.resolve(ACCEPTANCE_APPROVAL)),Approval.class));
            changed.put("originManifestHash",originApproval.manifestHash());changed.put("coordinatorHash",coordinator.sha256());
            changed.set("localHost",JSON.valueToTree(host));
            changed.set("custodyEvidence",JSON.valueToTree(put(prefix+"custody.json",encode(body))));
            fixture.put(ACCEPTANCE_APPROVAL,encode(changed),"AUTHORIZATION");approved=fixture.readAcceptanceFixture();
            origin=OpeningLocalOwnedOrigin.readAcceptance(root,DB,uid,originApproval);
        }
        String initialLines(String table,boolean seeded,String fault){
            var lines=new ArrayList<String>();String initial=initialRows(table);if(!initial.isEmpty())lines.add(initial.stripTrailing());
            if(seeded){String seededLine=seedLines(table,fault);if(!seededLine.isEmpty())lines.add(seededLine.stripTrailing());}
            return lines.stream().reduce("",(x,y)->x+y+"\n");}
        ArtifactRef snapshot(String label,long start,boolean seeded,String evidenceType,String fault)throws Exception{
            var refs=new ArrayList<ArtifactRef>();long next=start;
            refs.add(event(label+"/columns.json","all-columns",DB,COLUMNS_SQL,columnsOut(TABLES),next));next+=2;
            for(String table:TABLES){
                String shown=schema(table);
                if(seeded&&table.equals("merchant"))shown=shown+" AUTO_INCREMENT=899850901";
                refs.add(event(label+"/schema-"+table+".json","schema-"+table,DB,"SHOW CREATE TABLE `"+table+"`",shown+"\n",next));next+=2;
                refs.add(event(label+"/rows-"+table+".json","rows-"+table,DB,"SELECT JSON_ARRAY("+String.join(",",columns(table).stream().map(c->"HEX(`"+c+"`)").toList())+") FROM `"+table+"`",initialLines(table,seeded,fault),next));next+=2;}
            for(String name:new TreeSet<>(EMPTY_METADATA.keySet())){refs.add(event(label+"/"+name+".json",name,DB,EMPTY_METADATA.get(name),"",next));next+=2;}
            refs.add(event(label+"/scheduler.json","scheduler",null,"SELECT @@event_scheduler","OFF\n",next));next+=2;
            return put(prefix+label+"/snapshot.json",encode(new Snapshot(1,evidenceType,originTarget,start,next,refs)));}
        /** Only 96 tables: the custody snapshot must still carry all 97 origin tables. */
        ArtifactRef shortSnapshot(String label,long start)throws Exception{
            var tables=TABLES.subList(0,96);var refs=new ArrayList<ArtifactRef>();long next=start;
            refs.add(event(label+"/columns.json","all-columns",DB,COLUMNS_SQL,columnsOut(tables),next));next+=2;
            for(String table:tables){
                refs.add(event(label+"/schema-"+table+".json","schema-"+table,DB,"SHOW CREATE TABLE `"+table+"`",schema(table)+"\n",next));next+=2;
                refs.add(event(label+"/rows-"+table+".json","rows-"+table,DB,"SELECT JSON_ARRAY("+String.join(",",columns(table).stream().map(c->"HEX(`"+c+"`)").toList())+") FROM `"+table+"`",initialLines(table,false,null),next));next+=2;}
            for(String name:new TreeSet<>(EMPTY_METADATA.keySet())){refs.add(event(label+"/"+name+".json",name,DB,EMPTY_METADATA.get(name),"",next));next+=2;}
            refs.add(event(label+"/scheduler.json","scheduler",null,"SELECT @@event_scheduler","OFF\n",next));next+=2;
            return put(prefix+label+"/snapshot.json",encode(new Snapshot(1,ACCEPTANCE_SNAPSHOT,originTarget,start,next,refs)));}
        ArtifactRef inventory(String label,long start,boolean after,String fault)throws Exception{
            var queries=new TreeMap<String,ArtifactRef>();
            for(var entry:INVENTORY.entrySet()){
                var rows=new ArrayList<List<String>>();
                if(entry.getKey().equals("users"))rows.add(List.of("root","localhost","caching_sha2_password","N","N"));
                if(entry.getKey().equals("global"))rows.add(List.of("'root'@'localhost'","UPDATE","YES"));
                if(after)switch(entry.getKey()){
                    case "users"->rows.add(List.of(ACCEPTANCE_USER,HOST,"caching_sha2_password","N","N"));
                    case "global"->rows.add(List.of(ACCEPTANCE_GRANTEE,"USAGE","NO"));
                    case "schema"->{for(String privilege:List.of("SELECT","INSERT","UPDATE","DELETE","LOCK TABLES"))rows.add(List.of(ACCEPTANCE_GRANTEE,ACCEPTANCE_GRANT_DATABASE,privilege,"NO"));}
                    default->{}}
                if(after&&fault!=null)switch(fault+":"+entry.getKey()){
                    case "missing-delete:schema"->rows.remove(List.of(ACCEPTANCE_GRANTEE,ACCEPTANCE_GRANT_DATABASE,"DELETE","NO"));
                    case "extra-table:table"->rows.add(List.of(ACCEPTANCE_GRANTEE,DB,"merchant","INSERT","NO"));
                    case "grant-option:schema"->{int index=rows.indexOf(List.of(ACCEPTANCE_GRANTEE,ACCEPTANCE_GRANT_DATABASE,"LOCK TABLES","NO"));rows.set(index,List.of(ACCEPTANCE_GRANTEE,ACCEPTANCE_GRANT_DATABASE,"LOCK TABLES","YES"));}
                    case "global-lock:global"->rows.add(List.of(ACCEPTANCE_GRANTEE,"LOCK TABLES","NO"));
                    default->{}}
                queries.put(entry.getKey(),event(label+"/"+entry.getKey()+".json",entry.getKey(),null,entry.getValue(),rows.stream().map(OpeningCoverageCodec::encode).reduce("",(x,y)->x+y+"\n"),start));}
            return put(prefix+label+"/inventory.json",encode(new Inventory(1,ACCEPTANCE_INVENTORY,start,start+10,queries)));}
        /** The synthetic coordinator re-pin must propagate into the verification test inputs, the package
         * body hash chain and the approval refs, mirroring the real root re-approval flow. */
        void rewriteVerification(String coordinatorHash)throws Exception{
            var batch=fixture.verification.batches().get(0);
            var testInputs=new TreeMap<>(inputManifest(Files.readString(root.resolve(batch.sourceInputs().relativePath()))));
            testInputs.put("dining-saas/scripts/opening-profile-coordinator.py",coordinatorHash);
            var ref=fixture.put("proof/test-inputs-custody.json",encode(testInputs),"PACKAGE");
            var results=exact(Files.readString(root.resolve(batch.results().relativePath())),Results.class);
            var rr=fixture.put(batch.results().relativePath(),encode(new Results(results.at(),results.exitCode(),results.compilationFailure(),results.suites(),results.missingFreshXml(),testInputs.size(),results.cases(),results.boundary())),"PACKAGE");
            var vr=fixture.put("proof/verification-custody.json",encode(new Verification(1,"PROFILE_VERIFICATION_V1",ACCEPTANCE_CYCLE,List.of(new Batch(rr,ref,batch.suites())))),"PACKAGE");
            var b=(ObjectNode)JSON.valueToTree(fixture.body);b.put("verificationManifestHash",vr.sha256());
            var p=fixture.put("proof/package-custody.json",encode(JSON.treeToValue(b,PackageBody.class)),"PACKAGE");
            var n=(ObjectNode)JSON.valueToTree(fixture.approval);n.set("verificationManifest",JSON.valueToTree(vr));n.set("packageEvidence",JSON.valueToTree(p));
            fixture.put(ACCEPTANCE_APPROVAL,encode(n),"AUTHORIZATION");
        }
        VerifiedProfileCustody readFixture()throws Exception{
            var m=OpeningProfileCustodyEvidence.class.getDeclaredMethod("readAt",VerifiedProfilePackage.class,OpeningLocalOwnedOrigin.class,long.class);m.setAccessible(true);
            try{return (VerifiedProfileCustody)m.invoke(null,approved,origin,3500L);}catch(java.lang.reflect.InvocationTargetException e){if(e.getCause() instanceof RuntimeException r)throw r;throw e;}}
        void approveBody(Object changed)throws Exception{
            var ref=put(prefix+"custody.json",encode(changed));var a=(ObjectNode)JSON.valueToTree(approved.approval);
            a.set("custodyEvidence",JSON.valueToTree(ref));fixture.put(ACCEPTANCE_APPROVAL,encode(a),"AUTHORIZATION");approved=fixture.readAcceptanceFixture();}
        ArtifactRef changedSnapshot(ArtifactRef original,String evidenceType,String fault,long start)throws Exception{
            return snapshot("changed-"+start,start,true,evidenceType,fault);}

        @Test void acceptanceCustodyChainVerifiesOriginSeedAccountAndProcesses()throws Exception{
            var verified=readFixture();
            assertEquals(body,verified.body);assertEquals(ACCEPTANCE_BODY,verified.body.evidenceType());assertEquals(ACCEPTANCE_CYCLE,verified.body.cycleId());
            assertEquals(DB,verified.body.target().database());assertEquals("opening_acceptance901@127.0.0.1",verified.body.target().account());
            assertEquals(97,verified.origin.snapshot.size());assertTrue(verified.unchanged());
            // Tampering with any merged frozen input breaks the accepted chain without touching the database.
            fixture.put("bin/opening-acceptance-coordinator.py","changed","CUSTODY");assertFalse(verified.unchanged());assertThrows(BizException.class,this::readFixture);
        }
        @ParameterizedTest @ValueSource(strings={"snapshot","preparation","execution","inventory","processes","os"})
        void everyAcceptanceArtifactEvidenceTypeIsPinned(String artifact)throws Exception{
            assertNotNull(readFixture());
            var b=(ObjectNode)JSON.valueToTree(body);
            switch(artifact){
                case "snapshot"->b.set("beforeSeed",JSON.valueToTree(changedSnapshot(body.beforeSeed(),"PROFILE_DATABASE_SNAPSHOT_V1",null,2400)));
                case "preparation"->b.set("accountPreparation",JSON.valueToTree(put(prefix+"changed-account.json",encode(new AccountPreparation(1,"PROFILE_ACCOUNT_PREPARATION_V1",
                        account.templateHash(),account.actualInputHash(),account.startedAt(),account.completedAt(),account.exitCode(),account.execution(),account.beforeInventory(),account.afterInventory())))));
                case "execution"->{var e=JSON.treeToValue(com.dining.saas.module.merchant.dto.ShopResourceInput.strict(Files.readString(temporary.resolve(account.execution().relativePath()))),AccountExecution.class);
                    var changed=new AccountExecution(e.version(),"PROFILE_ACCOUNT_EXECUTION_V1",e.command(),e.templateHash(),e.credentialHash(),e.actualInputHash(),e.startedAt(),e.completedAt(),e.exitCode(),e.stdoutHash(),e.stderrHash());
                    b.set("accountPreparation",JSON.valueToTree(put(prefix+"changed-account.json",encode(new AccountPreparation(1,ACCEPTANCE_PREPARATION,account.templateHash(),account.actualInputHash(),
                            account.startedAt(),account.completedAt(),account.exitCode(),put(prefix+"changed-execution.json",encode(changed)),account.beforeInventory(),account.afterInventory())))));}
                case "inventory"->{var i=JSON.treeToValue(com.dining.saas.module.merchant.dto.ShopResourceInput.strict(Files.readString(temporary.resolve(account.afterInventory().relativePath()))),Inventory.class);
                    var changed=new Inventory(i.version(),"PROFILE_ACCOUNT_INVENTORY_V1",i.startedAt(),i.completedAt(),i.queries());
                    b.set("accountPreparation",JSON.valueToTree(put(prefix+"changed-account.json",encode(new AccountPreparation(1,ACCEPTANCE_PREPARATION,account.templateHash(),account.actualInputHash(),
                            account.startedAt(),account.completedAt(),account.exitCode(),account.execution(),account.beforeInventory(),put(prefix+"changed-inventory.json",encode(changed)))))));}
                case "processes"->{var p=JSON.treeToValue(com.dining.saas.module.merchant.dto.ShopResourceInput.strict(Files.readString(temporary.resolve(body.processInventory().relativePath()))),Processes.class);
                    b.set("processInventory",JSON.valueToTree(put(prefix+"changed-processes.json",encode(new Processes(1,"PROFILE_PROCESS_INVENTORY_V1",p.capturedAt(),p.connections(),p.transactions(),p.operatingSystem(),p.relevantProcesses(),p.otherProcesses())))));}
                default->{var p=JSON.treeToValue(com.dining.saas.module.merchant.dto.ShopResourceInput.strict(Files.readString(temporary.resolve(body.processInventory().relativePath()))),Processes.class);
                    var o=JSON.treeToValue(com.dining.saas.module.merchant.dto.ShopResourceInput.strict(Files.readString(temporary.resolve(p.operatingSystem().relativePath()))),OperatingSystem.class);
                    var changed=new OperatingSystem(o.version(),"PROFILE_OS_PROCESSES_V1",o.command(),o.startedAt(),o.completedAt(),o.exitCode(),o.stdout(),o.stderrHash());
                    b.set("processInventory",JSON.valueToTree(put(prefix+"changed-processes.json",encode(new Processes(1,ACCEPTANCE_PROCESSES,p.capturedAt(),p.connections(),p.transactions(),
                            put(prefix+"changed-os.json",encode(changed)),p.relevantProcesses(),p.otherProcesses())))));}
            }
            approveBody(b);assertThrows(BizException.class,this::readFixture,artifact);
        }
        @ParameterizedTest @ValueSource(strings={"body-cycle","body-profile-type","account","fd"})
        void acceptanceCustodyHeaderStaysFrozenOnCycleBodyAccountAndLock(String fault)throws Exception{
            var b=(ObjectNode)JSON.valueToTree(body);switch(fault){
                case "body-cycle"->b.put("cycleId",CYCLE);case "body-profile-type"->b.put("evidenceType","OWNED_PROFILE_CUSTODY_V1");
                case "account"->((ObjectNode)b.get("target")).put("account","opening_profile005@127.0.0.1");
                default->((ObjectNode)b.get("lock")).put("descriptor",197);}
            approveBody(b);assertThrows(BizException.class,this::readFixture,fault);
        }
        @Test void seedEventMustCarryThePinnedAcceptanceChain()throws Exception{
            var b=(ObjectNode)JSON.valueToTree(body);
            b.set("seedEvent",JSON.valueToTree(event("empty-operation.json","acceptance-seed",DB,"SELECT 1","",1100)));
            approveBody(b);assertThrows(BizException.class,this::readFixture);
        }
        @ParameterizedTest @ValueSource(strings={"before","seed"})
        void missingOrDanglingSnapshotOrSeedEvidenceIsRejected(String which)throws Exception{
            var b=(ObjectNode)JSON.valueToTree(body);
            var dangling=new ArtifactRef(prefix+"missing/"+which+"/artifact.json","d".repeat(64),2,"CUSTODY");
            b.set(which.equals("before")?"beforeSeed":"seedEvent",JSON.valueToTree(dangling));
            approveBody(b);assertThrows(BizException.class,this::readFixture,which);
        }
        @ParameterizedTest @ValueSource(strings={"foreign-id","non-seed"})
        void seedDiffMustBeExactlyThePinnedSeedRows(String fault)throws Exception{
            var b=(ObjectNode)JSON.valueToTree(body);
            b.set("afterSeed",JSON.valueToTree(changedSnapshot(body.afterSeed(),ACCEPTANCE_SNAPSHOT,fault,2400)));
            b.set("finalSnapshot",JSON.valueToTree(changedSnapshot(body.finalSnapshot(),ACCEPTANCE_SNAPSHOT,fault,2900)));
            approveBody(b);assertThrows(BizException.class,this::readFixture,fault);
        }
        @Test void custodySnapshotMustCarryAllNinetySevenOriginTables()throws Exception{
            var b=(ObjectNode)JSON.valueToTree(body);b.set("afterSeed",JSON.valueToTree(shortSnapshot("short-after",1300)));
            approveBody(b);assertThrows(BizException.class,this::readFixture);
        }
        @ParameterizedTest @ValueSource(strings={"missing-delete","extra-table","grant-option","global-lock"})
        void acceptanceAccountGrantsAreExactlyTheSingleDatabaseTemplate(String fault)throws Exception{
            assertNotNull(readFixture());
            var changed=inventory("changed-account",1780,true,fault);
            var b=(ObjectNode)JSON.valueToTree(body);b.set("accountPreparation",JSON.valueToTree(put(prefix+"changed-account.json",
                    encode(new AccountPreparation(1,ACCEPTANCE_PREPARATION,account.templateHash(),account.actualInputHash(),account.startedAt(),account.completedAt(),account.exitCode(),account.execution(),account.beforeInventory(),changed)))));
            approveBody(b);assertThrows(BizException.class,this::readFixture,fault);
        }
        @Test void accountExecutionMustTargetTheAcceptanceSocketAndCredential()throws Exception{
            var execution=JSON.treeToValue(com.dining.saas.module.merchant.dto.ShopResourceInput.strict(Files.readString(temporary.resolve(account.execution().relativePath()))),AccountExecution.class);
            var changed=new AccountExecution(execution.version(),ACCEPTANCE_EXECUTION,
                    List.of("/opt/homebrew/Cellar/mysql/9.3.0/bin/mysql","--no-defaults","--socket="+CYCLE_ROOT+"/mysql.sock","-uroot","-N","-B","--raw","--binary-mode"),
                    execution.templateHash(),execution.credentialHash(),execution.actualInputHash(),execution.startedAt(),execution.completedAt(),execution.exitCode(),execution.stdoutHash(),execution.stderrHash());
            var b=(ObjectNode)JSON.valueToTree(body);b.set("accountPreparation",JSON.valueToTree(put(prefix+"changed-account.json",
                    encode(new AccountPreparation(1,ACCEPTANCE_PREPARATION,account.templateHash(),account.actualInputHash(),account.startedAt(),account.completedAt(),account.exitCode(),
                            put(prefix+"changed-execution.json",encode(changed)),account.beforeInventory(),account.afterInventory())))));
            approveBody(b);assertThrows(BizException.class,this::readFixture);
        }
        @Test void relevantProcessesStayCoordinatorPlusMysqld()throws Exception{
            var p=JSON.treeToValue(com.dining.saas.module.merchant.dto.ShopResourceInput.strict(Files.readString(temporary.resolve(body.processInventory().relativePath()))),Processes.class);
            var extra=new ArrayList<>(p.relevantProcesses());extra.add(new OpeningLocalOwnedOrigin.ServerProcess("789","1",50,"/other/java"));
            var os=JSON.treeToValue(com.dining.saas.module.merchant.dto.ShopResourceInput.strict(Files.readString(temporary.resolve(p.operatingSystem().relativePath()))),OperatingSystem.class);
            var extended=new OperatingSystem(os.version(),os.evidenceType(),os.command(),os.startedAt(),os.completedAt(),os.exitCode(),os.stdout()+"789 1 /other/java\n",os.stderrHash());
            var changed=new Processes(p.version(),p.evidenceType(),p.capturedAt(),p.connections(),p.transactions(),put(prefix+"changed-os.json",encode(extended)),List.copyOf(extra),p.otherProcesses());
            var a=(ObjectNode)JSON.valueToTree(approved.approval);a.set("allowedOtherProcesses",JSON.valueToTree(Map.of("789","/other/java")));
            fixture.put(ACCEPTANCE_APPROVAL,encode(a),"AUTHORIZATION");approved=fixture.readAcceptanceFixture();
            var b=(ObjectNode)JSON.valueToTree(body);b.set("processInventory",JSON.valueToTree(put(prefix+"changed-processes.json",encode(changed))));
            approveBody(b);assertThrows(BizException.class,this::readFixture);
        }
        @Test void credentialBytesStayHashPinnedToTheActualExecution()throws Exception{
            assertNotNull(readFixture());fixture.put(ACCEPTANCE_CREDENTIAL,"b".repeat(48),"CUSTODY");
            assertThrows(BizException.class,this::readFixture);
        }
    }
}
