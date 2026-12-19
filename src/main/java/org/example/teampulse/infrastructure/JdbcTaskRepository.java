package org.example.teampulse.infrastructure;

import java.time.*;
import java.util.*;
import org.example.teampulse.domain.Task;
import org.example.teampulse.domain.TaskStatus;
import org.example.teampulse.repository.TaskRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
class JdbcTaskRepository implements TaskRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;

    JdbcTaskRepository(CollaborationJdbc db) {
        this.db = db;
        this.jdbc = db.jdbc;
    }

    @Override
    public Optional<Task.Receipt> receipt(long team, long actor, String key) {
        return jdbc.query("SELECT id,request_hash FROM task WHERE team_id=? AND created_by=? AND request_key=?",
                (rs, i) -> new Task.Receipt(rs.getLong(1), rs.getString(2)), team, actor, key).stream().findFirst();
    }

    @Override
    public long create(long project, long team, long actor, String key, String hash, Task.Details d, long owner) {
        long id = db.insert("""
                INSERT INTO task (project_id,team_id,created_by,request_key,request_hash,name,description,
                    priority,difficulty,est_hours,start_date,due_date,planned_days,owner_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, project, team, actor, key, hash, d.name(), d.description(), d.priority(), d.difficulty(),
                d.estHours(), d.startDate(), d.dueDate(), d.plannedDays(), owner);
        jdbc.update("""
                INSERT INTO task_status_history(task_id,to_status,reason,operator_id,row_version)
                VALUES (?,'NOT_STARTED','创建任务',?,1)
                """, id, actor);
        return id;
    }

    @Override
    public boolean edit(long id, long team, long version, Task.Details d, long owner) {
        return jdbc.update("""
                UPDATE task SET name=?,description=?,priority=?,difficulty=?,est_hours=?,start_date=?,due_date=?,
                    planned_days=?,owner_id=?,row_version=row_version+1
                WHERE id=? AND team_id=? AND row_version=? AND status='NOT_STARTED'
                """, d.name(), d.description(), d.priority(), d.difficulty(), d.estHours(), d.startDate(),
                d.dueDate(), d.plannedDays(), owner, id, team, version) == 1;
    }

    @Override
    public void reviseAssignments(Task task, List<Long> members, long actor) {
        long from = task.ownerId();
        long to = members.getFirst();
        if (jdbc.update("""
                UPDATE task SET owner_id=?,row_version=row_version+1
                WHERE id=? AND team_id=? AND row_version=? AND owner_id=? AND status NOT IN ('DONE','CANCELLED')
                """, to, task.id(), task.teamId(), task.rowVersion(), from) != 1) {
            throw org.example.teampulse.application.collaboration.CollaborationException.conflict();
        }
        long revision = task.rowVersion() + 1;
        var at = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        insertAssignments(task.id(), actor, revision, members, task.details().difficulty(), at);
        if (from == to) return;
        jdbc.update("""
                INSERT INTO task_handover(task_id,from_member_id,to_member_id,operator_id,task_version,changed_at)
                VALUES (?,?,?,?,?,?)
                """, task.id(), from, to, actor, revision, at);
    }

    @Override
    public void appendRevision(long project, long task, long actor, long revision, List<Long> members,
                               int difficulty, boolean created, boolean planChanged) {
        // 调用方已锁定项目，版本号按项目递增，分工与计划共用同一生效时点。
        var at = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        insertAssignments(task, actor, revision, members, difficulty, at);
        long plan = planChanged ? appendPlan(project, actor, at, created)
                : jdbc.queryForObject("SELECT current_plan_version_id FROM project WHERE id=?", Long.class, project);
        jdbc.update("""
                INSERT INTO collaboration_change(operator_id,action_name,object_id,detail,changed_at)
                VALUES (?,?,?,?,?)
                """, actor, created ? "TASK_CREATED" : "TASK_EDITED", task,
                "UC-04 revision=" + revision + ", plan=" + plan, at);
    }

    private void insertAssignments(long task, long actor, long revision, List<Long> members,
                                   int difficulty, LocalDateTime at) {
        for (long member : members) {
            jdbc.update("""
                    INSERT INTO task_assignment(task_id,member_id,is_main,revision,effective_at,operator_id,difficulty)
                    VALUES (?,?,?,?,?,?,?)
                    """, task, member, member == members.getFirst(), revision, at, actor, difficulty);
        }
    }

    @Override
    public void ensureCurrentPlan(long project, long restoredTask, long actor) {
        boolean included = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM project p JOIN schedule_plan_item i
                    ON i.plan_version_id=p.current_plan_version_id AND i.project_id=p.id
                    WHERE p.id=? AND i.task_id=?)
                """, Boolean.class, project, restoredTask));
        // 恢复已递增状态版本。只在当前计划缺少该任务时追加全量快照，旧版本保持原样。
        if (!included) appendPlan(project, actor, LocalDateTime.now(ZoneId.of("Asia/Shanghai")), false);
    }

    private long appendPlan(long project, long actor, LocalDateTime at, boolean created) {
        long next = jdbc.queryForObject("""
                SELECT COALESCE(MAX(version_no),0)+1 FROM schedule_plan_version WHERE project_id=?
                """, Long.class, project);
        long plan = db.insert("""
                INSERT INTO schedule_plan_version(project_id,version_no,effective_at,created_by) VALUES (?,?,?,?)
                """, project, next, at, actor);
        jdbc.update("""
                INSERT INTO schedule_plan_item(plan_version_id,project_id,task_id,
                    planned_start_date,planned_due_date,planned_days,est_hours_snapshot)
                SELECT ?,project_id,id,start_date,due_date,planned_days,est_hours FROM task
                WHERE project_id=? AND status<>'CANCELLED'
                """, plan, project);
        jdbc.update("""
                UPDATE project SET current_plan_version_id=?, schedule_state_version=schedule_state_version+?
                WHERE id=?
                """, plan, created ? 1 : 0, project);
        jdbc.update("UPDATE critical_path_snapshot SET snapshot_status='EXPIRED' WHERE project_id=? AND snapshot_status='VALID'", project);
        return plan;
    }

    private static final RowMapper<Task.Assignment> MEMBER = (rs, row) ->
            new Task.Assignment(rs.getLong("member_id"), rs.getBoolean("is_main"), rs.getString("username"));

    private static final String LIST = """
            SELECT t.*,a.is_main,a.member_id,u.username FROM
                (SELECT * FROM task WHERE team_id=? %s ORDER BY due_date,id LIMIT ? OFFSET ?) t
            JOIN task_assignment a ON a.task_id=t.id AND a.revision=(
                SELECT MAX(r.revision) FROM task_assignment r WHERE r.task_id=t.id)
            JOIN membership m ON a.member_id=m.id JOIN user_account u ON u.id=m.account_id
            WHERE a.is_main OR t.status IN ('DONE','CANCELLED') OR m.left_at IS NULL
            ORDER BY t.due_date,t.id,a.is_main DESC,a.id
            """;

    private List<Task> read(String sql, Object... params) {
        Map<Long, Task> rows = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            long id = rs.getLong("id");
            if (!rows.containsKey(id)) {
                var details = new Task.Details(rs.getString("name"), rs.getString("description"),
                        rs.getInt("priority"), rs.getInt("difficulty"), rs.getBigDecimal("est_hours"),
                        rs.getObject("start_date", LocalDate.class), rs.getObject("due_date", LocalDate.class),
                        rs.getObject("planned_days", Integer.class));
                rows.put(id, new Task(id, rs.getLong("project_id"), rs.getLong("team_id"),
                        TaskStatus.valueOf(rs.getString("status")), rs.getLong("row_version"), details, new ArrayList<>()));
            }
            rows.get(id).assignments().add(MEMBER.mapRow(rs, 0));
        }, params);
        return List.copyOf(rows.values());
    }

    @Override
    public List<Task> board(long team, long offset, int limit) {
        return read(LIST.formatted(""), team, limit, offset);
    }

    @Override
    public Optional<Task> find(long team, long task) {
        return read(LIST.formatted("AND id=?"), team, task, 1, 0).stream().findFirst();
    }

    @Override
    public List<Long> openTaskIds(long team, long member) {
        return openAssignments(team, member, true);
    }

    @Override
    public List<Long> participatingTaskIds(long team, long member) {
        return openAssignments(team, member, false);
    }

    private List<Long> openAssignments(long team, long member, boolean main) {
        return jdbc.queryForList("""
                SELECT t.id FROM task t JOIN task_assignment a ON a.task_id=t.id
                WHERE t.team_id=? AND t.status NOT IN ('CANCELLED','DONE') AND a.member_id=? AND a.is_main=?
                AND a.revision=(SELECT MAX(r.revision) FROM task_assignment r WHERE r.task_id=t.id)
                ORDER BY t.id
                """, Long.class, team, member, main);
    }

    @Override
    public List<Task.Assignment> assignmentsAt(long team, long task, LocalDateTime cutoff) {
        return jdbc.query("""
                SELECT a.member_id,a.is_main,u.username FROM task_assignment a
                JOIN membership m ON m.id=a.member_id JOIN user_account u ON u.id=m.account_id
                WHERE m.team_id=? AND a.task_id=? AND a.revision=(
                    SELECT r.revision FROM task_assignment r WHERE r.task_id=? AND r.effective_at<=?
                    ORDER BY r.effective_at DESC,r.revision DESC LIMIT 1)
                ORDER BY a.is_main DESC,a.id
                """, MEMBER, team, task, task, cutoff);
    }
}
