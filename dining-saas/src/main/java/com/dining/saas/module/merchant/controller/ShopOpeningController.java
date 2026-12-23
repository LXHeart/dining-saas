package com.dining.saas.module.merchant.controller;

import com.dining.saas.common.*;
import com.dining.saas.module.merchant.dto.*;
import com.dining.saas.module.merchant.service.OpeningProfileService;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
import com.dining.saas.module.merchant.service.ShopOpeningService;
import com.fasterxml.jackson.databind.node.TextNode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor
public class ShopOpeningController {
    private final ShopOpeningService opening;
    private final com.dining.saas.module.merchant.service.OpeningRehearsalService rehearsals;
    private final OpeningProfileService profiles;
    private final com.dining.saas.module.merchant.service.OpeningCheckService checks;
    @GetMapping("/admin/shop/{id}/opening")
    public Result<ShopOpeningService.View> get(@PathVariable String id,HttpServletRequest request,@RequestBody(required=false) String body){
        if(request.getQueryString()!=null || body!=null)throw new BizException(ResultCode.PARAM_ERROR,"开业检查读取不接受查询参数或请求正文");
        return Result.ok(opening.get(ShopResourceInput.decimal(TextNode.valueOf(id),true)));
    }

    @GetMapping("/admin/shop/{id}/opening/owner-options")
    public Result<PageResult<OpeningProfileService.OwnerOption>> owners(@PathVariable String id,HttpServletRequest request,@RequestBody(required=false) String body){
        if(body!=null)throw new BizException(1000,"负责人查询不接受请求正文");
        for(var e:request.getParameterMap().entrySet())if(!Set.of("page","pageSize","keyword").contains(e.getKey())||e.getValue().length!=1)throw new BizException(1000,"负责人查询参数不正确");
        long page=positive(request.getParameter("page"),1),size=positive(request.getParameter("pageSize"),20);String keyword=request.getParameter("keyword");
        return Result.ok(profiles.owners(id(id),page,size,keyword==null?"":keyword.trim()));
    }
    @PutMapping("/admin/shop/{id}/opening/profile")
    public Result<JsonNode> save(@PathVariable String id,HttpServletRequest request,@RequestBody(required=false) String body,@RequestHeader(value="Idempotency-Key",required=false) String key){
        noQuery(request);return Result.ok(profiles.save(id(id),OpeningProfileInput.parse(body,key)));
    }
    @GetMapping("/admin/shop/{id}/opening/requests/{operation}/{key}")
    public Result<OpeningProfileService.RequestResult> request(@PathVariable String id,@PathVariable String operation,@PathVariable String key,HttpServletRequest request,@RequestBody(required=false) String body){
        noQuery(request);if(body!=null)throw new BizException(1000,"原申请查询不接受请求正文");return Result.ok(Set.of("TRIAL_CREATE","TRIAL_STEP").contains(operation)?rehearsals.request(id(id),operation,key):Set.of("CHECK_RUN","MATERIAL_ADD").contains(operation)?checks.request(id(id),operation,key):profiles.request(id(id),operation,key));
    }
    @PostMapping("/admin/shop/{id}/opening/checks")
    public Result<JsonNode> check(@PathVariable String id,HttpServletRequest request,@RequestBody(required=false) String body,@RequestHeader(value="Idempotency-Key",required=false) String key){noQuery(request);return Result.ok(checks.save(id(id),OpeningCheckInput.parse(body,"CHECK_RUN",key)));}
    @PostMapping("/admin/shop/{id}/opening/materials")
    public Result<JsonNode> material(@PathVariable String id,HttpServletRequest request,@RequestBody(required=false) String body,@RequestHeader(value="Idempotency-Key",required=false) String key){noQuery(request);return Result.ok(checks.save(id(id),OpeningCheckInput.parse(body,"MATERIAL_ADD",key)));}
    @GetMapping("/admin/shop/{id}/opening/checks")
    public Result<?> runs(@PathVariable String id,HttpServletRequest request,@RequestBody(required=false) String body){listQuery(request,body,false);return Result.ok(checks.runs(id(id),positive(request.getParameter("page"),1),positive(request.getParameter("pageSize"),20)));}
    @GetMapping("/admin/shop/{id}/opening/checks/{runId}")
    public Result<?> detail(@PathVariable String id,@PathVariable String runId,HttpServletRequest request,@RequestBody(required=false) String body){noQuery(request);if(body!=null)throw new BizException(1000,"检查记录读取不接受请求正文");return Result.ok(checks.detail(id(id),id(runId)));}
    @GetMapping("/admin/shop/{id}/opening/materials")
    public Result<?> materials(@PathVariable String id,HttpServletRequest request,@RequestBody(required=false) String body){listQuery(request,body,true);return Result.ok(checks.materials(id(id),positive(request.getParameter("page"),1),positive(request.getParameter("pageSize"),20),request.getParameter("checkCode")));}
    @PostMapping("/admin/shop/{id}/opening/rehearsals")
    public Result<JsonNode> createTrial(@PathVariable String id,HttpServletRequest request,@RequestBody(required=false) String body,@RequestHeader(value="Idempotency-Key",required=false) String key){noQuery(request);return Result.ok(rehearsals.save(id(id),OpeningRehearsalInput.parse(body,"TRIAL_CREATE",null,key)));}
    @PostMapping("/admin/shop/{id}/opening/rehearsals/{trialNo}/steps")
    public Result<JsonNode> stepTrial(@PathVariable String id,@PathVariable String trialNo,HttpServletRequest request,@RequestBody(required=false) String body,@RequestHeader(value="Idempotency-Key",required=false) String key){noQuery(request);return Result.ok(rehearsals.save(id(id),OpeningRehearsalInput.parse(body,"TRIAL_STEP",trialNo,key)));}
    @GetMapping("/admin/shop/{id}/opening/rehearsals/{trialNo}")
    public Result<?> trial(@PathVariable String id,@PathVariable String trialNo,HttpServletRequest request,@RequestBody(required=false) String body){noQuery(request);if(body!=null)throw new BizException(1000,"演练历史读取不接受请求正文");return Result.ok(rehearsals.detail(id(id),trialNo));}
    @GetMapping("/admin/shop/{id}/opening/rehearsals")
    public Result<?> trials(@PathVariable String id,HttpServletRequest request,@RequestBody(required=false) String body){
        if(body!=null)throw new BizException(1000,"演练列表不接受请求正文");
        for(var e:request.getParameterMap().entrySet())if(!Set.of("page","pageSize","stage").contains(e.getKey())||e.getValue().length!=1)throw new BizException(1000,"演练列表参数不正确");
        return Result.ok(rehearsals.list(id(id),positive(request.getParameter("page"),1),positive(request.getParameter("pageSize"),20),request.getParameter("stage")));
    }
    private static void listQuery(HttpServletRequest request,String body,boolean material){if(body!=null)throw new BizException(1000,"列表读取不接受请求正文");for(var e:request.getParameterMap().entrySet())if(!(e.getKey().equals("page")||e.getKey().equals("pageSize")||material&&e.getKey().equals("checkCode"))||e.getValue().length!=1)throw new BizException(1000,"列表查询参数不正确");}
    private static long positive(String s,long fallback){return s==null?fallback:ShopResourceInput.decimal(TextNode.valueOf(s),true);}
    private static long id(String s){return ShopResourceInput.decimal(TextNode.valueOf(s),true);}
    private static void noQuery(HttpServletRequest r){if(r.getQueryString()!=null)throw new BizException(1000,"此操作不接受查询参数");}
}
