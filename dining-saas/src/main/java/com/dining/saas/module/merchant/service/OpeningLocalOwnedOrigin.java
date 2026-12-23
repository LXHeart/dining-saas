package com.dining.saas.module.merchant.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapFiles.*;

/** One root-reviewed creation origin. This verifies historical facts, not current custody or a runtime permit. */
final class OpeningLocalOwnedOrigin {
    record Approval(int version,String database,String originId,String manifestHash,String collectorHash,String processProbeHash,
            String sourceDdlHash,String appliedDdlHash,int tableCount,long rowCount,long completedAt) {}
    record Manifest(int version,OpeningCoverageDiagnosticOwner.Target target,String collectorHash,String processProbeHash,String sourceDdlHash,Map<String,String> files){
        Manifest {files=ordered(files);}
    }
    record ServerProcess(String pid,String parentPid,long startedAt,String executable) {}
    record Intent(int version,String evidenceType,String cycleId,String originId,OpeningCoverageDiagnosticOwner.Target target,String ownerUid,
            ServerProcess serverProcess,long startedAt,String collectorHash,String sourceDdlHash,String appliedDdlHash,String decisionId) {}
    record Result(int version,String evidenceType,String cycleId,String originId,OpeningCoverageDiagnosticOwner.Target target,long startedAt,long completedAt,
            int tables,long rows,List<String> neverInstalledTables,String boundary){Result{neverInstalledTables=List.copyOf(neverInstalledTables);}}
    record Empty(boolean databaseExistedBefore,boolean createCompleted,List<String> tables,long capturedAt){Empty{tables=List.copyOf(tables);}}
    record Event(String label,long startedAt,long completedAt,String database,String sql,int exitCode,String stdout,String stderr) {}
    record IndexLine(int sequence,String path,String sha256,long bytes,String label,int exitCode) {}
    record Schema(String table,String showCreate) {}
    record TableState(long rows,String hash) {}
    private static final List<String> NEVER=List.of("shop_rehearsal","shop_rehearsal_event","opening_coverage_environment","opening_source_coverage","opening_coverage_change");
    private static final String PROBE="probe/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java";
    final Approval approval;final Manifest manifest;final Intent intent;final Result result;
    final Map<String,TableState> snapshot;final Map<String,ReadFile> files;
    final FrozenFiles frozen;
    private OpeningLocalOwnedOrigin(Approval approval,Manifest manifest,Intent intent,Result result,Map<String,TableState> snapshot,Map<String,ReadFile> files){
        this.approval=approval;this.manifest=manifest;this.intent=intent;this.result=result;this.snapshot=ordered(snapshot);this.files=ordered(files);
        frozen=freezeFiles(this.files.values().stream().map(ReadFile::file).toList(),intent.ownerUid);
    }
    static Approval approved(){
        try(var input=OpeningLocalOwnedOrigin.class.getResourceAsStream("/opening-local-owned-origin.json")){
            check(input!=null);byte[] bytes=input.readNBytes(MAX_BYTES+1);check(bytes.length<=MAX_BYTES);
            return exact(new String(bytes,StandardCharsets.UTF_8),Approval.class);
        }catch(Exception e){throw untrusted();}
    }
    /** env-trust-20261119 §3⑧ acceptance creation origin; same record shape, frozen acceptance constants. */
    static Approval approvedAcceptance(){
        try(var input=OpeningLocalOwnedOrigin.class.getResourceAsStream("/opening-local-acceptance-origin.json")){
            check(input!=null);byte[] bytes=input.readNBytes(MAX_BYTES+1);check(bytes.length<=MAX_BYTES);
            return exact(new String(bytes,StandardCharsets.UTF_8),Approval.class);
        }catch(Exception e){throw untrusted();}
    }
    static OpeningLocalOwnedOrigin read(Path trustedRoot,String database,String uid){
        var a=approved();check(a.version==1&&a.database.equals(database));uuid(a.originId);timestamp(a.completedAt);
        for(String h:List.of(a.manifestHash,a.collectorHash,a.processProbeHash,a.sourceDdlHash,a.appliedDdlHash))sha(h);
        String prefix="origins/"+database+"/";var files=new LinkedHashMap<String,ReadFile>();
        var root=readExpected(trustedRoot,prefix+"manifest.json",a.manifestHash,uid);files.put("manifest.json",root);
        var manifest=exact(root.text(),Manifest.class);validate(manifest.target);
        check(manifest.version==1&&manifest.target.database().equals(database)&&manifest.target.account().equals("root@localhost")
                &&a.collectorHash.equals(manifest.collectorHash)&&a.processProbeHash.equals(manifest.processProbeHash)&&a.sourceDdlHash.equals(manifest.sourceDdlHash));
        String previous=null;
        for(var ref:manifest.files.entrySet()){
            relative(ref.getKey());sha(ref.getValue());check(previous==null||previous.compareTo(ref.getKey())<0);previous=ref.getKey();
            check(!ref.getKey().equals("manifest.json"));files.put(ref.getKey(),readExpected(trustedRoot,prefix+ref.getKey(),ref.getValue(),uid));
        }
        check(a.collectorHash.equals(file(files,"collector.py").file().sha256())&&a.processProbeHash.equals(file(files,PROBE).file().sha256())
                &&a.sourceDdlHash.equals(file(files,"source-ddl.sql").file().sha256())&&a.appliedDdlHash.equals(file(files,"applied-v421.sql").file().sha256()));
        var intent=exact(file(files,"creation-intent.json").text(),Intent.class);var result=exact(file(files,"result.json").text(),Result.class);
        var empty=exact(file(files,"empty-schema.json").text(),Empty.class);
        check(intent.version==1&&intent.evidenceType.equals("OWNED_NEW_DATABASE_INTENT")&&intent.cycleId.equals(CYCLE)&&intent.originId.equals(a.originId)
                &&intent.target.equals(manifest.target)&&intent.ownerUid.equals(uid)&&intent.decisionId.equals("D-SAAS-DEV-001")
                &&intent.collectorHash.equals(a.collectorHash)&&intent.sourceDdlHash.equals(a.sourceDdlHash)&&intent.appliedDdlHash.equals(a.appliedDdlHash));
        decimal(intent.serverProcess.pid,false);decimal(intent.serverProcess.parentPid,false);absolute(intent.serverProcess.executable);timestamp(intent.serverProcess.startedAt);
        check(Path.of(intent.serverProcess.executable).getFileName().toString().equals("mysqld")&&intent.serverProcess.startedAt<=intent.startedAt);
        check(result.version==1&&result.evidenceType.equals("OWNED_NEW_DATABASE_RESULT")&&result.cycleId.equals(CYCLE)&&result.originId.equals(a.originId)
                &&result.target.equals(manifest.target)&&result.startedAt==intent.startedAt&&result.completedAt==a.completedAt&&result.startedAt<=result.completedAt
                &&result.tables==a.tableCount&&result.rows==a.rowCount&&result.neverInstalledTables.equals(NEVER));
        check(!empty.databaseExistedBefore&&empty.createCompleted&&empty.tables.isEmpty()&&empty.capturedAt>=intent.startedAt&&empty.capturedAt<=result.completedAt);
        Map<String,TableState> snapshot=snapshot(file(files,"after-snapshot.json").text());
        check(snapshot.size()==a.tableCount&&snapshot.values().stream().mapToLong(TableState::rows).sum()==a.rowCount&&Collections.disjoint(snapshot.keySet(),NEVER));
        var events=events(files);verifyEvents(events,files,snapshot,database,intent,result,empty,"apply-frozen-v421","applied-v421.sql",CYCLE_ROOT);
        check(events.get(0).startedAt>=intent.serverProcess.startedAt);
        return new OpeningLocalOwnedOrigin(a,manifest,intent,result,snapshot,files);
    }
    /** env-trust-20261119 §3⑧ acceptance branch: the approval evidence type selects this path; identical
     * verification with the frozen acceptance constants (acceptance cycle/decision, applied v4, ACCEPTANCE_ROOT
     * pin, full 97-table DDL v4 set, empty never-installed list). PROFILE construction above stays verbatim. */
    static OpeningLocalOwnedOrigin readAcceptance(Path trustedRoot,String database,String uid){
        return readAcceptance(trustedRoot,database,uid,approvedAcceptance());
    }
    static OpeningLocalOwnedOrigin readAcceptance(Path trustedRoot,String database,String uid,Approval a){
        check(a.version==1&&a.database.equals(database));uuid(a.originId);timestamp(a.completedAt);
        for(String h:List.of(a.manifestHash,a.collectorHash,a.processProbeHash,a.sourceDdlHash,a.appliedDdlHash))sha(h);
        String prefix="origins/"+database+"/";var files=new LinkedHashMap<String,ReadFile>();
        var root=readExpected(trustedRoot,prefix+"manifest.json",a.manifestHash,uid);files.put("manifest.json",root);
        var manifest=exact(root.text(),Manifest.class);validate(manifest.target);
        check(manifest.version==1&&manifest.target.database().equals(database)&&manifest.target.account().equals("root@localhost")
                &&a.collectorHash.equals(manifest.collectorHash)&&a.processProbeHash.equals(manifest.processProbeHash)&&a.sourceDdlHash.equals(manifest.sourceDdlHash));
        String previous=null;
        for(var ref:manifest.files.entrySet()){
            relative(ref.getKey());sha(ref.getValue());check(previous==null||previous.compareTo(ref.getKey())<0);previous=ref.getKey();
            check(!ref.getKey().equals("manifest.json"));files.put(ref.getKey(),readExpected(trustedRoot,prefix+ref.getKey(),ref.getValue(),uid));
        }
        check(a.collectorHash.equals(file(files,"collector.py").file().sha256())&&a.processProbeHash.equals(file(files,PROBE).file().sha256())
                &&a.sourceDdlHash.equals(file(files,"source-ddl.sql").file().sha256())&&a.appliedDdlHash.equals(file(files,"applied-v4.sql").file().sha256()));
        var intent=exact(file(files,"creation-intent.json").text(),Intent.class);var result=exact(file(files,"result.json").text(),Result.class);
        var empty=exact(file(files,"empty-schema.json").text(),Empty.class);
        check(intent.version==1&&intent.evidenceType.equals("OWNED_NEW_DATABASE_INTENT")&&intent.cycleId.equals(ACCEPTANCE_CYCLE)&&intent.originId.equals(a.originId)
                &&intent.target.equals(manifest.target)&&intent.ownerUid.equals(uid)&&intent.decisionId.equals("D-ENV-01")
                &&intent.collectorHash.equals(a.collectorHash)&&intent.sourceDdlHash.equals(a.sourceDdlHash)&&intent.appliedDdlHash.equals(a.appliedDdlHash));
        decimal(intent.serverProcess.pid,false);decimal(intent.serverProcess.parentPid,false);absolute(intent.serverProcess.executable);timestamp(intent.serverProcess.startedAt);
        check(Path.of(intent.serverProcess.executable).getFileName().toString().equals("mysqld")&&intent.serverProcess.startedAt<=intent.startedAt);
        check(result.version==1&&result.evidenceType.equals("OWNED_NEW_DATABASE_RESULT")&&result.cycleId.equals(ACCEPTANCE_CYCLE)&&result.originId.equals(a.originId)
                &&result.target.equals(manifest.target)&&result.startedAt==intent.startedAt&&result.completedAt==a.completedAt&&result.startedAt<=result.completedAt
                &&result.tables==a.tableCount&&result.rows==a.rowCount&&result.neverInstalledTables.isEmpty());
        check(!empty.databaseExistedBefore&&empty.createCompleted&&empty.tables.isEmpty()&&empty.capturedAt>=intent.startedAt&&empty.capturedAt<=result.completedAt);
        Map<String,TableState> snapshot=snapshot(file(files,"after-snapshot.json").text());
        check(snapshot.size()==a.tableCount&&snapshot.values().stream().mapToLong(TableState::rows).sum()==a.rowCount
                &&snapshot.keySet().containsAll(NEVER));
        for(String table:NEVER)check(snapshot.get(table).rows==0);
        var events=events(files);verifyEvents(events,files,snapshot,database,intent,result,empty,"apply-frozen-v4","applied-v4.sql",ACCEPTANCE_ROOT);
        check(events.get(0).startedAt>=intent.serverProcess.startedAt);
        return new OpeningLocalOwnedOrigin(a,manifest,intent,result,snapshot,files);
    }
    /** Current custody, actual JDBC Target and package authorization must still be verified by the loader. */
    void match(OwnedLegacyRecord record,OpeningCoverageDiagnosticOwner.Target actual,LocalHost host){
        ownershipHeader(record,actual,host);
        try{
            var process=OpeningLocalProcessIdentity.read(Long.parseLong(host.serverPid()));
            check(process.pid().equals(intent.serverProcess.pid)&&process.startedAt()==intent.serverProcess.startedAt&&process.executable().equals(intent.serverProcess.executable));
            localPaths(actual,host);
        }catch(Exception e){throw untrusted();}
    }
    private void ownershipHeader(OwnedLegacyRecord record,OpeningCoverageDiagnosticOwner.Target actual,LocalHost host){
        validate(record);validate(actual);validate(host);var origin=manifest.target;
        check(record.state().equals("ELIGIBLE_LOCAL")&&record.target().equals(actual)&&record.ownerUid().equals(intent.ownerUid)&&record.hostRecordId().equals(host.hostRecordId())
                &&record.createdAt()>=result.completedAt&&record.provenance().origin().equals("OWNED_CREATION")&&record.provenance().chain().equals(List.of(approval.manifestHash))
                &&record.provenance().originRecordHash().equals(approval.manifestHash)&&host.ownerUid().equals(intent.ownerUid)
                &&host.serverPid().equals(intent.serverProcess.pid)&&host.serverStartedAt()==intent.serverProcess.startedAt
                &&actual.serverUuid().equals(origin.serverUuid())&&actual.port()==origin.port()&&actual.socket().equals(origin.socket())
                &&actual.dataDirectory().equals(origin.dataDirectory())&&actual.database().equals(origin.database()));
        check(record.artifacts().stream().anyMatch(r->r.kind().equals("CREATION")&&r.relativePath().equals("origins/"+approval.database+"/manifest.json")
                &&r.sha256().equals(approval.manifestHash)&&r.bytes()==files.get("manifest.json").file().bytes()));
    }
    boolean unchanged(String uid){return frozen.ownedBy(uid)&&frozen.unchanged();}
    private static void verifyEvents(List<Event> events,Map<String,ReadFile> files,Map<String,TableState> snapshot,String db,Intent intent,Result result,Empty empty,String appliedLabel,String appliedFile,String rootPin){
        int at=0;Event server=events.get(at++);check(server.label.equals("server-identity")&&server.database==null&&server.exitCode==0);
        var origin=intent.target;check(server.stdout.equals(origin.serverUuid()+"\t3418\t"+origin.socket()+"\t"+origin.dataDirectory()+"\troot@localhost\t"+rootPin+"/mysql.pid\n"));
        expect(events.get(at++),"before-existence",null,"SELECT schema_name FROM information_schema.schemata WHERE schema_name='"+db+"'","");
        expect(events.get(at++),"before-writers",null,"SELECT ID FROM information_schema.processlist WHERE DB='"+db+"'","");
        expect(events.get(at++),"create-database",null,"CREATE DATABASE `"+db+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci","");
        var zero=events.get(at++);expect(zero,"new-empty-schema",db,"SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() ORDER BY table_name","");check(zero.completedAt<=empty.capturedAt);
        var applied=events.get(at++);check(applied.label.equals(appliedLabel)&&db.equals(applied.database)&&applied.sql.equals(file(files,appliedFile).text()));
        var columns=events.get(at++);check(columns.label.equals("all-columns")&&db.equals(columns.database));
        var names=new LinkedHashMap<String,List<String>>();
        for(String row:columns.stdout.stripTrailing().split("\n")){
            String[] parts=row.split("\t",-1);check(parts.length==2&&parts[0].matches("[a-z][a-z0-9_]*")&&parts[1].matches("[a-z][a-z0-9_]*"));
            names.computeIfAbsent(parts[0],k->new ArrayList<>()).add(parts[1]);
        }
        check(new ArrayList<>(names.keySet()).equals(new ArrayList<>(snapshot.keySet())));
        for(var table:names.entrySet()){
            String name=table.getKey();var schema=exact(file(files,"schema/"+name+".json").text(),Schema.class);check(schema.table.equals(name));
            expect(events.get(at++),"schema-"+name,db,"SHOW CREATE TABLE `"+name+"`",schema.showCreate+"\n");
            var rows=events.get(at++);String sql="SELECT JSON_ARRAY("+String.join(",",table.getValue().stream().map(c->"HEX(`"+c+"`)").toList())+") FROM `"+name+"`";
            check(rows.label.equals("rows-"+name)&&db.equals(rows.database)&&rows.sql.equals(sql));
            List<String> data=rows.stdout.isEmpty()?List.of():Arrays.asList(rows.stdout.stripTrailing().split("\n"));var sorted=new ArrayList<>(data);Collections.sort(sorted);
            check(snapshot.get(name).rows==data.size()&&snapshot.get(name).hash.equals(hash(String.join("\n",sorted))));
        }
        expect(events.get(at++),"after-trigger-count",db,"SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE()","0\n");
        expect(events.get(at++),"after-routine-count",db,"SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema=DATABASE()","0\n");
        expect(events.get(at++),"after-writers",db,"SELECT ID FROM information_schema.processlist WHERE DB='"+db+"' AND ID<>CONNECTION_ID()","");
        check(at==events.size()&&events.get(1).startedAt>=intent.startedAt&&events.get(at-1).completedAt<=result.completedAt);
    }
    private static List<Event> events(Map<String,ReadFile> files){
        var events=new ArrayList<Event>();int sequence=0;long last=0;
        String index=file(files,"execution.jsonl").text();check(index.endsWith("\n"));
        for(String line:index.substring(0,index.length()-1).split("\n")){
            var ref=exact(line,IndexLine.class);sequence++;check(ref.sequence==sequence&&ref.path.equals("events/"+String.format(Locale.ROOT,"%04d",sequence)+".json"));
            var raw=file(files,ref.path);check(raw.file().sha256().equals(ref.sha256)&&raw.file().bytes()==ref.bytes&&ref.exitCode==0);
            var event=exact(raw.text(),Event.class);check(event.label.equals(ref.label)&&event.exitCode==0&&event.startedAt>=last&&event.completedAt>=event.startedAt);last=event.completedAt;events.add(event);
        }
        check(files.keySet().stream().filter(p->p.startsWith("events/")).count()==events.size());return List.copyOf(events);
    }
    private static void expect(Event e,String label,String db,String sql,String out){check(e.label.equals(label)&&Objects.equals(e.database,db)&&e.sql.equals(sql)&&e.stdout.equals(out));}
    private static Map<String,TableState> snapshot(String raw){
        try{
            var tree=com.dining.saas.module.merchant.dto.ShopResourceInput.strict(raw);check(tree.isObject());var result=new LinkedHashMap<String,TableState>();
            var fields=tree.fields();while(fields.hasNext()){var e=fields.next();check(e.getKey().matches("[a-z][a-z0-9_]*"));var state=exact(encode(e.getValue()),TableState.class);check(state.rows>=0);sha(state.hash);result.put(e.getKey(),state);}
            check(raw.equals(encode(result)));return result;
        }catch(Exception e){throw untrusted();}
    }
    private static ReadFile file(Map<String,ReadFile> files,String name){var f=files.get(name);check(f!=null);return f;}
    private static <T>T exact(String raw,Class<T> type){
        try{var tree=com.dining.saas.module.merchant.dto.ShopResourceInput.strict(raw);check(tree.isObject());T value=JSON.treeToValue(tree,type);check(raw.equals(encode(value)));return value;}
        catch(Exception e){throw untrusted();}
    }
    private OpeningLocalOwnedOrigin(){throw new AssertionError();}
}
