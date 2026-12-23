package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningRehearsalCodec.*;
import static com.dining.saas.module.merchant.service.OpeningRehearsalMachine.*;

/** Isolated history. Internal persistence needs an existing transaction; C0 HTTP never calls it. */
@Component
public class OpeningRehearsalStore {
    private final JdbcTemplate jdbc;
    private final boolean enabled;
    public OpeningRehearsalStore(JdbcTemplate jdbc,
            @Value("${dining.opening.rehearsal-schema-enabled:false}") boolean enabled,
            @Value("${dining.opening.rehearsal-write-enabled:false}") boolean writeEnabled) {
        if(writeEnabled)throw new IllegalStateException("C0 cannot enable rehearsal writes");
        this.jdbc=jdbc;this.enabled=enabled;if(enabled)OpeningRehearsalSchema.verify(jdbc);
    }
    public boolean enabled(){return enabled;}
    private void ready(){if(!enabled)throw new BizException(3013,"隔离演练尚未开放，请保留原申请");}
    private void transaction(){ready();require(TransactionSynchronizationManager.isActualTransactionActive());require(jdbc.getDataSource()!=null&&TransactionSynchronizationManager.hasResource(jdbc.getDataSource()));}
    record Head(long id,String definition) {}
    record Row(long id,Trial trial,String definition,String stateHash) {}
    record Request(long id,long shop,long actor,int contract,String input,String inputHash,String trialNo,long seq,String result,String hash,long at) {}
    public record History(Trial trial,List<Event> events) { public History{events=List.copyOf(events);} }

    private Row row(long tenant,long shop,String trialNo,boolean lock) {
        ready();OpeningRehearsalInput.trial(trialNo);
        var rows=jdbc.query("SELECT * FROM shop_rehearsal WHERE merchant_id=? AND shop_id=? AND trial_no=?"+(lock?" FOR UPDATE":""),(r,n)->readRow(r,tenant,shop),tenant,shop,trialNo);
        return rows.isEmpty()?null:rows.get(0);
    }
    /** Receipt recovery depends only on the immutable definition, never on the current mutable state. */
    private Head head(long tenant,long shop,String trialNo) {
        ready();OpeningRehearsalInput.trial(trialNo);
        var heads=jdbc.query("SELECT id,trial_no,merchant_id,shop_id,contract_version,simulation_only,scenario,check_run_id,checker_version,profile_version,source_versions_json,item_snapshot_json,table_snapshot_json,fulfillment_mode,created_by,created_at,definition_hash FROM shop_rehearsal WHERE merchant_id=? AND shop_id=? AND trial_no=?",(r,n)->{
            require(r.getLong("id")>0&&r.getLong("merchant_id")==tenant&&r.getLong("shop_id")==shop&&r.getInt("simulation_only")==1);
            // Supply a deterministic initial state only to validate the definition projection.
            var definition=new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("trialNo",r.getString("trial_no")).put("shopId",Long.toString(shop))
                .put("version","1").put("environment","SIMULATION").put("simulationOnly",true).put("stage","AWAITING_SIM_PAYMENT")
                .put("scenario",r.getString("scenario")).put("checkerVersion",r.getString("checker_version")).put("checkRunId",r.getString("check_run_id"))
                .put("profileVersion",r.getString("profile_version")).put("fulfillmentMode",r.getString("fulfillment_mode"))
                .put("simulatedPaid",false).put("simulatedRefunded",false).put("createdBy",r.getString("created_by"))
                .put("createdAt",epoch(r,"created_at")).put("updatedAt",epoch(r,"created_at"));
            definition.set("sourceVersions",ShopResourceInput.strict(r.getString("source_versions_json")));
            definition.set("item",ShopResourceInput.strict(r.getString("item_snapshot_json")));
            definition.set("table",ShopResourceInput.strict(r.getString("table_snapshot_json")));
            Trial carrier=decode(r.getInt("contract_version"),definition.toString(),tenant,shop);
            require(carrier.trialNo().equals("TRIAL-"+r.getLong("id"))&&definitionHash(carrier).equals(r.getString("definition_hash")));
            return new Head(r.getLong("id"),r.getString("definition_hash"));
        },tenant,shop,trialNo);
        return heads.isEmpty()?null:heads.get(0);
    }
    private Row readRow(ResultSet r,long tenant,long shop)throws SQLException {
        try {
            require(r.getLong("id")>0&&r.getLong("merchant_id")==tenant&&r.getLong("shop_id")==shop&&r.getInt("contract_version")==1);
            int simulation=r.getInt("simulation_only"),paid=r.getInt("simulated_paid"),refunded=r.getInt("simulated_refunded");
            require(simulation==1&&(paid==0||paid==1)&&(refunded==0||refunded==1));
            ObjectNode n=new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("trialNo",r.getString("trial_no")).put("shopId",Long.toString(shop))
                    .put("version",r.getString("version")).put("environment","SIMULATION").put("simulationOnly",true)
                    .put("stage",r.getString("stage")).put("scenario",r.getString("scenario")).put("checkerVersion",r.getString("checker_version"))
                    .put("checkRunId",r.getString("check_run_id")).put("profileVersion",r.getString("profile_version"))
                    .put("fulfillmentMode",r.getString("fulfillment_mode")).put("simulatedPaid",paid==1).put("simulatedRefunded",refunded==1)
                    .put("createdBy",r.getString("created_by")).put("createdAt",epoch(r,"created_at")).put("updatedAt",epoch(r,"updated_at"));
            n.set("sourceVersions",ShopResourceInput.strict(r.getString("source_versions_json")));n.set("item",ShopResourceInput.strict(r.getString("item_snapshot_json")));n.set("table",ShopResourceInput.strict(r.getString("table_snapshot_json")));
            Trial t=decode(r.getInt("contract_version"),n.toString(),tenant,shop);require(t.trialNo().equals("TRIAL-"+r.getLong("id")));
            require(definitionHash(t).equals(r.getString("definition_hash"))&&hash(t).equals(r.getString("state_hash")));
            return new Row(r.getLong("id"),t,r.getString("definition_hash"),r.getString("state_hash"));
        } catch(RuntimeException ex){throw OpeningProfileStore.corrupt();}
    }
    private static long epoch(ResultSet r,String field)throws SQLException {Long value=OpeningProfileStore.epoch(r.getObject(field,LocalDateTime.class));require(value!=null);return value;}
    private SavedEvent event(ResultSet r,long tenant,long shop,long id)throws SQLException {
        try {
            require(r.getLong("id")>0&&r.getLong("merchant_id")==tenant&&r.getLong("shop_id")==shop&&r.getLong("rehearsal_id")==id);
            Trial result=decode(r.getInt("contract_version"),r.getString("result_json"),tenant,shop);
            String from=r.getString("from_stage");Event event=new Event(r.getString("seq"),r.getString("action"),from==null?null:Stage.valueOf(from),Stage.valueOf(r.getString("to_stage")),r.getString("request_id"),r.getString("actor_id"),epoch(r,"created_at"),Outcome.valueOf(r.getString("outcome")));
            require(result.trialNo().equals("TRIAL-"+id)&&event.seq().equals(result.version())&&event.at()==result.updatedAt()
                    &&event.toStage()==result.stage()&&hash(result).equals(r.getString("result_hash"))&&sha(r.getString("input_hash")));
            id(event.actorId(),true);ShopResourceInput.request(TextNode.valueOf(event.requestId()));
            return new SavedEvent(event,result,r.getString("input_hash"),r.getString("result_hash"));
        }catch(RuntimeException ex){throw OpeningProfileStore.corrupt();}
    }
    History history(long tenant,long shop,String no) {
        transaction();var current=row(tenant,shop,no,false);if(current==null)return null;
        var events=jdbc.query("SELECT * FROM shop_rehearsal_event WHERE merchant_id=? AND rehearsal_id=? ORDER BY seq LIMIT 8",(r,n)->event(r,tenant,shop,current.id()),tenant,current.id());
        try {
            chain(current.trial(),events,tenant,shop);
            for(var saved:events) {
                Event e=saved.event();String operation=e.seq().equals("1")?"TRIAL_CREATE":"TRIAL_STEP";
                var request=find(tenant,Long.parseLong(e.actorId()),operation,e.requestId());require(request!=null&&request.shop()==shop);
                verify(tenant,operation,e.requestId(),request,new Head(current.id(),current.definition()),saved);
            }
            return new History(current.trial(),events.stream().map(SavedEvent::event).toList());
        }catch(DataAccessException ex){throw ex;}catch(RuntimeException ex){throw OpeningProfileStore.corrupt();}
    }
    List<String> numbers(long tenant,long shop,long size,long offset,String stage){
        transaction();String sql="SELECT trial_no FROM shop_rehearsal WHERE merchant_id=? AND shop_id=?";var args=new ArrayList<Object>(List.of(tenant,shop));
        if(stage!=null){sql+=" AND stage=?";args.add(stage);}args.add(size);args.add(offset);
        return jdbc.query(sql+" ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",(r,n)->r.getString(1),args.toArray());
    }
    long count(long tenant,long shop,String stage){transaction();return stage==null?jdbc.queryForObject("SELECT COUNT(*) FROM shop_rehearsal WHERE merchant_id=? AND shop_id=?",Long.class,tenant,shop):jdbc.queryForObject("SELECT COUNT(*) FROM shop_rehearsal WHERE merchant_id=? AND shop_id=? AND stage=?",Long.class,tenant,shop,stage);}
    Request find(long tenant,long actor,String operation,String key) {
        transaction();require(Set.of("TRIAL_CREATE","TRIAL_STEP").contains(operation));
        var rows=jdbc.query("SELECT * FROM opening_request WHERE merchant_id=? AND actor_type='ADMIN' AND actor_id=? AND operation=? AND request_id=?",(r,n)->new Request(r.getLong("id"),r.getLong("shop_id"),r.getLong("actor_id"),r.getInt("contract_version"),r.getString("input_json"),r.getString("payload_hash"),r.getString("resource_id"),r.getLong("resource_version"),r.getString("result_json"),r.getString("result_hash"),epoch(r,"completed_at")),tenant,actor,operation,key);
        return rows.isEmpty()?null:rows.get(0);
    }
    ObjectNode replay(long tenant,long shop,long actor,OpeningRehearsalInput input,Request request) {
        if(request.shop()!=shop)throw conflict();ObjectNode result=verified(tenant,input.operation(),input.requestId(),request);
        if(!input.hash(tenant,actor,shop).equals(request.inputHash()))throw conflict();return result;
    }
    ObjectNode verified(long tenant,String operation,String key,Request request) {
        transaction();try {
            var parent=head(tenant,request.shop(),request.trialNo());require(parent!=null);
            var rows=jdbc.query("SELECT * FROM shop_rehearsal_event WHERE merchant_id=? AND rehearsal_id=? AND seq=?",(r,n)->event(r,tenant,request.shop(),parent.id()),tenant,parent.id(),request.seq());
            require(rows.size()==1);return verify(tenant,operation,key,request,parent,rows.get(0)).put("replayed",true);
        }catch(DataAccessException ex){throw ex;}catch(RuntimeException ex){throw OpeningProfileStore.corrupt();}
    }
    private ObjectNode verify(long tenant,String operation,String key,Request request,Head parent,SavedEvent saved) {
        require(request.id()>0&&request.actor()>0&&request.contract()==1&&request.seq()>=1&&request.seq()<=7);
        Trial result=saved.result();Event event=saved.event();var input=input(request.input(),tenant,request.actor(),request.shop(),operation,key);
        require(request.trialNo().equals(result.trialNo())&&Long.toString(request.seq()).equals(result.version())&&request.at()==result.updatedAt()
                &&event.actorId().equals(Long.toString(request.actor()))&&saved.inputHash().equals(request.inputHash())&&input.hash(tenant,request.actor(),request.shop()).equals(request.inputHash())
                &&definitionHash(result).equals(parent.definition()));
        binding(input,event,result);
        ObjectNode receipt=receipt(request.shop(),input,result);require(receipt.equals(ShopResourceInput.strict(request.result()))&&hash(receipt).equals(request.hash()));return receipt;
    }

    /** Called only by controlled internal plans; no production C0 call site constructs a plan. */
    ObjectNode persist(long tenant,long actor,OpeningRehearsalInput input,Trial result,long eventId,long requestId,long auditId) {
        transaction();
        try{return persistInTransaction(tenant,actor,input,result,eventId,requestId,auditId);}
        catch(RuntimeException|Error ex){
            var holder=(org.springframework.jdbc.datasource.ConnectionHolder)TransactionSynchronizationManager.getResource(jdbc.getDataSource());
            if(holder!=null)holder.setRollbackOnly();
            throw ex;
        }
    }
    private ObjectNode persistInTransaction(long tenant,long actor,OpeningRehearsalInput input,Trial result,long eventId,long requestId,long auditId) {
        require(!TransactionSynchronizationManager.isCurrentTransactionReadOnly());require(actor>0&&eventId>0&&requestId>0&&auditId>0);
        long shop=id(result.shopId(),true),id=Long.parseLong(OpeningRehearsalInput.trial(result.trialNo()).substring(6));
        validate(result,tenant,shop);input.validateScope(tenant,shop);
        require(input.canonical(tenant,actor,shop).equals(input(input.canonical(tenant,actor,shop).toString(),tenant,actor,shop,input.operation(),input.requestId()).canonical(tenant,actor,shop)));
        var old=find(tenant,actor,input.operation(),input.requestId());if(old!=null)return replay(tenant,shop,actor,input,old);
        boolean create=input.operation().equals("TRIAL_CREATE");Row previous=row(tenant,shop,result.trialNo(),true);
        if(create&&previous!=null||!create&&previous==null)throw conflict();
        Event event;
        if(create)event=new Event("1","CREATE",null,Stage.AWAITING_SIM_PAYMENT,input.requestId(),Long.toString(actor),result.updatedAt(),Outcome.APPLIED);
        else {
            require(history(tenant,shop,result.trialNo())!=null);
            if(!previous.trial().version().equals(input.expectedVersion().toString()))throw conflict();
            Trial expected;try{expected=advance(previous.trial(),input.action(),result.updatedAt());}catch(OpeningRehearsalMachine.InvalidTransitionException ex){throw conflict();}
            if(!expected.equals(result))throw conflict();require(result.updatedAt()>=previous.trial().updatedAt());
            event=new Event(result.version(),input.action().name(),previous.trial().stage(),result.stage(),input.requestId(),Long.toString(actor),result.updatedAt(),outcome(result.stage()));
        }
        binding(input,event,result);var json=tree(result);var at=OpeningProfileStore.date(result.updatedAt());
        if(create) {
            require(jdbc.queryForObject("SELECT COUNT(*) FROM shop s JOIN merchant m ON m.id=s.merchant_id JOIN shop_opening_check_run r ON r.merchant_id=s.merchant_id AND r.shop_id=s.id WHERE s.merchant_id=? AND s.id=? AND r.id=? AND r.checker_version=? AND r.profile_version=?",Long.class,tenant,shop,Long.parseLong(result.checkRunId()),result.checkerVersion(),Long.parseLong(result.profileVersion()))==1);
            var bindings=jdbc.query("SELECT source_versions_json,checked_at FROM shop_opening_check_run WHERE merchant_id=? AND shop_id=? AND id=?",(r,n)->new Object[]{r.getString(1),epoch(r,"checked_at")},tenant,shop,Long.parseLong(result.checkRunId()));
            require(bindings.size()==1&&result.createdAt()>=(Long)bindings.get(0)[1]);
            var originalSources=OpeningCheckInput.sources(ShopResourceInput.strict((String)bindings.get(0)[0]));
            require(originalSources.stream().filter(source->OpeningRehearsalInput.DOMAINS.contains(source.scopeType()+"."+source.domain())).toList().equals(result.sourceVersions()));
            jdbc.update("INSERT INTO shop_rehearsal(id,trial_no,merchant_id,shop_id,contract_version,version,stage,scenario,simulation_only,check_run_id,checker_version,profile_version,source_versions_json,item_snapshot_json,table_snapshot_json,fulfillment_mode,simulated_paid,simulated_refunded,created_by,created_at,updated_at,definition_hash,state_hash) VALUES(?,?,?,?,1,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id,result.trialNo(),tenant,shop,Long.parseLong(result.version()),result.stage().name(),result.scenario().name(),1,Long.parseLong(result.checkRunId()),result.checkerVersion(),Long.parseLong(result.profileVersion()),json.get("sourceVersions").toString(),json.get("item").toString(),json.get("table").toString(),result.fulfillmentMode(),result.simulatedPaid()?1:0,result.simulatedRefunded()?1:0,actor,OpeningProfileStore.date(result.createdAt()),at,definitionHash(result),hash(result));
        }else if(jdbc.update("UPDATE shop_rehearsal SET version=?,stage=?,simulated_paid=?,simulated_refunded=?,updated_at=?,state_hash=? WHERE merchant_id=? AND shop_id=? AND id=? AND version=?",Long.parseLong(result.version()),result.stage().name(),result.simulatedPaid()?1:0,result.simulatedRefunded()?1:0,at,hash(result),tenant,shop,id,input.expectedVersion())!=1)throw conflict();
        jdbc.update("INSERT INTO shop_rehearsal_event(id,merchant_id,shop_id,rehearsal_id,seq,contract_version,action,from_stage,to_stage,request_id,actor_id,outcome,created_at,input_hash,result_json,result_hash) VALUES(?,?,?,?,?,1,?,?,?,?,?,?,?,?,?,?)",eventId,tenant,shop,id,Long.parseLong(event.seq()),event.action(),event.fromStage()==null?null:event.fromStage().name(),event.toStage().name(),input.requestId(),actor,event.outcome().name(),at,input.hash(tenant,actor,shop),json.toString(),hash(result));
        var receipt=receipt(shop,input,result);
        jdbc.update("INSERT INTO opening_request(id,merchant_id,actor_type,actor_id,shop_id,operation,request_id,payload_hash,contract_version,input_json,resource_id,resource_version,result_json,result_hash,completed_at) VALUES(?,?,'ADMIN',?,?,?,?,?,1,?,?,?,?,?,?)",requestId,tenant,actor,shop,input.operation(),input.requestId(),input.hash(tenant,actor,shop),input.canonical(tenant,actor,shop).toString(),result.trialNo(),Long.parseLong(result.version()),receipt.toString(),hash(receipt),at);
        var audit=tree(Map.of("environment","SIMULATION","requestId",input.requestId(),"reason",input.reason(),"trialNo",result.trialNo(),"version",result.version()));
        jdbc.update("INSERT INTO admin_operation_log(id,merchant_id,user_id,module,action,target_type,target_id,after_json,created_at,updated_at) VALUES(?,?,?,'SHOP_OPENING',?,'SHOP_REHEARSAL',?,?,?,?)",auditId,tenant,actor,input.operation(),id,audit.toString(),at,at);
        require(history(tenant,shop,result.trialNo()).trial().equals(result));return receipt;
    }
    static BizException conflict(){return new BizException(3014,"演练状态或原申请已变化，请先核对");}
}
