package org.example.teampulse.application.monitoring;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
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
import org.example.teampulse.domain.Dashboard;
import org.example.teampulse.domain.TaskStatus;
import org.example.teampulse.domain.UserAccount;
import org.example.teampulse.repository.DependencyRepository;
import org.example.teampulse.repository.MembershipRepository;
import org.example.teampulse.repository.ProjectRepository;
import org.example.teampulse.repository.ScheduleRepository;
import org.example.teampulse.repository.StatisticsRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** UC-10 进度看板与明细。统计范围默认限本组，教师可跨组；刷新由版本三元组变化或时间流逝触发。 */
@Service
@Transactional(readOnly = true)
public class DashboardService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long SNAPSHOT_TTL_MINUTES = 5;

    private final ProjectService projectService;
    private final ProjectRepository projects;
    private final MembershipRepository memberships;
    private final DependencyRepository dependencies;
    private final ScheduleRepository schedules;
    private final StatisticsRepository statistics;

    public DashboardService(ProjectService projectService, ProjectRepository projects,
                            MembershipRepository memberships, DependencyRepository dependencies,
                            ScheduleRepository schedules, StatisticsRepository statistics) {
        this.projectService = projectService;
        this.projects = projects;
        this.memberships = memberships;
        this.dependencies = dependencies;
        this.schedules = schedules;
        this.statistics = statistics;
    }

    /** 统计范围解析：null 表示全项目（仅教师）；具体 teamId 表示单组。学生越权访问其他组返回 403。 */
    private Scope resolveScope(AccountProfile actor, long projectId, Long requestedTeamId) {
        projectService.detail(actor, projectId);
        boolean teacher = actor.role() == UserAccount.Role.TEACHER;
        if (teacher) {
            if (requestedTeamId != null) {
                memberships.team(projectId, requestedTeamId).orElseThrow(CollaborationException::denied);
                return new Scope(requestedTeamId, "team:" + requestedTeamId, true);
            }
            return new Scope(null, "ALL", true);
        }
        Set<Long> myTeams = new java.util.HashSet<>();
        memberships.teams(projectId, actor.id(), 0, 200).forEach(t -> myTeams.add(t.id()));
        if (requestedTeamId != null) {
            if (!myTeams.contains(requestedTeamId)) throw denied();
            return new Scope(requestedTeamId, "team:" + requestedTeamId, false);
        }
        // 学生默认只统计本人所在小组（按字典序取组的组合不适合单一快照，故默认第一组；显式指定可切换）
        if (myTeams.isEmpty()) return new Scope(-1L, "team:none", false);
        Long only = myTeams.iterator().next();
        return new Scope(only, "team:" + only, false);
    }

    private record Scope(Long teamId, String scopeKey, boolean crossTeam) {}

    /** 统计总览：命中新鲜快照则复用，否则重算并写入快照（写操作需读写事务，覆盖类级 readOnly）。 */
    @Transactional
    public Dashboard.Overview overview(AccountProfile actor, long projectId, Long teamId, boolean refresh) {
        Scope scope = resolveScope(actor, projectId, teamId);
        var triple = schedules.versionTriple(projectId);
        LocalDateTime now = now();
        // R19：已关闭/归档项目按只读查询处理，查询本身不得回写统计快照。
        boolean writable = projects.project(projectId, false).map(p -> p.isEditable()).orElse(false);

        Dashboard.Snapshot snap = null;
        boolean didRefresh = false;
        if (scope.teamId() != null && scope.teamId() < 0) {
            // 学生不属于任何小组：空统计
            return emptyOverview(projectId, scope, now);
        }
        if (!refresh) {
            snap = statistics.findSnapshot(projectId, scope.scopeKey(),
                    triple.depVersion(), triple.planVersionId(), triple.scheduleStateVersion()).orElse(null);
            if (snap != null && snap.isFresh(triple.depVersion(), triple.planVersionId(),
                    triple.scheduleStateVersion(), now, SNAPSHOT_TTL_MINUTES)) {
                didRefresh = false;
            } else {
                snap = null;
            }
        }
        if (snap == null) {
            snap = recompute(projectId, scope, triple, now, writable);
            didRefresh = true;
        }
        long done = n(snap.counts(), "DONE");
        long cancelled = n(snap.counts(), "CANCELLED");
        // D08：命中缓存时必须返回快照生成时间，而不是本次读取时间。
        LocalDateTime evaluatedAt = snap.computedAt() == null ? now : snap.computedAt();
        // D09：同范围、同时点展示逾期与阻塞明细，暂停单列。
        List<Dashboard.AttentionItem> overdue = statistics.attention(projectId, scope.teamId(),
                scope.crossTeam(), "OVERDUE", evaluatedAt);
        List<Dashboard.AttentionItem> blocked = statistics.attention(projectId, scope.teamId(),
                scope.crossTeam(), "BLOCKED", evaluatedAt);
        List<Dashboard.AttentionItem> paused = statistics.attention(projectId, scope.teamId(),
                scope.crossTeam(), "PAUSED", evaluatedAt);
        return new Dashboard.Overview(projectId, scope.teamId(), scope.scopeKey(),
                snap.counts(), snap.activeTotal(), (int) done, (int) cancelled,
                snap.completionRate(), evaluatedAt, didRefresh, hints(scope, snap),
                overdue, blocked, paused);
    }

    private Dashboard.Snapshot recompute(long projectId, Scope scope, ScheduleRepository.VersionTriple triple,
                                         LocalDateTime at, boolean persist) {
        Map<String, Long> counts = statistics.countByStatus(projectId, scope.teamId(), scope.crossTeam());
        Map<String, Long> ordered = new LinkedHashMap<>();
        for (TaskStatus s : TaskStatus.values()) ordered.put(s.name(), n(counts, s.name()));
        int active = 0;
        for (TaskStatus s : TaskStatus.values()) {
            if (s != TaskStatus.CANCELLED) active += (int) n(ordered, s.name());
        }
        int done = (int) n(ordered, "DONE");
        BigDecimal rate = active == 0 ? null
                : BigDecimal.valueOf(done).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(active), 2, RoundingMode.HALF_UP);
        long id = persist ? statistics.upsertSnapshot(projectId, scope.scopeKey(), scope.teamId(),
                triple.depVersion(), triple.planVersionId(), triple.scheduleStateVersion(),
                ordered, active, rate, at) : 0L;
        return new Dashboard.Snapshot(id, projectId, scope.scopeKey(), scope.teamId(),
                triple.depVersion(), triple.planVersionId(), triple.scheduleStateVersion(),
                ordered, active, rate, at);
    }

    private Dashboard.Overview emptyOverview(long projectId, Scope scope, LocalDateTime now) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (TaskStatus s : TaskStatus.values()) counts.put(s.name(), 0L);
        return new Dashboard.Overview(projectId, scope.teamId(), scope.scopeKey(), counts, 0, 0, 0,
                null, now, false, List.of("你尚未加入该项目的任何小组"));
    }

    private List<String> hints(Scope scope, Dashboard.Snapshot snap) {
        List<String> hints = new ArrayList<>();
        if (snap.activeTotal() == 0) hints.add("当前统计范围暂无有效任务（已排除已取消任务）");
        return hints;
    }

    /**
     * 下钻明细。status 为空时返回全部状态。
     * D08：下钻不得与总览口径不一致——先按当前版本三元组同步刷新汇总，
     * 若原总览已失效则以 stale=true 返回同步后的 counts，由前端一并刷新。
     */
    @Transactional
    public Dashboard.DetailPage detail(AccountProfile actor, long projectId, Long teamId, TaskStatus status,
                                       int pageNum, int pageSize) {
        Scope scope = resolveScope(actor, projectId, teamId);
        check(pageNum > 0 && pageSize > 0 && pageSize <= 100, "页码应为正数，每页 1～100 条");
        long offset = (pageNum - 1L) * pageSize;
        if (scope.teamId() != null && scope.teamId() < 0) {
            return new Dashboard.DetailPage(List.of(), false, 0, pageNum, pageSize);
        }
        var triple = schedules.versionTriple(projectId);
        LocalDateTime now = now();
        boolean writable = projects.project(projectId, false).map(p -> p.isEditable()).orElse(false);
        Dashboard.Snapshot snap = statistics.findSnapshot(projectId, scope.scopeKey(),
                triple.depVersion(), triple.planVersionId(), triple.scheduleStateVersion()).orElse(null);
        boolean stale = true;
        if (snap != null && snap.isFresh(triple.depVersion(), triple.planVersionId(),
                triple.scheduleStateVersion(), now, SNAPSHOT_TTL_MINUTES)) {
            stale = false;
        } else {
            snap = recompute(projectId, scope, triple, now, writable);
        }
        long total = statistics.countDetail(projectId, scope.teamId(), scope.crossTeam(), status);
        List<Dashboard.DetailItem> rows = statistics.detail(projectId, scope.teamId(), scope.crossTeam(),
                status, offset, pageSize + 1);
        boolean hasMore = rows.size() > pageSize;
        return new Dashboard.DetailPage(rows.stream().limit(pageSize).toList(), hasMore, total, pageNum, pageSize,
                stale, snap.counts(), snap.computedAt() == null ? now : snap.computedAt());
    }

    private static long n(Map<String, Long> map, String key) {
        Long v = map.get(key);
        return v == null ? 0L : v;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
