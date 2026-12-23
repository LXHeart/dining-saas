package com.dining.saas.module.store.controller;

import com.dining.saas.common.Result;
import com.dining.saas.module.store.service.TableSessionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * C 端桌台与会话（接口清单 M12–M13）。
 *
 * <p>走 {@code /mini/**}，JWT 必须是 {@code token_type=member}；无权限点（登录即可）。
 */
@RestController
@RequestMapping("/mini")
@RequiredArgsConstructor
public class MiniTableController {

    private final TableSessionService tableSessionService;
    private final com.dining.saas.module.table.service.SessionPeopleService peopleService;

    @org.springframework.web.bind.annotation.PutMapping("/session/{sessionNo}/people")
    public Result<com.dining.saas.module.table.service.SessionPeopleService.View> people(@PathVariable String sessionNo,
            @RequestBody com.dining.saas.module.table.service.SessionPeopleService.Request req) {
        return Result.ok(peopleService.update(sessionNo,req,false));
    }
    @GetMapping("/session/{sessionNo}/people-requests/{requestId}")
    public Result<com.dining.saas.module.table.service.SessionPeopleService.View> peopleRequest(@PathVariable String sessionNo,@PathVariable String requestId) {
        return Result.ok(peopleService.receipt(sessionNo,requestId));
    }

    /**
     * M12 扫码绑定桌台。业务幂等：同一桌码重复扫码返回同一会话，不重复开台。
     */
    @PostMapping("/table/bind")
    public Result<TableSessionService.BindVO> bind(@RequestBody TableSessionService.BindRequest req) {
        return Result.ok(tableSessionService.bind(req == null ? null : req.qrToken()));
    }

    /** M13 当前开台会话（已点、人数、已消费） */
    @GetMapping("/session/{sessionNo}")
    public Result<TableSessionService.SessionVO> session(@PathVariable String sessionNo) {
        return Result.ok(tableSessionService.session(sessionNo));
    }
}
