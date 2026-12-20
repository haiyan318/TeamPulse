package org.example.teampulse.api;

import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.evaluation.ContributionService;
import org.example.teampulse.application.evaluation.ContributionService.RuleInput;
import org.example.teampulse.application.evaluation.ContributionService.SnapshotInput;
import org.example.teampulse.domain.Contribution;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/contributions")
public class ContributionController {
    private final ContributionService service;

    public ContributionController(ContributionService service) {
        this.service = service;
    }

    @GetMapping("/rules")
    public ApiResponse<List<Contribution.RuleVersion>> rules(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId) {
        return ApiResponse.of("OK", "规则版本列表", service.rules(actor, projectId));
    }

    @PostMapping("/rules")
    public ApiResponse<Contribution.RuleVersion> saveRule(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody RuleInput input) {
        return ApiResponse.of("OK", "规则版本已保存", service.saveRule(actor, projectId, input));
    }

    @PostMapping("/rules/{ruleId}/activate")
    public ApiResponse<Contribution.RuleVersion> activateRule(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long ruleId) {
        return ApiResponse.of("OK", "规则版本已激活", service.activateRule(actor, projectId, ruleId));
    }

    @GetMapping("/peer-summary")
    public ApiResponse<Contribution.PeerFact> peerSummary(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestParam long cycleId, @RequestParam long memberId) {
        return ApiResponse.of("OK", "互评汇总", service.peerSummary(actor, projectId, cycleId, memberId));
    }

    @PostMapping("/snapshots")
    public ApiResponse<Contribution.InputSnapshot> freeze(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody SnapshotInput input) {
        return ApiResponse.of("OK", "评分输入已冻结", service.freeze(actor, projectId, input));
    }
}
