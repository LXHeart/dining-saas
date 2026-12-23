package com.dining.saas.module.merchant.service;

import java.nio.file.*;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapFiles.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;

/** Immutable file inputs only. Neither hash binding nor loading this bundle grants a runtime lease. */
final class OpeningLocalLaunchBundle {
    final OpeningLocalLaunchInput input;
    final OpeningLocalLaunchInput.Issued issuance;
    final LocalLaunchPermit writePermit,historyPermit;
    final OwnedLegacyRecord writeRecord;
    final HistoryReadRecord historyRecord;
    final RuntimeCapabilityManifest manifest;
    final ResolvedConfig config;
    final JarBinding jar;
    final OpeningCreationSchemaBinding.Binding creation;
    final Map<String,ReadFile> files;
    final FrozenFiles frozen;
    private OpeningLocalLaunchBundle(OpeningLocalLaunchInput input,OpeningLocalLaunchInput.Issued issuance,
            LocalLaunchPermit writePermit,LocalLaunchPermit historyPermit,OwnedLegacyRecord writeRecord,HistoryReadRecord historyRecord,
            RuntimeCapabilityManifest manifest,ResolvedConfig config,JarBinding jar,OpeningCreationSchemaBinding.Binding creation,Map<String,ReadFile> files,String uid){
        this.input=input;this.issuance=issuance;this.writePermit=writePermit;this.historyPermit=historyPermit;this.writeRecord=writeRecord;this.historyRecord=historyRecord;
        this.manifest=manifest;this.config=config;this.jar=jar;this.creation=creation;this.files=Collections.unmodifiableMap(new LinkedHashMap<>(files));
        var all=new ArrayList<FrozenFile>();all.add(jar.file());this.files.values().forEach(file->all.add(file.file()));frozen=freezeFiles(all,uid);
    }
    static OpeningLocalLaunchBundle read(String raw,String expectedInputHash,String expectedLaunchId,String uid,
            ResolvedConfig actual,boolean rehearsalSchema,boolean rehearsalWrite,long now){
        sha(expectedInputHash);uuid(expectedLaunchId);check(expectedInputHash.equals(hash(raw)));
        var input=parse(raw,OpeningLocalLaunchInput.class);check(expectedLaunchId.equals(input.launchId()));
        validate(actual);check(!rehearsalWrite);Path root=Path.of(input.controlRoot());var files=new LinkedHashMap<String,ReadFile>();
        String launch="launches/"+input.launchId()+"/";
        var issuance=parse(read(root,launch+"issuance.json",input.issuanceHash(),uid,files),OpeningLocalLaunchInput.Issued.class);
        // This only binds the file's self-described parent. Runtime loader must recheck the actual parent separately.
        OpeningLocalLaunchInput.issued(input,issuance,issuance.launcherPid(),issuance.launcherStartedAt(),now);
        var manifest=parse(read(root,launch+"runtime-manifest.json",input.runtimeManifestHash(),uid,files),RuntimeCapabilityManifest.class);
        check(input.jarRelativePath().equals("packages/"+manifest.buildHash()+".jar"));
        var jar=jar(root,input.jarRelativePath(),uid,manifest.buildHash());check(manifest.core().equals(jar.core()));
        LocalLaunchPermit write=null,history=null;OwnedLegacyRecord owned=null;HistoryReadRecord historical=null;
        if(input.writePermitHash()!=null){
            write=parse(read(root,launch+"write-permit.json",input.writePermitHash(),uid,files),LocalLaunchPermit.class);
            check(write.purpose().equals("LOCAL_LEGACY_WRITE"));
            owned=parse(read(root,"records/"+input.writeRecordId()+".json",write.ownershipRecordHash(),uid,files),OwnedLegacyRecord.class);
            check(input.writeRecordId().equals(owned.recordId()));ownership(write,owned);evidence(root,owned.artifacts(),uid,files);
        }
        if(input.historyPermitHash()!=null){
            history=parse(read(root,launch+"history-permit.json",input.historyPermitHash(),uid,files),LocalLaunchPermit.class);
            check(history.purpose().equals("LOCAL_HISTORY_READ"));
            historical=parse(read(root,"records/"+input.historyRecordId()+".json",history.authorizationRefHash(),uid,files),HistoryReadRecord.class);
            check(input.historyRecordId().equals(historical.recordId()));historyAuthorization(history,historical);evidence(root,historical.artifacts(),uid,files);
        }
        var first=write==null?history:write;check(first!=null);
        var config=parse(read(root,launch+"resolved-config.json",first.configHash(),uid,files),ResolvedConfig.class);
        if(!config.equals(actual))throw protocol();
        if(write==null)check(config.operationMode().equals("READ_REPLAY_ONLY"));
        else for(String entry:write.entryScope())if(HISTORY_ENTRIES.contains(entry))check(history!=null&&history.entryScope().contains(entry));
        for(var p:Arrays.asList(write,history))if(p!=null){
            check(p.launchId().equals(input.launchId())&&p.localHost().ownerUid().equals(uid)&&p.issuedAt()<=issuance.issuedAt()
                    &&p.localHost().equals(first.localHost())&&p.target().equals(first.target())&&p.issuerArtifactHash().equals(first.issuerArtifactHash()));
            bindings(p,manifest,jar.core(),actual,first.target(),first.localHost(),jar.file().sha256(),first.issuerArtifactHash(),now);
        }
        OpeningCreationSchemaBinding.Binding creation=null;
        if(owned!=null){
            String path=OpeningCreationSchemaBinding.relativePath(input.launchId());var data=files.get(path);
            if(data!=null)creation=OpeningCreationSchemaBinding.bind(data.text(),write,owned,config,rehearsalSchema,rehearsalWrite);
        }
        // A missing creation attachment grants no tracked CREATE capability; update-only and history are separate.
        var bundle=new OpeningLocalLaunchBundle(input,issuance,write,history,owned,historical,manifest,config,jar,creation,files,uid);
        check(bundle.unchanged(uid));return bundle;
    }
    boolean unchanged(String uid){
        return frozen.ownedBy(uid)&&frozen.unchanged();
    }
    private static String read(Path root,String path,String digest,String uid,Map<String,ReadFile> files){
        ReadFile read=readExpected(root,path,digest,uid);var previous=files.putIfAbsent(path,read);check(previous==null||previous.equals(read));return read.text();
    }
    private static void evidence(Path root,List<ArtifactRef> refs,String uid,Map<String,ReadFile> files){
        for(var ref:refs){ReadFile read=OpeningLocalBootstrapFiles.read(root,ref,uid);var previous=files.putIfAbsent(ref.relativePath(),read);check(previous==null||previous.equals(read));}
    }
}
