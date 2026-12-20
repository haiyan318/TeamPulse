package org.example.teampulse.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.CollaborationException;
import org.example.teampulse.application.evaluation.AppealService;
import org.example.teampulse.domain.Appeal;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/projects/{projectId}/appeals")
public class AppealController {
    private final AppealService service;

    public AppealController(AppealService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<Appeal.View>> list(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestParam(required = false) Long cycleId,
            @RequestParam(required = false) Long memberId, @RequestParam(required = false) Appeal.Status status) {
        return ApiResponse.of("OK", "申诉工单", service.list(actor, projectId, cycleId, memberId, status));
    }

    @GetMapping("/policy")
    public ApiResponse<Appeal.Policy> policy(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId) {
        return ApiResponse.of("OK", "申诉策略", service.policy(actor, projectId));
    }

    @PutMapping("/policy")
    public ApiResponse<Appeal.Policy> updatePolicy(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody AppealService.PolicyInput input) {
        return ApiResponse.of("OK", "申诉策略已保存", service.updatePolicy(actor, projectId, input));
    }

    @PostMapping
    public ApiResponse<Appeal.View> create(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody AppealService.CreateInput input) {
        return ApiResponse.of("OK", "申诉工单已提交", service.create(actor, projectId, input));
    }

    @GetMapping("/{appealId}")
    public ApiResponse<Appeal.View> detail(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long appealId) {
        return ApiResponse.of("OK", "申诉详情", service.detail(actor, projectId, appealId));
    }

    @PostMapping("/{appealId}/accept")
    public ApiResponse<Appeal.View> accept(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long appealId,
            @RequestBody(required = false) AppealService.TransitionInput input) {
        return ApiResponse.of("OK", "申诉已受理", service.accept(actor, projectId, appealId, input));
    }

    @PostMapping("/{appealId}/request-info")
    public ApiResponse<Appeal.View> requestInfo(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long appealId,
            @RequestBody AppealService.RequestInfoInput input) {
        return ApiResponse.of("OK", "已要求补证", service.requestInfo(actor, projectId, appealId, input));
    }

    @PostMapping("/{appealId}/supplement")
    public ApiResponse<Appeal.View> supplement(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long appealId,
            @RequestBody AppealService.SupplementInput input) {
        return ApiResponse.of("OK", "补证材料已提交", service.supplement(actor, projectId, appealId, input));
    }

    @PostMapping(value = "/{appealId}/supplement-file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Appeal.View> supplementFile(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long appealId,
            @RequestParam String requestKey, @RequestParam long expectedStatusVersion,
            @RequestParam(required = false) String title, @RequestParam(required = false) String comment,
            @RequestPart("file") MultipartFile file) {
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new CollaborationException(CollaborationException.Code.STORAGE_FAILED,
                    "STORAGE_FAILED", "读取补证文件失败，未新增材料", null);
        }
        String resolvedTitle = title == null || title.isBlank() ? file.getOriginalFilename() : title;
        return ApiResponse.of("OK", "补证文件已提交", service.supplementFile(actor, projectId, appealId,
                new AppealService.FileSupplementInput(resolvedTitle, comment, expectedStatusVersion, requestKey,
                        file.getOriginalFilename(), file.getContentType(), bytes)));
    }

    @PostMapping("/{appealId}/decision")
    public ApiResponse<Appeal.View> decide(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long appealId,
            @RequestBody AppealService.DecisionInput input) {
        return ApiResponse.of("OK", "申诉已裁决", service.decide(actor, projectId, appealId, input));
    }

    @GetMapping("/{appealId}/evidence/{evidenceId}/download")
    public ResponseEntity<byte[]> downloadEvidence(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long appealId, @PathVariable long evidenceId) {
        var file = service.downloadEvidence(actor, projectId, appealId, evidenceId);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(file.fileName(), StandardCharsets.UTF_8).build();
        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(file.contentType());
        } catch (Exception e) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(mediaType).body(file.bytes());
    }
}
