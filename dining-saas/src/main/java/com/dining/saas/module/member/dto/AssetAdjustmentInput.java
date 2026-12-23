package com.dining.saas.module.member.dto;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** IF13 strict wire inputs. Caller identities/balances never come from JSON. */
public final class AssetAdjustmentInput {
    private AssetAdjustmentInput() {}
    public record Content(String kind,long delta,String reason,String relatedBizNo,List<String> evidenceRefs) {}
    public record Create(Content content,String requestId,String snapshotToken,long policyRevision,Long expectedVersion) {}
    public record Review(String requestId,long expectedVersion,String decision,String reason) {}
    public record Action(String requestId,long expectedVersion,String reason) {}
    public record Limit(Long increase,Long decrease) {}
    public record Policy(boolean enabled,List<Long> applicants,List<Long> reviewers,Map<String,Limit> limits,long expectedRevision) {}
    private static final Set<String> CONTENT=Set.of("kind","delta","reason","relatedBizNo","evidenceRefs");
    public static Content preview(JsonNode b){fields(b,CONTENT);return content(b);}
    public static Create create(JsonNode b,String key,boolean revise){
        var allowed=new HashSet<>(CONTENT);allowed.addAll(Set.of("snapshotToken","policyRevision","confirm"));if(revise)allowed.add("expectedVersion");else allowed.add("requestId");fields(b,allowed);
        if(!b.path("confirm").isBoolean()||!b.path("confirm").booleanValue())throw bad("confirm");
        String token=text(b,"snapshotToken",64,true);if(!token.matches("[a-f0-9]{64}"))throw bad("snapshotToken");
        Long version=revise?positive(b,"expectedVersion",true):null;
        return new Create(content(b),revise?"revise-v"+version:request(b,key),token,positive(b,"policyRevision",false),version);
    }
    public static Review review(JsonNode b,String key){fields(b,Set.of("requestId","expectedVersion","decision","reason"));String decision=text(b,"decision",10,true);if(!Set.of("APPROVE","REJECT").contains(decision))throw bad("decision");return new Review(request(b,key==null?text(b,"requestId",64,true):key),positive(b,"expectedVersion",true),decision,text(b,"reason",500,true));}
    public static Action action(JsonNode b,String action){fields(b,Set.of("expectedVersion","reason"));long version=positive(b,"expectedVersion",true);return new Action(action+"-v"+version,version,text(b,"reason",500,false));}
    public static Policy policy(JsonNode b){
        fields(b,Set.of("enabled","applicants","reviewers","limits","expectedRevision"));if(!b.path("enabled").isBoolean())throw bad("enabled");
        var limits=new TreeMap<String,Limit>();JsonNode l=b.get("limits");fields(l,Set.of("POINT","PRINCIPAL","GIFT"));
        l.fieldNames().forEachRemaining(kind->{var v=l.get(kind);fields(v,Set.of("increase","decrease"));limits.put(kind,new Limit(optionalPositive(v,"increase"),optionalPositive(v,"decrease")));});
        return new Policy(b.get("enabled").booleanValue(),ids(b,"applicants"),ids(b,"reviewers"),limits,positive(b,"expectedRevision",true));
    }
    private static Content content(JsonNode b){
        String kind=text(b,"kind",16,true);if(!Set.of("POINT","PRINCIPAL","GIFT").contains(kind))throw bad("kind");
        long delta=integer(b,"delta");if(delta==0||delta==Long.MIN_VALUE)throw bad("delta");
        List<String> refs=new ArrayList<>();var evidence=b.get("evidenceRefs");if(evidence!=null&&!evidence.isNull()){
            if(!evidence.isArray()||evidence.size()>10)throw bad("evidenceRefs");for(var e:evidence){if(!e.isTextual())throw bad("evidenceRefs");String t=e.textValue().trim();if(t.isEmpty()||t.length()>500||t.contains("://"))throw bad("evidenceRefs");refs.add(t);}
        }
        return new Content(kind,delta,text(b,"reason",500,true),text(b,"relatedBizNo",64,true),List.copyOf(refs));
    }
    public static void fields(JsonNode b,Set<String> names){if(b==null||!b.isObject())throw bad("body");b.fieldNames().forEachRemaining(n->{if(!names.contains(n))throw bad(n);});}
    public static String request(JsonNode b,String key){String s=text(b,"requestId",64,true);if(!s.matches("[A-Za-z0-9_-]{1,64}")||!s.equals(key))throw bad("requestId/Idempotency-Key");return s;}
    public static String text(JsonNode b,String k,int max,boolean required){var n=b.get(k);if(n==null||n.isNull()){if(required)throw bad(k);return null;}if(!n.isTextual())throw bad(k);String s=n.textValue().trim();if(s.length()>max||required&&s.isEmpty())throw bad(k);return s;}
    public static long integer(JsonNode b,String k){var n=b.get(k);if(n==null||!n.isIntegralNumber()||!n.canConvertToLong())throw bad(k);return n.longValue();}
    public static long positive(JsonNode b,String k,boolean zero){long v=integer(b,k);if(v<0||!zero&&v==0)throw bad(k);return v;}
    private static Long optionalPositive(JsonNode b,String k){return b.hasNonNull(k)?positive(b,k,true):null;}
    private static List<Long> ids(JsonNode b,String k){var a=b.get(k);if(a==null||!a.isArray()||a.size()>50)throw bad(k);Set<Long> ids=new TreeSet<>();for(var n:a){try{if(!(n.isIntegralNumber()||n.isTextual())||!n.asText().matches("[1-9][0-9]*")||!ids.add(Long.valueOf(n.asText())))throw bad(k);}catch(NumberFormatException e){throw bad(k);}}return List.copyOf(ids);}
    public static BizException bad(String field){return new BizException(1000,"参数不合法："+field);}
}
