package org.example.teampulse.infrastructure;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import org.example.teampulse.domain.CriticalPathResult;
import org.example.teampulse.domain.SchedulePlan;
import org.example.teampulse.domain.TaskDependency;
import org.example.teampulse.repository.ScheduleRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class JdbcScheduleRepository implements ScheduleRepository {
    private static final String TIMEZONE = "Asia/Shanghai";

    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;

    JdbcScheduleRepository(CollaborationJdbc db, JsonMapper mapper) {
        this.db = db;
        this.jdbc = db.jdbc;
        this.mapper = mapper;
    }

    @Override
    public VersionTriple versionTriple(long projectId) {
        return jdbc.queryForObject("""
                SELECT dep_version, COALESCE(current_plan_version_id, 0), schedule_state_version
                FROM project WHERE id=?
                """, (rs, i) -> new VersionTriple(rs.getLong(1), rs.getLong(2), rs.getLong(3)), projectId);
    }

    @Override
    public List<SchedulePlan.Version> listVersions(long projectId) {
        var headers = jdbc.query("""
                SELECT v.id, v.project_id, v.version_no, v.calendar_mode,
                       COALESCE(n.change_reason, '') AS change_reason,
                       v.created_by, u.username AS creator_name, v.effective_at
                FROM schedule_plan_version v
                JOIN user_account u ON u.id = v.created_by
                LEFT JOIN schedule_plan_change_note n ON n.plan_version_id = v.id
                WHERE v.project_id=?
                ORDER BY v.version_no DESC
                """, (rs, i) -> new SchedulePlan.Version(
                rs.getLong("id"), rs.getLong("project_id"), rs.getLong("version_no"),
                rs.getString("calendar_mode"), rs.getString("change_reason"),
                rs.getLong("created_by"), rs.getString("creator_name"),
                rs.getObject("effective_at", LocalDateTime.class), List.of()), projectId);
        return headers.stream().map(this::withItems).toList();
    }

    @Override
    public Optional<SchedulePlan.Version> findVersion(long projectId, long versionId) {
        return jdbc.query("""
                SELECT v.id, v.project_id, v.version_no, v.calendar_mode,
                       COALESCE(n.change_reason, '') AS change_reason,
                       v.created_by, u.username AS creator_name, v.effective_at
                FROM schedule_plan_version v
                JOIN user_account u ON u.id = v.created_by
                LEFT JOIN schedule_plan_change_note n ON n.plan_version_id = v.id
                WHERE v.project_id=? AND v.id=?
                """, (rs, i) -> new SchedulePlan.Version(
                rs.getLong("id"), rs.getLong("project_id"), rs.getLong("version_no"),
                rs.getString("calendar_mode"), rs.getString("change_reason"),
                rs.getLong("created_by"), rs.getString("creator_name"),
                rs.getObject("effective_at", LocalDateTime.class), List.of()), projectId, versionId)
                .stream().findFirst().map(this::withItems);
    }

    private SchedulePlan.Version withItems(SchedulePlan.Version header) {
        var items = jdbc.query("""
                SELECT i.id, i.plan_version_id, i.project_id, i.task_id, t.name AS task_name,
                       i.planned_start_date, i.planned_due_date, i.planned_days, i.est_hours_snapshot
                FROM schedule_plan_item i
                JOIN task t ON t.id = i.task_id
                WHERE i.plan_version_id=?
                ORDER BY i.task_id
                """, (rs, i) -> new SchedulePlan.Item(
                rs.getLong("id"), rs.getLong("plan_version_id"), rs.getLong("project_id"),
                rs.getLong("task_id"), rs.getString("task_name"),
                rs.getObject("planned_start_date", LocalDate.class),
                rs.getObject("planned_due_date", LocalDate.class),
                rs.getObject("planned_days", Integer.class),
                rs.getBigDecimal("est_hours_snapshot")), header.id());
        return new SchedulePlan.Version(header.id(), header.projectId(), header.versionNo(),
                header.calendarMode(), header.changeReason(), header.createdBy(),
                header.createdByName(), header.effectiveAt(), items);
    }

    @Override
    public long appendPlanVersion(long projectId, long actorId, String reason, LocalDateTime at) {
        long next = jdbc.queryForObject("""
                SELECT COALESCE(MAX(version_no),0)+1 FROM schedule_plan_version WHERE project_id=?
                """, Long.class, projectId);
        long planId = db.insert("""
                INSERT INTO schedule_plan_version(project_id,version_no,calendar_mode,effective_at,created_by)
                VALUES (?,?,'WEEKDAY_MON_FRI',?,?)
                """, projectId, next, at, actorId);
        if (reason != null && !reason.isBlank()) {
            jdbc.update("INSERT INTO schedule_plan_change_note(plan_version_id, change_reason) VALUES (?,?)",
                    planId, reason);
        }
        jdbc.update("""
                INSERT INTO schedule_plan_item(plan_version_id,project_id,task_id,
                    planned_start_date,planned_due_date,planned_days,est_hours_snapshot)
                SELECT ?,project_id,id,start_date,due_date,planned_days,est_hours
                FROM task WHERE project_id=? AND status<>'CANCELLED'
                """, planId, projectId);
        jdbc.update("UPDATE project SET current_plan_version_id=? WHERE id=?", planId, projectId);
        expireSnapshots(projectId);
        return planId;
    }

    @Override
    public boolean updateTaskPlanDates(long taskId, long projectId, LocalDate startDate,
                                       LocalDate dueDate, Integer plannedDays) {
        return jdbc.update("""
                UPDATE task SET start_date=?, due_date=?, planned_days=?, row_version=row_version+1
                WHERE id=? AND project_id=? AND status<>'CANCELLED'
                """, startDate, dueDate, plannedDays, taskId, projectId) == 1;
    }

    @Override
    public Optional<SchedulePlan.ResolvedBaseline> resolveLatestAtOrBefore(long projectId, long taskId,
                                                                           LocalDateTime queryAt) {
        return jdbc.query("""
                SELECT v.id AS plan_version_id, v.version_no, v.effective_at, v.calendar_mode,
                       i.planned_start_date, i.planned_due_date, i.planned_days
                FROM schedule_plan_item i
                JOIN schedule_plan_version v ON v.id = i.plan_version_id
                WHERE i.project_id=? AND i.task_id=? AND v.effective_at <= ?
                ORDER BY v.effective_at DESC, v.version_no DESC
                LIMIT 1
                """, (rs, i) -> toBaseline(projectId, taskId, rs), projectId, taskId, queryAt)
                .stream().findFirst();
    }

    @Override
    public Optional<SchedulePlan.ResolvedBaseline> resolveFirstWithin(long projectId, long taskId,
                                                                      LocalDateTime windowEndAt) {
        return jdbc.query("""
                SELECT v.id AS plan_version_id, v.version_no, v.effective_at, v.calendar_mode,
                       i.planned_start_date, i.planned_due_date, i.planned_days
                FROM schedule_plan_item i
                JOIN schedule_plan_version v ON v.id = i.plan_version_id
                WHERE i.project_id=? AND i.task_id=? AND v.effective_at <= ?
                ORDER BY v.effective_at ASC, v.version_no ASC
                LIMIT 1
                """, (rs, i) -> toBaseline(projectId, taskId, rs), projectId, taskId, windowEndAt)
                .stream().findFirst();
    }

    private SchedulePlan.ResolvedBaseline toBaseline(long projectId, long taskId, java.sql.ResultSet rs)
            throws java.sql.SQLException {
        LocalDate due = rs.getObject("planned_due_date", LocalDate.class);
        if (due == null) {
            return new SchedulePlan.ResolvedBaseline(projectId, taskId, null, null, null, null, null,
                    null, rs.getString("calendar_mode"), TIMEZONE, SchedulePlan.BaselineStatus.MISSING);
        }
        return new SchedulePlan.ResolvedBaseline(projectId, taskId,
                rs.getLong("plan_version_id"), rs.getLong("version_no"),
                rs.getObject("effective_at", LocalDateTime.class),
                rs.getObject("planned_start_date", LocalDate.class), due,
                rs.getObject("planned_days", Integer.class),
                rs.getString("calendar_mode"), TIMEZONE, SchedulePlan.BaselineStatus.FOUND);
    }

    @Override
    public Optional<CriticalPathResult> findSnapshot(long projectId, VersionTriple triple) {
        return jdbc.query("""
                SELECT * FROM critical_path_snapshot
                WHERE project_id=? AND dep_version=? AND plan_version_id=? AND schedule_state_version=?
                """, (rs, i) -> mapSnapshot(rs), projectId, triple.depVersion(),
                triple.planVersionId(), triple.scheduleStateVersion()).stream().findFirst();
    }

    @Override
    public Optional<CriticalPathResult> findSnapshotById(long projectId, long snapshotId) {
        return jdbc.query("SELECT * FROM critical_path_snapshot WHERE project_id=? AND id=?",
                (rs, i) -> mapSnapshot(rs), projectId, snapshotId).stream().findFirst();
    }

    @Override
    public long saveSnapshot(CriticalPathResult r) {
        String topo = writeJson(r.topoOrder());
        String paths = writeJson(r.criticalPaths());
        String metrics = writeJson(r.nodeMetrics());
        String paused = writeJson(r.pausedTaskIds());
        String pausedCrit = writeJson(r.pausedOnCritical());
        String blocking = writeJson(r.blockingItems());
        String missing = writeJson(r.missingPlanTaskIds());

        expireSnapshots(r.projectId());

        var existingId = jdbc.query("""
                SELECT id FROM critical_path_snapshot
                WHERE project_id=? AND dep_version=? AND plan_version_id=? AND schedule_state_version=?
                """, (rs, i) -> rs.getLong(1), r.projectId(), r.depVersion(),
                r.planVersionId(), r.scheduleStateVersion()).stream().findFirst();

        if (existingId.isPresent()) {
            jdbc.update("""
                    UPDATE critical_path_snapshot
                    SET snapshot_status=?, calc_status=?, total_days=?, topo_order_json=?,
                        critical_paths_json=?, node_metrics_json=?, paused_task_ids_json=?,
                        paused_on_critical_json=?, cancelled_blocking_json=?, missing_task_ids_json=?,
                        computed_at=?
                    WHERE id=?
                    """, r.snapshotStatus().name(), r.analysisStatus().name(), r.totalDays(), topo,
                    paths, metrics, paused, pausedCrit, blocking, missing, r.computedAt(), existingId.get());
            return existingId.get();
        }
        return db.insert("""
                INSERT INTO critical_path_snapshot(
                    project_id, dep_version, plan_version_id, schedule_state_version,
                    snapshot_status, calc_status, total_days, topo_order_json,
                    critical_paths_json, node_metrics_json, paused_task_ids_json,
                    paused_on_critical_json, cancelled_blocking_json, missing_task_ids_json, computed_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, r.projectId(), r.depVersion(), r.planVersionId(), r.scheduleStateVersion(),
                r.snapshotStatus().name(), r.analysisStatus().name(), r.totalDays(), topo,
                paths, metrics, paused, pausedCrit, blocking, missing, r.computedAt());
    }

    @Override
    public void expireSnapshots(long projectId) {
        jdbc.update("""
                UPDATE critical_path_snapshot SET snapshot_status='EXPIRED'
                WHERE project_id=? AND snapshot_status='VALID'
                """, projectId);
    }

    private CriticalPathResult mapSnapshot(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new CriticalPathResult(
                rs.getLong("id"), rs.getLong("project_id"),
                rs.getLong("dep_version"), rs.getLong("plan_version_id"),
                rs.getLong("schedule_state_version"),
                CriticalPathResult.SnapshotStatus.valueOf(rs.getString("snapshot_status")),
                CriticalPathResult.AnalysisStatus.valueOf(rs.getString("calc_status")),
                rs.getObject("total_days", Integer.class),
                readJson(rs.getString("topo_order_json"), new TypeReference<List<Long>>() {}),
                readJson(rs.getString("critical_paths_json"), new TypeReference<List<List<Long>>>() {}),
                readJson(rs.getString("node_metrics_json"), new TypeReference<Map<Long, CriticalPathResult.NodeMetric>>() {}),
                readJson(rs.getString("paused_task_ids_json"), new TypeReference<List<Long>>() {}),
                readJson(rs.getString("paused_on_critical_json"), new TypeReference<List<Long>>() {}),
                readJson(rs.getString("missing_task_ids_json"), new TypeReference<List<Long>>() {}),
                readJson(rs.getString("cancelled_blocking_json"), new TypeReference<List<TaskDependency.BlockingInfo>>() {}),
                rs.getObject("computed_at", LocalDateTime.class));
    }

    private String writeJson(Object value) {
        return mapper.writeValueAsString(value);
    }

    private <T> T readJson(String json, TypeReference<T> ref) {
        return mapper.readValue(json, ref);
    }
}
