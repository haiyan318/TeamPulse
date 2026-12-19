package org.example.teampulse.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.example.teampulse.domain.RiskEvent;
import org.example.teampulse.repository.RiskRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class JdbcRiskRepository implements RiskRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;

    JdbcRiskRepository(CollaborationJdbc db, JsonMapper mapper) {
        this.db = db;
        this.jdbc = db.jdbc;
        this.mapper = mapper;
    }

    @Override
    public Optional<RiskEvent.RuleConfig> latestRule(long projectId) {
        return jdbc.query("""
                SELECT * FROM risk_rule_config WHERE project_id=? ORDER BY version_no DESC LIMIT 1
                """, (rs, i) -> mapRule(rs), projectId).stream().findFirst();
    }

    @Override
    public List<RiskEvent.RuleConfig> listRules(long projectId) {
        return jdbc.query("""
                SELECT * FROM risk_rule_config WHERE project_id=? ORDER BY version_no DESC
                """, (rs, i) -> mapRule(rs), projectId);
    }

    private RiskEvent.RuleConfig mapRule(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RiskEvent.RuleConfig(
                rs.getLong("id"), rs.getLong("project_id"), rs.getLong("version_no"),
                rs.getInt("upcoming_days"), rs.getInt("stale_days"),
                rs.getBigDecimal("imbalance_ratio"), rs.getInt("min_tasks_for_imbalance"),
                rs.getLong("created_by"), rs.getObject("created_at", LocalDateTime.class));
    }

    @Override
    public long createRule(long projectId, int upcomingDays, int staleDays, BigDecimal imbalanceRatio,
                           int minTasksForImbalance, long actorId, LocalDateTime at) {
        long next = jdbc.queryForObject("""
                SELECT COALESCE(MAX(version_no),0)+1 FROM risk_rule_config WHERE project_id=?
                """, Long.class, projectId);
        return db.insert("""
                INSERT INTO risk_rule_config(project_id,version_no,upcoming_days,stale_days,
                    imbalance_ratio,min_tasks_for_imbalance,created_by,created_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, projectId, next, upcomingDays, staleDays, imbalanceRatio, minTasksForImbalance, actorId, at);
    }

    @Override
    public List<RiskEvent> listByProject(long projectId, Long teamId, RiskEvent.Type type,
                                         RiskEvent.Status status, RiskEvent.Level level) {
        StringBuilder sql = new StringBuilder("SELECT * FROM risk_event WHERE project_id=?");
        List<Object> params = new ArrayList<>();
        params.add(projectId);
        if (teamId != null) { sql.append(" AND team_id=?"); params.add(teamId); }
        if (type != null) { sql.append(" AND risk_type=?"); params.add(type.name()); }
        if (status != null) { sql.append(" AND status=?"); params.add(status.name()); }
        if (level != null) { sql.append(" AND level=?"); params.add(level.name()); }
        sql.append(" ORDER BY CASE status WHEN 'OPEN' THEN 0 WHEN 'HANDLING' THEN 1 ELSE 2 END, ");
        sql.append("CASE level WHEN 'HIGH' THEN 0 WHEN 'MEDIUM' THEN 1 ELSE 2 END, updated_at DESC, id DESC");
        return jdbc.query(sql.toString(), (rs, i) -> mapEvent(rs), params.toArray());
    }

    @Override
    public Optional<RiskEvent> find(long projectId, long riskId) {
        return jdbc.query("SELECT * FROM risk_event WHERE project_id=? AND id=?",
                (rs, i) -> mapEvent(rs), projectId, riskId).stream().findFirst();
    }

    @Override
    public Optional<RiskEvent> findByKey(long projectId, RiskEvent.Type type, String fingerprint) {
        return jdbc.query("SELECT * FROM risk_event WHERE project_id=? AND risk_type=? AND fingerprint=?",
                (rs, i) -> mapEvent(rs), projectId, type.name(), fingerprint).stream().findFirst();
    }

    @Override
    public long insertEvent(long projectId, long teamId, Long ruleVersionId, RiskEvent.Type type,
                            RiskEvent.Level level, String fingerprint, Long primaryTaskId,
                            List<Long> affectedTaskIds, String triggerRule,
                            Map<String, Object> evidence, String suggestion, LocalDateTime at) {
        String tasksJson = mapper.writeValueAsString(affectedTaskIds);
        String evJson = mapper.writeValueAsString(evidence);
        long id = db.insert("""
                INSERT INTO risk_event(project_id,team_id,rule_version_id,risk_type,level,fingerprint,
                    status,primary_task_id,affected_tasks_json,trigger_rule,evidence_json,suggestion,
                    detected_at,updated_at)
                VALUES (?,?,?,?,?,?,'OPEN',?,?,?,?,?,?,?)
                """, projectId, teamId, ruleVersionId, type.name(), level.name(), fingerprint,
                primaryTaskId, tasksJson, triggerRule, evJson, suggestion, at, at);
        for (Long tid : new LinkedHashSet<>(affectedTaskIds)) {
            if (tid != null && tid > 0) {
                jdbc.update("INSERT INTO risk_event_task(risk_event_id, task_id) VALUES (?,?)", id, tid);
            }
        }
        jdbc.update("""
                INSERT INTO risk_event_history(risk_event_id,level,evidence_json,affected_tasks_json,recorded_at)
                VALUES (?,?,?,?,?)
                """, id, level.name(), evJson, tasksJson, at);
        return id;
    }

    @Override
    public void updateEventEvidence(long riskId, Long ruleVersionId, RiskEvent.Level level, RiskEvent.Status status,
                                    List<Long> affectedTaskIds, String triggerRule,
                                    Map<String, Object> evidence, String suggestion, LocalDateTime at,
                                    boolean appendHistory) {
        String tasksJson = mapper.writeValueAsString(affectedTaskIds);
        String evJson = mapper.writeValueAsString(evidence);
        jdbc.update("""
                UPDATE risk_event
                SET rule_version_id=?, level=?, status=?, affected_tasks_json=?, trigger_rule=?,
                    evidence_json=?, suggestion=?, updated_at=?,
                    resolved_at = CASE WHEN ? = 'RESOLVED' THEN resolved_at ELSE NULL END
                WHERE id=?
                """, ruleVersionId, level.name(), status.name(), tasksJson, triggerRule,
                evJson, suggestion, at, status.name(), riskId);
        syncTasks(riskId, affectedTaskIds);
        if (appendHistory) {
            jdbc.update("""
                    INSERT INTO risk_event_history(risk_event_id,level,evidence_json,affected_tasks_json,recorded_at)
                    VALUES (?,?,?,?,?)
                    """, riskId, level.name(), evJson, tasksJson, at);
        }
    }

    @Override
    public void touchEvent(long riskId, LocalDateTime at) {
        jdbc.update("UPDATE risk_event SET updated_at=? WHERE id=?", at, riskId);
    }

    @Override
    public void resolveEvent(long riskId, LocalDateTime at) {
        jdbc.update("UPDATE risk_event SET status='RESOLVED', updated_at=?, resolved_at=? WHERE id=?",
                at, at, riskId);
    }

    @Override
    public boolean handleEvent(long riskId, RiskEvent.Status before, RiskEvent.Status after,
                               String note, long operatorId, LocalDateTime at) {
        int updated = jdbc.update("""
                UPDATE risk_event
                SET status=?, updated_at=?, resolved_at=?
                WHERE id=? AND status=?
                """, after.name(), at, after == RiskEvent.Status.RESOLVED ? at : null, riskId, before.name());
        if (updated != 1) return false;
        jdbc.update("""
                INSERT INTO risk_handling_record(risk_event_id,status_before,status_after,action_note,operator_id,handled_at)
                VALUES (?,?,?,?,?,?)
                """, riskId, before.name(), after.name(), note, operatorId, at);
        return true;
    }

    @Override
    public List<RiskEvent.EvidenceSnapshot> evidenceHistory(long riskId) {
        return jdbc.query("""
                SELECT * FROM risk_event_history WHERE risk_event_id=? ORDER BY recorded_at DESC, id DESC
                """, (rs, i) -> new RiskEvent.EvidenceSnapshot(
                rs.getLong("id"), rs.getLong("risk_event_id"),
                RiskEvent.Level.valueOf(rs.getString("level")),
                mapper.readValue(rs.getString("evidence_json"), new TypeReference<Map<String, Object>>() {}),
                mapper.readValue(rs.getString("affected_tasks_json"), new TypeReference<List<Long>>() {}),
                rs.getObject("recorded_at", LocalDateTime.class)), riskId);
    }

    @Override
    public List<RiskEvent.HandlingRecord> handlingHistory(long riskId) {
        return jdbc.query("""
                SELECT h.*, u.username AS operator_name
                FROM risk_handling_record h JOIN user_account u ON u.id = h.operator_id
                WHERE h.risk_event_id=? ORDER BY h.handled_at DESC, h.id DESC
                """, (rs, i) -> new RiskEvent.HandlingRecord(
                rs.getLong("id"), rs.getLong("risk_event_id"),
                RiskEvent.Status.valueOf(rs.getString("status_before")),
                RiskEvent.Status.valueOf(rs.getString("status_after")),
                rs.getString("action_note"), rs.getLong("operator_id"),
                rs.getString("operator_name"), rs.getObject("handled_at", LocalDateTime.class)), riskId);
    }

    @Override
    public Map<Long, LocalDateTime> latestValidWorkLogByProject(long projectId) {
        Map<Long, LocalDateTime> map = new HashMap<>();
        jdbc.query("""
                SELECT w.task_id, MAX(w.updated_at) AS last_at
                FROM work_log w JOIN task t ON t.id = w.task_id
                WHERE t.project_id=? AND w.verify_status <> 'INVALID' AND TRIM(w.content) <> ''
                GROUP BY w.task_id
                """, rs -> {
            LocalDateTime dt = rs.getObject("last_at", LocalDateTime.class);
            if (dt != null) map.put(rs.getLong("task_id"), dt);
        }, projectId);
        return map;
    }

    @Override
    public Map<Long, LocalDateTime> latestInProgressStartByProject(long projectId) {
        Map<Long, LocalDateTime> map = new HashMap<>();
        jdbc.query("""
                SELECT t.id AS task_id,
                       COALESCE((SELECT MAX(h.changed_at) FROM task_status_history h
                                 WHERE h.task_id=t.id AND h.to_status='IN_PROGRESS'), t.created_at) AS active_at
                FROM task t WHERE t.project_id=?
                """, rs -> {
            LocalDateTime dt = rs.getObject("active_at", LocalDateTime.class);
            if (dt != null) map.put(rs.getLong("task_id"), dt);
        }, projectId);
        return map;
    }

    private void syncTasks(long riskId, List<Long> taskIds) {
        Set<Long> desired = new LinkedHashSet<>();
        for (Long tid : taskIds) {
            if (tid != null && tid > 0) desired.add(tid);
        }
        Set<Long> current = new LinkedHashSet<>(jdbc.queryForList(
                "SELECT task_id FROM risk_event_task WHERE risk_event_id=?", Long.class, riskId));
        for (Long tid : current) {
            if (!desired.contains(tid)) {
                jdbc.update("DELETE FROM risk_event_task WHERE risk_event_id=? AND task_id=?", riskId, tid);
            }
        }
        for (Long tid : desired) {
            if (!current.contains(tid)) {
                jdbc.update("INSERT INTO risk_event_task(risk_event_id, task_id) VALUES (?,?)", riskId, tid);
            }
        }
    }

    private RiskEvent mapEvent(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RiskEvent(
                rs.getLong("id"), rs.getLong("project_id"), rs.getLong("team_id"),
                rs.getObject("rule_version_id", Long.class),
                RiskEvent.Type.valueOf(rs.getString("risk_type")),
                RiskEvent.Level.valueOf(rs.getString("level")),
                rs.getString("fingerprint"),
                RiskEvent.Status.valueOf(rs.getString("status")),
                rs.getObject("primary_task_id", Long.class),
                mapper.readValue(rs.getString("affected_tasks_json"), new TypeReference<List<Long>>() {}),
                rs.getString("trigger_rule"),
                mapper.readValue(rs.getString("evidence_json"), new TypeReference<Map<String, Object>>() {}),
                rs.getString("suggestion"),
                rs.getObject("detected_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class),
                rs.getObject("resolved_at", LocalDateTime.class));
    }
}
