package com.dining.saas.module.merchant.service;

import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;

/** Internal dependency only. No production file authority/provider is supplied by COV02-A. */
interface VerifiedCoverageEvidence {
    record Registration(String registrationHash,String environmentId,String lineageId,String environmentEpoch,String targetIdentityHash,String protocolFingerprint) {}
    record Proof(String proofHash,String registrationHash,String policyVersion,String protocolFingerprint,List<KeyJson> targets,List<String> allowedOperations) {
        public Proof {targets=List.copyOf(targets);allowedOperations=List.copyOf(allowedOperations);}
    }
    record Authorization(String authorizationHash,String registrationHash,String operatorId,List<String> operations,List<KeyJson> targets,String planHash,List<String> commandIds) {
        public Authorization {operations=List.copyOf(operations);targets=List.copyOf(targets);commandIds=List.copyOf(commandIds);}
    }
    record Permit(String mode,String registrationHash,String environmentId,String lineageId,String environmentEpoch,String targetIdentityHash,String protocolFingerprint,String packageHash) {}
    /** Immutable memory-only provider snapshot. No callbacks or file reads inside a read transaction. */
    final class Frozen implements VerifiedCoverageEvidence {
        private final Map<String,Registration> registrations;
        private final Map<String,Proof> proofs;
        private final Map<String,Authorization> authorizations;
        Frozen(Collection<Registration> registrations,Collection<Proof> proofs,Collection<Authorization> authorizations){
            this.registrations=index(registrations,Registration::registrationHash);
            this.proofs=index(proofs,Proof::proofHash);this.authorizations=index(authorizations,Authorization::authorizationHash);
        }
        private static <T> Map<String,T> index(Collection<T> values,java.util.function.Function<T,String> key){
            try{var out=new HashMap<String,T>();for(T value:values){String hash=key.apply(value);sha(hash);require(out.putIfAbsent(hash,value)==null);}return Map.copyOf(out);}
            catch(RuntimeException e){throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");}
        }
        public Registration registration(String hash){return registrations.get(hash);}
        public Proof proof(String hash){return proofs.get(hash);}
        public Authorization authorization(String hash){return authorizations.get(hash);}
    }
    Registration registration(String hash);
    Proof proof(String hash);
    Authorization authorization(String hash);

    static void require(boolean value){if(!value)throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");}
    static void registrationValid(Registration r) {
        try{require(r!=null);sha(r.registrationHash);uuid(r.environmentId);uuid(r.lineageId);number(r.environmentEpoch);sha(r.targetIdentityHash);sha(r.protocolFingerprint);}
        catch(RuntimeException e){throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");}
    }
    static <T extends Comparable<T>> void sorted(List<T> values) {
        require(values!=null&&!values.isEmpty());T prior=null;
        for(T v:values){require(v!=null&&(prior==null||prior.compareTo(v)<0));prior=v;}
    }
    static void keys(List<KeyJson> values){sorted(values);for(var key:values)try{validateKey(key);}catch(RuntimeException e){throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");}}
    static void operations(List<String> values){sorted(values);require(Set.of("INIT","ACTIVATE","REVOKE").containsAll(values));}
    static Registration check(VerifiedCoverageEvidence provider,Permit permit,Change change) {
        try {
            require(provider!=null);Input i=change.input();
            Proof p=provider.proof(i.proofHash());Authorization a=provider.authorization(i.authorizationHash());require(p!=null&&a!=null);
            sha(p.proofHash);sha(p.registrationHash);sha(p.protocolFingerprint);sha(a.authorizationHash);sha(a.registrationHash);sha(a.planHash);
            keys(p.targets);keys(a.targets);operations(p.allowedOperations);operations(a.operations);sorted(a.commandIds);a.commandIds.forEach(OpeningCoverageCodec::uuid);
            Registration r=provider.registration(p.registrationHash);registrationValid(r);
            require(p.proofHash.equals(i.proofHash())&&a.authorizationHash.equals(i.authorizationHash())&&p.registrationHash.equals(a.registrationHash)&&r.registrationHash.equals(p.registrationHash));
            require(r.environmentId.equals(i.environmentId())&&r.lineageId.equals(i.lineageId())&&r.environmentEpoch.equals(i.environmentEpoch())&&r.protocolFingerprint.equals(i.protocolFingerprint()));
            require(p.policyVersion.equals(i.policyVersion())&&p.protocolFingerprint.equals(i.protocolFingerprint())&&p.allowedOperations.contains(i.operation()));
            require(a.operatorId.equals(i.operatorId())&&a.operations.contains(i.operation())&&a.planHash.equals(i.planHash())&&a.commandIds.contains(i.commandId()));
            for(Before b:i.targets()){require(p.targets.contains(b.key())&&a.targets.contains(b.key()));}
            if(r.environmentId.equals(permit.environmentId()))require(r.registrationHash.equals(permit.registrationHash())&&r.lineageId.equals(permit.lineageId())&&r.environmentEpoch.equals(permit.environmentEpoch())&&r.targetIdentityHash.equals(permit.targetIdentityHash())&&r.protocolFingerprint.equals(permit.protocolFingerprint()));
            return r;
        }catch(RuntimeException e){throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");}
    }
}
