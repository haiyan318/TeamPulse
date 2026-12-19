package org.example.teampulse.api;

import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.WorkLogService;
import org.example.teampulse.application.collaboration.WorkLogService.*;
import org.example.teampulse.domain.WorkLog;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/teams/{teamId}/tasks/{taskId}/worklogs")
public class WorkLogController {
    private final WorkLogService service;

    public WorkLogController(WorkLogService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<WorkLog>> list(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId) {
        return ApiResponse.of("OK", "工作记录", service.list(actor, projectId, teamId, taskId));
    }

    @GetMapping("/{logId}/history")
    public ApiResponse<LogHistory> history(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId,
            @PathVariable long logId) {
        return ApiResponse.of("OK", "修订与核对历史", service.history(actor, projectId, teamId, taskId, logId));
    }

    @PostMapping
    public ApiResponse<WorkLog> create(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId,
            @RequestBody Command input) {
        return ApiResponse.of("OK", "工作记录已保存", service.create(actor, projectId, teamId, taskId, input));
    }

    @PutMapping("/{logId}")
    public ApiResponse<WorkLog> edit(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId,
            @PathVariable long logId, @RequestBody Command input) {
        return ApiResponse.of("OK", "工作记录已修订", service.edit(actor, projectId, teamId, taskId, logId, input));
    }

    @PostMapping("/{logId}/verify")
    public ApiResponse<WorkLog> verify(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId,
            @PathVariable long logId, @RequestBody VerifyCommand input) {
        return ApiResponse.of("OK", "核对结论已保存", service.verify(actor, projectId, teamId, taskId, logId, input));
    }
}
