package org.example.teampulse.api;

import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.reporting.ArchiveService;
import org.example.teampulse.domain.Archive;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/archive")
public class ArchiveController {
    private final ArchiveService service;

    public ArchiveController(ArchiveService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<Archive.StatusView> status(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId) {
        return ApiResponse.of("OK", "归档状态", service.status(actor, projectId));
    }

    @GetMapping("/integrity")
    public ApiResponse<Archive.Integrity> integrity(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId) {
        return ApiResponse.of("OK", "归档完整性检查", service.integrity(actor, projectId));
    }

    @PostMapping
    public ApiResponse<Archive.StatusView> archive(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody ArchiveService.ArchiveInput input) {
        return ApiResponse.of("OK", "项目已归档", service.archive(actor, projectId, input));
    }

    @PostMapping("/restore")
    public ApiResponse<Archive.StatusView> restore(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestBody ArchiveService.RestoreInput input) {
        return ApiResponse.of("OK", "项目已解除归档", service.restore(actor, projectId, input));
    }
}
