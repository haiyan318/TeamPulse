package org.example.teampulse.application.reporting;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.CollaborationException;
import org.example.teampulse.application.collaboration.ProjectService;
import org.example.teampulse.domain.Appeal;
import org.example.teampulse.domain.Archive;
import org.example.teampulse.domain.UserAccount;
import org.example.teampulse.repository.AppealRepository;
import org.example.teampulse.repository.ArchiveRepository;
import org.example.teampulse.repository.FileStorage;
import org.example.teampulse.repository.ProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** UC-15 归档、完整性检查与受控恢复。归档后项目通过 CLOSED 只读门禁阻止所有普通写入。 */
@Service
@Transactional(readOnly = true)
public class ArchiveService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ProjectService projectService;
    private final ProjectRepository projects;
    private final ArchiveRepository archives;
    private final AppealRepository appeals;
    private final FileStorage files;
    private final AuditRecorder audit;
    private final JsonMapper mapper;

    public ArchiveService(ProjectService projectService, ProjectRepository projects,
                          ArchiveRepository archives, AppealRepository appeals,
                          FileStorage files, AuditRecorder audit, JsonMapper mapper) {
        this.projectService = projectService;
        this.projects = projects;
        this.archives = archives;
        this.appeals = appeals;
        this.files = files;
        this.audit = audit;
        this.mapper = mapper;
    }

    public record ArchiveInput(String reason, Boolean confirmUnresolved) {}
    public record RestoreInput(String reason) {}

    public Archive.StatusView status(AccountProfile actor, long projectId) {
        projectService.detail(actor, projectId);
        requireTeacher(actor);
        return statusView(projectId);
    }

    public Archive.Integrity integrity(AccountProfile actor, long projectId) {
        projectService.detail(actor, projectId);
        requireTeacher(actor);
        return checkIntegrity(projectId);
    }

    @Transactional
    public Archive.StatusView archive(AccountProfile actor, long projectId, ArchiveInput input) {
        projectService.detail(actor, projectId);
        requireTeacher(actor);
        check(input != null, "请填写归档原因");
        String reason = required(input.reason(), 1000, "归档原因");
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        projectService.detail(actor, projectId);
        if (archives.active(projectId).isPresent()) {
            throw new CollaborationException(Code.CONFLICT, "PROJECT_ALREADY_ARCHIVED", "项目已经归档，无需重复归档", null);
        }
        List<Appeal.Row> unresolved = appeals.unresolvedByProject(projectId);
        if (!unresolved.isEmpty() && !Boolean.TRUE.equals(input.confirmUnresolved())) {
            throw new CollaborationException(Code.CONFLICT, "ARCHIVE_UNRESOLVED_APPEALS",
                    "存在未结申诉工单，请先确认处置后再归档", unresolved.stream().map(a -> Map.of(
                            "appealId", a.id(), "applicant", a.applicantName(), "status", a.status().name(),
                            "statusVersion", a.statusVersion())).toList());
        }
        Archive.Integrity integrity = checkIntegrity(projectId);
        if (!integrity.missing().isEmpty()) {
            throw new CollaborationException(Code.CONFLICT, "ARCHIVE_INTEGRITY_FAILED",
                    "归档前关联完整性检查未通过，请补齐缺失对象后再试",
                    Map.of("missing", integrity.missing(), "checkedAt", integrity.checkedAt().toString()));
        }
        if (!project.isEditable() && !"CLOSED".equals(project.status())) {
            throw new CollaborationException(Code.CONFLICT, "项目状态不允许归档");
        }
        LocalDateTime now = now();
        if (!archives.archiveProject(projectId, project.version())) throw conflict();
        String previous = project.status();
        long id = archives.insert(new Archive.Record(0, projectId, previous, reason,
                mapper.writeValueAsString(integrity), actor.id(), actor.username(), now, null, null, null, null));
        audit.record(projectId, null, "PROJECT", projectId, "PROJECT_ARCHIVED", actor.id(),
                Map.of("status", previous, "archived", false),
                Map.of("status", "CLOSED", "archived", true, "archiveId", id), reason);
        return statusView(projectId);
    }

    @Transactional
    public Archive.StatusView restore(AccountProfile actor, long projectId, RestoreInput input) {
        projectService.detail(actor, projectId);
        requireTeacher(actor);
        check(input != null, "请填写解除归档原因");
        String reason = required(input.reason(), 1000, "解除归档原因");
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        projectService.detail(actor, projectId);
        var active = archives.active(projectId).orElseThrow(() -> new CollaborationException(Code.CONFLICT,
                "项目未处于归档状态，无需解除归档"));
        LocalDateTime now = now();
        if (!archives.restoreProject(projectId, project.version(), active.previousStatus())) throw conflict();
        if (!archives.release(active.id(), actor.id(), now, reason)) throw conflict();
        audit.record(projectId, null, "PROJECT", projectId, "PROJECT_RESTORED", actor.id(),
                Map.of("status", "CLOSED", "archived", true),
                Map.of("status", active.previousStatus(), "archived", false), reason);
        return statusView(projectId);
    }

    private Archive.StatusView statusView(long projectId) {
        var active = archives.active(projectId);
        var latest = archives.latest(projectId).orElse(null);
        List<Archive.UnresolvedAppeal> unresolved = new ArrayList<>();
        for (Appeal.Row a : appeals.unresolvedByProject(projectId)) {
            unresolved.add(new Archive.UnresolvedAppeal(a.id(), a.memberId(), a.applicantName(),
                    a.disputeKey(), a.status().name(), a.statusVersion()));
        }
        return new Archive.StatusView(active.isPresent(), latest, unresolved,
                active.isEmpty(), active.isPresent());
    }

    private Archive.Integrity checkIntegrity(long projectId) {
        List<String> missing = new ArrayList<>();
        List<Archive.FileRef> evidence = archives.evidenceFiles(projectId);
        List<Archive.FileRef> appealFiles = archives.appealFiles(projectId);
        List<Archive.FileRef> reportFiles = archives.reportFiles(projectId);
        for (Archive.FileRef f : evidence) {
            if (f.storageKey() == null || !files.exists(f.storageKey())) {
                missing.add("成果文件 EVIDENCE#" + f.id());
            }
        }
        for (Archive.FileRef f : appealFiles) {
            if (f.storageKey() == null || !files.exists(f.storageKey())) {
                missing.add("申诉材料 APPEAL_EVIDENCE#" + f.id());
            }
        }
        for (Archive.FileRef f : reportFiles) {
            if (f.storageKey() == null || !files.exists(f.storageKey())) {
                missing.add("报告文件 REPORT#" + f.id());
            }
        }
        return new Archive.Integrity(projectId, missing, evidence.size(), appealFiles.size(),
                reportFiles.size(), now());
    }

    private void requireTeacher(AccountProfile actor) {
        if (actor.role() != UserAccount.Role.TEACHER) throw denied();
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
