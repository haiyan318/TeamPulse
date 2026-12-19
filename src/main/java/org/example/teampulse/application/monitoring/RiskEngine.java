package org.example.teampulse.application.monitoring;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.example.teampulse.domain.*;
import org.example.teampulse.domain.RiskEvent.*;
import org.springframework.stereotype.Component;

/**
 * 图 3-17、3-27、3-36：五类风险识别与数据完整度提示引擎。
 * 覆盖：逾期、临期、依赖阻塞、长期无有效更新、参与失衡。
 */
@Component
public class RiskEngine {
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public record Candidate(long teamId, Type riskType, Level level, String fingerprint,
                            Long primaryTaskId, List<Long> affectedTaskIds,
                            String triggerRule, Map<String, Object> evidence, String suggestion) {}

    public record Evaluation(List<Candidate> candidates, List<String> dataHints) {}

    public Evaluation evaluate(RuleConfig rule, List<Team> teams, List<TaskDependency.TaskNode> tasks,
                               CriticalPathResult schedule, Map<Long, LocalDateTime> latestValidLogs,
                               Map<Long, LocalDateTime> activeStartAt, LocalDateTime asOf) {
        return evaluate(rule, teams, tasks, schedule, latestValidLogs, activeStartAt, asOf, null);
    }

    public Evaluation evaluate(RuleConfig rule, List<Team> teams, List<TaskDependency.TaskNode> tasks,
                               CriticalPathResult schedule, Map<Long, LocalDateTime> latestValidLogs,
                               Map<Long, LocalDateTime> activeStartAt, LocalDateTime asOf,
                               Set<Long> allowedTeams) {
        LocalDate today = asOf.toLocalDate();
        List<Candidate> candidates = new ArrayList<>();
        List<String> hints = new ArrayList<>();

        Map<Long, TaskDependency.TaskNode> taskMap = new LinkedHashMap<>();
        for (var t : tasks) taskMap.put(t.id(), t);

        if (allowedTeams == null && schedule != null) {
            if (schedule.analysisStatus() == CriticalPathResult.AnalysisStatus.MISSING_PLAN) {
                hints.add("存在缺失工期的任务（" + String.join("、",
                        schedule.missingPlanTaskIds().stream().map(id -> "T" + id).toList())
                        + "），请补全计划日期或工期以完善关键路径分析");
            } else if (schedule.analysisStatus() == CriticalPathResult.AnalysisStatus.NO_ACTIVE_TASKS) {
                hints.add("当前项目暂无有效任务，请先创建并分配任务");
            }
        }

        // 1. 逾期 & 2. 临期（严格排除 DONE 与 CANCELLED）
        for (var t : tasks) {
            if (allowedTeams != null && !allowedTeams.contains(t.teamId())) continue;
            if (t.status() == TaskStatus.DONE || t.status() == TaskStatus.CANCELLED) continue;
            if (t.dueDate() == null) {
                hints.add("任务 T" + t.id() + "（" + t.name() + "）缺少截止日期，无法判定逾期/临期");
                continue;
            }
            if (today.isAfter(t.dueDate())) {
                long overdueDays = ChronoUnit.DAYS.between(t.dueDate(), today);
                Level level = overdueDays >= 7 ? Level.HIGH : (overdueDays >= 3 ? Level.MEDIUM : Level.LOW);
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("taskId", t.id());
                ev.put("taskName", t.name());
                ev.put("ownerName", t.ownerName());
                ev.put("status", t.status().name());
                ev.put("dueDate", t.dueDate().toString());
                ev.put("asOfDate", today.toString());
                ev.put("overdueDays", overdueDays);
                candidates.add(new Candidate(t.teamId(), Type.OVERDUE, level, "TASK:" + t.id(), t.id(),
                        List.of(t.id()),
                        "当前日期超过计划截止日且任务未完成、未取消",
                        ev,
                        "请核实任务进展，尽快提交成果审核或追加调整计划版本"));
            } else {
                long daysLeft = ChronoUnit.DAYS.between(today, t.dueDate());
                if (daysLeft <= rule.upcomingDays()) {
                    Level level = daysLeft <= 1 ? Level.HIGH : Level.MEDIUM;
                    String pendingStage = t.status() == TaskStatus.REVIEWING
                            ? "已提交成果，待审核人完成审核"
                            : "尚未完成交付与成果审核";
                    Map<String, Object> ev = new LinkedHashMap<>();
                    ev.put("taskId", t.id());
                    ev.put("taskName", t.name());
                    ev.put("ownerName", t.ownerName());
                    ev.put("status", t.status().name());
                    ev.put("dueDate", t.dueDate().toString());
                    ev.put("daysLeft", daysLeft);
                    ev.put("windowDays", rule.upcomingDays());
                    ev.put("pendingStage", pendingStage);
                    candidates.add(new Candidate(t.teamId(), Type.UPCOMING, level, "TASK:" + t.id(), t.id(),
                            List.of(t.id()),
                            "进入临期提醒窗口（剩余 ≤ " + rule.upcomingDays() + " 天）",
                            ev,
                            t.status() == TaskStatus.REVIEWING ? "请审核人尽快完成审核" : "请负责人加快推进并提前提交成果"));
                }
            }
        }

        // 3. 依赖阻塞（来自 R08/R09 统一阻塞分析，包含普通未完成和已取消前置阻塞）
        if (schedule != null && schedule.blockingItems() != null) {
            for (var b : schedule.blockingItems()) {
                var target = taskMap.get(b.taskId());
                if (target == null || target.status() == TaskStatus.DONE || target.status() == TaskStatus.CANCELLED) {
                    continue;
                }
                if (allowedTeams != null && !allowedTeams.contains(target.teamId())) {
                    continue;
                }
                Level level = (b.reasonType() == TaskDependency.BlockingReasonType.PRE_TASK_CANCELLED
                        || b.affectedDownstreamTaskIds().size() >= 2) ? Level.HIGH : Level.MEDIUM;
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("taskId", target.id());
                ev.put("taskName", target.name());
                ev.put("ownerName", target.ownerName());
                ev.put("reasonType", b.reasonType().name());
                ev.put("blockingPreTaskIds", b.blockingPreTaskIds());
                ev.put("preTaskOwners", b.preTaskOwners());
                ev.put("affectedDownstreamTaskIds", b.affectedDownstreamTaskIds());
                ev.put("reasonText", b.reasonText());
                String suggestion = b.reasonType() == TaskDependency.BlockingReasonType.PRE_TASK_CANCELLED
                        ? "请组长或教师在依赖维护中移除已取消的前置依赖，或授权恢复前置任务"
                        : "请协调前置任务负责人加快完成，避免拖延后续任务";
                candidates.add(new Candidate(target.teamId(), Type.DEP_BLOCKED, level, "TASK:" + target.id(),
                        target.id(), b.affectedDownstreamTaskIds(),
                        "存在未完成或已取消的必要前置任务",
                        ev, suggestion));
            }
        }

        // 4. 长期无有效更新（仅活动进行中任务，排除无效核对记录与空记录）
        List<Long> missingLogTasks = new ArrayList<>();
        for (var t : tasks) {
            if (allowedTeams != null && !allowedTeams.contains(t.teamId())) continue;
            if (t.status() != TaskStatus.IN_PROGRESS) continue;
            LocalDateTime validLogAt = latestValidLogs.get(t.id());
            boolean hasValidLog = validLogAt != null;
            if (!hasValidLog) missingLogTasks.add(t.id());
            LocalDateTime baselineAt = hasValidLog ? validLogAt : activeStartAt.get(t.id());
            if (baselineAt == null) continue;
            long silentDays = ChronoUnit.DAYS.between(baselineAt.toLocalDate(), today);
            if (silentDays >= rule.staleDays()) {
                Level level = silentDays >= rule.staleDays() * 2L ? Level.HIGH : Level.MEDIUM;
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("taskId", t.id());
                ev.put("taskName", t.name());
                ev.put("ownerName", t.ownerName());
                ev.put("hasValidWorkLog", hasValidLog);
                ev.put("lastEffectiveAt", TS.format(baselineAt));
                ev.put("silentDays", silentDays);
                ev.put("thresholdDays", rule.staleDays());
                candidates.add(new Candidate(t.teamId(), Type.STALE_UPDATE, level, "TASK:" + t.id(),
                        t.id(), List.of(t.id()),
                        "进行中任务距最近有效更新已达 " + rule.staleDays() + " 天以上",
                        ev,
                        "请负责人补充有效工作记录说明进展或阻塞，空记录与核对无效记录不计入有效更新"));
            }
        }
        if (!missingLogTasks.isEmpty()) {
            hints.add("进行中任务 " + String.join("、", missingLogTasks.stream().map(id -> "T" + id).toList())
                    + " 尚无有效工作记录，建议及时补充过程记录");
        }

        // 5. 参与失衡（按小组维度，关联同组多个任务；样本不足时提示补全而不误报）
        Map<Long, List<TaskDependency.TaskNode>> tasksByTeam = new LinkedHashMap<>();
        for (var t : tasks) {
            if (allowedTeams != null && !allowedTeams.contains(t.teamId())) continue;
            if (t.status() != TaskStatus.CANCELLED) {
                tasksByTeam.computeIfAbsent(t.teamId(), k -> new ArrayList<>()).add(t);
            }
        }
        for (var team : teams) {
            if (allowedTeams != null && !allowedTeams.contains(team.id())) continue;
            var activeMembers = team.members().stream()
                    .filter(Membership::active)
                    .sorted(Comparator.comparingLong(Membership::id))
                    .toList();
            var teamTasks = tasksByTeam.getOrDefault(team.id(), List.of());
            if (activeMembers.size() < 2 || teamTasks.size() < rule.minTasksForImbalance()) {
                hints.add("小组「" + team.name() + "」当前有效成员或任务数不足（至少需 2 名有效成员且 "
                        + rule.minTasksForImbalance() + " 项非取消任务），暂不判定参与失衡");
                continue;
            }
            Map<Long, String> memberNames = new LinkedHashMap<>();
            Map<Long, Integer> countByMember = new LinkedHashMap<>();
            Map<Long, BigDecimal> hoursByMember = new LinkedHashMap<>();
            Map<Long, List<Long>> taskIdsByMember = new LinkedHashMap<>();
            for (var m : activeMembers) {
                memberNames.put(m.id(), m.username());
                countByMember.put(m.id(), 0);
                hoursByMember.put(m.id(), BigDecimal.ZERO);
                taskIdsByMember.put(m.id(), new ArrayList<>());
            }
            BigDecimal totalHours = BigDecimal.ZERO;
            for (var t : teamTasks) {
                memberNames.putIfAbsent(t.ownerMemberId(), t.ownerName());
                countByMember.merge(t.ownerMemberId(), 1, Integer::sum);
                BigDecimal h = t.estHours() == null ? BigDecimal.ZERO : t.estHours();
                hoursByMember.merge(t.ownerMemberId(), h, BigDecimal::add);
                taskIdsByMember.computeIfAbsent(t.ownerMemberId(), k -> new ArrayList<>()).add(t.id());
                totalHours = totalHours.add(h);
            }
            int totalTasks = teamTasks.size();
            long topMember = -1;
            BigDecimal maxTaskShare = BigDecimal.ZERO;
            BigDecimal maxHourShare = BigDecimal.ZERO;
            BigDecimal peakRatio = BigDecimal.ZERO;
            for (var entry : countByMember.entrySet()) {
                long mid = entry.getKey();
                BigDecimal taskShare = BigDecimal.valueOf(entry.getValue())
                        .divide(BigDecimal.valueOf(totalTasks), 4, RoundingMode.HALF_UP);
                BigDecimal hourShare = totalHours.signum() > 0
                        ? hoursByMember.get(mid).divide(totalHours, 4, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO;
                BigDecimal maxOfTwo = taskShare.max(hourShare);
                if (maxOfTwo.compareTo(peakRatio) > 0) {
                    peakRatio = maxOfTwo;
                    topMember = mid;
                    maxTaskShare = taskShare;
                    maxHourShare = hourShare;
                }
            }
            if (topMember > 0 && peakRatio.compareTo(rule.imbalanceRatio()) >= 0) {
                Level level = peakRatio.compareTo(new BigDecimal("0.75")) >= 0 ? Level.HIGH : Level.MEDIUM;
                List<Map<String, Object>> distribution = new ArrayList<>();
                for (var entry : countByMember.entrySet()) {
                    long mid = entry.getKey();
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("memberId", mid);
                    row.put("username", memberNames.get(mid));
                    row.put("taskCount", entry.getValue());
                    row.put("estHours", hoursByMember.get(mid));
                    distribution.add(row);
                }
                List<Long> affected = taskIdsByMember.getOrDefault(topMember, List.of());
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("teamId", team.id());
                ev.put("teamName", team.name());
                ev.put("totalTasks", totalTasks);
                ev.put("totalEstHours", totalHours);
                ev.put("topMemberId", topMember);
                ev.put("topMemberName", memberNames.get(topMember));
                ev.put("maxTaskShare", maxTaskShare.setScale(2, RoundingMode.HALF_UP));
                ev.put("maxHourShare", maxHourShare.setScale(2, RoundingMode.HALF_UP));
                ev.put("thresholdRatio", rule.imbalanceRatio());
                ev.put("distribution", distribution);
                ev.put("note", "风险提示仅用于协作核实与分工平衡，不直接作为个人贡献或成绩结论");
                candidates.add(new Candidate(team.id(), Type.IMBALANCE, level, "TEAM:" + team.id(),
                        affected.isEmpty() ? null : affected.getFirst(), affected,
                        "单成员任务或工时占比达到或超过配置阈值（" + rule.imbalanceRatio() + "）",
                        ev,
                        "请组长与教师核实分工负荷，必要时调整部分任务分工"));
            }
        }

        return new Evaluation(candidates, hints);
    }

    public List<String> evaluateHints(RuleConfig rule, List<Team> teams, List<TaskDependency.TaskNode> tasks,
                                      CriticalPathResult schedule, Map<Long, LocalDateTime> latestValidLogs,
                                      Set<Long> allowedTeams) {
        if (allowedTeams == null) {
            return evaluate(rule, teams, tasks, schedule, latestValidLogs, Map.of(), LocalDateTime.now()).dataHints();
        }
        List<String> hints = new ArrayList<>();
        Set<Long> allowedTaskIds = new HashSet<>();
        List<TaskDependency.TaskNode> scopedTasks = new ArrayList<>();
        for (var t : tasks) {
            if (allowedTeams.contains(t.teamId())) {
                scopedTasks.add(t);
                allowedTaskIds.add(t.id());
            }
        }
        if (scopedTasks.stream().noneMatch(t -> t.status() != TaskStatus.CANCELLED)) {
            hints.add("当前所属小组暂无有效任务，请先创建并分配任务");
        } else if (schedule != null && schedule.analysisStatus() == CriticalPathResult.AnalysisStatus.MISSING_PLAN) {
            List<Long> scopedMissing = schedule.missingPlanTaskIds().stream()
                    .filter(allowedTaskIds::contains).toList();
            if (!scopedMissing.isEmpty()) {
                hints.add("存在缺失工期的任务（" + String.join("、",
                        scopedMissing.stream().map(id -> "T" + id).toList())
                        + "），请补全计划日期或工期以完善关键路径分析");
            }
        }
        List<Long> missingLogTasks = new ArrayList<>();
        for (var t : scopedTasks) {
            if (t.status() == TaskStatus.DONE || t.status() == TaskStatus.CANCELLED) continue;
            if (t.dueDate() == null) {
                hints.add("任务 T" + t.id() + "（" + t.name() + "）缺少截止日期，无法判定逾期/临期");
            }
            if (t.status() == TaskStatus.IN_PROGRESS && latestValidLogs.get(t.id()) == null) {
                missingLogTasks.add(t.id());
            }
        }
        if (!missingLogTasks.isEmpty()) {
            hints.add("进行中任务 " + String.join("、", missingLogTasks.stream().map(id -> "T" + id).toList())
                    + " 尚无有效工作记录，建议及时补充过程记录");
        }
        Map<Long, List<TaskDependency.TaskNode>> tasksByTeam = new LinkedHashMap<>();
        for (var t : scopedTasks) {
            if (t.status() != TaskStatus.CANCELLED) {
                tasksByTeam.computeIfAbsent(t.teamId(), k -> new ArrayList<>()).add(t);
            }
        }
        for (var team : teams) {
            if (!allowedTeams.contains(team.id())) continue;
            long activeCount = team.members().stream().filter(Membership::active).count();
            int teamTaskCount = tasksByTeam.getOrDefault(team.id(), List.of()).size();
            if (activeCount < 2 || teamTaskCount < rule.minTasksForImbalance()) {
                hints.add("小组「" + team.name() + "」当前有效成员或任务数不足（至少需 2 名有效成员且 "
                        + rule.minTasksForImbalance() + " 项非取消任务），暂不判定参与失衡");
            }
        }
        return hints;
    }
}
