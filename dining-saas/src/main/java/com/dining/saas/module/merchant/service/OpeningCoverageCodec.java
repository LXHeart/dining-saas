package com.dining.saas.module.merchant.service;

import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Canonical immutable control receipts, deliberately separate from opening v1 history. */
final class OpeningCoverageCodec {
    static final ObjectMapper JSON=new ObjectMapper().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    static final long MAX=Long.MAX_VALUE-1;
    static final long MAX_TIME=OpeningProfileStore.epoch(java.time.LocalDateTime.of(9999,12,31,23,59,59,999000000));
    static final String POLICY="opening-eight-local-v1";
    static final Set<String> DOMAINS=Set.of("SHOP.CALENDAR","SHOP.FULFILLMENT","SHOP.MENU","SHOP.OWNER","SHOP.SHOP","SHOP.TABLE","TENANT.SERVICE","TENANT.STAFF");
    record KeyJson(String tenant,String scopeType,String scopeId,String domain) implements Comparable<KeyJson> {
        OpeningSourceTx.Key key(){return new OpeningSourceTx.Key(number(tenant),scopeType,number(scopeId),domain);}
        @Override public int compareTo(KeyJson b){int c=Long.compare(number(tenant),number(b.tenant));if(c==0)c=scopeType.compareTo(b.scopeType);if(c==0)c=Long.compare(number(scopeId),number(b.scopeId));if(c==0)c=domain.compareTo(b.domain);return c;}
    }
    record SourceRow(String revision,long updatedAt) {}
    record CoverageRow(String merchantId,String scopeType,String scopeId,String domain,String policyVersion,String state,String generation,String environmentId,String protocolFingerprint,String proofHash,String activationRevision,String sourceFloor,String lastCommandId,long createdAt,long updatedAt) {
        KeyJson key(){return new KeyJson(merchantId,scopeType,scopeId,domain);}
    }
    record Before(KeyJson key,CoverageRow beforeCoverage,SourceRow beforeSource) {}
    record After(KeyJson key,CoverageRow afterCoverage,SourceRow afterSource) {}
    record Recovery(String restoreProofHash,String previousEnvironmentId,String previousEnvironmentEpoch,String highWaterHash) {}
    record Input(int contractVersion,String environmentId,String lineageId,String environmentEpoch,String commandId,String batchId,int batchIndex,String merchantId,String operation,String mode,String policyVersion,String protocolFingerprint,String proofHash,String planHash,String operatorId,String authorizationHash,String reason,long preparedAt,List<Before> targets,Recovery recovery) {
        Input {targets=List.copyOf(targets);}
    }
    record Result(int contractVersion,String environmentId,String commandId,String inputHash,String operation,String mode,String status,long completedAt,List<After> targets) {
        Result {targets=List.copyOf(targets);}
    }
    record Change(Input input,Result result,String inputHash,String resultHash) {}
    static String encode(Object o){try{return JSON.writeValueAsString(o);}catch(Exception e){throw corrupt();}}
    static String hash(String raw){return ShopResourceInput.sha(raw);}
    static <T> T decode(String raw,Class<T> type){
        try {
            require(raw!=null&&raw.getBytes(StandardCharsets.UTF_8).length<=524288);
            JsonNode n=ShopResourceInput.strict(raw);require(n!=null&&n.isObject());
            T value=JSON.treeToValue(n,type);require(raw.equals(encode(value))&&n.equals(JSON.valueToTree(value)));return value;
        } catch(RuntimeException e){throw corrupt();} catch(Exception e){throw corrupt();}
    }
    static Change change(String rawInput,String rawResult,String inputHash,String resultHash){
        try{return changeUnchecked(rawInput,rawResult,inputHash,resultHash);}
        catch(com.dining.saas.common.BizException e){throw e;}
        catch(RuntimeException e){throw corrupt();}
    }
    private static Change changeUnchecked(String rawInput,String rawResult,String inputHash,String resultHash){
        Input i=decode(rawInput,Input.class);Result r=decode(rawResult,Result.class);
        sha(inputHash);sha(resultHash);require(hash(rawInput).equals(inputHash)&&hash(rawResult).equals(resultHash));
        require(i.contractVersion==1&&r.contractVersion==1&&POLICY.equals(i.policyVersion));
        uuid(i.environmentId);uuid(i.lineageId);uuid(i.commandId);uuid(i.batchId);number(i.environmentEpoch);number(i.merchantId);
        require(i.batchIndex>=0&&i.batchIndex<Integer.MAX_VALUE);sha(i.protocolFingerprint);sha(i.proofHash);sha(i.planHash);sha(i.authorizationHash);
        require(i.operatorId!=null&&i.operatorId.matches("[\\x21-\\x7e]{1,64}"));text(i.reason);time(i.preparedAt);time(r.completedAt);require(r.completedAt>=i.preparedAt);
        require(Set.of("INIT","ACTIVATE","REVOKE").contains(i.operation));
        if("RESTORE_REVOKE".equals(i.mode))throw new com.dining.saas.common.BizException(3013,"COV_RESTORE_PROTOCOL_UNSUPPORTED");
        require("NORMAL".equals(i.mode)&&i.recovery==null);
        require(r.environmentId.equals(i.environmentId)&&r.commandId.equals(i.commandId)&&r.inputHash.equals(inputHash)&&r.operation.equals(i.operation)&&r.mode.equals(i.mode)&&"SUCCEEDED".equals(r.status));
        require(i.targets.size()>0&&i.targets.size()<=152&&i.targets.size()==r.targets.size());
        KeyJson previous=null;Set<String> shops=new HashSet<>();
        for(int n=0;n<i.targets.size();n++) {
            Before b=i.targets.get(n);After a=r.targets.get(n);validateKey(b.key);require(b.key.tenant.equals(i.merchantId)&&b.key.equals(a.key));
            require(previous==null||previous.compareTo(b.key)<0);previous=b.key;if("SHOP".equals(b.key.scopeType))shops.add(b.key.scopeId);
            validateSource(b.beforeSource);validateSource(a.afterSource);require(a.afterSource!=null);validateCoverage(a.afterCoverage);require(a.afterCoverage.key().equals(b.key));
            CoverageRow old=b.beforeCoverage,next=a.afterCoverage;
            require(next.environmentId.equals(i.environmentId)&&next.policyVersion.equals(i.policyVersion)&&next.protocolFingerprint.equals(i.protocolFingerprint)&&next.proofHash.equals(i.proofHash)&&next.lastCommandId.equals(i.commandId)&&next.updatedAt==r.completedAt);
            if("INIT".equals(i.operation)) {
                require(old==null&&"INACTIVE".equals(next.state)&&"1".equals(next.generation)&&next.activationRevision==null&&next.createdAt==r.completedAt);
                require(next.sourceFloor.equals(a.afterSource.revision));
                if(b.beforeSource==null)require(a.afterSource.equals(new SourceRow("1",r.completedAt)));else require(a.afterSource.equals(b.beforeSource));
            } else {
                validateCoverage(old);require(old.key().equals(b.key)&&old.environmentId.equals(i.environmentId)&&b.beforeSource!=null);
                require(number(b.beforeSource.revision)>=number(old.sourceFloor)&&number(old.generation)<MAX&&number(b.beforeSource.revision)<MAX);
                long rev=number(b.beforeSource.revision)+1;
                require(next.generation.equals(Long.toString(number(old.generation)+1))&&next.createdAt==old.createdAt&&next.sourceFloor.equals(Long.toString(rev))&&a.afterSource.equals(new SourceRow(Long.toString(rev),r.completedAt)));
                if("ACTIVATE".equals(i.operation))require(Set.of("INACTIVE","REVOKED").contains(old.state)&&"ACTIVE".equals(next.state)&&next.activationRevision.equals(Long.toString(rev)));
                else require("ACTIVE".equals(old.state)&&"REVOKED".equals(next.state)&&Objects.equals(next.activationRevision,old.activationRevision));
            }
        }
        require(shops.size()<=25);return new Change(i,r,inputHash,resultHash);
    }
    static void validateKey(KeyJson k){require(k!=null&&DOMAINS.contains(k.scopeType+"."+k.domain));k.key();}
    static void validateCoverage(CoverageRow r){
        require(r!=null);validateKey(r.key());require(POLICY.equals(r.policyVersion)&&Set.of("INACTIVE","ACTIVE","REVOKED").contains(r.state));
        number(r.generation);number(r.sourceFloor);uuid(r.environmentId);uuid(r.lastCommandId);sha(r.protocolFingerprint);sha(r.proofHash);time(r.createdAt);time(r.updatedAt);require(r.updatedAt>=r.createdAt);
        if(r.activationRevision!=null)require(number(r.activationRevision)<=number(r.sourceFloor));
        if(!"INACTIVE".equals(r.state))require(r.activationRevision!=null);
        if("INACTIVE".equals(r.state))require("1".equals(r.generation)&&r.activationRevision==null);
    }
    static void validateSource(SourceRow r){if(r!=null){number(r.revision);time(r.updatedAt);}}
    static long number(String value){try{require(value!=null&&value.matches("[1-9][0-9]{0,18}"));long v=Long.parseLong(value);require(v<=MAX);return v;}catch(RuntimeException e){throw corrupt();}}
    static void uuid(String s){require(s!=null&&s.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));}
    static void sha(String s){require(s!=null&&s.matches("[0-9a-f]{64}"));}
    static void time(long at){require(at>=0&&at<=MAX_TIME);}
    static void text(String s){
        require(s!=null&&!s.trim().isEmpty()&&s.indexOf(0)<0&&s.codePointCount(0,s.length())<=256);
        for(int n=0;n<s.length();n++){char ch=s.charAt(n);if(Character.isHighSurrogate(ch)){require(n+1<s.length()&&Character.isLowSurrogate(s.charAt(++n)));}else require(!Character.isLowSurrogate(ch));}
    }
    static void require(boolean ok){if(!ok)throw corrupt();}
    static com.dining.saas.common.BizException corrupt(){return new com.dining.saas.common.BizException(3013,"COV_CONTROL_CORRUPT");}
}
