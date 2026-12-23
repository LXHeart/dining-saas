package com.dining.saas.module.exception.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.exception.dto.ExceptionInput;
import com.dining.saas.module.exception.service.*;
import com.dining.saas.security.RequirePermission;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequiredArgsConstructor @RequestMapping("/platform")
public class PlatformExceptionController {
    private final ExceptionCaseService cases;
    private final ExceptionNotificationService notifications;
    @GetMapping("/exceptions/unbound-sources") @RequirePermission("platform:exception:view")
    public Result<Map<String,Object>> unbound(@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize){return Result.ok(cases.unbound(page,pageSize));}
    @GetMapping("/exceptions") @RequirePermission("platform:exception:view")
    public Result<Map<String,Object>> list(@RequestParam(required=false)Long merchantId,@RequestParam(required=false)Long shopId,@RequestParam(required=false)String type,@RequestParam(required=false)String status,@RequestParam(required=false)String severity,@RequestParam(required=false)String orderNo,@RequestParam(required=false)String dateStart,@RequestParam(required=false)String dateEnd,@RequestParam(defaultValue="false")boolean mine,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize){return Result.ok(cases.list(true,merchantId,shopId,type,status,severity,orderNo,dateStart,dateEnd,mine,page,pageSize));}
    @GetMapping("/exceptions/{caseNo}") @RequirePermission("platform:exception:view")
    public Result<Map<String,Object>> detail(@PathVariable String caseNo){return Result.ok(cases.get(true,caseNo));}
    @PostMapping("/exceptions/{caseNo}/claim") @RequirePermission("platform:exception:handle")
    public Result<Map<String,Object>> claim(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(true,caseNo,"claim",ExceptionInput.action(body,"claim")));}
    @PostMapping("/exceptions/{caseNo}/release") @RequirePermission("platform:exception:handle")
    public Result<Map<String,Object>> release(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(true,caseNo,"release",ExceptionInput.action(body,"release")));}
    @PostMapping("/exceptions/{caseNo}/assign") @RequirePermission("platform:exception:config")
    public Result<Map<String,Object>> assign(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(true,caseNo,"assign",ExceptionInput.action(body,"assign")));}
    @PostMapping("/exceptions/{caseNo}/notes") @RequirePermission("platform:exception:handle")
    public Result<Map<String,Object>> notes(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(true,caseNo,"notes",ExceptionInput.action(body,"notes")));}
    @PostMapping("/exceptions/{caseNo}/wait") @RequirePermission("platform:exception:handle")
    public Result<Map<String,Object>> waitForVerification(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(true,caseNo,"wait",ExceptionInput.action(body,"wait")));}
    @PostMapping("/exceptions/{caseNo}/recheck") @RequirePermission("platform:exception:handle")
    public Result<Map<String,Object>> recheck(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(true,caseNo,"recheck",ExceptionInput.action(body,"recheck")));}
    @PostMapping("/exceptions/{caseNo}/close") @RequirePermission("platform:exception:handle")
    public Result<Map<String,Object>> close(@PathVariable String caseNo,@RequestBody JsonNode body){return Result.ok(cases.action(true,caseNo,"close",ExceptionInput.action(body,"close")));}
    @GetMapping("/exception-notification-policy/{type}") @RequirePermission("platform:exception:config")
    public Result<Map<String,Object>> policy(@PathVariable String type,@RequestParam(required=false)Long shopId){return Result.ok(notifications.policy(true,type,shopId));}
    @PutMapping("/exception-notification-policy/{type}") @RequirePermission("platform:exception:config")
    public Result<Map<String,Object>> savePolicy(@PathVariable String type,@RequestParam(required=false)Long shopId,@RequestBody JsonNode body){return Result.ok(notifications.savePolicy(true,type,shopId,ExceptionInput.policy(body)));}
    @GetMapping("/exception-inbox") @RequirePermission("platform:exception:view")
    public Result<Map<String,Object>> inbox(@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize,@RequestParam(required=false)String readState){return Result.ok(notifications.inbox(true,page,pageSize,readState));}
    @PostMapping("/exception-inbox/{noticeNo}/read") @RequirePermission("platform:exception:view")
    public Result<Map<String,Object>> read(@PathVariable String noticeNo){return Result.ok(notifications.read(true,noticeNo));}
    @PostMapping("/exception-inbox/{noticeNo}/retry")
    public Result<Map<String,Object>> retry(@PathVariable String noticeNo){return Result.ok(notifications.retry(true,noticeNo));}
}
