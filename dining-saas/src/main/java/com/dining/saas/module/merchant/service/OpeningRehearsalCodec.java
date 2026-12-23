package com.dining.saas.module.merchant.service;

import com.dining.saas.module.merchant.dto.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningRehearsalMachine.*;
import static com.dining.saas.module.merchant.service.ShopOpeningService.SourceVersion;

/** Versioned immutable simulation snapshots. Decoding never consults mutable catalog or actor data. */
public final class OpeningRehearsalCodec {
    private OpeningRehearsalCodec() {}
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    public record Item(String skuId, String dishId, String dishName, String skuLabel,
                       int quantity, long unitAmount, long totalAmount) {}
    public record Table(String tableId, String tableNo) {}
    public record Trial(String trialNo, String shopId, String version, String environment, boolean simulationOnly,
                        Stage stage, Scenario scenario, String checkerVersion, String checkRunId, String profileVersion,
                        List<SourceVersion> sourceVersions, Item item, Table table, String fulfillmentMode,
                        boolean simulatedPaid, boolean simulatedRefunded, String createdBy, long createdAt, long updatedAt) {
        public Trial { sourceVersions = List.copyOf(sourceVersions); }
        public State state() { return new State(scenario, stage, Long.parseLong(version), simulatedPaid, simulatedRefunded); }
    }
    public record Event(String seq, String action, Stage fromStage, Stage toStage, String requestId,
                        String actorId, long at, Outcome outcome) {}
    public record SavedEvent(Event event, Trial result, String inputHash, String resultHash) {}
    public static ObjectNode tree(Object value) { return (ObjectNode) ShopResourceInput.strict(JSON.valueToTree(value).toString()); }
    public static String hash(Object value) { return ShopCalendarInput.hashJson(JSON.valueToTree(value)); }
    public static String definitionHash(Trial trial) {
        var n=tree(trial); n.remove(List.of("version","stage","simulatedPaid","simulatedRefunded","updatedAt"));
        return hash(n);
    }
    public static Trial decode(int contractVersion, String raw, long tenant, long shop) {
        try {
            require(contractVersion==1);
            var n=ShopResourceInput.strict(raw);
            Trial trial=JSON.treeToValue(n,Trial.class);
            require(n.equals(tree(trial))); // Forbid coercion, missing fields and unversioned additions.
            validate(trial,tenant,shop); return trial;
        } catch (Exception ex) { throw OpeningProfileStore.corrupt(); }
    }
    public static void validate(Trial t,long tenant,long shop) {
        try {
            require(tenant>0&&shop>0&&t!=null);
            OpeningRehearsalInput.trial(t.trialNo()); require(Long.toString(shop).equals(t.shopId()));
            require("SIMULATION".equals(t.environment())&&t.simulationOnly()); t.state();
            require(Long.toString(t.state().version()).equals(t.version()));
            require("opening-local-v1".equals(t.checkerVersion()));
            id(t.checkRunId(),true); id(t.createdBy(),true); require(id(t.profileVersion(),false)<Long.MAX_VALUE);
            var parsed=OpeningCheckInput.sources(JSON.valueToTree(t.sourceVersions()));
            require(parsed.stream().map(s->s.scopeType()+"."+s.domain()).toList().equals(OpeningRehearsalInput.DOMAINS));
            for(var s:parsed)require(s.scopeId().equals(Long.toString(s.scopeType().equals("TENANT")?tenant:shop)));
            Item i=t.item(); require(i!=null); id(i.skuId(),true);id(i.dishId(),true);
            text(i.dishName(),255);text(i.skuLabel(),255);require(i.quantity()==1&&i.unitAmount()>=0&&i.unitAmount()<=9007199254740991L&&i.totalAmount()==i.unitAmount());
            require(t.table()!=null);id(t.table().tableId(),true);text(t.table().tableNo(),255);
            require(Set.of("KDS","PRINT").contains(t.fulfillmentMode()));
            time(t.createdAt());time(t.updatedAt());require(t.updatedAt()>=t.createdAt());
            if(t.state().version()==1)require(t.createdAt()==t.updatedAt());
        } catch (RuntimeException ex) { throw OpeningProfileStore.corrupt(); }
    }
    static Trial advance(Trial before,Action action,long at) {
        var s=OpeningRehearsalMachine.apply(before.state(),action).after();
        return new Trial(before.trialNo(),before.shopId(),Long.toString(s.version()),before.environment(),true,
                s.stage(),s.scenario(),before.checkerVersion(),before.checkRunId(),before.profileVersion(),before.sourceVersions(),
                before.item(),before.table(),before.fulfillmentMode(),s.simulatedPaid(),s.simulatedRefunded(),before.createdBy(),before.createdAt(),at);
    }
    static ObjectNode receipt(long shop,OpeningRehearsalInput input,Trial result) {
        var n=JSON.createObjectNode().put("contractVersion",1).put("operation",input.operation()).put("requestId",input.requestId())
                .put("shopId",Long.toString(shop)).put("resourceId",result.trialNo()).put("resourceVersion",result.version())
                .put("completedAt",result.updatedAt()).put("replayed",false);
        n.set("result",tree(result)); return n;
    }
    static OpeningRehearsalInput input(String raw,long tenant,long actor,long shop,String operation,String key) {
        try {
            JsonNode full=ShopResourceInput.strict(raw);var n=((ObjectNode)full).deepCopy();
            String path="TRIAL_STEP".equals(operation)?n.path("trialNo").textValue():null;
            n.remove(List.of("merchantId","actorType","actorId","shopId","operation","trialNo"));
            var input=OpeningRehearsalInput.parse(n.toString(),operation,path,null);input.validateScope(tenant,shop);
            require(key.equals(input.requestId())&&input.canonical(tenant,actor,shop).equals(full));return input;
        } catch (RuntimeException ex) { throw OpeningProfileStore.corrupt(); }
    }
    static void binding(OpeningRehearsalInput input,Event event,Trial result) {
        require(event.requestId().equals(input.requestId())&&event.seq().equals(result.version())&&event.at()==result.updatedAt()&&event.toStage()==result.stage());
        if(input.operation().equals("TRIAL_CREATE")) {
            require(event.seq().equals("1")&&event.action().equals("CREATE")&&event.fromStage()==null&&event.outcome()==Outcome.APPLIED);
            require(result.checkRunId().equals(input.checkRunId().toString())&&result.profileVersion().equals(input.expectedProfileVersion().toString())
                    &&result.sourceVersions().equals(input.expectedSourceVersions())&&result.scenario()==input.scenario()
                    &&result.item().skuId().equals(input.skuId().toString())&&result.table().tableId().equals(input.tableId().toString())
                    &&result.createdBy().equals(event.actorId()));
        } else {
            require(input.trialNo().equals(result.trialNo())&&input.expectedVersion()+1==Long.parseLong(event.seq())&&input.action().name().equals(event.action()));
            require(event.fromStage()!=null&&event.outcome()==outcome(result.stage()));
            // The predecessor is determined by the scenario and the exact transition graph.
            State previous=OpeningRehearsalMachine.start(result.scenario());
            while(previous.version()<input.expectedVersion())previous=OpeningRehearsalMachine.apply(previous,allowedActions(previous).get(0)).after();
            require(previous.stage()==event.fromStage()&&OpeningRehearsalMachine.apply(previous,input.action()).after().equals(result.state()));
        }
    }
    static void chain(Trial current,List<SavedEvent> events,long tenant,long shop) {
        validate(current,tenant,shop);require(events.size()==current.state().version()&&events.size()<=7);
        String definition=definitionHash(current);Trial previous=null;
        for(int n=0;n<events.size();n++) {
            SavedEvent saved=events.get(n);Event event=saved.event();Trial result=saved.result();validate(result,tenant,shop);
            require(event.seq().equals(Integer.toString(n+1))&&event.seq().equals(result.version())&&result.trialNo().equals(current.trialNo())
                    &&definition.equals(definitionHash(result))&&hash(result).equals(saved.resultHash())&&sha(saved.inputHash())
                    &&event.at()==result.updatedAt()&&event.toStage()==result.stage());
            id(event.actorId(),true);ShopResourceInput.request(TextNode.valueOf(event.requestId()));
            if(n==0)require(event.action().equals("CREATE")&&event.fromStage()==null&&event.outcome()==Outcome.APPLIED&&result.createdBy().equals(event.actorId())&&result.state().equals(start(result.scenario())));
            else {
                require(event.fromStage()==previous.stage()&&result.updatedAt()>=previous.updatedAt());
                require(advance(previous,Action.valueOf(event.action()),result.updatedAt()).equals(result));
                require(event.outcome()==outcome(result.stage()));
            }
            previous=result;
        }
        require(current.equals(previous));
    }
    static Outcome outcome(Stage stage) { return stage==Stage.SIM_PAYMENT_UNKNOWN||stage==Stage.SIM_REFUND_UNKNOWN?Outcome.SIMULATED_UNKNOWN:Outcome.APPLIED; }
    static boolean sha(String value) { return value!=null&&value.matches("[0-9a-f]{64}"); }
    static long id(String value,boolean positive) { return ShopResourceInput.decimal(TextNode.valueOf(value),positive); }
    private static void text(String value,int max) { require(value!=null&&!value.isBlank()&&value.length()<=max); }
    private static void time(long value) { require(value>0&&value<253402300800000L); }
    static void require(boolean valid) { if(!valid)throw OpeningProfileStore.corrupt(); }
}
