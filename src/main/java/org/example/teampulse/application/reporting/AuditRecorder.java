package org.example.teampulse.application.reporting;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import org.example.teampulse.repository.AuditRepository;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 交叉写入留痕：业务事务同事务写入审计日志，失败随业务一起回滚。 */
@Component
public class AuditRecorder {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final AuditRepository audits;
    private final JsonMapper mapper;

    public AuditRecorder(AuditRepository audits, JsonMapper mapper) {
        this.audits = audits;
        this.mapper = mapper;
    }

    public long record(long projectId, Long teamId, String objectType, long objectId, String action,
                       long operatorId, Object before, Object after, String reason) {
        String text = reason == null ? "" : reason;
        if (text.codePointCount(0, text.length()) > 2000) {
            text = text.substring(0, text.offsetByCodePoints(0, 2000));
        }
        return audits.insert(projectId, teamId, objectType, objectId, action, operatorId,
                json(before), json(after), text, now());
    }

    private String json(Object value) {
        if (value == null) return null;
        if (value instanceof String text) {
            if (text.isBlank()) return null;
            String trimmed = text.strip();
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) return trimmed;
            return mapper.writeValueAsString(text);
        }
        return mapper.writeValueAsString(value);
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
