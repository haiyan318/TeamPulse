package org.example.teampulse.api;

import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.monitoring.RiskService;
import org.example.teampulse.application.monitoring.RiskService.*;
import org.example.teampulse.domain.RiskEvent;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/risks")
public class RiskController {
    private final RiskService service;

    public RiskController(RiskService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<Overview> overview(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId,
            @RequestParam(required = false) Long teamId,
            @RequestParam(required = false) RiskEvent.Type type,
            @RequestParam(required = false) RiskEvent.Status status,
            @RequestParam(required = false) RiskEvent.Level level,
            @RequestParam(defaultValue = "true") boolean refresh) {
        return ApiResponse.of("OK", "风险总览",
                service.scanAndList(actor, projectId, teamId, type, status, level, refresh));
    }

    @GetMapping("/{riskId}")
    public ApiResponse<RiskDetail> detail(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long riskId) {
        return ApiResponse.of("OK", "风险详情", service.detail(actor, projectId, riskId));
    }

    @PostMapping("/{riskId}/handle")
    public ApiResponse<RiskDetail> handle(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long riskId,
            @RequestBody HandleCommand input) {
        return ApiResponse.of("OK", "风险处置已保存", service.handle(actor, projectId, riskId, input));
    }

    @GetMapping("/rules")
    public ApiResponse<List<RiskEvent.RuleConfig>> rules(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId) {
        return ApiResponse.of("OK", "风险规则版本", service.listRules(actor, projectId));
    }

    @PutMapping("/rules")
    public ApiResponse<RiskEvent.RuleConfig> updateRule(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody RuleCommand input) {
        return ApiResponse.of("OK", "风险规则新版本已生效", service.updateRule(actor, projectId, input));
    }
}
