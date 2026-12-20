package org.example.teampulse.api;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.CollaborationException;
import org.example.teampulse.application.reporting.AuditService;
import org.example.teampulse.domain.Audit;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/projects/{projectId}/audit")
public class AuditController {
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AuditService service;

    public AuditController(AuditService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<Audit.Page> query(@AuthenticationPrincipal AccountProfile actor,
            @PathVariable long projectId, @RequestParam(required = false) Long teamId,
            @RequestParam(required = false) String objectType, @RequestParam(required = false) Long objectId,
            @RequestParam(required = false) Long operatorId, @RequestParam(required = false) String action,
            @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) Integer pageNum, @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.of("OK", "审计记录", service.query(actor, projectId, new Audit.Query(
                teamId, emptyToNull(objectType), objectId, operatorId, emptyToNull(action),
                parse(from), parse(to), pageNum, pageSize)));
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static LocalDateTime parse(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDateTime.parse(value.strip().replace(' ', 'T'));
        } catch (Exception e) {
            try {
                return LocalDateTime.parse(value.strip(), FMT);
            } catch (Exception ignored) {
                throw new CollaborationException(CollaborationException.Code.INVALID_INPUT,
                        "时间格式应为 yyyy-MM-dd HH:mm:ss");
            }
        }
    }
}
