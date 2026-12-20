package org.example.teampulse.api;

import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.monitoring.DashboardService;
import org.example.teampulse.domain.Dashboard;
import org.example.teampulse.domain.TaskStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/dashboard")
public class DashboardController {
    private final DashboardService service;

    public DashboardController(DashboardService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<Dashboard.Overview> overview(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId,
            @RequestParam(required = false) Long teamId,
            @RequestParam(defaultValue = "false") boolean refresh) {
        return ApiResponse.of("OK", "进度看板统计", service.overview(actor, projectId, teamId, refresh));
    }

    @GetMapping("/detail")
    public ApiResponse<Dashboard.DetailPage> detail(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId,
            @RequestParam(required = false) Long teamId,
            @RequestParam(required = false) TaskStatus status,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.of("OK", "进度看板明细", service.detail(actor, projectId, teamId, status, pageNum, pageSize));
    }
}
