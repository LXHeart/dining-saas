package com.dining.saas.module.merchant.service;

import java.nio.file.*;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapFiles.*;
import static com.dining.saas.module.merchant.service.OpeningProfilePackageEvidence.*;

/** First-launch custody only: creation, one fixed seed, one new account and one uninterrupted coordinator. */
final class OpeningProfileCustodyEvidence {
    static final String COORDINATOR="bin/opening-profile-coordinator.py",ACCEPTANCE_COORDINATOR="bin/opening-acceptance-coordinator.py",ACCOUNT="opening_profile005",HOST="127.0.0.1";
    static final String GRANTEE="'"+ACCOUNT+"'@'"+HOST+"'";
    static final long MERCHANT=899850300,SHOP=899850301,ADMIN=899850302;
    static final String COLUMNS="SELECT table_name,column_name FROM information_schema.columns WHERE table_schema=DATABASE() ORDER BY table_name,ordinal_position";
    static final String PROCESS_SQL="SELECT JSON_ARRAY(ID,USER,HOST,COALESCE(DB,''),COMMAND) FROM information_schema.processlist WHERE ID<>CONNECTION_ID() ORDER BY ID";
    static final String TRANSACTIONS_SQL="SELECT trx_id FROM information_schema.innodb_trx ORDER BY trx_id";
    static final String SEED_SQL="START TRANSACTION;\n"
            +"INSERT INTO merchant(id,merchant_no,name,status) VALUES(899850300,'OWNED_PROFILE005','Profile local verification',1);\n"
            +"INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(899850301,899850300,'Profile local shop',1,0);\n"
            +"INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(899850302,899850300,'profile-local','launch-only-no-password',1,1,'ALL');\nCOMMIT;\n";
    static final String GRANT_DATABASE=DATABASE.replace("_","\\_");
    static final String ACCOUNT_TEMPLATE="CREATE USER 'opening_profile005'@'127.0.0.1' IDENTIFIED BY <private-generated-password>;\n"
            +"GRANT SELECT, LOCK TABLES ON `"+GRANT_DATABASE+"`.* TO 'opening_profile005'@'127.0.0.1';\n"
            +"GRANT INSERT ON `dining_saas_opening_owned005`.`opening_request` TO 'opening_profile005'@'127.0.0.1';\n"
            +"GRANT INSERT,UPDATE ON `dining_saas_opening_owned005`.`shop_opening_profile` TO 'opening_profile005'@'127.0.0.1';\n"
            +"GRANT INSERT,UPDATE ON `dining_saas_opening_owned005`.`opening_source_revision` TO 'opening_profile005'@'127.0.0.1';\n"
            +"GRANT INSERT ON `dining_saas_opening_owned005`.`admin_operation_log` TO 'opening_profile005'@'127.0.0.1';\n";
    static final Map<String,String> INVENTORY=Collections.unmodifiableMap(new LinkedHashMap<>(Map.ofEntries(
            Map.entry("users","SELECT JSON_ARRAY(User,Host,plugin,account_locked,password_expired) FROM mysql.user ORDER BY User,Host"),
            Map.entry("global","SELECT JSON_ARRAY(GRANTEE,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.user_privileges ORDER BY GRANTEE,PRIVILEGE_TYPE"),
            Map.entry("schema","SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.schema_privileges ORDER BY GRANTEE,TABLE_SCHEMA,PRIVILEGE_TYPE"),
            Map.entry("table","SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,TABLE_NAME,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.table_privileges ORDER BY GRANTEE,TABLE_SCHEMA,TABLE_NAME,PRIVILEGE_TYPE"),
            Map.entry("column","SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.column_privileges ORDER BY GRANTEE,TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,PRIVILEGE_TYPE"),
            Map.entry("dynamic","SELECT JSON_ARRAY(USER,HOST,PRIV,WITH_GRANT_OPTION) FROM mysql.global_grants ORDER BY USER,HOST,PRIV"),
            Map.entry("roles","SELECT JSON_ARRAY(FROM_USER,FROM_HOST,TO_USER,TO_HOST,WITH_ADMIN_OPTION) FROM mysql.role_edges ORDER BY FROM_USER,FROM_HOST,TO_USER,TO_HOST"),
            Map.entry("defaults","SELECT JSON_ARRAY(USER,HOST,DEFAULT_ROLE_USER,DEFAULT_ROLE_HOST) FROM mysql.default_roles ORDER BY USER,HOST,DEFAULT_ROLE_USER,DEFAULT_ROLE_HOST"),
            Map.entry("proxies","SELECT JSON_ARRAY(User,Host,Proxied_user,Proxied_host,With_grant) FROM mysql.proxies_priv ORDER BY User,Host,Proxied_user,Proxied_host"))));
    static final Map<String,String> EMPTY_METADATA=Map.of(
            "triggers","SELECT trigger_name FROM information_schema.triggers WHERE trigger_schema=DATABASE() ORDER BY trigger_name",
            "routines","SELECT routine_name FROM information_schema.routines WHERE routine_schema=DATABASE() ORDER BY routine_name",
            "events","SELECT event_name FROM information_schema.events WHERE event_schema=DATABASE() ORDER BY event_name",
            "views","SELECT table_name FROM information_schema.views WHERE table_schema=DATABASE() ORDER BY table_name");
    // env-trust-20261119 §2/§3⑨ acceptance custody constants (body + the six ACCEPTANCE_* artifact evidence
    // types, single-database account template, one fixed seed chain). Every PROFILE constant stays verbatim.
    static final String ACCEPTANCE_BODY="OWNED_ACCEPTANCE_CUSTODY_V1";
    static final String ACCEPTANCE_SNAPSHOT="ACCEPTANCE_DATABASE_SNAPSHOT_V1",ACCEPTANCE_PREPARATION="ACCEPTANCE_ACCOUNT_PREPARATION_V1",
            ACCEPTANCE_EXECUTION="ACCEPTANCE_ACCOUNT_EXECUTION_V1",ACCEPTANCE_INVENTORY="ACCEPTANCE_ACCOUNT_INVENTORY_V1",
            ACCEPTANCE_PROCESSES="ACCEPTANCE_PROCESS_INVENTORY_V1",ACCEPTANCE_OS="ACCEPTANCE_OS_PROCESSES_V1";
    static final String ACCEPTANCE_GRANT_DATABASE=ACCEPTANCE_DATABASE.replace("_","\\_");
    static final String ACCEPTANCE_ACCOUNT_TEMPLATE="CREATE USER 'opening_acceptance901'@'127.0.0.1' IDENTIFIED BY <private-generated-password>;\n"
            +"GRANT SELECT,INSERT,UPDATE,DELETE,LOCK TABLES ON `"+ACCEPTANCE_GRANT_DATABASE+"`.* TO 'opening_acceptance901'@'127.0.0.1';\n";
    static final String ACCEPTANCE_GRANTEE="'"+ACCEPTANCE_USER+"'@'"+HOST+"'";
    static final long ACCEPTANCE_MERCHANT=899850900,ACCEPTANCE_SHOP=899850901,ACCEPTANCE_ADMIN=899850902,ACCEPTANCE_PLATFORM=899850903;
    /** §3⑨ seed pinning anchor: the custody read requires the seed event to carry exactly this chain; the
     * acceptance lane seed step must execute it verbatim (or re-pin this constant under root review). */
    static final String ACCEPTANCE_SEED_SQL="START TRANSACTION;\n"
            +"INSERT INTO merchant(id,merchant_no,name,status) VALUES(899850900,'OWNED_ACCEPTANCE901','Acceptance lane verification',1);\n"
            +"INSERT INTO shop(id,merchant_id,name,status,business_status) VALUES(899850901,899850900,'Acceptance lane shop',1,0);\n"
            +"INSERT INTO admin_user(id,merchant_id,username,password_hash,is_super,status,scope_mode) VALUES(899850902,899850900,'acceptance-local','launch-only-no-password',1,1,'ALL');\n"
            +"INSERT INTO platform_user(id,username,password_hash,real_name,status,token_version) VALUES(899850903,'acceptance-platform','launch-only-no-password','Acceptance lane platform operator',1,0);\nCOMMIT;\n";
    static final Set<String> ACCEPTANCE_SEED_TABLES=Set.of("merchant","shop","admin_user","platform_user");
    static final String ACCEPTANCE_CREDENTIAL="private/acceptance901-password";
    // env-trust-20261119 §5.2 reissue custody (AD-02): a pure-verification session over the existing origin.
    // Zero DB mutation: snapshots verify schema==origin (AUTO_INCREMENT normalized), the four pinned seed rows
    // equal the §3⑨ constants (literal-pinned), non-seed tables are count+aggregate identical across the window,
    // and the seed INSERT is replaced by a SELECT equal-readback. Account evidence is verification-only.
    static final String ACCEPTANCE_REISSUE_BODY="OWNED_ACCEPTANCE_REISSUE_CUSTODY_V1";
    static final String ACCEPTANCE_REISSUE_SNAPSHOT="OWNED_ACCEPTANCE_REISSUE_SNAPSHOT_V1";
    static final String ACCEPTANCE_REISSUE_PREPARATION="OWNED_ACCEPTANCE_REISSUE_ACCOUNT_VERIFICATION_V1";
    static final String ACCEPTANCE_REISSUE_EXECUTION="OWNED_ACCEPTANCE_REISSUE_ACCOUNT_EXECUTION_V1";
    static final String ACCEPTANCE_REISSUE_COORDINATOR="bin/opening-acceptance-reissue-collector.py";
    static final String ACCEPTANCE_REISSUE_SEED_SQL="SELECT 'merchant',HEX(id),HEX(merchant_no),HEX(name),HEX(status) FROM merchant WHERE id=899850900;\n"
            +"SELECT 'shop',HEX(id),HEX(merchant_id),HEX(name),HEX(status),HEX(business_status) FROM shop WHERE id=899850901;\n"
            +"SELECT 'admin_user',HEX(id),HEX(merchant_id),HEX(username),HEX(password_hash),HEX(is_super),HEX(status),HEX(scope_mode),HEX(token_version),HEX(authorization_version) FROM admin_user WHERE id=899850902;\n"
            +"SELECT 'platform_user',HEX(id),HEX(username),HEX(password_hash),HEX(real_name),HEX(status),HEX(token_version) FROM platform_user WHERE id=899850903;\n";
    // GRANTEE values carry literal single quotes — compare via double-quoted strings (default sql_mode),
    // otherwise the concatenated predicate is invalid SQL.
    static final String ACCEPTANCE_REISSUE_ACCOUNT_SQL="SELECT JSON_ARRAY(GRANTEE,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.user_privileges WHERE GRANTEE=\"'"+ACCEPTANCE_GRANTEE+"\";\n"
            +"SELECT JSON_ARRAY(GRANTEE,TABLE_SCHEMA,PRIVILEGE_TYPE,IS_GRANTABLE) FROM information_schema.schema_privileges WHERE GRANTEE=\"'"+ACCEPTANCE_GRANTEE+"\" AND TABLE_SCHEMA='"+ACCEPTANCE_DATABASE+"';\n"
            +"SELECT COUNT(*) FROM mysql.user WHERE User='"+ACCEPTANCE_USER+"' AND Host='"+HOST+"';\n";
    static String acceptanceReissueSeedExpectation(){return String.join("\n",
            "merchant|"+hex(ACCEPTANCE_MERCHANT)+"|"+hex("OWNED_ACCEPTANCE901")+"|"+hex("Acceptance lane verification")+"|"+hex(1),
            "shop|"+hex(ACCEPTANCE_SHOP)+"|"+hex(ACCEPTANCE_MERCHANT)+"|"+hex("Acceptance lane shop")+"|"+hex(1)+"|"+hex(0),
            "admin_user|"+hex(ACCEPTANCE_ADMIN)+"|"+hex(ACCEPTANCE_MERCHANT)+"|"+hex("acceptance-local")+"|"+hex("launch-only-no-password")+"|"+hex(1)+"|"+hex(1)+"|"+hex("ALL")+"|"+hex(0)+"|"+hex(0),
            "platform_user|"+hex(ACCEPTANCE_PLATFORM)+"|"+hex("acceptance-platform")+"|"+hex("launch-only-no-password")+"|"+hex("Acceptance lane platform operator")+"|"+hex(1)+"|"+hex(0))+"\n";}
    static String aggregateSql(String table,List<String> columns){
        var cells=columns.stream().map(c->"HEX(`"+c+"`)").collect(java.util.stream.Collectors.joining(","));
        return "SELECT CONCAT(COUNT(*),'|',COALESCE(SUM(CRC32(CONCAT_WS('#',"+cells+"))),0)) FROM `"+table+"`";}
    record LockIdentity(String device,String inode,String parentDevice,String parentInode,int descriptor){}
    record Body(int version,String evidenceType,String cycleId,String originManifestHash,OpeningCoverageDiagnosticOwner.Target target,
            LocalHost localHost,String coordinatorHash,String maintenanceSessionId,OpeningLocalOwnedOrigin.ServerProcess coordinatorProcess,
            LockIdentity lock,long acquiredAt,long intervalStart,long intervalEnd,ArtifactRef beforeSeed,ArtifactRef seedEvent,
            ArtifactRef afterSeed,ArtifactRef accountPreparation,ArtifactRef finalSnapshot,ArtifactRef processInventory){}
    record Snapshot(int version,String evidenceType,OpeningCoverageDiagnosticOwner.Target target,long startedAt,long completedAt,
            List<ArtifactRef> events){Snapshot{events=List.copyOf(events);}}
    record AccountPreparation(int version,String evidenceType,String templateHash,String actualInputHash,long startedAt,long completedAt,
            int exitCode,ArtifactRef execution,ArtifactRef beforeInventory,ArtifactRef afterInventory){}
    record AccountExecution(int version,String evidenceType,List<String> command,String templateHash,String credentialHash,
            String actualInputHash,long startedAt,long completedAt,int exitCode,String stdoutHash,String stderrHash){AccountExecution{command=List.copyOf(command);}}
    record Inventory(int version,String evidenceType,long startedAt,long completedAt,Map<String,ArtifactRef> queries){Inventory{queries=ordered(queries);}}
    record Processes(int version,String evidenceType,long capturedAt,ArtifactRef connections,ArtifactRef transactions,
            ArtifactRef operatingSystem,List<OpeningLocalOwnedOrigin.ServerProcess> relevantProcesses,List<OpeningLocalOwnedOrigin.ServerProcess> otherProcesses){Processes{relevantProcesses=List.copyOf(relevantProcesses);otherProcesses=List.copyOf(otherProcesses);}}
    record OperatingSystem(int version,String evidenceType,List<String> command,long startedAt,long completedAt,int exitCode,String stdout,String stderrHash){OperatingSystem{command=List.copyOf(command);}}
    private record Image(Map<String,String> schemas,Map<String,OpeningLocalOwnedOrigin.TableState> rows,Map<String,List<String>> rawRows,
            Map<String,List<String>> columns,long started,long completed){}
    private record InventoryImage(Map<String,List<List<String>>> values,long started,long completed){}
    static final class VerifiedProfileCustody {
        final VerifiedProfilePackage approvedPackage;final OpeningLocalOwnedOrigin origin;final Body body;
        final Map<String,ReadFile> files;
        final FrozenFiles frozen;
        private VerifiedProfileCustody(VerifiedProfilePackage p,OpeningLocalOwnedOrigin o,Body b,Map<String,ReadFile> f){
            approvedPackage=p;origin=o;body=b;files=Collections.unmodifiableMap(new LinkedHashMap<>(f));
            frozen=mergeFiles(List.of(p.frozen,o.frozen),files.values().stream().map(ReadFile::file).toList(),b.localHost.ownerUid());
        }
        boolean unchanged(){return frozen.unchanged();}
        void matchLauncher(OpeningLocalLauncherIdentity.Current launcher){
            matchLauncher(launcher,System.nanoTime(),STARTUP_BUDGET_NANOS);
        }
        void matchLauncher(OpeningLocalLauncherIdentity.Current launcher,long started,long limit){
            check(launcher!=null&&launcher.unchanged(started,limit)&&launcher.pid.equals(body.coordinatorProcess.pid())&&launcher.startedAt==body.coordinatorProcess.startedAt());
            liveLock(body,approvedPackage.jar.file().trustedRoot(),launcher.uid);
            withinBudget(started,limit);
        }
    }
    static VerifiedProfileCustody read(VerifiedProfilePackage approved,long now){
        check(approved!=null);
        // The approval evidence type selects the origin variant; the PROFILE construction stays verbatim.
        boolean acceptance=ACCEPTANCE_EVIDENCE.equals(approved.approval.evidenceType());
        return readAt(approved,acceptance?OpeningLocalOwnedOrigin.readAcceptance(approved.jar.file().trustedRoot(),ACCEPTANCE_DATABASE,approved.approval.ownerUid())
                :OpeningLocalOwnedOrigin.read(approved.jar.file().trustedRoot(),DATABASE,approved.approval.ownerUid()),now);
    }
    private static VerifiedProfileCustody readAt(VerifiedProfilePackage approved,OpeningLocalOwnedOrigin origin,long now){
        try{
            check(approved!=null&&origin!=null&&approved.unchanged());var a=approved.approval;validateApproval(a,a.ownerUid(),now);
            boolean acceptance=ACCEPTANCE_EVIDENCE.equals(a.evidenceType());
            var files=new LinkedHashMap<String,ReadFile>();var body=exact(read(approved,a.custodyEvidence(),files),Body.class);
            // §5.2 reissue dispatch: an acceptance approval whose custody body is a reissue session verifies
            // against the existing origin with zero DB mutation. First-issue and PROFILE branches stay verbatim.
            if(acceptance&&ACCEPTANCE_REISSUE_BODY.equals(body.evidenceType()))return readAtReissue(approved,origin,now,body,files);
            header(body,approved,origin,now,acceptance);
            var coordinatorPath=acceptance?ACCEPTANCE_COORDINATOR:COORDINATOR;
            var coordinator=readExpected(approved.jar.file().trustedRoot(),coordinatorPath,a.coordinatorHash(),a.ownerUid());files.put(coordinatorPath,coordinator);
            var before=snapshot(approved,body.beforeSeed,origin,files,acceptance);var after=snapshot(approved,body.afterSeed,origin,files,acceptance);var last=snapshot(approved,body.finalSnapshot,origin,files,acceptance);
            check(before.rows.equals(origin.snapshot));
            for(String table:before.rows.keySet()){
                boolean seeded=acceptance?ACCEPTANCE_SEED_TABLES.contains(table):Set.of("merchant","shop","admin_user").contains(table);
                if(seeded&&acceptance){check(normalizeAutoIncrement(before.schemas.get(table)).equals(normalizeAutoIncrement(after.schemas.get(table))));seedRow(table,before,after,true);}
                else if(seeded)seedRow(table,before,after,false);else check(before.rows.get(table).equals(after.rows.get(table)));
                check(table.equals("merchant")?normalizeAutoIncrement(before.schemas.get(table)).equals(normalizeAutoIncrement(after.schemas.get(table))):before.schemas.get(table).equals(after.schemas.get(table)));
            }
            check(last.rows.equals(after.rows)&&last.schemas.equals(after.schemas));
            var seed=event(approved,body.seedEvent,files);expect(seed,acceptance?"acceptance-seed":"profile-seed",origin.manifest.target().database(),acceptance?ACCEPTANCE_SEED_SQL:SEED_SQL);check(seed.stdout().isEmpty());
            var account=exact(read(approved,body.accountPreparation,files),AccountPreparation.class);
            check(account.version==1&&account.evidenceType.equals(acceptance?ACCEPTANCE_PREPARATION:"PROFILE_ACCOUNT_PREPARATION_V1")
                    &&account.templateHash.equals(hash(acceptance?ACCEPTANCE_ACCOUNT_TEMPLATE:ACCOUNT_TEMPLATE))&&account.exitCode==0);sha(account.actualInputHash);
            accountExecution(approved,account,files,acceptance);
            var inventoryBefore=inventory(approved,account.beforeInventory,files,acceptance);var inventoryAfter=inventory(approved,account.afterInventory,files,acceptance);
            accounts(inventoryBefore.values,inventoryAfter.values,acceptance);
            check(body.intervalStart<=before.started&&before.completed<=seed.startedAt()&&seed.completedAt()<=after.started
                    &&after.completed<=inventoryBefore.started&&inventoryBefore.completed<=account.startedAt&&account.startedAt<=account.completedAt
                    &&account.completedAt<=inventoryAfter.started&&inventoryAfter.completed<=last.started&&last.completed<=body.intervalEnd);
            var processes=exact(read(approved,body.processInventory,files),Processes.class);processes(approved,processes,body,origin,inventoryAfter.values,last.completed,files,acceptance);
            check(last.completed<=processes.capturedAt&&processes.capturedAt<=body.intervalEnd);
            var result=new VerifiedProfileCustody(approved,origin,body,files);check(result.unchanged());return result;
        }catch(Exception e){var x=untrusted();x.initCause(e);throw x;}
    }
    private static void header(Body b,VerifiedProfilePackage p,OpeningLocalOwnedOrigin o,long now,boolean acceptance){
        var a=p.approval;check(b.version==1&&b.evidenceType.equals(acceptance?ACCEPTANCE_BODY:"OWNED_PROFILE_CUSTODY_V1")
                &&b.cycleId.equals(acceptance?ACCEPTANCE_CYCLE:CYCLE)
                &&b.originManifestHash.equals(a.originManifestHash())&&b.originManifestHash.equals(o.approval.manifestHash())
                &&b.target.equals(a.target())&&b.localHost.equals(a.localHost())&&b.coordinatorHash.equals(a.coordinatorHash())
                &&b.coordinatorHash.equals(o.approval.collectorHash())&&b.target.account().equals(acceptance?ACCEPTANCE_ACCOUNT:ACCOUNT+"@"+HOST));
        uuid(b.maintenanceSessionId);check(a.custodyEvidence().relativePath().equals("custody/"+b.maintenanceSessionId+"/custody.json"));
        var t=o.manifest.target();check(t.database().equals(acceptance?ACCEPTANCE_DATABASE:DATABASE)&&t.serverUuid().equals(b.target.serverUuid())&&t.port()==b.target.port()
                &&t.socket().equals(b.target.socket())&&t.dataDirectory().equals(b.target.dataDirectory())&&o.intent.ownerUid().equals(a.ownerUid())
                &&o.intent.serverProcess().pid().equals(b.localHost.serverPid())&&o.intent.serverProcess().startedAt()==b.localHost.serverStartedAt());
        decimal(b.coordinatorProcess.pid(),false);decimal(b.coordinatorProcess.parentPid(),false);
        check(b.coordinatorProcess.executable().equals(OpeningLocalLauncherIdentity.INTERPRETER.toString())
                &&b.coordinatorProcess.startedAt()<=b.acquiredAt&&b.acquiredAt<=o.intent.startedAt()&&b.intervalStart==o.result.completedAt()
                &&b.intervalStart<=b.intervalEnd&&b.intervalEnd<=a.approvedAt()&&a.approvedAt()<=now&&now-b.intervalEnd<=900_000L);
        check(b.lock.descriptor==198);for(String value:List.of(b.lock.device,b.lock.inode,b.lock.parentDevice,b.lock.parentInode))decimal(value,true);
    }
    private static Image snapshot(VerifiedProfilePackage p,ArtifactRef ref,OpeningLocalOwnedOrigin origin,Map<String,ReadFile> files,boolean acceptance){
        String db=origin.manifest.target().database();
        var s=exact(read(p,ref,files),Snapshot.class);check(s.version==1&&s.evidenceType.equals(acceptance?ACCEPTANCE_SNAPSHOT:"PROFILE_DATABASE_SNAPSHOT_V1")
                &&s.target.equals(origin.manifest.target())&&s.startedAt<=s.completedAt&&s.events.size()==1+2*origin.snapshot.size()+EMPTY_METADATA.size()+1);
        int at=0;var columns=event(p,s.events.get(at++),files);expect(columns,"all-columns",db,COLUMNS);
        var originColumns=origin.files.entrySet().stream().filter(e->e.getKey().startsWith("events/"))
                .map(e->exact(e.getValue().text(),OpeningLocalOwnedOrigin.Event.class)).filter(e->e.label().equals("all-columns")).toList();
        check(originColumns.size()==1&&columns.stdout().equals(originColumns.get(0).stdout()));
        var names=new TreeMap<String,List<String>>();for(String line:columns.stdout().stripTrailing().split("\n")){
            String[] parts=line.split("\t",-1);check(parts.length==2&&parts[0].matches("[a-z][a-z0-9_]*")&&parts[1].matches("[a-z][a-z0-9_]*"));
            var list=names.computeIfAbsent(parts[0],k->new ArrayList<>());check(!list.contains(parts[1]));list.add(parts[1]);}
        check(names.keySet().equals(origin.snapshot.keySet())&&names.size()==(acceptance?97:92));var schema=new TreeMap<String,String>();var rows=new TreeMap<String,OpeningLocalOwnedOrigin.TableState>();var rawRows=new TreeMap<String,List<String>>();
        long previous=s.startedAt;check(columns.startedAt()>=previous);previous=columns.completedAt();
        for(var table:names.entrySet()){
            String name=table.getKey();var create=event(p,s.events.get(at++),files);expect(create,"schema-"+name,db,"SHOW CREATE TABLE `"+name+"`");
            check(create.startedAt()>=previous);previous=create.completedAt();schema.put(name,create.stdout());
            var data=event(p,s.events.get(at++),files);expect(data,"rows-"+name,db,"SELECT JSON_ARRAY("+String.join(",",table.getValue().stream().map(c->"HEX(`"+c+"`)").toList())+") FROM `"+name+"`");
            check(data.startedAt()>=previous);previous=data.completedAt();var sorted=new ArrayList<>(data.stdout().lines().toList());Collections.sort(sorted);
            rawRows.put(name,List.copyOf(sorted));
            rows.put(name,new OpeningLocalOwnedOrigin.TableState(sorted.size(),hash(String.join("\n",sorted))));
        }
        for(String label:new TreeSet<>(EMPTY_METADATA.keySet())){var e=event(p,s.events.get(at++),files);expect(e,label,db,EMPTY_METADATA.get(label));check(e.stdout().isEmpty()&&e.startedAt()>=previous);previous=e.completedAt();}
        var scheduler=event(p,s.events.get(at),files);expect(scheduler,"scheduler",null,"SELECT @@event_scheduler");check(scheduler.stdout().equals("OFF\n")&&scheduler.startedAt()>=previous&&scheduler.completedAt()<=s.completedAt);
        // The initial image is compared separately with the origin's actual SHOW CREATE outputs.
        if(rows.equals(origin.snapshot))for(String name:names.keySet()){
            var original=exact(origin.files.get("schema/"+name+".json").text(),OpeningLocalOwnedOrigin.Schema.class);check(schema.get(name).equals(original.showCreate()+"\n"));}
        return new Image(schema,rows,rawRows,names,s.startedAt,s.completedAt);
    }
    private static void seedRow(String table,Image before,Image after,boolean acceptance){
        var old=before.rawRows.get(table);var current=new ArrayList<>(after.rawRows.get(table));check(current.size()==old.size()+1);
        for(String row:old)check(current.remove(row));check(current.size()==1);
        var values=com.dining.saas.module.merchant.dto.ShopResourceInput.strict(current.get(0));var columns=after.columns.get(table);
        check(values.isArray()&&values.size()==columns.size());var expected=new LinkedHashMap<String,String>();
        if(acceptance){
            expected.put("id",hex(table.equals("merchant")?ACCEPTANCE_MERCHANT:table.equals("shop")?ACCEPTANCE_SHOP:table.equals("admin_user")?ACCEPTANCE_ADMIN:ACCEPTANCE_PLATFORM));expected.put("status",hex(1));
            if(table.equals("merchant")){expected.put("merchant_no",hex("OWNED_ACCEPTANCE901"));expected.put("name",hex("Acceptance lane verification"));}
            else if(table.equals("shop")){expected.put("merchant_id",hex(ACCEPTANCE_MERCHANT));expected.put("name",hex("Acceptance lane shop"));expected.put("business_status",hex(0));}
            else if(table.equals("admin_user")){expected.put("merchant_id",hex(ACCEPTANCE_MERCHANT));expected.put("username",hex("acceptance-local"));expected.put("password_hash",hex("launch-only-no-password"));expected.put("is_super",hex(1));expected.put("scope_mode",hex("ALL"));expected.put("token_version",hex(0));expected.put("authorization_version",hex(0));}
            else{expected.put("username",hex("acceptance-platform"));expected.put("password_hash",hex("launch-only-no-password"));expected.put("real_name",hex("Acceptance lane platform operator"));expected.put("token_version",hex(0));}
        }else{
            expected.put("id",hex(table.equals("merchant")?MERCHANT:table.equals("shop")?SHOP:ADMIN));expected.put("status",hex(1));
            if(table.equals("merchant")){expected.put("merchant_no",hex("OWNED_PROFILE005"));expected.put("name",hex("Profile local verification"));}
            else{
                expected.put("merchant_id",hex(MERCHANT));
                if(table.equals("shop")){expected.put("name",hex("Profile local shop"));expected.put("business_status",hex(0));}
                else{expected.put("username",hex("profile-local"));expected.put("password_hash",hex("launch-only-no-password"));expected.put("is_super",hex(1));expected.put("scope_mode",hex("ALL"));expected.put("token_version",hex(0));expected.put("authorization_version",hex(0));}
            }
        }
        for(var entry:expected.entrySet()){int index=columns.indexOf(entry.getKey());check(index>=0&&values.get(index).isTextual()&&values.get(index).textValue().equals(entry.getValue()));}
    }
    private static String hex(long value){return Long.toHexString(value).toUpperCase(Locale.ROOT);}
    private static String hex(String value){return HexFormat.of().withUpperCase().formatHex(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    private static void accountExecution(VerifiedProfilePackage p,AccountPreparation a,Map<String,ReadFile> files,boolean acceptance){
        var e=exact(read(p,a.execution,files),AccountExecution.class);sha(e.credentialHash);
        check(e.version==1&&e.evidenceType.equals(acceptance?ACCEPTANCE_EXECUTION:"PROFILE_ACCOUNT_EXECUTION_V1")&&e.command.equals(List.of(
                "/opt/homebrew/Cellar/mysql/9.3.0/bin/mysql","--no-defaults","--socket="+(acceptance?ACCEPTANCE_ROOT:CYCLE_ROOT)+"/mysql.sock","-uroot","-N","-B","--raw","--binary-mode"))
                &&e.templateHash.equals(a.templateHash)&&e.actualInputHash.equals(a.actualInputHash)&&e.startedAt==a.startedAt&&e.completedAt==a.completedAt
                &&e.exitCode==0&&e.stdoutHash.equals(hash(""))&&e.stderrHash.equals(hash("")));
        String credential=acceptance?ACCEPTANCE_CREDENTIAL:"private/profile-owned005-password",template=acceptance?ACCEPTANCE_ACCOUNT_TEMPLATE:ACCOUNT_TEMPLATE;
        var secret=readExpected(p.jar.file().trustedRoot(),credential,e.credentialHash,p.approval.ownerUid());
        check(secret.text().matches("[A-Za-z0-9_-]{48}")&&hash(template.replace("<private-generated-password>","'"+secret.text()+"'")).equals(e.actualInputHash));
        files.put(credential,new ReadFile(secret.file(),"[PRIVATE]"));
    }
    private static InventoryImage inventory(VerifiedProfilePackage p,ArtifactRef ref,Map<String,ReadFile> files,boolean acceptance){
        var inventory=exact(read(p,ref,files),Inventory.class);check(inventory.version==1&&inventory.evidenceType.equals(acceptance?ACCEPTANCE_INVENTORY:"PROFILE_ACCOUNT_INVENTORY_V1")
                &&inventory.startedAt<=inventory.completedAt&&inventory.queries.keySet().equals(INVENTORY.keySet()));
        var result=new TreeMap<String,List<List<String>>>();for(String label:new TreeSet<>(INVENTORY.keySet())){
            var e=event(p,inventory.queries.get(label),files);expect(e,label,null,INVENTORY.get(label));check(e.startedAt()>=inventory.startedAt&&e.completedAt()<=inventory.completedAt);result.put(label,lines(e.stdout()));}
        return new InventoryImage(result,inventory.startedAt,inventory.completedAt);
    }
    private static void accounts(Map<String,List<List<String>>> before,Map<String,List<List<String>>> after,boolean acceptance){
        var expected=new HashMap<String,Set<List<String>>>();for(String label:INVENTORY.keySet())expected.put(label,new HashSet<>());
        String account=acceptance?ACCEPTANCE_USER:ACCOUNT,grantee=acceptance?ACCEPTANCE_GRANTEE:GRANTEE,database=acceptance?ACCEPTANCE_DATABASE:DATABASE,grantDatabase=acceptance?ACCEPTANCE_GRANT_DATABASE:GRANT_DATABASE;
        expected.get("users").add(List.of(account,HOST,"caching_sha2_password","N","N"));
        expected.get("global").add(List.of(grantee,"USAGE","NO"));
        if(acceptance)for(String privilege:List.of("SELECT","INSERT","UPDATE","DELETE","LOCK TABLES"))expected.get("schema").add(List.of(grantee,grantDatabase,privilege,"NO"));
        else{
            for(String privilege:List.of("SELECT","LOCK TABLES"))expected.get("schema").add(List.of(grantee,grantDatabase,privilege,"NO"));
            for(String table:List.of("opening_request","shop_opening_profile","opening_source_revision","admin_operation_log"))expected.get("table").add(List.of(grantee,database,table,"INSERT","NO"));
            for(String table:List.of("shop_opening_profile","opening_source_revision"))expected.get("table").add(List.of(grantee,database,table,"UPDATE","NO"));
        }
        for(String label:INVENTORY.keySet()){
            var old=new HashSet<>(before.get(label));var current=new HashSet<>(after.get(label));check(old.size()==before.get(label).size()&&current.size()==after.get(label).size());
            check(old.stream().noneMatch(r->r.contains(account)||r.contains(grantee)));var wanted=new HashSet<>(old);wanted.addAll(expected.get(label));check(wanted.equals(current));
        }
    }
    private static void processes(VerifiedProfilePackage p,Processes processes,Body b,OpeningLocalOwnedOrigin origin,
            Map<String,List<List<String>>> accounts,long afterSnapshot,Map<String,ReadFile> files,boolean acceptance){
        check(processes.version==1&&processes.evidenceType.equals(acceptance?ACCEPTANCE_PROCESSES:"PROFILE_PROCESS_INVENTORY_V1"));
        var connections=event(p,processes.connections,files);expect(connections,"all-connections",null,PROCESS_SQL);
        var transactions=event(p,processes.transactions,files);expect(transactions,"all-transactions",null,TRANSACTIONS_SQL);check(transactions.stdout().isEmpty());
        check(afterSnapshot<=connections.startedAt()&&connections.completedAt()<=transactions.startedAt()&&transactions.completedAt()<=processes.capturedAt);
        String database=acceptance?ACCEPTANCE_DATABASE:DATABASE,account=acceptance?ACCEPTANCE_USER:ACCOUNT;
        var writers=possibleWriters(accounts,database);
        for(var row:lines(connections.stdout())){check(row.size()==5&&!row.get(1).equals("root")&&!row.get(1).equals(account)&&!writers.contains(row.get(1))&&!row.get(3).equals(database));}
        check(processes.relevantProcesses.size()==2);var ids=new HashSet<String>();boolean coordinator=false,server=false;
        for(var process:processes.relevantProcesses){decimal(process.pid(),false);decimal(process.parentPid(),false);absolute(process.executable());check(ids.add(process.pid())&&process.startedAt()<=processes.capturedAt);
            coordinator|=process.equals(b.coordinatorProcess);server|=process.equals(origin.intent.serverProcess());}
        check(coordinator&&server);
        var os=exact(read(p,processes.operatingSystem,files),OperatingSystem.class);
        check(os.version==1&&os.evidenceType.equals(acceptance?ACCEPTANCE_OS:"PROFILE_OS_PROCESSES_V1")&&os.command.equals(List.of("/bin/ps","-wwaxo","pid=,ppid=,comm="))
                &&transactions.completedAt()<=os.startedAt&&os.startedAt<=os.completedAt&&os.completedAt<=processes.capturedAt&&os.exitCode==0&&os.stderrHash.equals(hash("")));
        var observed=new HashMap<String,List<String>>();var extras=new TreeMap<String,String>();
        var others=new HashMap<String,OpeningLocalOwnedOrigin.ServerProcess>();
        check(processes.otherProcesses.size()<=128);
        for(var process:processes.otherProcesses){decimal(process.pid(),false);decimal(process.parentPid(),false);absolute(process.executable());
            check(!ids.contains(process.pid())&&process.startedAt()<=os.startedAt&&others.put(process.pid(),process)==null);}
        for(String line:os.stdout.lines().toList()){
            var fields=line.strip().split("\\s+",3);check(fields.length==3&&!fields[2].isBlank()&&fields[2].indexOf(0)<0);decimal(fields[0],false);decimal(fields[1],true);
            check(observed.put(fields[0],List.of(fields[1],fields[2]))==null);
            String name=Path.of(fields[2]).getFileName().toString().toLowerCase(Locale.ROOT);
            if(!ids.contains(fields[0])&&(name.equals("java")||name.startsWith("python")||name.startsWith("mysql"))){
                var actual=others.get(fields[0]);check(actual!=null&&actual.parentPid().equals(fields[1]));processCommand(actual.executable(),fields[2]);extras.put(fields[0],actual.executable());}
        }
        check(others.keySet().equals(extras.keySet()));
        for(var process:processes.relevantProcesses){var raw=observed.get(process.pid());check(raw!=null&&raw.get(0).equals(process.parentPid())&&process.startedAt()<=os.startedAt);processCommand(process.executable(),raw.get(1));}
        // The root explicitly reviews other Java/Python/MySQL processes in this frozen OS inventory.
        check(extras.equals(p.approval.allowedOtherProcesses()));
    }
    static void processCommand(String actual,String observed){
        absolute(actual);check(observed!=null&&!observed.isBlank());
        if(actual.equals(observed))return;
        var command=Path.of(observed);
        if(!command.isAbsolute()){check(observed.equals(Path.of(actual).getFileName().toString()));return;}
        try{check(command.toRealPath().toString().equals(actual));}catch(Exception e){var x=untrusted();x.initCause(e);throw x;}
    }
    private static Set<String> possibleWriters(Map<String,List<List<String>>> inventory,String database){
        var writers=new HashSet<String>();
        for(var row:inventory.get("global")){check(row.size()==3);if(!Set.of("USAGE","SELECT","SHOW DATABASES","PROCESS","REPLICATION CLIENT").contains(row.get(1)))writers.add(granteeUser(row.get(0)));}
        for(var row:inventory.get("dynamic")){check(row.size()==4);writers.add(row.get(0));}
        for(String scope:List.of("schema","table","column"))for(var row:inventory.get(scope)){
            check(row.size()==(scope.equals("schema")?4:scope.equals("table")?5:6));String privilege=row.get(row.size()-2);
            if(schemaMatches(row.get(1),database)&&!privilege.equals("SELECT"))writers.add(granteeUser(row.get(0)));
        }
        // Roles and proxy delegation are transitive and can be activated after a connection is sampled.
        boolean changed;do{changed=false;
            for(var row:inventory.get("roles")){check(row.size()==5);if(writers.contains(row.get(0)))changed|=writers.add(row.get(2));}
            for(var row:inventory.get("proxies")){check(row.size()==5);if(writers.contains(row.get(2)))changed|=writers.add(row.get(0));}
        }while(changed);
        return writers;
    }
    private static String granteeUser(String value){
        var match=java.util.regex.Pattern.compile("'([^']+)'@'([^']+)'").matcher(value);check(match.matches());return match.group(1);
    }
    private static boolean schemaMatches(String pattern,String database){
        StringBuilder regex=new StringBuilder();boolean escaped=false;
        for(char c:pattern.toCharArray()){if(escaped){regex.append(java.util.regex.Pattern.quote(String.valueOf(c)));escaped=false;}
            else if(c=='\\')escaped=true;else if(c=='%')regex.append(".*");else if(c=='_')regex.append('.');else regex.append(java.util.regex.Pattern.quote(String.valueOf(c)));}
        check(!escaped);return database.matches(regex.toString());
    }
    private static void liveLock(Body b,Path root,String uid){
        try{Path path=resolve(root,"locks/"+b.target().database()+".lock",uid);check(b.lock.device.equals(String.valueOf(Files.getAttribute(path,"unix:dev")))&&b.lock.inode.equals(String.valueOf(Files.getAttribute(path,"unix:ino")))
                    &&b.lock.parentDevice.equals(String.valueOf(Files.getAttribute(path.getParent(),"unix:dev")))&&b.lock.parentInode.equals(String.valueOf(Files.getAttribute(path.getParent(),"unix:ino"))));}
        catch(Exception e){throw untrusted();}
    }
    private static String normalizeAutoIncrement(String value){return value.replaceAll(" AUTO_INCREMENT=[0-9]+","");}
    private static List<List<String>> lines(String raw){
        try{var rows=new ArrayList<List<String>>();for(String line:raw.lines().toList()){
            var tree=com.dining.saas.module.merchant.dto.ShopResourceInput.strict(line);check(tree.isArray());var row=new ArrayList<String>();
            for(var cell:tree){check(cell.isTextual()||cell.isIntegralNumber());row.add(cell.asText());}rows.add(List.copyOf(row));}return List.copyOf(rows);
        }catch(Exception e){var x=untrusted();x.initCause(e);throw x;}
    }
    private static OpeningLocalOwnedOrigin.Event event(VerifiedProfilePackage p,ArtifactRef ref,Map<String,ReadFile> files){
        var event=exact(read(p,ref,files),OpeningLocalOwnedOrigin.Event.class);check(event.exitCode()==0&&event.startedAt()<=event.completedAt());return event;
    }
    private static void expect(OpeningLocalOwnedOrigin.Event e,String label,String database,String sql){check(e.label().equals(label)&&Objects.equals(e.database(),database)&&e.sql().equals(sql));}
    private static String read(VerifiedProfilePackage p,ArtifactRef ref,Map<String,ReadFile> files){
        artifact(ref);check(ref.kind().equals("CUSTODY"));var file=OpeningLocalBootstrapFiles.read(p.jar.file().trustedRoot(),ref,p.approval.ownerUid());
        var old=files.putIfAbsent(ref.relativePath(),file);check(old==null||old.equals(file));return file.text();
    }
    /** §5.2 reissue custody verification: reuse the existing origin, zero DB mutation, same-instance B1 anchor.
     * Approval/packaging/verification citations are validated by the shared readAt prologue before dispatch. */
    private static VerifiedProfileCustody readAtReissue(VerifiedProfilePackage approved,OpeningLocalOwnedOrigin origin,long now,Body b,Map<String,ReadFile> files){
        try{
            var a=approved.approval;
            check(b.version==1&&b.cycleId.equals(ACCEPTANCE_CYCLE)&&b.originManifestHash.equals(a.originManifestHash())
                    &&b.originManifestHash.equals(origin.approval.manifestHash())&&b.target.equals(a.target())
                    &&b.coordinatorHash.equals(a.coordinatorHash())&&b.target.account().equals(ACCEPTANCE_ACCOUNT));
            var collector=readExpected(approved.jar.file().trustedRoot(),ACCEPTANCE_REISSUE_COORDINATOR,b.coordinatorHash(),a.ownerUid());files.put(ACCEPTANCE_REISSUE_COORDINATOR,collector);
            uuid(b.maintenanceSessionId);check(a.custodyEvidence().relativePath().equals("custody/"+b.maintenanceSessionId+"/custody.json"));
            var t=origin.manifest.target();check(t.database().equals(ACCEPTANCE_DATABASE)&&t.serverUuid().equals(b.target.serverUuid())&&t.port()==b.target.port()
                    &&t.socket().equals(b.target.socket())&&t.dataDirectory().equals(b.target.dataDirectory())&&origin.intent.ownerUid().equals(a.ownerUid())
                    &&origin.intent.serverProcess().pid().equals(b.localHost.serverPid())&&origin.intent.serverProcess().startedAt()==b.localHost.serverStartedAt());
            decimal(b.coordinatorProcess.pid(),false);decimal(b.coordinatorProcess.parentPid(),false);
            check(b.coordinatorProcess.executable().equals(OpeningLocalLauncherIdentity.INTERPRETER.toString())
                    &&b.coordinatorProcess.startedAt()<=b.acquiredAt&&origin.intent.startedAt()<=b.acquiredAt
                    &&b.intervalStart==origin.result.completedAt()&&b.intervalStart<=b.intervalEnd&&b.intervalEnd<=a.approvedAt()
                    &&a.approvedAt()<=now&&now-b.intervalEnd<=900_000L);
            check(b.lock.descriptor==198);for(String value:List.of(b.lock.device,b.lock.inode,b.lock.parentDevice,b.lock.parentInode))decimal(value,true);
            var before=reissueSnapshot(approved,b.beforeSeed,origin,files);var after=reissueSnapshot(approved,b.afterSeed,origin,files);var last=reissueSnapshot(approved,b.finalSnapshot,origin,files);
            // §5.2: the reissue window is read-only — schemas and non-seed aggregates must be identical across the window.
            check(before.schemas.equals(after.schemas)&&before.rawRows.equals(after.rawRows));
            check(last.schemas.equals(after.schemas)&&last.rawRows.equals(after.rawRows));
            reissueSeedRows(after,after.columns);
            var seed=event(approved,b.seedEvent,files);expect(seed,"acceptance-reissue-seed-verification",origin.manifest.target().database(),ACCEPTANCE_REISSUE_SEED_SQL);
            check(seed.stdout().equals(acceptanceReissueSeedExpectation()));
            var account=exact(read(approved,b.accountPreparation,files),AccountPreparation.class);
            check(account.version==1&&account.evidenceType.equals(ACCEPTANCE_REISSUE_PREPARATION)&&account.templateHash.equals(hash(ACCEPTANCE_ACCOUNT_TEMPLATE))&&account.exitCode==0);
            reissueAccountExecution(approved,account,files);
            var inventoryBefore=inventory(approved,account.beforeInventory,files,true);var inventoryAfter=inventory(approved,account.afterInventory,files,true);
            check(inventoryBefore.values.equals(inventoryAfter.values));reissueAccounts(inventoryAfter.values);
            check(b.intervalStart<=before.started&&before.completed<=seed.startedAt()&&seed.completedAt()<=after.started
                    &&after.completed<=inventoryBefore.started&&inventoryBefore.completed<=account.startedAt&&account.startedAt<=account.completedAt
                    &&account.completedAt<=inventoryAfter.started&&inventoryAfter.completed<=last.started&&last.completed<=b.intervalEnd);
            var processes=exact(read(approved,b.processInventory,files),Processes.class);processes(approved,processes,b,origin,inventoryAfter.values,last.completed,files,true);
            check(last.completed<=processes.capturedAt&&processes.capturedAt<=b.intervalEnd);
            var result=new VerifiedProfileCustody(approved,origin,b,files);check(result.unchanged());return result;
        }catch(Exception e){var x=untrusted();x.initCause(e);throw x;}
    }
    /** Reissue snapshot: identical event skeleton to the first-issue capture, but non-seed tables carry a
     * count+aggregate line (§5.2 允许计数+聚合) and every schema is compared against the origin (normalized). */
    private static Image reissueSnapshot(VerifiedProfilePackage p,ArtifactRef ref,OpeningLocalOwnedOrigin origin,Map<String,ReadFile> files){
        try{
            String db=origin.manifest.target().database();
            var s=exact(read(p,ref,files),Snapshot.class);check(s.version==1&&s.evidenceType.equals(ACCEPTANCE_REISSUE_SNAPSHOT)
                    &&s.target.equals(origin.manifest.target())&&s.startedAt<=s.completedAt&&s.events.size()==1+2*origin.snapshot.size()+EMPTY_METADATA.size()+1);
            int at=0;var columns=event(p,s.events.get(at++),files);expect(columns,"all-columns",db,COLUMNS);
            var originColumns=origin.files.entrySet().stream().filter(e->e.getKey().startsWith("events/"))
                    .map(e->exact(e.getValue().text(),OpeningLocalOwnedOrigin.Event.class)).filter(e->e.label().equals("all-columns")).toList();
            check(originColumns.size()==1&&columns.stdout().equals(originColumns.get(0).stdout()));
            var names=new TreeMap<String,List<String>>();for(String line:columns.stdout().stripTrailing().split("\n")){
                String[] parts=line.split("\t",-1);check(parts.length==2&&parts[0].matches("[a-z][a-z0-9_]*")&&parts[1].matches("[a-z][a-z0-9_]*"));
                var list=names.computeIfAbsent(parts[0],k->new ArrayList<>());check(!list.contains(parts[1]));list.add(parts[1]);}
            check(names.keySet().equals(origin.snapshot.keySet())&&names.size()==97);
            var schema=new TreeMap<String,String>();var rows=new TreeMap<String,OpeningLocalOwnedOrigin.TableState>();var rawRows=new TreeMap<String,List<String>>();
            long previous=s.startedAt;check(columns.startedAt()>=previous);previous=columns.completedAt();
            for(var table:names.entrySet()){
                String name=table.getKey();var create=event(p,s.events.get(at++),files);expect(create,"schema-"+name,db,"SHOW CREATE TABLE `"+name+"`");
                check(create.startedAt()>=previous);previous=create.completedAt();schema.put(name,create.stdout());
                var original=exact(origin.files.get("schema/"+name+".json").text(),OpeningLocalOwnedOrigin.Schema.class);
                check(normalizeAutoIncrement(create.stdout()).equals(normalizeAutoIncrement(original.showCreate()+"\n")));
                var data=event(p,s.events.get(at++),files);check(data.startedAt()>=previous);previous=data.completedAt();
                var sorted=new ArrayList<String>();
                if(ACCEPTANCE_SEED_TABLES.contains(name)){
                    expect(data,"rows-"+name,db,"SELECT JSON_ARRAY("+String.join(",",table.getValue().stream().map(c->"HEX(`"+c+"`)").toList())+") FROM `"+name+"`");
                    sorted=new ArrayList<>(data.stdout().lines().toList());Collections.sort(sorted);
                }else{
                    expect(data,"rows-"+name,db,aggregateSql(name,table.getValue()));
                    var all=data.stdout().lines().toList();check(all.size()<=1);sorted=new ArrayList<>(all);
                }
                rawRows.put(name,List.copyOf(sorted));
                rows.put(name,new OpeningLocalOwnedOrigin.TableState(sorted.size(),hash(String.join("\n",sorted))));
            }
            for(String label:new TreeSet<>(EMPTY_METADATA.keySet())){var e=event(p,s.events.get(at++),files);expect(e,label,db,EMPTY_METADATA.get(label));check(e.stdout().isEmpty()&&e.startedAt()>=previous);previous=e.completedAt();}
            var scheduler=event(p,s.events.get(at),files);expect(scheduler,"scheduler",null,"SELECT @@event_scheduler");check(scheduler.stdout().equals("OFF\n")&&scheduler.startedAt()>=previous&&scheduler.completedAt()<=s.completedAt);
            return new Image(schema,rows,rawRows,names,s.startedAt,s.completedAt);
        }catch(Exception e){var x=untrusted();x.initCause(e);throw x;}
    }
    /** Literal-pinned seed-row presence: exactly one row per seed table carries the §3⑨ constant cells. */
    private static void reissueSeedRows(Image after,Map<String,List<String>> names){
        for(var table:ACCEPTANCE_SEED_TABLES.stream().sorted().toList()){
            var columns=names.get(table);var idColumn=columns.indexOf("id");
            var expected=reissueExpectedCells(table,columns);check(expected.keySet().stream().allMatch(index->index>=0));
            var matching=after.rawRows.get(table).stream().filter(line->cellsMatch(line,expected)).count();
            check(matching==1&&after.rawRows.get(table).size()>=1);
        }
    }
    private static Map<Integer,String> reissueExpectedCells(String table,List<String> columns){
        return switch(table){
            case "merchant"->Map.of(columns.indexOf("id"),hex(ACCEPTANCE_MERCHANT),columns.indexOf("merchant_no"),hex("OWNED_ACCEPTANCE901"),
                    columns.indexOf("name"),hex("Acceptance lane verification"),columns.indexOf("status"),hex(1));
            case "shop"->Map.of(columns.indexOf("id"),hex(ACCEPTANCE_SHOP),columns.indexOf("merchant_id"),hex(ACCEPTANCE_MERCHANT),
                    columns.indexOf("name"),hex("Acceptance lane shop"),columns.indexOf("status"),hex(1),columns.indexOf("business_status"),hex(0));
            case "admin_user"->Map.of(columns.indexOf("id"),hex(ACCEPTANCE_ADMIN),columns.indexOf("merchant_id"),hex(ACCEPTANCE_MERCHANT),
                    columns.indexOf("username"),hex("acceptance-local"),columns.indexOf("password_hash"),hex("launch-only-no-password"),
                    columns.indexOf("is_super"),hex(1),columns.indexOf("status"),hex(1),columns.indexOf("scope_mode"),hex("ALL"),
                    columns.indexOf("token_version"),hex(0),columns.indexOf("authorization_version"),hex(0));
            default->Map.of(columns.indexOf("id"),hex(ACCEPTANCE_PLATFORM),columns.indexOf("username"),hex("acceptance-platform"),
                    columns.indexOf("password_hash"),hex("launch-only-no-password"),columns.indexOf("real_name"),hex("Acceptance lane platform operator"),
                    columns.indexOf("status"),hex(1),columns.indexOf("token_version"),hex(0));};
    }
    private static boolean cellsMatch(String line,Map<Integer,String> expected){
        try{var tree=com.dining.saas.module.merchant.dto.ShopResourceInput.strict(line);if(!tree.isArray())return false;
            for(var entry:expected.entrySet()){if(entry.getKey()<0||entry.getKey()>=tree.size())return false;
                var cell=tree.get(entry.getKey());if(!cell.isTextual()||!cell.textValue().equals(entry.getValue()))return false;}
            return true;
        }catch(Exception e){return false;}
    }
    /** Reissue account verification: credential file intact, grants equal to the template, inventory unchanged. */
    private static void reissueAccountExecution(VerifiedProfilePackage p,AccountPreparation a,Map<String,ReadFile> files){
        var e=exact(read(p,a.execution,files),AccountExecution.class);
        check(e.version==1&&e.evidenceType.equals(ACCEPTANCE_REISSUE_EXECUTION)&&e.command.equals(List.of(
                "/opt/homebrew/Cellar/mysql/9.3.0/bin/mysql","--no-defaults","--socket="+ACCEPTANCE_ROOT+"/mysql.sock","-uroot","-N","-B","--raw","--binary-mode"))
                &&e.templateHash.equals(a.templateHash)&&e.actualInputHash.equals(a.actualInputHash)&&e.startedAt==a.startedAt&&e.completedAt==a.completedAt
                &&e.exitCode==0&&e.stderrHash.equals(hash("")));
        check(e.actualInputHash.equals(hash(ACCEPTANCE_REISSUE_ACCOUNT_SQL)));
        var credential=readExpected(p.jar.file().trustedRoot(),ACCEPTANCE_CREDENTIAL,e.credentialHash,p.approval.ownerUid());
        check(credential.text().matches("[A-Za-z0-9_-]{48}"));
        files.put(ACCEPTANCE_CREDENTIAL,new ReadFile(credential.file(),"[PRIVATE]"));
    }
    private static void reissueAccounts(Map<String,List<List<String>>> after){
        boolean user=false;var schema=new ArrayList<List<String>>();
        for(var row:after.get("users"))if(row.size()==5&&row.get(0).equals(ACCEPTANCE_USER)&&row.get(1).equals(HOST))user=true;
        for(var row:after.get("schema"))if(row.size()==4&&row.get(0).equals(ACCEPTANCE_GRANTEE)&&row.get(1).equals(ACCEPTANCE_GRANT_DATABASE))schema.add(row);
        check(user&&schema.size()==5);
        for(var privilege:List.of("SELECT","INSERT","UPDATE","DELETE","LOCK TABLES"))
            check(schema.stream().anyMatch(row->row.get(2).equals(privilege)&&row.get(3).equals("NO")));
    }
    private OpeningProfileCustodyEvidence(){}
}
