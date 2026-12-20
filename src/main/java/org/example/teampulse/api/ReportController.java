package org.example.teampulse.api;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.reporting.ReportService;
import org.example.teampulse.domain.Report;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/reports")
public class ReportController {
    private final ReportService service;

    public ReportController(ReportService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<Report.Summary>> list(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestParam(required = false) Long cycleId,
            @RequestParam(required = false) Long teamId) {
        return ApiResponse.of("OK", "报告列表", service.list(actor, projectId, cycleId, teamId));
    }

    @PostMapping
    public ApiResponse<Report.View> create(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody Report.CreateInput input) {
        return ApiResponse.of("OK", "报告任务已创建", service.create(actor, projectId, input));
    }

    @GetMapping("/{reportId}")
    public ApiResponse<Report.View> read(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable String reportId) {
        return ApiResponse.of("OK", "报告详情", service.read(actor, projectId, reportId));
    }

    @PostMapping("/{reportId}/retry")
    public ApiResponse<Report.View> retry(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable String reportId) {
        return ApiResponse.of("OK", "报告已重新生成", service.retry(actor, projectId, reportId));
    }

    @GetMapping("/{reportId}/download")
    public ResponseEntity<byte[]> download(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable String reportId) {
        Report.Download file = service.download(actor, projectId, reportId);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(file.fileName(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.parseMediaType(file.contentType())).body(file.bytes());
    }
}
