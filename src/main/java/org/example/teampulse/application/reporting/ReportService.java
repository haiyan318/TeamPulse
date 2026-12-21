package org.example.teampulse.application.reporting;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.CollaborationException;
import org.example.teampulse.application.collaboration.ProjectService;
import org.example.teampulse.application.evaluation.ContributionService;
import org.example.teampulse.application.evaluation.Hash;
import org.example.teampulse.application.evaluation.ReportRegistry;
import org.example.teampulse.application.monitoring.DashboardService;
import org.example.teampulse.application.monitoring.RiskService;
import org.example.teampulse.domain.Contribution;
import org.example.teampulse.domain.Membership;
import org.example.teampulse.domain.Report;
import org.example.teampulse.domain.Team;
import org.example.teampulse.domain.UserAccount;
import org.example.teampulse.repository.FileStorage;
import org.example.teampulse.repository.MembershipRepository;
import org.example.teampulse.repository.ProjectRepository;
import org.example.teampulse.repository.ReportRepository;
import org.example.teampulse.repository.ResultRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** UC-14 报告：持久化异步任务、固定引用、失败重试与下载二次鉴权。 */
@Service
@Transactional(readOnly = true)
public class ReportService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ProjectService projectService;
    private final ProjectRepository projects;
    private final MembershipRepository memberships;
    private final ResultRepository results;
    private final ContributionService contributions;
    private final ReportRegistry registry;
    private final ReportRepository reports;
    private final DashboardService dashboards;
    private final RiskService risks;
    private final FileStorage files;
    private final JsonMapper mapper;
    private final AuditRecorder audit;
    private final TaskExecutor executor;

    public ReportService(ProjectService projectService, ProjectRepository projects,
                         MembershipRepository memberships, ResultRepository results,
                         ContributionService contributions, ReportRegistry registry,
                         ReportRepository reports, DashboardService dashboards,
                         RiskService risks, FileStorage files, JsonMapper mapper,
                         AuditRecorder audit, @Qualifier("applicationTaskExecutor") TaskExecutor executor) {
        this.projectService = projectService;
        this.projects = projects;
        this.memberships = memberships;
        this.results = results;
        this.contributions = contributions;
        this.registry = registry;
        this.reports = reports;
        this.dashboards = dashboards;
        this.risks = risks;
        this.files = files;
        this.mapper = mapper;
        this.audit = audit;
        this.executor = executor;
    }

    /** 启动时把上次进程中断的任务标为失败，允许用户显式重试；不伪装成功。 */
    @Transactional
    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterrupted() {
        reports.interruptUnfinished();
    }

    @Transactional
    public Report.View create(AccountProfile actor, long projectId, Report.CreateInput input) {
        var project = projectService.detail(actor, projectId);
        check(input != null, "请提供报告范围");
        check(input.cycleId() > 0, "请选择评价周期");
        String requestKey = required(input.requestKey(), 80, "请求键");
        Report.Type type = parseType(input.reportType());
        check(input.periodStart() != null && input.periodEnd() != null, "请选择统计起止日期");
        check(!input.periodStart().isAfter(input.periodEnd()), "统计开始日期不能晚于结束日期");
        Long teamId = resolveScope(actor, projectId, input.teamId());
        String title = input.title() == null || input.title().isBlank()
                ? project.name() + " · " + typeLabel(type) + " · " + input.periodStart() + " 至 " + input.periodEnd()
                : required(input.title(), 128, "报告标题");
        String dataRange = input.dataRange() == null || input.dataRange().isBlank()
                ? (teamId == null ? "全项目" : "小组 " + teamId) : required(input.dataRange(), 255, "数据范围说明");
        String payload = Hash.sha256(String.join("|", String.valueOf(input.cycleId()), String.valueOf(teamId),
                type.name(), input.periodStart().toString(), input.periodEnd().toString(), dataRange, title));

        var existing = reports.jobByRequestKey(projectId, actor.id(), requestKey);
        if (existing.isPresent()) {
            if (!existing.get().payloadHash().equals(payload)) throw requestKeyConflict();
            return view(actor, projectId, existing.get());
        }
        // 项目锁与唯一请求键一起防并发重复生成；锁内再查一次。
        var locked = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        projectService.detail(actor, projectId);
        if (!locked.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，不能生成新报告");
        existing = reports.jobByRequestKey(projectId, actor.id(), requestKey);
        if (existing.isPresent()) {
            if (!existing.get().payloadHash().equals(payload)) throw requestKeyConflict();
            return view(actor, projectId, existing.get());
        }

        Contribution.FixedReference ref = contributions.createReport(actor, projectId, input.cycleId(), teamId);
        var progress = dashboards.overview(actor, projectId, teamId, false);
        var risk = risks.scanAndList(actor, projectId, teamId, null, null, null, false);
        var stored = registry.find(ref.reportId()).orElseThrow(CollaborationException::denied);
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("title", title);
        content.put("reportType", type.name());
        content.put("periodStart", input.periodStart().toString());
        content.put("periodEnd", input.periodEnd().toString());
        content.put("dataRange", dataRange);
        content.put("generatedAt", now().toString());
        content.put("progress", progress);
        content.put("risks", risk);
        content.put("contributions", stored.entries());
        content.put("fixedReference", ref);
        String contentJson = mapper.writeValueAsString(content);
        String progressJson = mapper.writeValueAsString(progress);
        String riskJson = mapper.writeValueAsString(risk);
        Report.Job job = new Report.Job(0, ref.reportId(), projectId, input.cycleId(), teamId, type,
                input.periodStart(), input.periodEnd(), dataRange, title, actor.id(), requestKey, payload,
                Report.Status.PENDING, "", progressJson, riskJson, contentJson, null, null, null, null,
                now(), null, null, null);
        long id = reports.insertJob(job);
        audit.record(projectId, teamId, "REPORT", id, "REPORT_CREATED", actor.id(), null,
                Map.of("reportId", ref.reportId(), "reportType", type.name(), "status", "PENDING",
                        "cycleId", input.cycleId()), title);
        enqueue(projectId, id);
        Report.Job saved = reports.job(projectId, id).orElseThrow();
        return view(actor, projectId, saved);
    }

    public Report.View read(AccountProfile actor, long projectId, String reportId) {
        var job = reports.jobByReportId(projectId, reportId).orElseThrow(CollaborationException::denied);
        authorizeRead(actor, projectId, job);
        return view(actor, projectId, job);
    }

    public List<Report.Summary> list(AccountProfile actor, long projectId, Long cycleId, Long teamId) {
        projectService.detail(actor, projectId);
        List<Report.Job> jobs;
        if (actor.role() == UserAccount.Role.TEACHER) {
            jobs = reports.jobs(projectId, cycleId, teamId);
        } else {
            List<Team> led = ledTeams(projectId, actor.id());
            if (led.isEmpty()) throw denied();
            if (teamId != null) {
                long requested = teamId;
                if (led.stream().noneMatch(t -> t.id() == requested)) throw denied();
                jobs = reports.jobs(projectId, cycleId, teamId);
            } else {
                Set<Long> ids = led.stream().map(Team::id).collect(java.util.stream.Collectors.toSet());
                jobs = reports.jobs(projectId, cycleId, null).stream().filter(j -> j.teamId() != null
                        && ids.contains(j.teamId())).toList();
            }
        }
        return jobs.stream().map(this::summary).toList();
    }

    @Transactional
    public Report.View retry(AccountProfile actor, long projectId, String reportId) {
        var job = reports.jobByReportId(projectId, reportId).orElseThrow(CollaborationException::denied);
        authorizeRead(actor, projectId, job);
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，不能重试报告");
        if (job.status() != Report.Status.FAILED) {
            throw new CollaborationException(Code.CONFLICT, "只有失败的报告任务可以重试");
        }
        if (!reports.requeue(job.id())) throw conflict();
        audit.record(projectId, job.teamId(), "REPORT", job.id(), "REPORT_RETRIED", actor.id(),
                Map.of("status", "FAILED"), Map.of("status", "PENDING"), "重试报告生成");
        enqueue(projectId, job.id());
        return view(actor, projectId, reports.job(projectId, job.id()).orElseThrow());
    }

    public Report.Download download(AccountProfile actor, long projectId, String reportId) {
        var job = reports.jobByReportId(projectId, reportId).orElseThrow(CollaborationException::denied);
        authorizeRead(actor, projectId, job);
        if (job.status() != Report.Status.SUCCEEDED || job.fileKey() == null) {
            throw new CollaborationException(Code.CONFLICT, "报告尚未生成成功，不能下载");
        }
        byte[] bytes = files.read(job.fileKey());
        return new Report.Download(job.fileName(), "text/html; charset=UTF-8", bytes);
    }

    // ==================== 异步生成 ====================

    private void enqueue(long projectId, long jobId) {
        Runnable run = () -> executor.execute(() -> generate(projectId, jobId));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    run.run();
                }
            });
        } else {
            run.run();
        }
    }

    private void generate(long projectId, long jobId) {
        String fileKey = null;
        try {
            if (!reports.start(jobId)) return;
            Report.Job job = reports.job(projectId, jobId).orElseThrow();
            var stored = registry.find(job.reportId()).orElseThrow();
            String html = render(job, stored);
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            String fileName = "teampulse-report-" + job.reportId() + ".html";
            var storedFile = files.store("report", projectId, fileName, "text/html; charset=UTF-8", bytes);
            fileKey = storedFile.storageKey();
            if (!reports.succeed(jobId, storedFile.storageKey(), storedFile.fileName(), storedFile.size(),
                    storedFile.sha256(), now())) {
                files.deleteQuietly(fileKey);
                reports.fail(jobId, "报告文件已生成但状态保存失败，请重试", now());
            }
        } catch (RuntimeException e) {
            if (fileKey != null) files.deleteQuietly(fileKey);
            reports.fail(jobId, e.getMessage(), now());
        }
    }

    private String render(Report.Job job, ReportRegistry.Stored stored) {
        StringBuilder html = new StringBuilder();
        html.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<title>").append(escape(job.title())).append("</title>")
                .append("<style>body{font-family:system-ui,'Microsoft YaHei',sans-serif;max-width:1100px;margin:32px auto;line-height:1.6;color:#1f2937}h1{font-size:26px}h2{border-bottom:1px solid #d1d5db;padding-bottom:6px;margin-top:28px}pre{background:#f6f8fa;padding:12px;overflow:auto;white-space:pre-wrap;border-radius:6px}table{border-collapse:collapse;width:100%;margin:8px 0}td,th{border:1px solid #d1d5db;padding:6px 10px;text-align:left}.muted{color:#6b7280}</style></head><body>");
        html.append("<h1>").append(escape(job.title())).append("</h1>");
        html.append("<p class=\"muted\">生成时间：").append(escape(String.valueOf(job.createdAt())))
                .append(" · 统计范围：").append(escape(job.periodStart() + " 至 " + job.periodEnd()))
                .append(" · 数据范围：").append(escape(job.dataRange())).append("</p>");
        html.append("<p>报告类型：").append(escape(typeLabel(job.reportType()))).append(" · 聚合版本：")
                .append(escape(stored.reference().aggregationVersion())).append(" · 发布集合：")
                .append(escape(stored.reference().publicationSetId())).append("</p>");
        html.append("<h2>贡献摘要</h2><table><thead><tr><th>成员关系</th><th>结果版本</th><th>展示分</th><th>发布时间</th></tr></thead><tbody>");
        for (Contribution.PublicationEntry e : stored.entries()) {
            html.append("<tr><td>").append(e.memberId()).append("</td><td>v").append(e.versionNo()).append("</td><td>")
                    .append(e.displayScore() == null ? "—" : e.displayScore().toPlainString()).append("</td><td>")
                    .append(escape(String.valueOf(e.publishedAt()))).append("</td></tr>");
        }
        html.append("</tbody></table>");
        String coverage = stored.reference().denominator() == 0 ? "不适用"
                : BigDecimal.valueOf(stored.entries().size()).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(stored.reference().denominator()), 2, RoundingMode.HALF_UP)
                        .toPlainString() + "%";
        html.append("<p>分母成员数：").append(stored.reference().denominator())
                .append(" · 已发布：").append(stored.entries().size()).append(" · 覆盖率：").append(coverage)
                .append(" · 聚合版本：").append(escape(stored.reference().aggregationVersion())).append("</p>");
        try {
            JsonNode content = mapper.readTree(job.reportPayloadJson());
            html.append("<h2>进度与任务</h2><pre>").append(escape(pretty(content.get("progress")))).append("</pre>");
            html.append("<h2>风险与缺项</h2><pre>").append(escape(pretty(content.get("risks")))).append("</pre>");
            html.append("<h2>固定引用（原范围与逐人结果版本）</h2><pre>")
                    .append(escape(pretty(content.get("fixedReference")))).append("</pre>");
        } catch (RuntimeException e) {
            html.append("<p>报告取数依据解析失败，仅保留已固化的固定引用。</p>");
        }
        html.append("</body></html>");
        return html.toString();
    }

    // ==================== 授权与展示 ====================

    private void authorizeRead(AccountProfile actor, long projectId, Report.Job job) {
        projectService.detail(actor, projectId);
        if (actor.role() == UserAccount.Role.TEACHER) return;
        if (job.teamId() == null) throw denied();
        boolean leader = ledTeams(projectId, actor.id()).stream().anyMatch(t -> t.id() == job.teamId());
        if (!leader) throw denied();
        var stored = registry.find(job.reportId()).orElseThrow(CollaborationException::denied);
        for (Contribution.MemberResult mr : stored.reference().results()) {
            var r = results.result(mr.resultId()).orElseThrow(CollaborationException::denied);
            if (r.projectId() != projectId || r.cycleId() != job.cycleId()
                    || r.memberId() != mr.memberId()) throw denied();
            if (results.publication(mr.resultId()).isEmpty()) throw denied();
        }
    }

    private Report.View view(AccountProfile actor, long projectId, Report.Job job) {
        authorizeRead(actor, projectId, job);
        var stored = registry.find(job.reportId()).orElseThrow(CollaborationException::denied);
        Contribution.FixedReport fixed = new Contribution.FixedReport(stored.reference(), stored.entries(),
                true, now().toString());
        JsonNode content = null;
        JsonNode risk = null;
        try {
            content = mapper.readTree(job.reportPayloadJson());
            risk = mapper.readTree(job.riskJson());
        } catch (RuntimeException ignored) {
        }
        return new Report.View(job.id(), job.reportId(), job.projectId(), job.cycleId(), job.teamId(),
                job.reportType().name(), job.periodStart(), job.periodEnd(), job.dataRange(), job.title(),
                job.status().name(), job.errorMessage(), job.createdAt(), job.startedAt(), job.completedAt(),
                job.generatedAt(), job.fileName(), job.fileSize(), job.fileSha256(),
                job.status() == Report.Status.SUCCEEDED, fixed, content, risk);
    }

    private Report.Summary summary(Report.Job j) {
        return new Report.Summary(j.id(), j.reportId(), j.projectId(), j.cycleId(), j.teamId(),
                j.reportType().name(), j.periodStart(), j.periodEnd(), j.dataRange(), j.title(),
                j.status().name(), j.errorMessage(), j.createdAt(), j.completedAt(), j.generatedAt(),
                j.fileName(), j.fileSize(), j.status() == Report.Status.SUCCEEDED);
    }

    private Long resolveScope(AccountProfile actor, long projectId, Long requestedTeam) {
        return resolveTeam(projectId, actor, requestedTeam);
    }

    private Long resolveTeam(long projectId, AccountProfile actor, Long requestedTeam) {
        boolean teacher = actor.role() == UserAccount.Role.TEACHER;
        if (teacher) {
            if (requestedTeam != null) memberships.team(projectId, requestedTeam)
                    .orElseThrow(CollaborationException::denied);
            return requestedTeam;
        }
        List<Team> led = ledTeams(projectId, actor.id());
        if (led.isEmpty()) throw denied();
        if (requestedTeam != null) {
            long id = requestedTeam;
            return led.stream().filter(t -> t.id() == id).map(Team::id).findFirst()
                    .orElseThrow(CollaborationException::denied);
        }
        if (led.size() == 1) return led.get(0).id();
        throw new CollaborationException(Code.INVALID_INPUT, "你管理多个小组，请选择获授权的小组");
    }

    private List<Team> ledTeams(long projectId, long accountId) {
        List<Team> out = new ArrayList<>();
        for (Team t : memberships.teams(projectId, accountId, 0, 200)) {
            if (t.isLeader(accountId)) out.add(t);
        }
        return out;
    }

    private Report.Type parseType(String raw) {
        String value = raw == null ? "FINAL" : raw.strip().toUpperCase();
        check(Set.of("WEEKLY", "FINAL").contains(value), "报告类型只能为周报或最终报告");
        return Report.Type.valueOf(value);
    }

    private static String typeLabel(Report.Type type) {
        return type == Report.Type.WEEKLY ? "周报" : "最终报告";
    }

    private static String pretty(JsonNode node) {
        if (node == null || node.isNull()) return "无";
        return node.toString();
    }

    private static String escape(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static CollaborationException requestKeyConflict() {
        return new CollaborationException(Code.CONFLICT, "REQUEST_KEY_CONFLICT",
                "相同请求键的报告范围不一致，请使用新的请求键", null);
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
