package org.example.teampulse.application.monitoring;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.*;
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.*;
import org.example.teampulse.domain.RiskEvent.*;
import org.example.teampulse.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
@Transactional(readOnly = true)
public class RiskService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ProjectService projectService;
    private final ProjectRepository projects;
    private final MembershipRepository memberships;
    private final DependencyRepository dependencies;
    private final SchedulePlanService schedulePlans;
    private final RiskRepository risks;
    private final RiskEngine engine;
    private final JsonMapper mapper;
    private final AuditRecorder audit;

    public RiskService(ProjectService projectService, ProjectRepository projects,
                       MembershipRepository memberships, DependencyRepository dependencies,
                       SchedulePlanService schedulePlans, RiskRepository risks,
                       RiskEngine engine, JsonMapper mapper, AuditRecorder audit) {
        this.projectService = projectService;
        this.projects = projects;
        this.memberships = memberships;
        this.dependencies = dependencies;
        this.schedulePlans = schedulePlans;
        this.risks = risks;
        this.engine = engine;
        this.mapper = mapper;
        this.audit = audit;
    }

    public record RuleCommand(Integer upcomingDays, Integer staleDays, BigDecimal imbalanceRatio,
                              Integer minTasksForImbalance) {}
    public record HandleCommand(Status targetStatus, String actionNote) {}
    public record RiskDetail(RiskEvent event, List<EvidenceSnapshot> evidenceHistory,
                             List<HandlingRecord> handlingHistory) {}
    public record Overview(long projectId, RuleConfig activeRule, Map<String, Long> countsByLevel,
                           Map<String, Long> countsByType, List<RiskEvent> events,
                           List<String> dataHints, LocalDateTime evaluatedAt) {}

    private record EvaluationData(List<Team> teams, List<TaskDependency.TaskNode> tasks,
                                  CriticalPathResult schedule, Map<Long, LocalDateTime> validLogs,
                                  RiskEngine.Evaluation eval) {}

    @Transactional
    public Overview scanAndList(AccountProfile actor, long projectId, Long teamId,
                                Type type, Status status, Level level, boolean refresh) {
        // 先加项目行锁（当 refresh=true 时）再做普通 SELECT，避免 MySQL REPEATABLE READ 下并发扫描读到旧快照
        var project = projects.project(projectId, refresh).orElseThrow(CollaborationException::denied);
        projectService.detail(actor, projectId);
        Set<Long> allowedTeams = resolveAllowedTeams(actor, projectId, teamId);
        var rule = risks.latestRule(projectId).orElse(RuleConfig.defaults(projectId));

        LocalDateTime now = now();
        EvaluationData data;
        if (refresh && project.isEditable()) {
            data = runDetection(projectId, rule, now, allowedTeams);
        } else {
            // 只读评估提示（即使项目已关闭也不写库，仍给出数据完整度提示）
            data = evaluateOnly(projectId, rule, now, allowedTeams, false);
        }
        List<String> hints = allowedTeams == null
                ? data.eval().dataHints()
                : engine.evaluateHints(rule, data.teams(), data.tasks(), data.schedule(), data.validLogs(), allowedTeams);

        List<RiskEvent> all = risks.listByProject(projectId, teamId, type, status, level);
        List<RiskEvent> scoped = all.stream()
                .filter(e -> allowedTeams == null || allowedTeams.contains(e.teamId()))
                .toList();
        scoped = sanitizeEventsForStudent(actor, projectId, scoped, data.tasks());

        Map<String, Long> byLevel = new LinkedHashMap<>();
        byLevel.put("HIGH", scoped.stream().filter(e -> e.status() != Status.RESOLVED && e.level() == Level.HIGH).count());
        byLevel.put("MEDIUM", scoped.stream().filter(e -> e.status() != Status.RESOLVED && e.level() == Level.MEDIUM).count());
        byLevel.put("LOW", scoped.stream().filter(e -> e.status() != Status.RESOLVED && e.level() == Level.LOW).count());

        Map<String, Long> byType = new LinkedHashMap<>();
        for (var t : Type.values()) {
            byType.put(t.name(), scoped.stream().filter(e -> e.status() != Status.RESOLVED && e.riskType() == t).count());
        }

        return new Overview(projectId, rule, byLevel, byType, scoped, hints, now);
    }

    public RiskDetail detail(AccountProfile actor, long projectId, long riskId) {
        projectService.detail(actor, projectId);
        var event = risks.find(projectId, riskId).orElseThrow(CollaborationException::denied);
        Set<Long> allowedTeams = resolveAllowedTeams(actor, projectId, null);
        if (allowedTeams != null && !allowedTeams.contains(event.teamId())) {
            throw denied();
        }
        var evidenceHist = risks.evidenceHistory(riskId);
        if (actor.role() != UserAccount.Role.TEACHER
                && event.riskType() == Type.DEP_BLOCKED
                && !dependencies.allowCrossTeamRef(projectId)) {
            Set<Long> visibleTaskIds = visibleTaskIds(actor, projectId, dependencies.projectTasks(projectId));
            event = sanitizeEvent(event, visibleTaskIds);
            evidenceHist = evidenceHist.stream()
                    .map(s -> new EvidenceSnapshot(s.id(), s.riskEventId(), s.level(),
                            sanitizeDepEvidence(s.evidence(), visibleTaskIds),
                            s.affectedTaskIds().stream().filter(visibleTaskIds::contains).toList(),
                            s.recordedAt()))
                    .toList();
        }
        return new RiskDetail(event, evidenceHist, risks.handlingHistory(riskId));
    }

    @Transactional
    public RiskDetail handle(AccountProfile actor, long projectId, long riskId, HandleCommand input) {
        projectService.detail(actor, projectId);
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        if (!project.isEditable()) {
            throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅风险记录");
        }
        var event = risks.find(projectId, riskId).orElseThrow(CollaborationException::denied);
        if (!canHandleTeam(actor, projectId, event.teamId())) {
            throw denied();
        }
        check(input != null && input.targetStatus() != null, "请选择处置后状态");
        check(input.targetStatus() == Status.HANDLING || input.targetStatus() == Status.RESOLVED,
                "处置后状态仅可设为处理中或已解决");
        String note = required(input.actionNote(), 500, "风险处置意见");
        var now = now();
        if (!risks.handleEvent(riskId, event.status(), input.targetStatus(), note, actor.id(), now)) {
            throw conflict();
        }
        projects.recordChange(actor.id(), "RISK_HANDLED", riskId,
                "project=" + projectId + ", status=" + event.status() + "->" + input.targetStatus());
        audit.record(projectId, event.teamId(), "RISK_EVENT", riskId, "RISK_HANDLED", actor.id(),
                Map.of("status", event.status().name()), Map.of("status", input.targetStatus().name()), note);
        return detail(actor, projectId, riskId);
    }

    public List<RuleConfig> listRules(AccountProfile actor, long projectId) {
        projectService.detail(actor, projectId);
        var list = risks.listRules(projectId);
        return list.isEmpty() ? List.of(RuleConfig.defaults(projectId)) : list;
    }

    @Transactional
    public RuleConfig updateRule(AccountProfile actor, long projectId, RuleCommand input) {
        projectService.lockOwnedProject(actor, projectId);
        check(input != null, "请提供风险规则参数");
        int upcoming = input.upcomingDays() == null ? 3 : input.upcomingDays();
        int stale = input.staleDays() == null ? 5 : input.staleDays();
        BigDecimal ratio = input.imbalanceRatio() == null ? new BigDecimal("0.60") : input.imbalanceRatio();
        int minTasks = input.minTasksForImbalance() == null ? 3 : input.minTasksForImbalance();
        check(upcoming >= 1 && upcoming <= 60, "临期提醒窗口须为 1～60 天");
        check(stale >= 1 && stale <= 60, "长期无有效更新阈值须为 1～60 天");
        check(ratio.compareTo(new BigDecimal("0.30")) > 0 && ratio.compareTo(BigDecimal.ONE) <= 0
                && ratio.stripTrailingZeros().scale() <= 2, "参与失衡占比阈值须在 0.31～1.00 之间，最多两位小数");
        check(minTasks >= 2 && minTasks <= 50, "参与失衡最小任务数须为 2～50");
        long id = risks.createRule(projectId, upcoming, stale, ratio.setScale(2), minTasks, actor.id(), now());
        projects.recordChange(actor.id(), "RISK_RULE_CREATED", id,
                "project=" + projectId + ", upcoming=" + upcoming + ", stale=" + stale + ", ratio=" + ratio);
        audit.record(projectId, null, "RISK_RULE", id, "RISK_RULE_CREATED", actor.id(), null,
                Map.of("upcomingDays", upcoming, "staleDays", stale, "imbalanceRatio", ratio,
                        "minTasksForImbalance", minTasks), "");
        return risks.latestRule(projectId).orElseThrow();
    }

    private EvaluationData runDetection(long projectId, RuleConfig rule, LocalDateTime now, Set<Long> allowedTeams) {
        projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        var data = evaluateOnly(projectId, rule, now, allowedTeams, allowedTeams == null);
        var eval = data.eval();
        Set<String> activeKeys = new HashSet<>();

        for (var c : eval.candidates()) {
            if (allowedTeams != null && !allowedTeams.contains(c.teamId())) {
                continue;
            }
            String key = c.riskType().name() + "|" + c.fingerprint();
            activeKeys.add(key);
            var existing = risks.findByKey(projectId, c.riskType(), c.fingerprint());
            if (existing.isEmpty()) {
                risks.insertEvent(projectId, c.teamId(), rule.id(), c.riskType(), c.level(), c.fingerprint(),
                        c.primaryTaskId(), c.affectedTaskIds(), c.triggerRule(), c.evidence(), c.suggestion(), now);
            } else {
                var prev = existing.get();
                boolean changed = prev.level() != c.level()
                        || !canonicalJson(prev.evidence()).equals(canonicalJson(c.evidence()))
                        || !Objects.equals(prev.affectedTaskIds(), c.affectedTaskIds());
                if (prev.status() == Status.RESOLVED) {
                    // 风险复发：重新打开并追加历史触发证据
                    risks.updateEventEvidence(prev.id(), rule.id(), c.level(), Status.OPEN,
                            c.affectedTaskIds(), c.triggerRule(), c.evidence(), c.suggestion(), now, true);
                } else if (changed) {
                    // 证据或等级变化：更新事件并追加历史
                    risks.updateEventEvidence(prev.id(), rule.id(), c.level(), prev.status(),
                            c.affectedTaskIds(), c.triggerRule(), c.evidence(), c.suggestion(), now, true);
                } else {
                    // 同证据去重：保留原事件与原状态，不重复创建、不写冗余历史
                    risks.touchEvent(prev.id(), now);
                }
            }
        }

        // 不再满足条件的未解决风险自动转为已解决（严格限制在当前扫描允许的小组范围内，保留原触发证据和历史）
        for (var open : risks.listByProject(projectId, null, null, null, null)) {
            if (open.status() == Status.RESOLVED) continue;
            if (allowedTeams != null && !allowedTeams.contains(open.teamId())) continue;
            String key = open.riskType().name() + "|" + open.fingerprint();
            if (!activeKeys.contains(key)) {
                risks.resolveEvent(open.id(), now);
            }
        }
        return data;
    }

    private EvaluationData evaluateOnly(long projectId, RuleConfig rule, LocalDateTime now,
                                        Set<Long> allowedTeams, boolean allowSnapshotWrite) {
        var teams = memberships.teams(projectId, null, 0, 200);
        var tasks = dependencies.projectTasks(projectId);
        var schedule = (allowSnapshotWrite && allowedTeams == null)
                ? schedulePlans.getOrCompute(projectId, false)
                : schedulePlans.getOrAnalyzeReadOnly(projectId);
        var validLogs = risks.latestValidWorkLogByProject(projectId);
        var starts = risks.latestInProgressStartByProject(projectId);
        var eval = engine.evaluate(rule, teams, tasks, schedule, validLogs, starts, now, allowedTeams);
        return new EvaluationData(teams, tasks, schedule, validLogs, eval);
    }

    private List<RiskEvent> sanitizeEventsForStudent(AccountProfile actor, long projectId,
                                                     List<RiskEvent> events, List<TaskDependency.TaskNode> tasks) {
        if (actor.role() == UserAccount.Role.TEACHER || dependencies.allowCrossTeamRef(projectId)) {
            return events;
        }
        Set<Long> visibleTaskIds = visibleTaskIds(actor, projectId, tasks);
        return events.stream().map(e -> sanitizeEvent(e, visibleTaskIds)).toList();
    }

    private Set<Long> visibleTaskIds(AccountProfile actor, long projectId, List<TaskDependency.TaskNode> tasks) {
        Set<Long> myTeams = new HashSet<>();
        memberships.teams(projectId, actor.id(), 0, 200).forEach(t -> myTeams.add(t.id()));
        Set<Long> ids = new HashSet<>();
        for (var t : tasks) {
            if (myTeams.contains(t.teamId())) ids.add(t.id());
        }
        return ids;
    }

    private RiskEvent sanitizeEvent(RiskEvent e, Set<Long> visibleTaskIds) {
        if (e.riskType() != Type.DEP_BLOCKED) {
            return e;
        }
        List<Long> affected = e.affectedTaskIds().stream().filter(visibleTaskIds::contains).toList();
        Map<String, Object> ev = sanitizeDepEvidence(e.evidence(), visibleTaskIds);
        return new RiskEvent(e.id(), e.projectId(), e.teamId(), e.ruleVersionId(), e.riskType(),
                e.level(), e.fingerprint(), e.status(), e.primaryTaskId(), affected,
                e.triggerRule(), ev, e.suggestion(), e.detectedAt(), e.updatedAt(), e.resolvedAt());
    }

    private Map<String, Object> sanitizeDepEvidence(Map<String, Object> rawEvidence, Set<Long> visibleTaskIds) {
        if (rawEvidence == null || rawEvidence.isEmpty()) {
            return rawEvidence;
        }
        List<Long> rawPre = asLongList(rawEvidence.get("blockingPreTaskIds"));
        List<Long> rawDown = asLongList(rawEvidence.get("affectedDownstreamTaskIds"));
        boolean allPreVisible = rawPre.stream().allMatch(visibleTaskIds::contains);
        boolean allDownVisible = rawDown.stream().allMatch(visibleTaskIds::contains);
        if (allPreVisible && allDownVisible) {
            return rawEvidence;
        }
        Map<String, Object> ev = new LinkedHashMap<>(rawEvidence);
        List<Long> visiblePre = rawPre.stream().filter(visibleTaskIds::contains).toList();
        List<Long> visibleDown = rawDown.stream().filter(visibleTaskIds::contains).toList();
        ev.put("blockingPreTaskIds", visiblePre);
        ev.put("affectedDownstreamTaskIds", visibleDown);
        if (rawEvidence.get("preTaskOwners") instanceof Map<?, ?> rawOwners) {
            Map<String, Object> filteredOwners = new LinkedHashMap<>();
            for (var entry : rawOwners.entrySet()) {
                Long tid = tryParseLong(entry.getKey());
                if (tid != null && visibleTaskIds.contains(tid)) {
                    filteredOwners.put(String.valueOf(tid), entry.getValue());
                }
            }
            ev.put("preTaskOwners", filteredOwners);
        }
        if (!allPreVisible) {
            ev.put("reasonText", visiblePre.isEmpty()
                    ? "存在跨组前置任务阻塞（未开启跨组查看授权，外部任务明细已隐藏）"
                    : "前置任务 " + String.join("、", visiblePre.stream().map(id -> "T" + id).toList())
                    + " 等尚未完成或已取消（外部任务明细已隐藏）");
        }
        return ev;
    }

    private static List<Long> asLongList(Object val) {
        if (!(val instanceof Collection<?> col)) return List.of();
        List<Long> list = new ArrayList<>();
        for (Object item : col) {
            Long id = tryParseLong(item);
            if (id != null) list.add(id);
        }
        return list;
    }

    private static Long tryParseLong(Object val) {
        if (val instanceof Number n) return n.longValue();
        if (val instanceof String s) {
            try {
                return Long.parseLong(s);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private String canonicalJson(Object obj) {
        return mapper.writeValueAsString(normalizeForCompare(obj));
    }

    private Object normalizeForCompare(Object obj) {
        if (obj == null) return null;
        if (obj instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (var entry : map.entrySet()) {
                sorted.put(String.valueOf(entry.getKey()), normalizeForCompare(entry.getValue()));
            }
            return sorted;
        }
        if (obj instanceof Collection<?> col) {
            List<Object> list = new ArrayList<>(col.size());
            for (var item : col) {
                list.add(normalizeForCompare(item));
            }
            return list;
        }
        if (obj instanceof BigDecimal bd) {
            return canonicalDecimalToken(bd);
        }
        if (obj instanceof Number) {
            return canonicalDecimalToken(new BigDecimal(obj.toString()));
        }
        if (obj instanceof String s) {
            return "#STR:" + s;
        }
        return obj;
    }

    private static String canonicalDecimalToken(BigDecimal bd) {
        if (bd.compareTo(BigDecimal.ZERO) == 0) {
            return "#NUM:0";
        }
        return "#NUM:" + bd.stripTrailingZeros().toPlainString();
    }

    private Set<Long> resolveAllowedTeams(AccountProfile actor, long projectId, Long requestedTeamId) {
        if (actor.role() == UserAccount.Role.TEACHER) {
            if (requestedTeamId != null) {
                memberships.team(projectId, requestedTeamId).orElseThrow(CollaborationException::denied);
            }
            return null; // 教师可查项目内全部小组
        }
        Set<Long> myTeams = new HashSet<>();
        memberships.teams(projectId, actor.id(), 0, 200).forEach(t -> myTeams.add(t.id()));
        if (requestedTeamId != null) {
            if (!myTeams.contains(requestedTeamId)) {
                throw denied();
            }
            return Set.of(requestedTeamId);
        }
        return Set.copyOf(myTeams);
    }

    private boolean canHandleTeam(AccountProfile actor, long projectId, long teamId) {
        if (actor.role() == UserAccount.Role.TEACHER) return true;
        return memberships.team(projectId, teamId)
                .map(t -> t.isLeader(actor.id()))
                .orElse(false);
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
