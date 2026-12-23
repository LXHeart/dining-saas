package com.dining.saas.module.exception.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.exception.dto.ExceptionInput;
import com.dining.saas.module.exception.service.*;
import com.dining.saas.security.RequirePermission;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequiredArgsConstructor @RequestMapping("/admin")
public class AdminExceptionController {
    private final ExceptionCaseService cases;
    private final ExceptionNotificationService notifications;
    @GetMapping("/exception-sources/{sourceType}/{sourceId}")
    public Result<Map<String,Object>> source(@PathVariable String sourceType,@PathVariable long sourceId){return Result.ok(cases.source(sourceType,sourceId));}
    @PostMapping("/exception-sources/{sourceType}/{sourceId}/case") @RequirePermission("exception:handle")
    public Result<Map<String,Object>> create(@PathVariable String sourceType,@PathVariable long sourceId,@RequestBody JsonNode body){return Result.ok(cases.create(sourceType,sourceId,ExceptionInput.create(body)));}
    @GetMapping("/report/daily-check") @RequirePermission("report:view")
    public Result<Map<String,Object>> dailyChecks(@RequestParam(required=false)Long shopId,@RequestParam(required=false)String dateStart,@RequestParam(required=false)String dateEnd,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize){return Result.ok(cases.dailyChecks(shopId,dateStart,dateEnd,page,pageSize));}
    @GetMapping("/report/daily-check/{id}/sources") @RequirePermission("report:view")
    public Result<Map<String,Object>> dailySources(@PathVariable long id,@RequestParam(required=false)Long shopId,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize){return Result.ok(cases.dailySources(id,shopId,page,pageSize));}
    @GetMapping("/exceptions") @RequirePermission("exception:view")
    public Result<Map<String,Object>> list(@RequestParam(required=false)Long merchantId,@RequestParam(required=false)Long shopId,@RequestParam(required=false)String type,@RequestParam(required=false)String status,@RequestParam(required=false)String severity,@RequestParam(required=false)String orderNo,@RequestParam(required=false)String dateStart,@RequestParam(required=false)String dateEnd,@RequestParam(defaultValue="false")boolean mine,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize){return Result.ok(cases.list(false,merchantId,shopId,type,status,severity,orderNo,dateStart,dateEnd,mine,page,pageSize));}
    @GetMapping("/exceptions/{caseNo}") @RequirePermission("exception:view")
    public Result<Map<String,Object>> detail(@PathVariable String caseNo){return Result.ok(cases.get(false,caseNo));}
    @PostMapping("/exceptions/{caseNo}/claim") @RequirePermission("exception:handle")
    public Result<Map<String,Object>> claim(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(false,caseNo,"claim",ExceptionInput.action(body,"claim")));}
    @PostMapping("/exceptions/{caseNo}/release") @RequirePermission("exception:handle")
    public Result<Map<String,Object>> release(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(false,caseNo,"release",ExceptionInput.action(body,"release")));}
    @PostMapping("/exceptions/{caseNo}/assign") @RequirePermission("exception:assign")
    public Result<Map<String,Object>> assign(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(false,caseNo,"assign",ExceptionInput.action(body,"assign")));}
    @PostMapping("/exceptions/{caseNo}/notes") @RequirePermission("exception:handle")
    public Result<Map<String,Object>> notes(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(false,caseNo,"notes",ExceptionInput.action(body,"notes")));}
    @PostMapping("/exceptions/{caseNo}/wait") @RequirePermission("exception:handle")
    public Result<Map<String,Object>> waitForVerification(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(false,caseNo,"wait",ExceptionInput.action(body,"wait")));}
    @PostMapping("/exceptions/{caseNo}/recheck") @RequirePermission("exception:handle")
    public Result<Map<String,Object>> recheck(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(false,caseNo,"recheck",ExceptionInput.action(body,"recheck")));}
    @PostMapping("/exceptions/{caseNo}/close") @RequirePermission("exception:handle")
    public Result<Map<String,Object>> close(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(false,caseNo,"close",ExceptionInput.action(body,"close")));}
    @GetMapping("/exception-notification-policy/{type}") @RequirePermission("account:manage")
    public Result<Map<String,Object>> policy(@PathVariable String type,@RequestParam(required=false)Long shopId){return Result.ok(notifications.policy(false,type,shopId));}
    @PutMapping("/exception-notification-policy/{type}") @RequirePermission("account:manage")
    public Result<Map<String,Object>> savePolicy(@PathVariable String type,@RequestParam(required=false)Long shopId,@RequestBody JsonNode body){return Result.ok(notifications.savePolicy(false,type,shopId,ExceptionInput.policy(body)));}
    @GetMapping("/exception-inbox") @RequirePermission("exception:view")
    public Result<Map<String,Object>> inbox(@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize,@RequestParam(required=false)String readState){return Result.ok(notifications.inbox(false,page,pageSize,readState));}
    @PostMapping("/exception-inbox/{noticeNo}/read") @RequirePermission("exception:view")
    public Result<Map<String,Object>> read(@PathVariable String noticeNo){return Result.ok(notifications.read(false,noticeNo));}
    @PostMapping("/exception-inbox/{noticeNo}/retry")
    public Result<Map<String,Object>> retry(@PathVariable String noticeNo){return Result.ok(notifications.retry(false,noticeNo));}
}
