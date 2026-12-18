package org.example.teampulse.application.monitoring;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.*;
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

    public RiskService(ProjectService projectService, ProjectRepository projects,
                       MembershipRepository memberships, DependencyRepository dependencies,
                       SchedulePlanService schedulePlans, RiskRepository risks,
                       RiskEngine engine, JsonMapper mapper) {
        this.projectService = projectService;
        this.projects = projects;
        this.memberships = memberships;
        this.dependencies = dependencies;
        this.schedulePlans = schedulePlans;
        this.risks = risks;
        this.engine = engine;
        this.mapper = mapper;
    }

    public record RuleCommand(Integer upcomingDays, Integer staleDays, BigDecimal imbalanceRatio,
                              Integer minTasksForImbalance) {}
    public record HandleCommand(Status targetStatus, String actionNote) {}
    public record RiskDetail(RiskEvent event, List<EvidenceSnapshot> evidenceHistory,
                             List<HandlingRecord> handlingHistory) {}
    public record Overview(long projectId, RuleConfig activeRule, Map<String, Long> countsByLevel,
                           Map<String, Long> countsByType, List<RiskEvent> events,
                           List<String> dataHints, LocalDateTime evaluatedAt) {}

    @Transactional
    public Overview scanAndList(AccountProfile actor, long projectId, Long teamId,
                                Type type, Status status, Level level, boolean refresh) {
        projectService.detail(actor, projectId);
        Set<Long> allowedTeams = resolveAllowedTeams(actor, projectId, teamId);
        var project = projects.project(projectId, false).orElseThrow(CollaborationException::denied);
        var rule = risks.latestRule(projectId).orElse(RuleConfig.defaults(projectId));

        List<String> hints = List.of();
        LocalDateTime now = now();
        if (refresh && project.isEditable()) {
            hints = runDetection(projectId, rule, now);
        } else {
            // 只读评估提示（即使项目已关闭也不写库，仍给出数据完整度提示）
            var eval = evaluateOnly(projectId, rule, now);
            hints = eval.dataHints();
        }

        List<RiskEvent> all = risks.listByProject(projectId, teamId, type, status, level);
        List<RiskEvent> scoped = all.stream()
                .filter(e -> allowedTeams == null || allowedTeams.contains(e.teamId()))
                .toList();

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
        return new RiskDetail(event, risks.evidenceHistory(riskId), risks.handlingHistory(riskId));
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
        return risks.latestRule(projectId).orElseThrow();
    }

    private List<String> runDetection(long projectId, RuleConfig rule, LocalDateTime now) {
        projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        var eval = evaluateOnly(projectId, rule, now);
        Set<String> activeKeys = new HashSet<>();

        for (var c : eval.candidates()) {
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

        // 不再满足条件的未解决风险自动转为已解决（保留原触发证据和历史）
        for (var open : risks.listByProject(projectId, null, null, null, null)) {
            if (open.status() == Status.RESOLVED) continue;
            String key = open.riskType().name() + "|" + open.fingerprint();
            if (!activeKeys.contains(key)) {
                risks.resolveEvent(open.id(), now);
            }
        }
        return eval.dataHints();
    }

    private RiskEngine.Evaluation evaluateOnly(long projectId, RuleConfig rule, LocalDateTime now) {
        var teams = memberships.teams(projectId, null, 0, 200);
        var tasks = dependencies.projectTasks(projectId);
        var schedule = schedulePlans.getOrCompute(projectId, false);
        var validLogs = risks.latestValidWorkLogByProject(projectId);
        var starts = risks.latestInProgressStartByProject(projectId);
        return engine.evaluate(rule, teams, tasks, schedule, validLogs, starts, now);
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
        if (requestedTeamId != null && !myTeams.contains(requestedTeamId)) {
            throw denied();
        }
        return myTeams;
    }

    private boolean canHandleTeam(AccountProfile actor, long projectId, long teamId) {
        if (actor.role() == UserAccount.Role.TEACHER) return true;
        return memberships.team(projectId, teamId)
                .map(t -> t.isLeader(actor.id()))
                .orElse(false);
    }

    private String canonicalJson(Object obj) {
        return mapper.writeValueAsString(obj);
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
