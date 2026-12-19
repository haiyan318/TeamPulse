package org.example.teampulse.api;

import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.ReviewService;
import org.example.teampulse.application.collaboration.ReviewService.*;
import org.example.teampulse.domain.ReviewRecord;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/teams/{teamId}/tasks/{taskId}/reviews")
public class ReviewController {
    private final ReviewService service;

    public ReviewController(ReviewService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<ReviewRecord>> history(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId) {
        return ApiResponse.of("OK", "审核历史", service.history(actor, projectId, teamId, taskId));
    }

    @PostMapping("/submit")
    public ApiResponse<ReviewOutcome> submit(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId,
            @RequestBody SubmitCommand input) {
        return ApiResponse.of("OK", "成果已提交审核", service.submit(actor, projectId, teamId, taskId, input));
    }

    @PostMapping("/decision")
    public ApiResponse<ReviewOutcome> decide(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId,
            @RequestBody DecisionCommand input) {
        return ApiResponse.of("OK", input.approved() ? "审核已通过" : "已退回修改",
                service.decide(actor, projectId, teamId, taskId, input));
    }

    @PostMapping("/reopen")
    public ApiResponse<ReviewOutcome> reopen(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId,
            @RequestBody ReopenCommand input) {
        return ApiResponse.of("OK", "已发起复核", service.reopen(actor, projectId, teamId, taskId, input));
    }
}
