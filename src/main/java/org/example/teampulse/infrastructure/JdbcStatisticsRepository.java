package org.example.teampulse.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.teampulse.domain.Dashboard;
import org.example.teampulse.domain.TaskStatus;
import org.example.teampulse.repository.StatisticsRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class JdbcStatisticsRepository implements StatisticsRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;

    JdbcStatisticsRepository(CollaborationJdbc db) {
        this.db = db;
        this.jdbc = db.jdbc;
    }

    @Override
    public Optional<Dashboard.Snapshot> findSnapshot(long projectId, String scopeKey,
                                                     long depVersion, long planVersionId, long scheduleStateVersion) {
        return jdbc.query("""
                SELECT * FROM statistics_snapshot
                WHERE project_id=? AND scope_key=? AND dep_version=? AND plan_version_id=? AND schedule_state_version=?
                """, (rs, i) -> {
            Map<String, Long> counts = new LinkedHashMap<>();
            counts.put("NOT_STARTED", rs.getLong("not_started_count"));
            counts.put("IN_PROGRESS", rs.getLong("in_progress_count"));
            counts.put("REVIEWING", rs.getLong("reviewing_count"));
            counts.put("DONE", rs.getLong("done_count"));
            counts.put("PAUSED", rs.getLong("paused_count"));
            counts.put("CANCELLED", rs.getLong("cancelled_count"));
            return new Dashboard.Snapshot(rs.getLong("id"), rs.getLong("project_id"),
                    rs.getString("scope_key"), rs.getObject("team_id", Long.class),
                    rs.getLong("dep_version"), rs.getLong("plan_version_id"), rs.getLong("schedule_state_version"),
                    counts, rs.getInt("active_total"), rs.getBigDecimal("completion_rate"),
                    rs.getObject("computed_at", LocalDateTime.class));
        }, projectId, scopeKey, depVersion, planVersionId, scheduleStateVersion).stream().findFirst();
    }

    @Override
    public long upsertSnapshot(long projectId, String scopeKey, Long teamId,
                               long depVersion, long planVersionId, long scheduleStateVersion,
                               Map<String, Long> counts, int activeTotal, BigDecimal completionRate,
                               LocalDateTime at) {
        long existing = jdbc.queryForObject("""
                SELECT COUNT(*) FROM statistics_snapshot
                WHERE project_id=? AND scope_key=? AND dep_version=? AND plan_version_id=? AND schedule_state_version=?
                """, Long.class, projectId, scopeKey, depVersion, planVersionId, scheduleStateVersion);
        if (existing > 0) {
            jdbc.update("""
                    UPDATE statistics_snapshot SET not_started_count=?, in_progress_count=?, reviewing_count=?,
                        done_count=?, paused_count=?, cancelled_count=?, active_total=?, completion_rate=?, computed_at=?
                    WHERE project_id=? AND scope_key=? AND dep_version=? AND plan_version_id=? AND schedule_state_version=?
                    """, n(counts, "NOT_STARTED"), n(counts, "IN_PROGRESS"), n(counts, "REVIEWING"),
                    n(counts, "DONE"), n(counts, "PAUSED"), n(counts, "CANCELLED"), activeTotal,
                    completionRate, at, projectId, scopeKey, depVersion, planVersionId, scheduleStateVersion);
            return jdbc.queryForObject("""
                    SELECT id FROM statistics_snapshot
                    WHERE project_id=? AND scope_key=? AND dep_version=? AND plan_version_id=? AND schedule_state_version=?
                    """, Long.class, projectId, scopeKey, depVersion, planVersionId, scheduleStateVersion);
        }
        return db.insert("""
                INSERT INTO statistics_snapshot(project_id,scope_key,team_id,dep_version,plan_version_id,
                    schedule_state_version,not_started_count,in_progress_count,reviewing_count,done_count,
                    paused_count,cancelled_count,active_total,completion_rate,computed_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, projectId, scopeKey, teamId, depVersion, planVersionId, scheduleStateVersion,
                n(counts, "NOT_STARTED"), n(counts, "IN_PROGRESS"), n(counts, "REVIEWING"),
                n(counts, "DONE"), n(counts, "PAUSED"), n(counts, "CANCELLED"), activeTotal,
                completionRate, at);
    }

    private static long n(Map<String, Long> counts, String status) {
        Long v = counts.get(status);
        return v == null ? 0L : v;
    }

    @Override
    public Map<String, Long> countByStatus(long projectId, Long teamId, boolean crossTeam) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (TaskStatus s : TaskStatus.values()) counts.put(s.name(), 0L);
        StringBuilder sql = new StringBuilder("SELECT status, COUNT(*) AS c FROM task WHERE project_id=?");
        List<Object> params = new ArrayList<>();
        params.add(projectId);
        if (teamId != null) { sql.append(" AND team_id=?"); params.add(teamId); }
        else if (!crossTeam) {
            // 非跨组：仅统计调用者可见小组，由服务层传入 teamId；此处 teamId==null 表示教师/全项目
        }
        sql.append(" GROUP BY status");
        jdbc.query(sql.toString(), new org.springframework.jdbc.core.RowCallbackHandler() {
            @Override
            public void processRow(java.sql.ResultSet rs) throws java.sql.SQLException {
                counts.put(rs.getString("status"), rs.getLong("c"));
            }
        }, params.toArray());
        return counts;
    }

    @Override
    public List<Dashboard.DetailItem> detail(long projectId, Long teamId, boolean crossTeam,
                                             TaskStatus status, long offset, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT t.id, t.name, t.status, t.owner_id, u.username AS owner_name, t.team_id,
                       tm.name AS team_name, t.due_date, t.planned_days
                FROM task t
                JOIN membership m ON m.team_id=t.team_id AND m.id=t.owner_id
                JOIN user_account u ON u.id=m.account_id
                JOIN team tm ON tm.id=t.team_id
                WHERE t.project_id=?
                """);
        List<Object> params = new ArrayList<>();
        params.add(projectId);
        if (teamId != null) { sql.append(" AND t.team_id=?"); params.add(teamId); }
        if (status != null) { sql.append(" AND t.status=?"); params.add(status.name()); }
        sql.append(" ORDER BY t.due_date, t.id LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return jdbc.query(sql.toString(), (rs, i) -> new Dashboard.DetailItem(
                rs.getLong("id"), rs.getString("name"), TaskStatus.valueOf(rs.getString("status")),
                rs.getLong("owner_id"), rs.getString("owner_name"), rs.getLong("team_id"),
                rs.getString("team_name"), rs.getObject("due_date", java.time.LocalDate.class),
                rs.getObject("planned_days", Integer.class)), params.toArray());
    }

    @Override
    public long countDetail(long projectId, Long teamId, boolean crossTeam, TaskStatus status) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM task WHERE project_id=?");
        List<Object> params = new ArrayList<>();
        params.add(projectId);
        if (teamId != null) { sql.append(" AND team_id=?"); params.add(teamId); }
        if (status != null) { sql.append(" AND status=?"); params.add(status.name()); }
        return jdbc.queryForObject(sql.toString(), Long.class, params.toArray());
    }

    @Override
    public List<Dashboard.AttentionItem> attention(long projectId, Long teamId, boolean crossTeam,
                                                   String kind, LocalDateTime at) {
        StringBuilder sql = new StringBuilder("""
                SELECT t.id, t.name, t.status, t.owner_id, u.username AS owner_name, t.team_id,
                       tm.name AS team_name, t.due_date
                FROM task t
                JOIN membership m ON m.team_id=t.team_id AND m.id=t.owner_id
                JOIN user_account u ON u.id=m.account_id
                JOIN team tm ON tm.id=t.team_id
                WHERE t.project_id=?
                """);
        List<Object> params = new ArrayList<>();
        params.add(projectId);
        if (teamId != null) { sql.append(" AND t.team_id=?"); params.add(teamId); }
        switch (kind) {
            case "OVERDUE" -> {
                sql.append(" AND t.status NOT IN ('DONE','CANCELLED') AND t.due_date < ?");
                params.add(java.sql.Date.valueOf(at.toLocalDate()));
            }
            case "BLOCKED" -> sql.append("""
                     AND t.status NOT IN ('DONE','CANCELLED')
                     AND EXISTS (SELECT 1 FROM task_dependency d JOIN task p ON p.id=d.pre_task_id
                                 WHERE d.project_id=t.project_id AND d.task_id=t.id
                                   AND p.status NOT IN ('DONE','CANCELLED'))
                    """);
            case "PAUSED" -> sql.append(" AND t.status='PAUSED'");
            default -> throw new IllegalArgumentException("未知看板定位类别：" + kind);
        }
        sql.append(" ORDER BY t.due_date, t.id");
        return jdbc.query(sql.toString(), (rs, i) -> new Dashboard.AttentionItem(
                rs.getLong("id"), rs.getString("name"), TaskStatus.valueOf(rs.getString("status")),
                rs.getLong("owner_id"), rs.getString("owner_name"), rs.getLong("team_id"),
                rs.getString("team_name"), rs.getObject("due_date", java.time.LocalDate.class),
                kind, reasonOf(kind)), params.toArray());
    }

    private static String reasonOf(String kind) {
        return switch (kind) {
            case "OVERDUE" -> "已逾期且未完成";
            case "BLOCKED" -> "前置任务尚未完成";
            case "PAUSED" -> "任务已暂停";
            default -> "";
        };
    }
}
