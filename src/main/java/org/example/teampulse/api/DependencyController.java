package org.example.teampulse.api;

import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.DependencyService;
import org.example.teampulse.application.collaboration.DependencyService.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/dependencies")
public class DependencyController {
    private final DependencyService service;

    public DependencyController(DependencyService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<ProjectDependenciesView> overview(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId) {
        return ApiResponse.of("OK", "前置依赖列表", service.overview(actor, projectId));
    }

    @PostMapping
    public ApiResponse<ChangeResult> add(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody SingleRequest input) {
        var result = service.addSingle(actor, projectId, input);
        return ApiResponse.of("OK", result.notice(), result);
    }

    @DeleteMapping
    public ApiResponse<ChangeResult> remove(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody SingleRequest input) {
        var result = service.removeSingle(actor, projectId, input);
        return ApiResponse.of("OK", result.notice(), result);
    }

    @PutMapping("/batch")
    public ApiResponse<ChangeResult> batch(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody BatchRequest input) {
        var result = service.applyBatch(actor, projectId, input);
        return ApiResponse.of("OK", result.notice(), result);
    }

    @PutMapping("/policy")
    public ApiResponse<Boolean> updatePolicy(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody PolicyRequest input) {
        return ApiResponse.of("OK", "跨组依赖授权配置已更新",
                service.updateCrossTeamPolicy(actor, projectId, input != null && input.allowCrossTeamRef()));
    }
}
