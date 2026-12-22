package org.example.teampulse.infrastructure;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.teampulse.domain.RiskEvent;
import org.example.teampulse.domain.TaskStatus;
import org.example.teampulse.repository.ReportSnapshotRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 报告专用历史取数：任务状态、分工、期间状态变化和风险证据都按报告时点重建，不读取当前看板缓存。 */
@Repository
class JdbcReportSnapshotRepository implements ReportSnapshotRepository {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;

    JdbcReportSnapshotRepository(CollaborationJdbc db, JsonMapper mapper) {
        this.jdbc = db.jdbc;
        this.mapper = mapper;
    }

    private record TaskRow(long id, long teamId, String teamName, String name, String currentStatus,
                           long currentOwnerId, String currentOwnerName, LocalDate dueDate,
                           Integer plannedDays, LocalDateTime createdAt) {}

    private record StatusAt(String status, LocalDateTime changedAt) {}
    private record OwnerAt(long memberId, String username) {}

    @Override
    public Map<String, Object> progress(long projectId, Long teamId, LocalDateTime periodStart,
                                        LocalDateTime periodEnd) {
        StringBuilder sql = new StringBuilder("""
                SELECT t.id,t.team_id,tm.name AS team_name,t.name,t.status,t.owner_id,
                       ou.username AS current_owner_name,t.due_date,t.planned_days,t.created_at
                FROM task t
                JOIN team tm ON tm.id=t.team_id
                LEFT JOIN membership om ON om.id=t.owner_id
                LEFT JOIN user_account ou ON ou.id=om.account_id
                WHERE t.project_id=? AND t.created_at<=?
                """);
        List<Object> args = new ArrayList<>();
        args.add(projectId);
        args.add(periodEnd);
        if (teamId != null) {
            sql.append(" AND t.team_id=?");
            args.add(teamId);
        }
        sql.append(" ORDER BY t.id");
        List<TaskRow> rows = jdbc.query(sql.toString(), (rs, i) -> new TaskRow(rs.getLong("id"),
                rs.getLong("team_id"), rs.getString("team_name"), rs.getString("name"),
                rs.getString("status"), rs.getLong("owner_id"), rs.getString("current_owner_name"),
                rs.getObject("due_date", LocalDate.class), rs.getObject("planned_days", Integer.class),
                rs.getObject("created_at", LocalDateTime.class)), args.toArray());

        Map<String, Long> counts = new LinkedHashMap<>();
        for (TaskStatus s : TaskStatus.values()) counts.put(s.name(), 0L);
        List<Map<String, Object>> taskItems = new ArrayList<>();
        boolean statusFallback = false;
        boolean ownerFallback = false;
        for (TaskRow row : rows) {
            StatusAt status = statusAt(row.id, periodEnd);
            String statusAsOf = status == null ? row.currentStatus() : status.status();
            if (status == null) statusFallback = true;
            counts.merge(statusAsOf, 1L, Long::sum);

            OwnerAt owner = ownerAt(row.id, periodEnd);
            if (owner == null) {
                ownerFallback = true;
                owner = new OwnerAt(row.currentOwnerId(), row.currentOwnerName());
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("taskId", row.id());
            item.put("teamId", row.teamId());
            item.put("teamName", row.teamName());
            item.put("name", row.name());
            item.put("status", statusAsOf);
            item.put("statusChangedAt", status == null ? null : status.changedAt());
            item.put("ownerMemberId", owner.memberId());
            item.put("ownerName", owner.username());
            item.put("dueDate", row.dueDate());
            item.put("plannedDays", row.plannedDays());
            item.put("createdAt", row.createdAt());
            taskItems.add(item);
        }
        int activeTotal = 0;
        long doneCount = 0;
        long cancelledCount = 0;
        for (TaskStatus s : TaskStatus.values()) {
            long n = counts.getOrDefault(s.name(), 0L);
            if (s == TaskStatus.CANCELLED) cancelledCount += n;
            else activeTotal += (int) n;
            if (s == TaskStatus.DONE) doneCount += n;
        }
        BigDecimal completionRate = activeTotal == 0 ? null
                : BigDecimal.valueOf(doneCount).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(activeTotal), 2, RoundingMode.HALF_UP);

        Map<String, Object> stock = new LinkedHashMap<>();
        stock.put("counts", counts);
        stock.put("activeTotal", activeTotal);
        stock.put("doneCount", doneCount);
        stock.put("cancelledCount", cancelledCount);
        stock.put("completionRate", completionRate);
        stock.put("tasks", taskItems);

        // 周内发生量：新建任务和状态流转，均限定在报告期间内。
        long created = 0;
        Map<String, Long> byTarget = new LinkedHashMap<>();
        for (TaskStatus s : TaskStatus.values()) byTarget.put(s.name(), 0L);
        if (teamId == null) {
            created = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM task WHERE project_id=? AND created_at>=? AND created_at<=?
                    """, Long.class, projectId, periodStart, periodEnd);
            jdbc.query("""
                    SELECT h.to_status,COUNT(*) AS c FROM task_status_history h
                    JOIN task t ON t.id=h.task_id
                    WHERE t.project_id=? AND h.changed_at>=? AND h.changed_at<=?
                    GROUP BY h.to_status
                    """, rs -> { byTarget.put(rs.getString("to_status"), rs.getLong("c")); },
                    projectId, periodStart, periodEnd);
        } else {
            created = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM task WHERE project_id=? AND team_id=? AND created_at>=? AND created_at<=?
                    """, Long.class, projectId, teamId, periodStart, periodEnd);
            jdbc.query("""
                    SELECT h.to_status,COUNT(*) AS c FROM task_status_history h
                    JOIN task t ON t.id=h.task_id
                    WHERE t.project_id=? AND t.team_id=? AND h.changed_at>=? AND h.changed_at<=?
                    GROUP BY h.to_status
                    """, rs -> { byTarget.put(rs.getString("to_status"), rs.getLong("c")); },
                    projectId, teamId, periodStart, periodEnd);
        }
        long transitions = byTarget.values().stream().mapToLong(Long::longValue).sum();
        Map<String, Object> activity = new LinkedHashMap<>();
        activity.put("createdTasks", created);
        activity.put("statusChangesTotal", transitions);
        activity.put("byTargetStatus", byTarget);

        Map<String, Object> basis = new LinkedHashMap<>();
        basis.put("timezone", "Asia/Shanghai");
        basis.put("periodStart", periodStart);
        basis.put("periodEnd", periodEnd);
        basis.put("stockAsOf", periodEnd);
        basis.put("stockDefinition", "截至 periodEnd 的任务状态存量，排除 periodEnd 之后创建的任务");
        basis.put("activityDefinition", "periodStart 至 periodEnd 内新建任务与状态流转发生量");
        basis.put("taskStatusSource", "task_status_history 截止 periodEnd 的最后一次状态");

        List<String> hints = new ArrayList<>();
        if (rows.isEmpty()) hints.add("统计截止时暂无任务");
        if (statusFallback) hints.add("部分任务缺少统计截止前的状态历史，已按当前状态回退");
        if (ownerFallback) hints.add("部分任务缺少统计截止时的分工历史，已按当前负责人回退");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("basis", basis);
        out.put("stock", stock);
        out.put("activity", activity);
        out.put("dataHints", hints);
        return out;
    }

    private StatusAt statusAt(long taskId, LocalDateTime asOf) {
        return jdbc.query("""
                SELECT to_status,changed_at FROM task_status_history
                WHERE task_id=? AND changed_at<=?
                ORDER BY changed_at DESC,row_version DESC LIMIT 1
                """, (rs, i) -> new StatusAt(rs.getString("to_status"),
                rs.getObject("changed_at", LocalDateTime.class)), taskId, asOf).stream().findFirst().orElse(null);
    }

    private OwnerAt ownerAt(long taskId, LocalDateTime asOf) {
        return jdbc.query("""
                SELECT a.member_id,u.username FROM task_assignment a
                JOIN membership m ON m.id=a.member_id
                JOIN user_account u ON u.id=m.account_id
                WHERE a.task_id=? AND a.effective_at<=?
                ORDER BY a.revision DESC,a.is_main DESC,a.member_id LIMIT 1
                """, (rs, i) -> new OwnerAt(rs.getLong("member_id"), rs.getString("username")),
                taskId, asOf).stream().findFirst().orElse(null);
    }

    private record RiskRow(long id, long teamId, String riskType, String currentLevel, String currentStatus,
                           Long primaryTaskId, String currentAffectedJson, String currentEvidenceJson,
                           String triggerRule, String suggestion, LocalDateTime detectedAt,
                           LocalDateTime updatedAt, LocalDateTime resolvedAt) {}

    @Override
    public Map<String, Object> risks(long projectId, Long teamId, LocalDateTime asOf) {
        StringBuilder sql = new StringBuilder("""
                SELECT id,team_id,risk_type,level,status,primary_task_id,affected_tasks_json,
                       evidence_json,trigger_rule,suggestion,detected_at,updated_at,resolved_at
                FROM risk_event WHERE project_id=? AND detected_at<=?
                """);
        List<Object> args = new ArrayList<>();
        args.add(projectId);
        args.add(asOf);
        if (teamId != null) {
            sql.append(" AND team_id=?");
            args.add(teamId);
        }
        sql.append(" ORDER BY id");
        List<RiskRow> rows = jdbc.query(sql.toString(), (rs, i) -> new RiskRow(rs.getLong("id"),
                rs.getLong("team_id"), rs.getString("risk_type"), rs.getString("level"),
                rs.getString("status"), rs.getObject("primary_task_id", Long.class),
                rs.getString("affected_tasks_json"), rs.getString("evidence_json"),
                rs.getString("trigger_rule"), rs.getString("suggestion"),
                rs.getObject("detected_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class),
                rs.getObject("resolved_at", LocalDateTime.class)), args.toArray());

        Map<String, Long> byType = new LinkedHashMap<>();
        for (RiskEvent.Type type : RiskEvent.Type.values()) byType.put(type.name(), 0L);
        Map<String, Long> byLevel = new LinkedHashMap<>();
        for (RiskEvent.Level level : RiskEvent.Level.values()) byLevel.put(level.name(), 0L);
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (RiskEvent.Status status : RiskEvent.Status.values()) byStatus.put(status.name(), 0L);
        List<Map<String, Object>> items = new ArrayList<>();
        for (RiskRow row : rows) {
            Map<String, Object> history = jdbc.query("""
                    SELECT level,evidence_json,affected_tasks_json,recorded_at FROM risk_event_history
                    WHERE risk_event_id=? AND recorded_at<=?
                    ORDER BY recorded_at DESC,id DESC LIMIT 1
                    """, (rs, i) -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("level", rs.getString("level"));
                m.put("evidenceJson", rs.getString("evidence_json"));
                m.put("affectedJson", rs.getString("affected_tasks_json"));
                m.put("recordedAt", rs.getObject("recorded_at", LocalDateTime.class));
                return m;
            }, row.id(), asOf).stream().findFirst().orElse(null);
            String lastHandling = jdbc.query("""
                    SELECT status_after FROM risk_handling_record
                    WHERE risk_event_id=? AND handled_at<=?
                    ORDER BY handled_at DESC,id DESC LIMIT 1
                    """, (rs, i) -> rs.getString("status_after"), row.id(), asOf).stream().findFirst().orElse(null);

            String statusAsOf;
            if (row.updatedAt() != null && !row.updatedAt().isAfter(asOf)) {
                statusAsOf = row.currentStatus();
            } else if (row.resolvedAt() != null && !row.resolvedAt().isAfter(asOf)) {
                statusAsOf = RiskEvent.Status.RESOLVED.name();
            } else if (lastHandling != null) {
                statusAsOf = lastHandling;
            } else {
                statusAsOf = RiskEvent.Status.OPEN.name();
            }
            String level = history == null ? row.currentLevel() : String.valueOf(history.get("level"));
            String evidenceJson = history == null ? row.currentEvidenceJson() : String.valueOf(history.get("evidenceJson"));
            String affectedJson = history == null ? row.currentAffectedJson() : String.valueOf(history.get("affectedJson"));
            Map<String, Object> evidence = parseMap(evidenceJson);
            List<Long> affected = parseLongs(affectedJson);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("eventId", row.id());
            item.put("teamId", row.teamId());
            item.put("riskType", row.riskType());
            item.put("level", level);
            item.put("status", statusAsOf);
            item.put("primaryTaskId", row.primaryTaskId());
            item.put("affectedTaskIds", affected);
            item.put("triggerRule", row.triggerRule());
            item.put("suggestion", row.suggestion());
            item.put("detectedAt", row.detectedAt());
            item.put("evidenceRecordedAt", history == null ? row.updatedAt() : history.get("recordedAt"));
            item.put("evidence", evidence);
            items.add(item);
            byType.merge(row.riskType(), 1L, Long::sum);
            byLevel.merge(level, 1L, Long::sum);
            byStatus.merge(statusAsOf, 1L, Long::sum);
        }

        List<String> hints = new ArrayList<>();
        if (rows.isEmpty()) hints.add("统计截止时暂无已登记风险事件");
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> basis = new LinkedHashMap<>();
        basis.put("asOf", asOf);
        basis.put("timezone", "Asia/Shanghai");
        basis.put("riskSource", "risk_event 仅取 detected_at<=asOf；证据取 risk_event_history 截止 asOf 的最近快照");
        basis.put("statusSource", "当前事件 updated_at<=asOf 用当前状态；否则用处置记录或 resolved_at 回退");
        out.put("basis", basis);
        out.put("byType", byType);
        out.put("byLevel", byLevel);
        out.put("byStatus", byStatus);
        out.put("events", items);
        out.put("dataHints", hints);
        return out;
    }

    private Map<String, Object> parseMap(String json) {
        if (json == null || json.isBlank()) return Map.of();
        return mapper.readValue(json, new TypeReference<Map<String, Object>>() {});
    }

    private List<Long> parseLongs(String json) {
        if (json == null || json.isBlank()) return List.of();
        return mapper.readValue(json, new TypeReference<List<Long>>() {});
    }
}
