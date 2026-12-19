package org.example.teampulse.api;

import java.time.LocalDateTime;
import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.SchedulePlanService;
import org.example.teampulse.application.collaboration.SchedulePlanService.*;
import org.example.teampulse.domain.CriticalPathResult;
import org.example.teampulse.domain.SchedulePlan;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/schedule")
public class ScheduleController {
    private final SchedulePlanService service;

    public ScheduleController(SchedulePlanService service) {
        this.service = service;
    }

    @GetMapping("/plans")
    public ApiResponse<List<SchedulePlan.Version>> plans(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId) {
        return ApiResponse.of("OK", "计划版本列表", service.listVersions(actor, projectId));
    }

    @PostMapping("/plans")
    public ApiResponse<AppendPlanOutcome> appendPlan(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody AppendPlanCommand input) {
        return ApiResponse.of("OK", "计划版本已追加", service.appendPlanVersion(actor, projectId, input));
    }

    @GetMapping("/plans/resolve")
    public ApiResponse<List<SchedulePlan.ResolvedBaseline>> resolve(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId,
            @RequestParam List<Long> taskIds,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime planQueryAt,
            @RequestParam(defaultValue = "LATEST_AT_OR_BEFORE") SchedulePlan.QueryMode queryMode,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime evalWindowEndAt) {
        return ApiResponse.of("OK", "历史计划基线", service.resolveBaselines(
                actor, projectId, taskIds, planQueryAt, queryMode, evalWindowEndAt));
    }

    @GetMapping("/critical-path")
    public ApiResponse<CriticalPathResult> criticalPath(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId,
            @RequestParam(defaultValue = "false") boolean forceRefresh) {
        return ApiResponse.of("OK", "关键路径分析", service.criticalPath(actor, projectId, forceRefresh));
    }

    @GetMapping("/snapshots/{snapshotId}")
    public ApiResponse<CriticalPathResult> snapshot(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long snapshotId) {
        return ApiResponse.of("OK", "历史关键路径快照", service.snapshotById(actor, projectId, snapshotId));
    }
}
