package org.example.teampulse.api;

import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.evaluation.ContributionService;
import org.example.teampulse.application.evaluation.ContributionService.RuleInput;
import org.example.teampulse.application.evaluation.ContributionService.SnapshotInput;
import org.example.teampulse.application.evaluation.ContributionService.GenerateInput;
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

    @PostMapping("/generate")
    public ApiResponse<Contribution.Generation> generate(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody GenerateInput input) {
        return ApiResponse.of("OK", "贡献结果已生成", service.generate(actor, projectId, input));
    }

    @GetMapping("/review")
    public ApiResponse<Contribution.Generation> review(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestParam long cycleId, @RequestParam long memberId,
            @RequestParam(required = false) Long resultId) {
        return ApiResponse.of("OK", "复核明细", service.review(actor, projectId, cycleId, memberId, resultId));
    }

    @GetMapping("/me")
    public ApiResponse<Contribution.MyResult> myResult(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestParam long cycleId) {
        return ApiResponse.of("OK", "本人贡献结果", service.myResult(actor, projectId, cycleId).orElse(null));
    }

    @PostMapping("/publish")
    public ApiResponse<Contribution.Publication> publish(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestParam long cycleId, @RequestParam long resultId,
            @RequestParam(required = false) Long memberId, @RequestParam String requestKey) {
        return ApiResponse.of("OK", "结果已发布",
                service.publish(actor, projectId, cycleId, resultId, memberId, requestKey));
    }

    @GetMapping("/publication-set")
    public ApiResponse<Contribution.PublicationSet> publicationSet(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestParam long cycleId,
            @RequestParam(required = false) Long teamId) {
        return ApiResponse.of("OK", "已发布集合", service.publicationSet(actor, projectId, cycleId, teamId));
    }

    /** D20：受控报告取数，返回 fixedReference。 */
    @PostMapping("/reports")
    public ApiResponse<Contribution.FixedReference> createReport(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestParam long cycleId,
            @RequestParam(required = false) Long teamId) {
        return ApiResponse.of("OK", "报告引用已生成", service.createReport(actor, projectId, cycleId, teamId));
    }

    /** D20：按 reportId 的 FIXED 重读，验证原范围、分母、版本、配置并重新授权。 */
    @GetMapping("/reports/{reportId}")
    public ApiResponse<Contribution.FixedReport> readReport(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable String reportId) {
        return ApiResponse.of("OK", "报告固定版本重读", service.readReport(actor, projectId, reportId));
    }
}
