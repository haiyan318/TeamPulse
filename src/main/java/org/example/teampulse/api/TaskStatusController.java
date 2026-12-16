package org.example.teampulse.api;

import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.TaskStatusService;
import org.example.teampulse.application.collaboration.TaskStatusService.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/teams/{teamId}/tasks/{taskId}")
public class TaskStatusController {
    private final TaskStatusService service;

    public TaskStatusController(TaskStatusService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<Detail> detail(@AuthenticationPrincipal AccountProfile actor, @PathVariable long projectId,
            @PathVariable long teamId, @PathVariable long taskId) {
        return ApiResponse.of("OK", "任务详情", service.detail(actor, projectId, teamId, taskId));
    }

    @PostMapping("/status")
    public ApiResponse<Detail> transition(@AuthenticationPrincipal AccountProfile actor, @PathVariable long projectId,
            @PathVariable long teamId, @PathVariable long taskId, @RequestBody Change input) {
        return ApiResponse.of("OK", "状态已更新", service.transition(actor, projectId, teamId, taskId, input));
    }
}
