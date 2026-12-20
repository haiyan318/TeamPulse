package org.example.teampulse.api;

import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.evaluation.PeerReviewService;
import org.example.teampulse.application.evaluation.PeerReviewService.*;
import org.example.teampulse.domain.PeerReview;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/peer-reviews")
public class PeerReviewController {
    private final PeerReviewService service;

    public PeerReviewController(PeerReviewService service) {
        this.service = service;
    }

    @GetMapping("/cycles")
    public ApiResponse<List<PeerReview.Cycle>> cycles(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId) {
        return ApiResponse.of("OK", "互评周期列表", service.listCycles(actor, projectId));
    }

    @PostMapping("/cycles")
    public ApiResponse<PeerReview.Cycle> createCycle(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody CycleInput input) {
        return ApiResponse.of("OK", "互评周期已创建", service.createCycle(actor, projectId, input));
    }

    @PostMapping("/cycles/{cycleId}/open")
    public ApiResponse<PeerReview.Cycle> openCycle(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long cycleId) {
        return ApiResponse.of("OK", "互评周期已开放", service.openCycle(actor, projectId, cycleId));
    }

    @PostMapping("/submit")
    public ApiResponse<PeerReview.Receipt> submit(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody SubmitInput input) {
        return ApiResponse.of("OK", "互评已提交", service.submit(actor, projectId, input));
    }
}
