package com.dining.saas.module.member.service;

import com.dining.saas.common.*;
import com.dining.saas.id.IdGenerator;
import com.dining.saas.module.account.service.AdminPermissionService;
import com.dining.saas.module.member.dto.AssetAdjustmentInput.*;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import com.fasterxml.jackson.databind.*;
import org.springframework.dao.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;

/** IF13: applicant/reviewer transaction, then a separate internal execution transaction. */
@Service
public class AssetAdjustmentService {
    static final String POLICY="member.asset.adjustment.policy.v1";
    private final JdbcTemplate db;
    private final IdGenerator ids;
    private final ObjectMapper json;
    private final ShopScopeResolver scopes;
    private final AdminPermissionService permissions;
    private final TransactionTemplate tx;
    public AssetAdjustmentService(JdbcTemplate db,IdGenerator ids,ObjectMapper json,ShopScopeResolver scopes,
                                  AdminPermissionService permissions,PlatformTransactionManager manager){
        this.db=db;this.ids=ids;this.json=json;this.scopes=scopes;this.permissions=permissions;
        tx=new TransactionTemplate(manager);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    private <T>T transaction(Supplier<T> action){return tx.execute(s->action.get());}
    private long tenant(){return TenantContext.getTenantId();}
    private long actor(){return UserContext.getUserId();}
    private void access(String permission,boolean write){
        ShopScope scope=write?scopes.lockForWrite():scopes.resolve(UserContext.get());
        if(scope.mode()!=ShopScope.Mode.ALL||!UserContext.get().hasPermission("member:asset:view")||permission!=null&&!UserContext.get().hasPermission(permission))throw forbidden("调账需要当前全商户范围及对应资产权限");
    }
    public Map<String,Object> policy(){scopes.resolve(UserContext.get());if(!UserContext.get().hasPermission("member:asset:view"))throw forbidden("需要资产查看权限");return policyView(readPolicy(false));}
    public Map<String,Object> savePolicy(Policy input){return transaction(()->{
        // Match existing writers: merchant parent before the complete ID-ordered user set and authorization.
        if(db.queryForList("SELECT id FROM merchant WHERE id=? FOR UPDATE",tenant()).size()!=1)throw forbidden("商户不存在或不可访问");
        Set<Long> people=new TreeSet<>(input.applicants());people.addAll(input.reviewers());people.add(actor());lockUsers(people);
        access("account:manage",true);
        JsonNode before=readPolicy(true);long revision=before.path("revision").asLong();if(revision!=input.expectedRevision())throw conflict("POLICY_VERSION_CONFLICT");
        for(long user:input.applicants())if(!qualified(user,"member:asset:adjust",false,true))throw forbidden("申请人员当前权限或范围不合法");
        for(long user:input.reviewers())if(!qualified(user,"member:asset:review",false,true))throw forbidden("复核人员当前权限或范围不合法");
        var next=new LinkedHashMap<String,Object>();next.put("revision",Math.addExact(revision,1));next.put("enabled",input.enabled());next.put("applicants",input.applicants());next.put("reviewers",input.reviewers());next.put("limits",input.limits());
        String encoded=encode(next);if(encoded.length()>2000)throw invalid("政策超过2000字符容量");
        db.update("INSERT INTO merchant_config(id,merchant_id,config_key,config_value,updated_by) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE config_value=VALUES(config_value),updated_by=VALUES(updated_by)",ids.nextId(),tenant(),POLICY,encoded,actor());
        audit(actor(),"asset_adjustment_policy",null,before,next);return policyView(tree(encoded));
    });}
    private JsonNode readPolicy(boolean lock){
        var rows=db.queryForList("SELECT config_value FROM merchant_config WHERE merchant_id=? AND config_key=?"+(lock?" FOR UPDATE":""),tenant(),POLICY);
        if(rows.isEmpty())return json.valueToTree(Map.of("revision",0,"enabled",false,"applicants",List.of(),"reviewers",List.of(),"limits",Map.of()));
        try{JsonNode p=tree((String)rows.get(0).get("config_value"));if(!p.isObject()||!p.path("revision").canConvertToLong()||p.path("revision").asLong()<1||!p.path("enabled").isBoolean()||!p.path("applicants").isArray()||!p.path("reviewers").isArray()||!p.path("limits").isObject())throw conflict("CAPABILITY_NOT_CONFIGURED");return p;}catch(RuntimeException e){throw conflict("CAPABILITY_NOT_CONFIGURED：政策数据待核");}
    }
    private Map<String,Object> policyView(JsonNode p){
        var result=new LinkedHashMap<String,Object>();result.put("revision",p.path("revision").asLong());result.put("enabled",p.path("enabled").asBoolean());
        for(String group:List.of("applicants","reviewers")){List<String> list=new ArrayList<>();p.path(group).forEach(n->list.add(n.asText()));result.put(group,list);}
        result.put("limits",p.path("limits"));result.put("gaps",policyGaps(p));return result;
    }
    private List<String> policyGaps(JsonNode p){
        List<String> gaps=new ArrayList<>();if(!p.path("enabled").asBoolean())gaps.add("POLICY_DISABLED");
        Set<Long> a=people(p,"applicants"),r=people(p,"reviewers");
        boolean pair=false;for(long applicant:a)for(long reviewer:r)if(applicant!=reviewer&&qualified(applicant,"member:asset:adjust",false,false)&&qualified(reviewer,"member:asset:review",false,false))pair=true;
        if(!pair)gaps.add("NO_VALID_DISTINCT_ACTORS");
        for(String k:List.of("POINT","PRINCIPAL","GIFT"))for(String d:List.of("increase","decrease"))if(limit(p,k,d)==null)gaps.add("LIMIT_MISSING_"+k+"_"+d.toUpperCase(Locale.ROOT));return gaps;
    }
    private Set<Long> people(JsonNode p,String group){Set<Long> users=new TreeSet<>();for(var n:p.path(group)){try{long id=Long.parseLong(n.asText());if(id>0)users.add(id);}catch(NumberFormatException ignored){}}return users;}
    private Long limit(JsonNode p,String kind,String direction){JsonNode n=p.path("limits").path(kind).path(direction);return n.isIntegralNumber()&&n.canConvertToLong()&&n.longValue()>=0?n.longValue():null;}
    public Map<String,Object> preview(long member,Content input){access("member:asset:adjust",false);requireMoney(input.kind());return previewResult(member,input,readPolicy(false),false,actor());}
    private Map<String,Object> previewResult(long member,Content input,JsonNode policy,boolean lock,long applicant){
        var snapshot=snapshot(member,input,policy,lock);var reasons=eligibility(input,policy,snapshot,applicant,lock);
        var out=new LinkedHashMap<String,Object>(snapshot);out.remove("content");out.remove("memberStatus");out.remove("accountId");out.put("memberId",Long.toString(member));
        out.put("snapshotToken",digest(snapshot));out.put("eligibility",Map.of("eligible",reasons.isEmpty(),"reasons",reasons));out.put("gaps",reasons);
        out.put("relatedApplications",db.queryForList("SELECT application_no applicationNo,status,version FROM member_asset_adjustment WHERE merchant_id=? AND member_id=? AND kind=? AND related_biz_no=? ORDER BY id DESC LIMIT 20",tenant(),member,input.kind(),input.relatedBizNo()));return out;
    }
    private Map<String,Object> snapshot(long member,Content input,JsonNode policy,boolean lock){
        var members=db.queryForList("SELECT status FROM member WHERE merchant_id=? AND id=?"+(lock?" FOR UPDATE":""),tenant(),member);if(members.isEmpty())throw new BizException(404,"会员不存在或不可访问");
        boolean point=input.kind().equals("POINT");var accounts=db.queryForList("SELECT * FROM "+(point?"point_account":"stored_account")+" WHERE merchant_id=? AND member_id=?"+(lock?" FOR UPDATE":""),tenant(),member);
        Map<String,Object> account=accounts.isEmpty()?null:accounts.get(0);var s=new TreeMap<String,Object>();s.put("memberId",member);s.put("memberStatus",members.get(0).get("status"));s.put("policyRevision",policy.path("revision").asLong());s.put("content",input);
        s.put("accountState",account==null?"ABSENT":"PRESENT");s.put("accountId",account==null?null:n(account,"id"));s.put("version",account==null?null:n(account,"version"));s.put("status",account==null?1:n(account,"status"));
        var balances=new TreeMap<String,Long>();var frozen=new TreeMap<String,Long>();
        if(point){balances.put("POINT",account==null?0:n(account,"balance"));}
        else{balances.put("PRINCIPAL",account==null?0:n(account,"balance"));balances.put("GIFT",account==null?0:n(account,"gift_balance"));frozen.put("principal",account==null?0:n(account,"frozen_principal"));frozen.put("gift",account==null?0:n(account,"frozen_gift"));}
        s.put("balances",balances);s.put("frozen",frozen);long before=balances.get(input.kind());s.put("before",before);
        try{s.put("after",Math.addExact(before,input.delta()));}catch(ArithmeticException e){s.put("after",null);}
        // Ledger consistency is checked; a balance correction must not pretend to repair an existing unexplained ledger gap.
        boolean clean=true;if(!point){for(int type:List.of(1,2)){java.math.BigDecimal sum=db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM stored_flow WHERE merchant_id=? AND member_id=? AND account_type=?",java.math.BigDecimal.class,tenant(),member,type);if(sum==null||sum.compareTo(java.math.BigDecimal.valueOf(balances.get(type==1?"PRINCIPAL":"GIFT")))!=0)clean=false;}}
        s.put("ledgerConsistent",clean);return s;
    }
    @SuppressWarnings("unchecked") private List<String> eligibility(Content input,JsonNode p,Map<String,Object> s,long applicant,boolean locked){
        List<String> reasons=new ArrayList<>();if(!p.path("enabled").asBoolean())reasons.add("CAPABILITY_NOT_CONFIGURED");
        boolean money=!input.kind().equals("POINT");if(!people(p,"applicants").contains(applicant)||!qualified(applicant,"member:asset:adjust",money,locked))reasons.add("APPLICANT_NOT_ELIGIBLE");
        boolean reviewer=false;for(long id:people(p,"reviewers"))if(id!=applicant&&qualified(id,"member:asset:review",money,false))reviewer=true;if(!reviewer)reasons.add("NO_VALID_DISTINCT_REVIEWER");
        Long cap=limit(p,input.kind(),input.delta()>0?"increase":"decrease");if(cap==null)reasons.add("LIMIT_NOT_CONFIGURED");else if(Math.abs(input.delta())>cap)reasons.add("LIMIT_EXCEEDED");
        if(number(s.get("memberStatus"))!=1||number(s.get("status"))!=1)reasons.add("ACCOUNT_DISABLED");
        if(((Map<String,Long>)s.get("balances")).values().stream().anyMatch(v->v<0))reasons.add("ACCOUNT_DATA_INVALID");
        if(((Map<String,Long>)s.get("frozen")).values().stream().anyMatch(v->v!=0))reasons.add("ACCOUNT_FROZEN");
        if(s.get("after")==null||number(s.get("after"))<0)reasons.add("BALANCE_OUT_OF_RANGE");
        if(s.get("version")!=null&&number(s.get("version"))>=Integer.MAX_VALUE)reasons.add("ACCOUNT_VERSION_EXHAUSTED");
        if(!Boolean.TRUE.equals(s.get("ledgerConsistent")))reasons.add("LEDGER_MISMATCH");return reasons;
    }
    public Map<String,Object> create(long member,Create input){return transaction(()->{
        lockUsers(Set.of(actor()));access("member:asset:adjust",true);requireMoney(input.content().kind());JsonNode p=readPolicy(true);
        var existing=db.queryForList("SELECT * FROM member_asset_adjustment WHERE merchant_id=? AND applicant_id=? AND request_id=? FOR UPDATE",tenant(),actor(),input.requestId());
        String hash=digest(Map.of("member",member,"input",input));if(!existing.isEmpty()){if(!hash.equals(existing.get(0).get("request_hash")))throw invalid("同一requestId不能改变申请内容");return detail(existing.get(0));}
        var s=snapshot(member,input.content(),p,true);checkPreview(input,p,s);var reasons=eligibility(input.content(),p,s,actor(),true);if(!reasons.isEmpty())throw conflict(String.join(",",reasons));
        long id=ids.nextId();String no="AA"+id;
        db.update("INSERT INTO member_asset_adjustment(id,merchant_id,member_id,applicant_id,application_no,request_id,request_hash,kind,delta,related_biz_no,reason,evidence_json,policy_revision,snapshot_hash,snapshot_json,status) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'PENDING_REVIEW')",id,tenant(),member,actor(),no,input.requestId(),hash,input.content().kind(),input.content().delta(),input.content().relatedBizNo(),input.content().reason(),encode(input.content().evidenceRefs()),input.policyRevision(),input.snapshotToken(),encode(s));
        var row=load(no,true);event(row,actor(),"SUBMIT",input.requestId(),hash,null,input);audit(actor(),"asset_adjustment_submit",id,null,detail(row));return detail(row);
    });}
    public Map<String,Object> get(String no){access(null,false);var row=load(no,false);visible(row);return detail(row);}
    public Map<String,Object> request(String request){access("member:asset:adjust",false);var rows=db.queryForList("SELECT * FROM member_asset_adjustment WHERE merchant_id=? AND applicant_id=? AND request_id=?",tenant(),actor(),request);if(rows.isEmpty())throw new BizException(404,"申请意图暂无回执");return detail(rows.get(0));}
    public Map<String,Object> list(String status,String kind,Long member,int page,int size){
        access(null,false);if(page<1||size<1||size>100)throw invalid("分页参数");
        if(status!=null&&!Set.of("PENDING_REVIEW","REJECTED","CANCELLED","EXECUTING","SUCCEEDED","FAILED","RECHECK_REQUIRED").contains(status))throw invalid("status");
        if(kind!=null&&!Set.of("POINT","PRINCIPAL","GIFT").contains(kind))throw invalid("kind");
        String where="merchant_id=?";List<Object> args=new ArrayList<>(List.of(tenant()));
        if(!UserContext.get().hasPermission("member:asset:review")){if(!UserContext.get().hasPermission("member:asset:adjust"))throw forbidden("需要申请或复核权限");where+=" AND applicant_id=?";args.add(actor());}
        if(status!=null){where+=" AND status=?";args.add(status);}if(kind!=null){where+=" AND kind=?";args.add(kind);}if(member!=null){where+=" AND member_id=?";args.add(member);}
        long count=db.queryForObject("SELECT COUNT(*) FROM member_asset_adjustment WHERE "+where,Long.class,args.toArray());args.add(size);args.add(Math.multiplyExact((long)page-1,size));
        var rows=db.queryForList("SELECT * FROM member_asset_adjustment WHERE "+where+" ORDER BY id DESC LIMIT ? OFFSET ?",args.toArray());return Map.of("page",page,"pageSize",size,"total",count,"records",rows.stream().map(this::summary).toList());
    }
    private void visible(Map<String,Object> row){if(!UserContext.get().hasPermission("member:asset:review")&&!(n(row,"applicant_id")==actor()&&UserContext.get().hasPermission("member:asset:adjust")))throw forbidden("无申请读取权限");}
    public Map<String,Object> review(String no,Review input){
        String state=transaction(()->{
            var initial=load(no,false);lockUsers(new TreeSet<>(List.of(n(initial,"applicant_id"),actor())));access("member:asset:review",true);JsonNode p=readPolicy(true);var row=load(no,true);
            requireMoney(text(row,"kind"));if(n(row,"applicant_id")==actor())throw forbidden("申请人与复核人必须不同");
            if(!people(p,"reviewers").contains(actor())||!qualified(actor(),"member:asset:review",!text(row,"kind").equals("POINT"),true))throw forbidden("当前不具备复核资格");
            String hash=digest(input);if(replayed(row,"REVIEW",input.requestId(),hash))return text(row,"status");
            version(row,input.expectedVersion());requireStatus(row,Set.of("PENDING_REVIEW"));
            var before=summary(row);
            if(input.decision().equals("REJECT")){change(row,"REJECTED",null);event(row,actor(),"REVIEW",input.requestId(),hash,before,input);audit(actor(),"asset_adjustment_reject",n(row,"id"),before,summary(row));return "REJECTED";}
            var snapshot=snapshot(n(row,"member_id"),content(row),p,true);var reasons=eligibility(content(row),p,snapshot,n(row,"applicant_id"),true);
            if(!text(row,"snapshot_hash").equals(digest(snapshot)))reasons.add("SNAPSHOT_CHANGED");
            if(!reasons.isEmpty()){change(row,"RECHECK_REQUIRED",String.join(",",reasons));event(row,actor(),"REVIEW",input.requestId(),hash,before,input);return "RECHECK_REQUIRED";}
            db.update("UPDATE member_asset_adjustment SET status='EXECUTING',reviewer_id=?,approved_revision=revision,approved_at=NOW(3),version=version+1,error_code=NULL,error_message=NULL WHERE merchant_id=? AND id=?",actor(),tenant(),n(row,"id"));row=load(no,true);
            var approval=new LinkedHashMap<String,Object>();approval.put("decision",input);approval.put("applicantAuthorization",authorization(n(row,"applicant_id")));approval.put("reviewerAuthorization",authorization(actor()));
            event(row,actor(),"REVIEW",input.requestId(),hash,before,approval);audit(actor(),"asset_adjustment_approve",n(row,"id"),before,summary(row));return "EXECUTING";
        });
        if(state.equals("EXECUTING"))execute(no);return get(no);
    }
    public Map<String,Object> cancel(String no,Action input){return transaction(()->{
        lockUsers(Set.of(actor()));access("member:asset:adjust",true);readPolicy(true);var row=load(no,true);requireMoney(text(row,"kind"));if(n(row,"applicant_id")!=actor())throw forbidden("仅原申请人可取消");
        String hash=digest(input);if(replayed(row,"CANCEL",input.requestId(),hash))return detail(row);version(row,input.expectedVersion());requireStatus(row,Set.of("PENDING_REVIEW","RECHECK_REQUIRED"));var before=summary(row);change(row,"CANCELLED",null);event(row,actor(),"CANCEL",input.requestId(),hash,before,input);audit(actor(),"asset_adjustment_cancel",n(row,"id"),before,summary(row));return detail(row);
    });}
    public Map<String,Object> revise(String no,Create input){return transaction(()->{
        lockUsers(Set.of(actor()));access("member:asset:adjust",true);requireMoney(input.content().kind());JsonNode p=readPolicy(true);var row=load(no,true);if(n(row,"applicant_id")!=actor())throw forbidden("仅原申请人可修订");
        String hash=digest(input);if(replayed(row,"REVISE",input.requestId(),hash))return detail(row);version(row,input.expectedVersion());requireStatus(row,Set.of("RECHECK_REQUIRED"));
        if(!text(row,"kind").equals(input.content().kind())||!text(row,"related_biz_no").equals(input.content().relatedBizNo()))throw invalid("修订不得改变资产类型或来源");
        var s=snapshot(n(row,"member_id"),input.content(),p,true);checkPreview(input,p,s);var reasons=eligibility(input.content(),p,s,actor(),true);if(!reasons.isEmpty())throw conflict(String.join(",",reasons));var before=summary(row);
        db.update("UPDATE member_asset_adjustment SET delta=?,reason=?,evidence_json=?,policy_revision=?,snapshot_hash=?,snapshot_json=?,revision=revision+1,version=version+1,status='PENDING_REVIEW',reviewer_id=NULL,approved_revision=NULL,approved_at=NULL,error_code=NULL,error_message=NULL WHERE merchant_id=? AND id=?",input.content().delta(),input.content().reason(),encode(input.content().evidenceRefs()),input.policyRevision(),input.snapshotToken(),encode(s),tenant(),n(row,"id"));row=load(no,true);event(row,actor(),"REVISE",input.requestId(),hash,before,input);audit(actor(),"asset_adjustment_revise",n(row,"id"),before,summary(row));return detail(row);
    });}
    public Map<String,Object> resume(String no,Action input){
        boolean run=transaction(()->{
            var first=load(no,false);Set<Long> users=new TreeSet<>(List.of(n(first,"applicant_id"),actor()));if(first.get("reviewer_id")!=null)users.add(n(first,"reviewer_id"));lockUsers(users);access("member:asset:review",true);JsonNode p=readPolicy(true);var row=load(no,true);
            requireMoney(text(row,"kind"));boolean money=!text(row,"kind").equals("POINT");if(!qualified(actor(),"member:asset:review",money,true)||!(people(p,"reviewers").contains(actor())||Objects.equals(row.get("reviewer_id"),actor())))throw forbidden("当前不具备恢复复核资格");
            if(text(row,"status").equals("SUCCEEDED"))return false;
            String hash=digest(input);if(replayed(row,"RESUME",input.requestId(),hash))return text(row,"status").equals("EXECUTING");
            version(row,input.expectedVersion());requireStatus(row,Set.of("EXECUTING","FAILED"));if(row.get("reviewer_id")==null)throw conflict("MISSING_APPROVAL");
            var before=summary(row);if(text(row,"status").equals("FAILED"))change(row,"EXECUTING",null);else{db.update("UPDATE member_asset_adjustment SET version=version+1 WHERE merchant_id=? AND id=?",tenant(),n(row,"id"));row=load(no,true);}
            event(row,actor(),"RESUME",input.requestId(),hash,before,input);return true;
        });if(run)execute(no);return get(no);
    }
    /** No current HTTP actor is used as an execution authority. Both stored actors are checked again. */
    public void execute(String no){
        try{transaction(()->{executeLocked(no);return null;});}
        catch(TransactionException|DataAccessResourceFailureException|TransientDataAccessResourceException|RecoverableDataAccessException unknown){
            // A connection/commit outcome may be unknown: retain EXECUTING and let original-no observation/resume decide.
        }catch(DataAccessException failure){
            // TransactionTemplate has returned only after rolling back this definite statement failure.
            failure(no,"FAILED","EXECUTION_ROLLED_BACK");
        }catch(BizException invalidState){failure(no,"RECHECK_REQUIRED","EXECUTION_RECHECK_REQUIRED");}
    }
    private void failure(String no,String state,String reason){
        transaction(()->{var row=load(no,true);if(text(row,"status").equals("EXECUTING")){var before=summary(row);change(row,state,reason);event(row,0,state.equals("FAILED")?"FAIL":"RECHECK","failure-v"+row.get("version"),digest(reason),before,Map.of("reason",reason));}return null;});
    }
    private void executeLocked(String no){
        var first=load(no,false);if(text(first,"status").equals("SUCCEEDED")||!text(first,"status").equals("EXECUTING"))return;
        if(first.get("reviewer_id")==null)return;
        long applicant=n(first,"applicant_id"),reviewer=n(first,"reviewer_id");lockUsers(Set.of(applicant,reviewer));JsonNode p=readPolicy(true);var row=load(no,true);if(!text(row,"status").equals("EXECUTING"))return;
        var before=summary(row);Content c=content(row);var s=snapshot(n(row,"member_id"),c,p,true);var reasons=eligibility(c,p,s,applicant,true);
        if(applicant==reviewer||!people(p,"reviewers").contains(reviewer)||!qualified(reviewer,"member:asset:review",!c.kind().equals("POINT"),true))reasons.add("REVIEWER_NOT_ELIGIBLE");
        if(number(row.get("approved_revision"))!=n(row,"revision")||!text(row,"snapshot_hash").equals(digest(s)))reasons.add("SNAPSHOT_CHANGED");
        var approvals=db.queryForList("SELECT content_json FROM member_asset_adjustment_event WHERE merchant_id=? AND application_id=? AND application_revision=? AND action='REVIEW' AND after_status='EXECUTING' ORDER BY id DESC LIMIT 1",tenant(),n(row,"id"),n(row,"revision"));
        if(approvals.isEmpty())reasons.add("MISSING_APPROVAL_EVENT");else{var approval=tree(text(approvals.get(0),"content_json"));if(!approval.path("applicantAuthorization").equals(tree(encode(authorization(applicant))))||!approval.path("reviewerAuthorization").equals(tree(encode(authorization(reviewer)))))reasons.add("AUTHORIZATION_CHANGED");}
        String key="ASSET_ADJUST:"+tenant()+":"+no;String table=c.kind().equals("POINT")?"point_flow":"stored_flow";
        if(db.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE merchant_id=? AND idempotent_key=?",Long.class,tenant(),key)!=0)reasons.add("FLOW_STATE_INCONSISTENT");
        if(!reasons.isEmpty()){change(row,"RECHECK_REQUIRED",String.join(",",reasons));event(row,0,"RECHECK","recheck-v"+row.get("version"),digest(reasons),before,reasons);return;}
        long member=n(row,"member_id"),balance=number(s.get("before")),after=number(s.get("after"));boolean point=c.kind().equals("POINT");String account=point?"point_account":"stored_account";
        if(s.get("accountId")==null){db.update("INSERT INTO "+account+"(id,merchant_id,member_id) VALUES(?,?,?)",ids.nextId(),tenant(),member);s=snapshot(member,c,p,true);}
        String column=point||c.kind().equals("PRINCIPAL")?"balance":"gift_balance";
        int changed=db.update("UPDATE "+account+" SET "+column+"=?,version=version+1 WHERE merchant_id=? AND member_id=? AND id=? AND version=? AND status=1 AND "+column+"=?"+(point?"":" AND frozen_principal=0 AND frozen_gift=0"),after,tenant(),member,s.get("accountId"),s.get("version"),balance);
        if(changed!=1)throw new ConcurrencyFailureException("asset snapshot conditional update failed");
        long flow=ids.nextId();String remark=c.reason().substring(0,Math.min(c.reason().length(),255));
        if(point)db.update("INSERT INTO point_flow(id,merchant_id,member_id,biz_no,biz_type,amount,before_balance,after_balance,idempotent_key,operator_id,remark) VALUES(?,?,?,?,4,?,?,?,?,?,?)",flow,tenant(),member,no,c.delta(),balance,after,key,reviewer,remark);
        else db.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key,operator_id,remark) VALUES(?,?,?,?,6,?,?,?,?,?,?,?)",flow,tenant(),member,no,c.kind().equals("PRINCIPAL")?1:2,c.delta(),balance,after,key,reviewer,remark);
        db.update("UPDATE member_asset_adjustment SET status='SUCCEEDED',version=version+1,flow_id=?,before_value=?,after_value=?,executed_at=NOW(3),error_code=NULL,error_message=NULL WHERE merchant_id=? AND id=?",flow,balance,after,tenant(),n(row,"id"));row=load(no,true);
        audit(reviewer,"asset_adjustment_execute",n(row,"id"),before,summary(row));event(row,0,"EXECUTE","execute-r"+row.get("revision"),digest(Map.of("applicationNo",no,"revision",row.get("revision"))),before,summary(row));
    }
    private Map<String,Object> authorization(long user){var rows=db.queryForList("SELECT id,status,scope_mode,authorization_version,token_version FROM admin_user WHERE merchant_id=? AND id=?",tenant(),user);return rows.isEmpty()?Map.of("missing",true):rows.get(0);}
    private void checkPreview(Create input,JsonNode p,Map<String,Object> s){if(input.policyRevision()!=p.path("revision").asLong()||!input.snapshotToken().equals(digest(s)))throw conflict("SNAPSHOT_CHANGED：请重新预览");}
    private void lockUsers(Collection<Long> users){for(long user:new TreeSet<>(users))db.queryForList("SELECT id FROM admin_user WHERE merchant_id=? AND id=? FOR UPDATE",tenant(),user);}
    private void requireMoney(String kind){if(!kind.equals("POINT")&&!UserContext.get().hasPermission("stored:refund"))throw forbidden("储值调账还需要stored:refund权限");}
    private boolean qualified(long user,String permission,boolean money,boolean locked){
        var rows=db.queryForList("SELECT is_super,status,scope_mode FROM admin_user WHERE merchant_id=? AND id=?",tenant(),user);if(rows.isEmpty())return false;var r=rows.get(0);if(n(r,"status")!=1||!"ALL".equals(r.get("scope_mode")))return false;
        Set<String> live=permissions.loadPermissionCodes(user,tenant(),n(r,"is_super")==1,locked);return live.contains("member:asset:view")&&live.contains(permission)&&(!money||live.contains("stored:refund"));
    }
    private Map<String,Object> load(String no,boolean lock){var rows=db.queryForList("SELECT * FROM member_asset_adjustment WHERE merchant_id=? AND application_no=?"+(lock?" FOR UPDATE":""),tenant(),no);if(rows.isEmpty())throw new BizException(404,"申请不存在或不可访问");return rows.get(0);}
    private Content content(Map<String,Object> r){List<String> refs=new ArrayList<>();tree(text(r,"evidence_json")).forEach(n->refs.add(n.asText()));return new Content(text(r,"kind"),n(r,"delta"),text(r,"reason"),text(r,"related_biz_no"),refs);}
    private void version(Map<String,Object> row,long expected){if(n(row,"version")!=expected)throw conflict("APPLICATION_VERSION_CONFLICT");}
    private void requireStatus(Map<String,Object> row,Set<String> states){if(!states.contains(text(row,"status")))throw conflict("APPLICATION_STATE_CONFLICT");}
    private void change(Map<String,Object> row,String state,String reason){db.update("UPDATE member_asset_adjustment SET status=?,version=version+1,error_code=?,error_message=? WHERE merchant_id=? AND id=?",state,reason==null?null:reason.split(",")[0],reason,tenant(),n(row,"id"));row.put("status",state);row.put("version",n(row,"version")+1);row.put("error_code",reason==null?null:reason.split(",")[0]);row.put("error_message",reason);}
    private boolean replayed(Map<String,Object> row,String action,String request,String hash){var events=db.queryForList("SELECT payload_hash FROM member_asset_adjustment_event WHERE merchant_id=? AND application_id=? AND actor_id=? AND action=? AND request_id=?",tenant(),n(row,"id"),actor(),action,request);if(events.isEmpty())return false;if(!hash.equals(events.get(0).get("payload_hash")))throw invalid("同一动作意图不可改变参数");return true;}
    private Map<String,Object> summary(Map<String,Object> row){var result=new LinkedHashMap<String,Object>();
        for(String field:List.of("application_no","member_id","applicant_id","reviewer_id","kind","delta","related_biz_no","reason","revision","policy_revision","status","version","flow_id","error_code","error_message","created_at","updated_at","approved_at","executed_at")){
            Object value=row.get(field);if(field.endsWith("_id")&&value!=null)value=value.toString();if(value instanceof LocalDateTime t)value=t.atOffset(ZoneOffset.ofHours(8)).toString();if(value instanceof java.sql.Timestamp t)value=t.toLocalDateTime().atOffset(ZoneOffset.ofHours(8)).toString();result.put(camel(field),value);
        }result.put("before",row.get("before_value"));result.put("after",row.get("after_value"));result.put("evidenceRefs",tree(text(row,"evidence_json")));return result;
    }
    private Map<String,Object> detail(Map<String,Object> row){var result=summary(row);var events=new ArrayList<Map<String,Object>>();for(var e:db.queryForList("SELECT application_revision,actor_id,action,request_id,before_status,after_status,before_version,after_version,content_json,created_at FROM member_asset_adjustment_event WHERE merchant_id=? AND application_id=? ORDER BY id",tenant(),n(row,"id"))){var v=new LinkedHashMap<String,Object>();for(var entry:e.entrySet()){Object value=entry.getValue();if(entry.getKey().equals("actor_id"))value=value.toString();if(value instanceof LocalDateTime t)value=t.atOffset(ZoneOffset.ofHours(8)).toString();v.put(camel(entry.getKey()),value);}events.add(v);}result.put("events",events);return result;}
    private void event(Map<String,Object> row,long actor,String action,String request,String hash,Map<String,Object> before,Object content){db.update("INSERT INTO member_asset_adjustment_event(id,merchant_id,application_id,application_revision,actor_id,action,request_id,payload_hash,before_status,after_status,before_version,after_version,content_json,result_json) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",ids.nextId(),tenant(),n(row,"id"),n(row,"revision"),actor,action,request,hash,before==null?null:before.get("status"),row.get("status"),before==null?null:before.get("version"),row.get("version"),encode(content),encode(summary(row)));}
    private void audit(long actor,String action,Long target,Object before,Object after){db.update("INSERT INTO admin_operation_log(id,merchant_id,user_id,module,action,target_type,target_id,before_json,after_json) VALUES(?,?,?,'member',?,'member_asset_adjustment',?,?,?)",ids.nextId(),tenant(),actor,action,target,encode(before),encode(after));}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw conflict("AUDIT_SERIALIZATION_FAILED");}}
    private JsonNode tree(String text){try{return json.readTree(text);}catch(Exception e){throw conflict("PERSISTED_DATA_INVALID");}}
    private String digest(Object value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encode(value).getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static long n(Map<String,Object> row,String key){return number(row.get(key));}
    private static long number(Object value){if(!(value instanceof Number n))throw conflict("ACCOUNT_DATA_INVALID");return n.longValue();}
    private static String text(Map<String,Object> row,String key){return (String)row.get(key);}
    private static String camel(String value){StringBuilder out=new StringBuilder();boolean up=false;for(char c:value.toCharArray()){if(c=='_')up=true;else{out.append(up?Character.toUpperCase(c):c);up=false;}}return out.toString();}
    private static BizException invalid(String message){return new BizException(ResultCode.PARAM_ERROR,message);}
    private static BizException conflict(String message){return new BizException(ResultCode.BIZ_ERROR,message);}
    private static BizException forbidden(String message){return new BizException(ResultCode.FORBIDDEN,message);}
}
