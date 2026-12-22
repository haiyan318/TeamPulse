package org.example.teampulse.application.collaboration;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.*;
import org.example.teampulse.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class EvidenceService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long MAX_FILE_BYTES = 20L * 1024 * 1024;
    private static final Set<String> BLOCKED_EXT = Set.of(
            ".exe", ".bat", ".cmd", ".sh", ".ps1", ".msi", ".dll", ".com", ".scr", ".vbs", ".js");

    private final GroupService groups;
    private final ProjectRepository projects;
    private final TaskRepository tasks;
    private final EvidenceRepository evidences;
    private final EvidenceStorage storage;
    private final AuditRecorder audit;

    public EvidenceService(GroupService groups, ProjectRepository projects, TaskRepository tasks,
                           EvidenceRepository evidences, EvidenceStorage storage, AuditRecorder audit) {
        this.groups = groups;
        this.projects = projects;
        this.tasks = tasks;
        this.evidences = evidences;
        this.storage = storage;
        this.audit = audit;
    }

    public record LinkCommand(String title, String summary, String linkUrl, String requestKey) {}
    public record Download(String fileName, String contentType, byte[] bytes) {}

    public List<Evidence> list(AccountProfile actor, long projectId, long teamId, long taskId) {
        groups.visibleTeam(actor, projectId, teamId);
        tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        return evidences.listByTask(taskId);
    }

    @Transactional
    public Evidence createLink(AccountProfile actor, long projectId, long teamId, long taskId, LinkCommand input) {
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        var team = groups.visibleTeam(actor, projectId, teamId);
        var task = tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        if (!canSubmitterWrite(actor, team, task)) throw denied();
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        if (task.status() == TaskStatus.CANCELLED) {
            throw new CollaborationException(Code.CONFLICT, "已取消任务不能上传成果版本");
        }
        String title = required(input.title(), 128, "成果标题");
        String summary = required(input.summary(), 4000, "版本说明");
        String linkUrl = validateUrl(input.linkUrl());
        String key = validateKey(input.requestKey());
        String opaqueKey = digest(key);
        String hash = digest("LINK|" + title + "|" + summary + "|" + linkUrl);
        var prior = evidences.receipt(taskId, actor.id(), opaqueKey);
        if (prior.isPresent()) {
            if (!prior.get().hash().equals(hash)) {
                throw new CollaborationException(Code.CONFLICT, "该请求号已用于不同成果内容，请刷新核对");
            }
            return evidences.find(taskId, prior.get().evidenceId()).orElseThrow();
        }
        long id = evidences.createLink(taskId, actor.id(), title, summary, linkUrl, opaqueKey, hash, now());
        projects.recordChange(actor.id(), "EVIDENCE_DRAFT_CREATED", id, "task=" + taskId + ", kind=LINK");
        Evidence created = evidences.find(taskId, id).orElseThrow();
        audit.record(projectId, teamId, "EVIDENCE", id, "EVIDENCE_DRAFT_CREATED", actor.id(), null, created, "");
        return created;
    }

    @Transactional
    public Evidence uploadFile(AccountProfile actor, long projectId, long teamId, long taskId,
                               String titleRaw, String summaryRaw, String requestKeyRaw,
                               String fileName, String contentType, byte[] bytes) {
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        var team = groups.visibleTeam(actor, projectId, teamId);
        var task = tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        if (!canSubmitterWrite(actor, team, task)) throw denied();
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        if (task.status() == TaskStatus.CANCELLED) {
            throw new CollaborationException(Code.CONFLICT, "已取消任务不能上传成果版本");
        }
        String title = required(titleRaw, 128, "成果标题");
        String summary = required(summaryRaw, 4000, "版本说明");
        String key = validateKey(requestKeyRaw);
        check(bytes != null && bytes.length > 0, "请上传非空成果文件");
        check(bytes.length <= MAX_FILE_BYTES, "成果文件不能超过 20 MB");
        String safeFileName = required(fileName, 255, "文件名");
        String lower = safeFileName.toLowerCase();
        for (String ext : BLOCKED_EXT) {
            check(!lower.endsWith(ext), "不支持上传可执行脚本文件");
        }
        String mime = (contentType == null || contentType.isBlank()) ? "application/octet-stream" : contentType.strip();
        if (mime.length() > 128) mime = "application/octet-stream";

        String opaqueKey = digest(key);
        String fileHash = digestBytes(bytes);
        String hash = digest("FILE|" + title + "|" + summary + "|" + safeFileName + "|" + fileHash);
        var prior = evidences.receipt(taskId, actor.id(), opaqueKey);
        if (prior.isPresent()) {
            if (!prior.get().hash().equals(hash)) {
                throw new CollaborationException(Code.CONFLICT, "该请求号已用于不同成果文件，请刷新核对");
            }
            return evidences.find(taskId, prior.get().evidenceId()).orElseThrow();
        }
        var stored = storage.store(projectId, taskId, safeFileName, mime, bytes);
        try {
            long id = evidences.createFile(taskId, actor.id(), title, summary, stored, opaqueKey, hash, now());
            projects.recordChange(actor.id(), "EVIDENCE_DRAFT_CREATED", id,
                    "task=" + taskId + ", kind=FILE, size=" + stored.size());
            Evidence created = evidences.find(taskId, id).orElseThrow();
            audit.record(projectId, teamId, "EVIDENCE", id, "EVIDENCE_DRAFT_CREATED", actor.id(), null, created, "");
            return created;
        } catch (RuntimeException e) {
            storage.deleteQuietly(stored.storageKey());
            throw e;
        }
    }

    public Download download(AccountProfile actor, long projectId, long teamId, long taskId, long evidenceId) {
        groups.visibleTeam(actor, projectId, teamId);
        tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        var evidence = evidences.find(taskId, evidenceId).orElseThrow(CollaborationException::denied);
        check(evidence.kind() == Evidence.Kind.FILE, "该成果为外部链接，无需文件下载");
        String key = evidences.storageKey(taskId, evidenceId)
                .orElseThrow(() -> new CollaborationException(Code.STORAGE_FAILED, "成果文件索引缺失"));
        byte[] bytes = storage.read(key);
        return new Download(evidence.fileName(), evidence.contentType(), bytes);
    }

    static boolean canSubmitterWrite(AccountProfile actor, Team team, Task task) {
        if (actor.role() == UserAccount.Role.TEACHER || team.isLeader(actor.id())) return true;
        return team.members().stream()
                .filter(m -> m.active() && m.accountId() == actor.id())
                .anyMatch(m -> task.assignments().stream().anyMatch(a -> a.memberId() == m.id()));
    }

    private static String validateUrl(String raw) {
        String url = required(raw, 512, "成果链接");
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            check(("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null && !uri.getHost().isBlank(),
                    "成果链接须为合法的 http 或 https 地址");
            return url;
        } catch (IllegalArgumentException e) {
            throw new CollaborationException(Code.INVALID_INPUT, "成果链接格式不正确");
        }
    }

    private static String validateKey(String raw) {
        String key = required(raw, 80, "提交请求号");
        check(key.matches("[A-Za-z0-9_-]+"), "提交请求号格式错误");
        return key;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }

    private static String digest(String value) {
        return digestBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String digestBytes(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
