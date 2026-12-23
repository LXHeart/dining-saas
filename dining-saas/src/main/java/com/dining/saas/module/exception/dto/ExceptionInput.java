package com.dining.saas.module.exception.dto;

import com.dining.saas.common.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalTime;
import java.util.*;

/** Fixed IF14/15 commands: no client supplied identity, money or completion evidence. */
public final class ExceptionInput {
    private ExceptionInput() {}
    public record Action(String requestId,long expectedVersion,String reason,String conclusion,String targetActorType,Long targetActorId) {}
    public record Duty(int weekday,String start,String end) {}
    public record Policy(long expectedRevision,boolean enabled,Long primaryActorId,Long backupActorId,List<Duty> dutyWindows,
                         Integer unclaimedEscalationMinutes,String severityThreshold,List<String> channels) {}
    public static Action action(JsonNode b,String action) {
        Set<String> allowed=new HashSet<>(Set.of("requestId","expectedVersion"));
        if(Set.of("release","assign","notes","wait").contains(action))allowed.add("reason");
        if(action.equals("close"))allowed.add("conclusion");
        if(action.equals("assign"))allowed.addAll(Set.of("targetActorType","targetActorId"));
        fields(b,allowed);String type=action.equals("assign")?text(b,"targetActorType",16,true):null;
        if(type!=null&&!Set.of("ADMIN","PLATFORM").contains(type))throw bad("targetActorType");
        return new Action(request(b),number(b,"expectedVersion",true),text(b,"reason",500,allowed.contains("reason")),
                text(b,"conclusion",500,action.equals("close")),type,type==null?null:id(b,"targetActorId"));
    }
    public static String create(JsonNode b){fields(b,Set.of("requestId"));return request(b);}
    public static Policy policy(JsonNode b){
        fields(b,Set.of("expectedRevision","enabled","primaryActorId","backupActorId","dutyWindows","unclaimedEscalationMinutes","severityThreshold","channels"));
        if(!b.path("enabled").isBoolean())throw bad("enabled");
        List<Duty> windows=new ArrayList<>();JsonNode w=b.path("dutyWindows");if(!w.isArray()||w.size()>14)throw bad("dutyWindows");
        for(JsonNode x:w){fields(x,Set.of("weekday","start","end"));long day=number(x,"weekday",false);String start=text(x,"start",5,true),end=text(x,"end",5,true);
            if(day>7||!start.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")||!end.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]|24:00")||start.compareTo(end)>=0)throw bad("dutyWindows");
            LocalTime.parse(start);if(!end.equals("24:00"))LocalTime.parse(end);windows.add(new Duty((int)day,start,end));}
        List<String> channels=new ArrayList<>();JsonNode c=b.path("channels");if(!c.isArray()||c.size()>4)throw bad("channels");
        for(JsonNode x:c){if(!x.isTextual()||!Set.of("IN_APP","WECOM","SMS","PHONE").contains(x.asText())||channels.contains(x.asText()))throw bad("channels");channels.add(x.asText());}
        channels.sort(Comparator.comparingInt(List.of("IN_APP","WECOM","SMS","PHONE")::indexOf));
        Long primary=b.hasNonNull("primaryActorId")?id(b,"primaryActorId"):null,backup=b.hasNonNull("backupActorId")?id(b,"backupActorId"):null;
        if(primary!=null&&primary.equals(backup))throw bad("主备不能同人");
        Long rawMinutes=b.hasNonNull("unclaimedEscalationMinutes")?number(b,"unclaimedEscalationMinutes",false):null;
        if(rawMinutes!=null&&rawMinutes>10080)throw bad("unclaimedEscalationMinutes");
        Integer minutes=rawMinutes==null?null:rawMinutes.intValue();
        String threshold=text(b,"severityThreshold",16,false);if(threshold!=null&&!Set.of("INFO","WARNING","CRITICAL").contains(threshold))throw bad("severityThreshold");
        return new Policy(number(b,"expectedRevision",true),b.path("enabled").booleanValue(),primary,backup,List.copyOf(windows),minutes,threshold,List.copyOf(channels));
    }
    public static void fields(JsonNode b,Set<String> names){if(b==null||!b.isObject())throw bad("body");b.fieldNames().forEachRemaining(k->{if(!names.contains(k))throw bad(k);});}
    private static String request(JsonNode b){String s=text(b,"requestId",64,true);if(!s.matches("[A-Za-z0-9_-]{1,64}"))throw bad("requestId");return s;}
    public static String text(JsonNode b,String k,int max,boolean required){JsonNode n=b.get(k);if(n==null||n.isNull()){if(required)throw bad(k);return null;}if(!n.isTextual())throw bad(k);String s=n.asText().trim();if(s.length()>max||required&&s.isEmpty())throw bad(k);return s;}
    public static long number(JsonNode b,String k,boolean zero){JsonNode n=b.get(k);if(n==null||!n.isIntegralNumber()||!n.canConvertToLong()||n.longValue()<(zero?0:1))throw bad(k);return n.longValue();}
    private static long id(JsonNode b,String k){JsonNode n=b.get(k);try{if(n==null||!(n.isTextual()||n.isIntegralNumber())||!n.asText().matches("[1-9][0-9]*"))throw bad(k);return Long.parseLong(n.asText());}catch(NumberFormatException e){throw bad(k);}}
    public static void page(int p,int s){if(p<1||s<1||s>100)throw bad("page/pageSize");}
    public static BizException bad(String field){return new BizException(1000,"参数不合法："+field);}
}
