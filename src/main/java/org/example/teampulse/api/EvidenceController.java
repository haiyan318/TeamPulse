package org.example.teampulse.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.CollaborationException;
import org.example.teampulse.application.collaboration.EvidenceService;
import org.example.teampulse.domain.Evidence;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/projects/{projectId}/teams/{teamId}/tasks/{taskId}/evidences")
public class EvidenceController {
    private final EvidenceService service;

    public EvidenceController(EvidenceService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<Evidence>> list(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId) {
        return ApiResponse.of("OK", "成果版本", service.list(actor, projectId, teamId, taskId));
    }

    @PostMapping("/link")
    public ApiResponse<Evidence> createLink(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId,
            @RequestBody EvidenceService.LinkCommand input) {
        return ApiResponse.of("OK", "成果版本已创建", service.createLink(actor, projectId, teamId, taskId, input));
    }

    @PostMapping(value = "/file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Evidence> uploadFile(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId,
            @RequestParam String title, @RequestParam String summary, @RequestParam String requestKey,
            @RequestPart("file") MultipartFile file) {
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new CollaborationException(CollaborationException.Code.STORAGE_FAILED,
                    "STORAGE_FAILED", "读取上传文件失败，未生成成果版本", null);
        }
        return ApiResponse.of("OK", "成果文件已上传", service.uploadFile(actor, projectId, teamId, taskId,
                title, summary, requestKey, file.getOriginalFilename(), file.getContentType(), bytes));
    }

    @GetMapping("/{evidenceId}/download")
    public ResponseEntity<byte[]> download(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @PathVariable long teamId, @PathVariable long taskId,
            @PathVariable long evidenceId) {
        var file = service.download(actor, projectId, teamId, taskId, evidenceId);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(file.fileName(), StandardCharsets.UTF_8).build();
        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(file.contentType());
        } catch (Exception e) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(mediaType)
                .body(file.bytes());
    }
}
