package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageDiagnosticOwner.Target;

/** Strict wire data only. Parsing these objects never grants a runtime capability or a write lease. */
final class OpeningLocalBootstrapProtocol {
    static final String CYCLE="DEV-SAAS-20261108-01";
    static final String CYCLE_ROOT="/tmp/y2-DEV-SAAS-20261108-01";
    static final String MAIN="com.dining.saas.DiningSaasApplication";
    static final int MAX_BYTES=524288;
    static final List<String> WRITERS=List.of("CHECK_MATERIAL","PROFILE","W1A","W1B","W1C","W2","W2_MAINTENANCE","W3");
    static final List<String> FLAGS=List.of("W1A","W1B","W1C","W2","W3");
    static final Set<String> ARTIFACT_KINDS=Set.of("CREATION","CLONE","MIGRATION","BACKUP","RESTORE","PACKAGE","CUSTODY","AUTHORIZATION");
    // Only these existing entry points have a persisted request key and strict historical decoder.
    static final Set<String> HISTORY_ENTRIES=Set.of(
            "OpeningCheckService.request#CHECK_RUN","OpeningCheckService.request#MATERIAL_ADD",
            "OpeningCheckService.save#CHECK_RUN","OpeningCheckService.save#MATERIAL_ADD",
            "OpeningProfileService.request#PROFILE_SAVE","OpeningProfileService.save",
            "OpeningRehearsalService.request#TRIAL_CREATE","OpeningRehearsalService.request#TRIAL_STEP",
            "OpeningRehearsalService.save#TRIAL_CREATE","OpeningRehearsalService.save#TRIAL_STEP",
            "ShopCalendarService.request","ShopCalendarService.save",
            "ShopResourceService.archive","ShopResourceService.create","ShopResourceService.legacy",
            "ShopResourceService.request#ARCHIVE","ShopResourceService.request#CREATE","ShopResourceService.request#HOURS",
            "ShopResourceService.request#RESTORE","ShopResourceService.request#UPDATE",
            "ShopResourceService.restore","ShopResourceService.saveHours","ShopResourceService.update");
    // env-trust-20261119 §2 frozen acceptance constants. Same wire discipline as PROFILE; the cycle
    // value carried inside each record is what selects the variant branch. Nothing here weakens a PROFILE check.
    static final String ACCEPTANCE_CYCLE="ENV-ACC-20261119-01";
    static final String ACCEPTANCE_ROOT="/Users/LXH/.codex/y2-acceptance-lane";
    static final String ACCEPTANCE_DATABASE="dining_saas_acceptance901";
    /** architecture.md §4.1, ASCII ascending = the protocol entries() order. Exactly 45 entries. */
    static final List<String> ACCEPTANCE_WRITE=List.of(
            "AdminAccountService.assignRoles","AdminAccountService.delete","AdminAccountService.disable","AdminAccountService.update",
            "AdminRoleService.bindPermissions","AdminRoleService.create","AdminRoleService.delete","AdminRoleService.update",
            "AdminShopScopeService.update",
            "ComboService.addItem","ComboService.create","ComboService.removeItem","ComboService.update",
            "DishService.addSpec","DishService.changePrice","DishService.create","DishService.createCategory","DishService.deleteCategory",
            "DishService.deleteSpec","DishService.ensureDefaultSku","DishService.setStatus","DishService.toggleSoldOut","DishService.update",
            "DishService.updateCategory","DishService.updateSpec","KitchenService.setSoldOut",
            "OpeningCheckService.save#CHECK_RUN","OpeningCheckService.save#MATERIAL_ADD","OpeningProfileService.save",
            "PlatformMerchantService.disable","PlatformMerchantService.enable","PlatformMerchantService.onboard",
            "PlatformOnboardingService.advance","PlatformOnboardingService.reject",
            "ShopCalendarService.save","ShopResourceService.archive","ShopResourceService.create","ShopResourceService.restore",
            "ShopResourceService.saveHours","ShopResourceService.update",
            "TableConfigService.createArea","TableConfigService.createTable","TableConfigService.deleteTable","TableConfigService.updateTable",
            "TableService.resetQrCode");
    /** architecture.md §4.2, the HISTORY_ENTRIES set as one ASCII-ascending list. Exactly 23 entries. */
    static final List<String> ACCEPTANCE_HISTORY=List.of(
            "OpeningCheckService.request#CHECK_RUN","OpeningCheckService.request#MATERIAL_ADD",
            "OpeningCheckService.save#CHECK_RUN","OpeningCheckService.save#MATERIAL_ADD",
            "OpeningProfileService.request#PROFILE_SAVE","OpeningProfileService.save",
            "OpeningRehearsalService.request#TRIAL_CREATE","OpeningRehearsalService.request#TRIAL_STEP",
            "OpeningRehearsalService.save#TRIAL_CREATE","OpeningRehearsalService.save#TRIAL_STEP",
            "ShopCalendarService.request","ShopCalendarService.save",
            "ShopResourceService.archive","ShopResourceService.create","ShopResourceService.legacy",
            "ShopResourceService.request#ARCHIVE","ShopResourceService.request#CREATE","ShopResourceService.request#HOURS",
            "ShopResourceService.request#RESTORE","ShopResourceService.request#UPDATE",
            "ShopResourceService.restore","ShopResourceService.saveHours","ShopResourceService.update");
    /** architecture.md §2/§4: ASCII-ascending union of the two lists; List.of rejects any duplicate. */
    static final List<String> ACCEPTANCE_ENTRY_GATES=List.of(
            "AdminAccountService.assignRoles","AdminAccountService.delete","AdminAccountService.disable","AdminAccountService.update",
            "AdminRoleService.bindPermissions","AdminRoleService.create","AdminRoleService.delete","AdminRoleService.update",
            "AdminShopScopeService.update",
            "ComboService.addItem","ComboService.create","ComboService.removeItem","ComboService.update",
            "DishService.addSpec","DishService.changePrice","DishService.create","DishService.createCategory","DishService.deleteCategory",
            "DishService.deleteSpec","DishService.ensureDefaultSku","DishService.setStatus","DishService.toggleSoldOut","DishService.update",
            "DishService.updateCategory","DishService.updateSpec","KitchenService.setSoldOut",
            "OpeningCheckService.request#CHECK_RUN","OpeningCheckService.request#MATERIAL_ADD",
            "OpeningCheckService.save#CHECK_RUN","OpeningCheckService.save#MATERIAL_ADD",
            "OpeningProfileService.request#PROFILE_SAVE","OpeningProfileService.save",
            "OpeningRehearsalService.request#TRIAL_CREATE","OpeningRehearsalService.request#TRIAL_STEP",
            "OpeningRehearsalService.save#TRIAL_CREATE","OpeningRehearsalService.save#TRIAL_STEP",
            "PlatformMerchantService.disable","PlatformMerchantService.enable","PlatformMerchantService.onboard",
            "PlatformOnboardingService.advance","PlatformOnboardingService.reject",
            "ShopCalendarService.request","ShopCalendarService.save",
            "ShopResourceService.archive","ShopResourceService.create","ShopResourceService.legacy",
            "ShopResourceService.request#ARCHIVE","ShopResourceService.request#CREATE","ShopResourceService.request#HOURS",
            "ShopResourceService.request#RESTORE","ShopResourceService.request#UPDATE",
            "ShopResourceService.restore","ShopResourceService.saveHours","ShopResourceService.update",
            "TableConfigService.createArea","TableConfigService.createTable","TableConfigService.deleteTable","TableConfigService.updateTable",
            "TableService.resetQrCode");
    static final Set<String> ACCEPTANCE_ENTRIES=Set.copyOf(ACCEPTANCE_ENTRY_GATES);

    record LocalHost(String hostRecordId,String ownerUid,String cycleRoot,String serverPid,long serverStartedAt) {}
    record ArtifactRef(String relativePath,String sha256,long bytes,String kind) {}
    record Provenance(String origin,String originRecordHash,List<String> chain,String disposition) {
        Provenance {chain=List.copyOf(chain);}
    }
    record ExecutableBinding(String kind,String entry,String sha256) {}
    record OwnedLegacyRecord(int version,String cycleId,String recordId,String decisionId,String ownerUid,String hostRecordId,
            Target target,Provenance provenance,List<ExecutableBinding> executables,List<ArtifactRef> artifacts,String state,long createdAt) {
        OwnedLegacyRecord {executables=List.copyOf(executables);artifacts=List.copyOf(artifacts);}
    }
    record HistoryReadRecord(int version,String cycleId,String recordId,String decisionId,String ownerUid,String hostRecordId,
            Target target,ExecutableBinding executable,List<String> entryScope,List<ArtifactRef> artifacts,String state,long createdAt) {
        HistoryReadRecord {entryScope=List.copyOf(entryScope);artifacts=List.copyOf(artifacts);}
    }
    record RuntimeCapabilityCore(String protocolFingerprint,String sourceTailVersion,String coverageReaderVersion,
            Map<String,String> writerCapabilities,List<String> entryGates) {
        RuntimeCapabilityCore {writerCapabilities=ordered(writerCapabilities);entryGates=List.copyOf(entryGates);}
    }
    record RuntimeCapabilityManifest(String buildHash,String protocolFingerprint,String sourceTailVersion,String coverageReaderVersion,
            Map<String,String> writerCapabilities,List<String> entryGates) {
        RuntimeCapabilityManifest {writerCapabilities=ordered(writerCapabilities);entryGates=List.copyOf(entryGates);}
        RuntimeCapabilityCore core(){return new RuntimeCapabilityCore(protocolFingerprint,sourceTailVersion,coverageReaderVersion,writerCapabilities,entryGates);}
    }
    record ResolvedConfig(boolean coverageSchemaEnabled,boolean coverageControlEnabled,boolean profileEnabled,
            boolean checkMaterialEnabled,Map<String,Boolean> writerFlags,String operationMode) {
        ResolvedConfig {writerFlags=ordered(writerFlags);}
    }
    record LocalLaunchPermit(int version,String cycleId,String permitId,String launchId,String purpose,String mode,
            Target target,LocalHost localHost,String ownershipRecordHash,String authorizationRefHash,ExecutableBinding executable,
            String runtimeManifestHash,String configHash,List<String> entryScope,long issuedAt,long expiresAt,String issuerArtifactHash) {
        LocalLaunchPermit {entryScope=List.copyOf(entryScope);}
    }

    static <T> T parse(String raw,Class<T> type){
        try {
            if(raw==null||raw.getBytes(StandardCharsets.UTF_8).length>MAX_BYTES)throw untrusted();
            var tree=com.dining.saas.module.merchant.dto.ShopResourceInput.strict(raw);
            check(tree!=null&&tree.isObject());
            T value=JSON.treeToValue(tree,type);
            // Byte equality rejects coercion/missing fields. IntNode vs LongNode equality would
            // incorrectly reject canonical small nonnegative long values such as artifact bytes.
            check(raw.equals(encode(value)));validate(value);return value;
        }catch(BizException e){if(Set.of("COV_WRITER_PROTOCOL_UNAVAILABLE","COV_EVIDENCE_VERIFIER_UNAVAILABLE").contains(e.getMessage()))throw e;throw untrusted();}
        catch(Exception e){throw untrusted();}
    }
    static void validate(Object value){
        try {
            if(value instanceof Target v)target(v);
            else if(value instanceof LocalHost v)host(v);
            else if(value instanceof ArtifactRef v)artifact(v);
            else if(value instanceof ExecutableBinding v)executable(v);
            else if(value instanceof OwnedLegacyRecord v)owned(v);
            else if(value instanceof HistoryReadRecord v)history(v);
            else if(value instanceof RuntimeCapabilityCore v)core(v);
            else if(value instanceof RuntimeCapabilityManifest v){sha(v.buildHash);core(v.core());}
            else if(value instanceof ResolvedConfig v)config(v);
            else if(value instanceof LocalLaunchPermit v)permit(v);
            else if(value instanceof OpeningLocalLaunchSession.Consumption v)OpeningLocalLaunchSession.validate(v);
            else if(value instanceof OpeningLocalLaunchSession.Heartbeat v)OpeningLocalLaunchSession.validate(v);
            else if(value instanceof OpeningLocalLaunchChannel.Hello v)OpeningLocalLaunchChannel.validate(v);
            else if(value instanceof OpeningLocalLaunchChannel.Acknowledgement v)OpeningLocalLaunchChannel.validate(v);
            else if(value instanceof OpeningLocalLaunchInput v)OpeningLocalLaunchInput.validate(v);
            else if(value instanceof OpeningLocalLaunchInput.Issued v)OpeningLocalLaunchInput.validate(v);
            else if(value instanceof OpeningCreationSchemaBinding.Binding v)OpeningCreationSchemaBinding.validate(v);
            else throw untrusted();
        }catch(BizException e){if(Set.of("COV_WRITER_PROTOCOL_UNAVAILABLE","COV_EVIDENCE_VERIFIER_UNAVAILABLE").contains(e.getMessage()))throw e;throw untrusted();}
        catch(RuntimeException e){throw untrusted();}
    }
    static void target(Target v){
        check(v!=null);uuid(v.serverUuid());check(v.port()==3418);
        absolute(v.socket());absolute(v.dataDirectory());
        check(v.database()!=null&&v.database().matches("[a-zA-Z0-9_]{1,64}"));
        check(v.account()!=null&&v.account().matches("[^\\s@\\x00]{1,32}@[^\\s@\\x00]{1,255}"));
    }
    static void host(LocalHost v){check(v!=null);uuid(v.hostRecordId);decimal(v.ownerUid,true);decimal(v.serverPid,false);absolute(v.cycleRoot);timestamp(v.serverStartedAt);}
    static void artifact(ArtifactRef v){check(v!=null);relative(v.relativePath);sha(v.sha256);check(v.bytes>=0&&v.bytes<=MAX_BYTES&&ARTIFACT_KINDS.contains(v.kind));}
    static void executable(ExecutableBinding v){check(v!=null&&"JAR".equals(v.kind)&&MAIN.equals(v.entry));sha(v.sha256);}
    static void header(int version,String cycle,String recordId,String decision,String uid,String hostId,long at){
        check(version==1&&(CYCLE.equals(cycle)||ACCEPTANCE_CYCLE.equals(cycle)));uuid(recordId);identifier(decision);decimal(uid,true);uuid(hostId);timestamp(at);
    }
    static void owned(OwnedLegacyRecord v){
        header(v.version,v.cycleId,v.recordId,v.decisionId,v.ownerUid,v.hostRecordId,v.createdAt);target(v.target);
        check(Set.of("ELIGIBLE_LOCAL","SUSPENDED").contains(v.state));artifacts(v.artifacts);
        check(v.executables.size()==1);v.executables.forEach(OpeningLocalBootstrapProtocol::executable);
        var p=v.provenance;check(p!=null&&Set.of("OWNED_CREATION","OWNED_CLONE").contains(p.origin)&&"OWNED_NEVER_REGISTERED_LOCAL".equals(p.disposition));
        sha(p.originRecordHash);check(!p.chain.isEmpty()&&new HashSet<>(p.chain).size()==p.chain.size());p.chain.forEach(OpeningCoverageCodec::sha);
        var byHash=new HashMap<String,ArtifactRef>();for(var a:v.artifacts)check(byHash.put(a.sha256,a)==null);
        check(p.chain.get(0).equals(p.originRecordHash)&&byHash.keySet().containsAll(p.chain));
        check((p.origin.equals("OWNED_CREATION")?"CREATION":"CLONE").equals(byHash.get(p.originRecordHash).kind));
        check(v.artifacts.stream().filter(a->"AUTHORIZATION".equals(a.kind)).count()==1);
        check(v.artifacts.stream().anyMatch(a->"PACKAGE".equals(a.kind))&&v.artifacts.stream().anyMatch(a->"CUSTODY".equals(a.kind)));
        if(p.origin.equals("OWNED_CLONE"))check(v.artifacts.stream().anyMatch(a->"BACKUP".equals(a.kind)));
    }
    static void history(HistoryReadRecord v){
        header(v.version,v.cycleId,v.recordId,v.decisionId,v.ownerUid,v.hostRecordId,v.createdAt);target(v.target);executable(v.executable);
        historyEntries(v.entryScope);artifacts(v.artifacts);check(Set.of("ELIGIBLE_READONLY","SUSPENDED").contains(v.state));
        check(v.artifacts.stream().filter(a->"AUTHORIZATION".equals(a.kind)).count()==1);
        check(v.artifacts.stream().anyMatch(a->"PACKAGE".equals(a.kind))&&v.artifacts.stream().anyMatch(a->"CUSTODY".equals(a.kind)));
    }
    static void core(RuntimeCapabilityCore v){
        sha(v.protocolFingerprint);version(v.sourceTailVersion);version(v.coverageReaderVersion);
        check(new ArrayList<>(v.writerCapabilities.keySet()).equals(WRITERS));v.writerCapabilities.values().forEach(OpeningLocalBootstrapProtocol::version);
        check("UNAVAILABLE".equals(v.writerCapabilities.get("W2_MAINTENANCE")));entries(v.entryGates);
    }
    static void config(ResolvedConfig v){
        if(v.coverageSchemaEnabled||v.coverageControlEnabled)throw protocol();
        check(new ArrayList<>(v.writerFlags.keySet()).equals(FLAGS)&&v.writerFlags.values().stream().allMatch(Objects::nonNull));
        if(v.writerFlags.get("W2")&&!v.writerFlags.get("W1A")||v.checkMaterialEnabled&&!v.profileEnabled)throw protocol();
        check(Set.of("NEW_INTENTS","READ_REPLAY_ONLY").contains(v.operationMode));
    }
    static void permit(LocalLaunchPermit v){
        check(v.version==1&&(CYCLE.equals(v.cycleId)||ACCEPTANCE_CYCLE.equals(v.cycleId)));uuid(v.permitId);uuid(v.launchId);target(v.target);host(v.localHost);executable(v.executable);
        if("GOVERNED".equals(v.mode))throw new BizException(3013,"COV_EVIDENCE_VERIFIER_UNAVAILABLE");
        if("LOCAL_LEGACY_WRITE".equals(v.purpose)){check("LEGACY_UNREGISTERED".equals(v.mode));sha(v.ownershipRecordHash);}
        else {check("LOCAL_HISTORY_READ".equals(v.purpose)&&v.mode==null&&v.ownershipRecordHash==null);historyEntries(v.entryScope);}
        sha(v.authorizationRefHash);sha(v.runtimeManifestHash);sha(v.configHash);sha(v.issuerArtifactHash);entries(v.entryScope);
        // An acceptance permit may never name an entry outside the frozen §4 union, whatever its purpose claims.
        if(ACCEPTANCE_CYCLE.equals(v.cycleId))check(ACCEPTANCE_ENTRIES.containsAll(v.entryScope));
        timestamp(v.issuedAt);timestamp(v.expiresAt);check(v.expiresAt>v.issuedAt&&v.expiresAt-v.issuedAt<=3_600_000L);
    }
    /** Cross-links are checked against independently read actual values, never just self-reported hashes. */
    static void bindings(LocalLaunchPermit p,RuntimeCapabilityManifest manifest,RuntimeCapabilityCore embedded,ResolvedConfig actual,
            Target target,LocalHost host,String actualJarHash,String actualIssuerHash,long now){
        validate(p);validate(manifest);validate(embedded);validate(actual);timestamp(now);
        check(p.issuedAt<=now&&now<p.expiresAt&&now-p.issuedAt<=60_000L);
        check(p.target.equals(target)&&p.localHost.equals(host)&&p.issuerArtifactHash.equals(actualIssuerHash));
        if(!manifest.buildHash.equals(actualJarHash)||!p.executable.sha256.equals(actualJarHash)||!manifest.core().equals(embedded)
                ||!p.runtimeManifestHash.equals(hash(encode(manifest)))||!p.configHash.equals(hash(encode(actual)))
                ||!manifest.entryGates.containsAll(p.entryScope))throw protocol();
        // Variant pairing: an acceptance launch may only bind the frozen acceptance gate set.
        if(ACCEPTANCE_CYCLE.equals(p.cycleId())&&!manifest.entryGates.equals(ACCEPTANCE_ENTRY_GATES))throw protocol();
        if(p.purpose.equals("LOCAL_LEGACY_WRITE")&&!actual.operationMode.equals("NEW_INTENTS"))throw protocol();
    }
    static void ownership(LocalLaunchPermit p,OwnedLegacyRecord record){
        validate(p);validate(record);check(p.purpose.equals("LOCAL_LEGACY_WRITE")&&record.state.equals("ELIGIBLE_LOCAL"));
        check(p.ownershipRecordHash.equals(hash(encode(record)))&&record.createdAt<=p.issuedAt&&p.target.equals(record.target)
                &&p.localHost.ownerUid.equals(record.ownerUid)&&p.localHost.hostRecordId.equals(record.hostRecordId)&&record.executables.contains(p.executable));
        check(record.artifacts.stream().anyMatch(a->a.kind.equals("AUTHORIZATION")&&a.sha256.equals(p.authorizationRefHash)));
    }
    static void historyAuthorization(LocalLaunchPermit p,HistoryReadRecord record){
        validate(p);validate(record);check(p.purpose.equals("LOCAL_HISTORY_READ")&&record.state.equals("ELIGIBLE_READONLY"));
        check(p.authorizationRefHash.equals(hash(encode(record)))&&record.createdAt<=p.issuedAt&&p.target.equals(record.target)
                &&p.localHost.ownerUid.equals(record.ownerUid)&&p.localHost.hostRecordId.equals(record.hostRecordId)
                &&record.executable.equals(p.executable)&&record.entryScope.containsAll(p.entryScope));
    }
    static void artifacts(List<ArtifactRef> list){check(list!=null&&!list.isEmpty());String last=null;for(var a:list){artifact(a);check(last==null||last.compareTo(a.relativePath)<0);last=a.relativePath;}}
    static void entries(List<String> list){
        check(list!=null&&!list.isEmpty());String last=null;for(String e:list){check(e!=null&&e.matches("[A-Z][A-Za-z0-9]*\\.[a-z][A-Za-z0-9]*(#[A-Z_]+)?")&&(last==null||last.compareTo(e)<0));last=e;}
    }
    static void relative(String text){
        check(text!=null&&!text.isEmpty()&&text.length()<=4096&&!text.contains("\\")&&text.indexOf(0)<0);
        Path path=Path.of(text);check(!path.isAbsolute()&&path.normalize().toString().equals(text)&&!path.startsWith(".."));
        for(Path part:path)check(!part.toString().equals(".")&&!part.toString().equals(".."));
    }
    static void absolute(String text){
        check(text!=null&&!text.isEmpty()&&text.length()<=4096&&text.indexOf(0)<0&&!text.contains("\\"));
        Path path=Path.of(text);check(path.isAbsolute()&&path.normalize().equals(path));
        for(Path part:path)check(!part.toString().equals(".")&&!part.toString().equals(".."));
    }
    static void historyEntries(List<String> list){entries(list);check(HISTORY_ENTRIES.containsAll(list));}
    static void decimal(String value,boolean zero){check(value!=null&&value.matches(zero?"0|[1-9][0-9]*":"[1-9][0-9]*"));try{check(Long.parseLong(value)>=0);}catch(NumberFormatException e){throw untrusted();}}
    static void timestamp(long at){check(at>=0);}
    static void identifier(String text){check(text!=null&&text.matches("[A-Za-z0-9_-]{1,128}"));}
    static void version(String text){check(text!=null&&text.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}"));}
    static <V> Map<String,V> ordered(Map<String,V> input){return Collections.unmodifiableMap(new LinkedHashMap<>(input));}
    static void check(boolean ok){if(!ok)throw untrusted();}
    static BizException untrusted(){return new BizException(3013,"COV_ENVIRONMENT_UNTRUSTED");}
    static BizException protocol(){return new BizException(3013,"COV_WRITER_PROTOCOL_UNAVAILABLE");}
    private OpeningLocalBootstrapProtocol(){}
}
