package org.example.teampulse.infrastructure;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Course;
import org.example.teampulse.domain.Project;
import org.example.teampulse.repository.ProjectRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
class JdbcProjectRepository implements ProjectRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;

    JdbcProjectRepository(CollaborationJdbc db) {
        this.db = db;
        this.jdbc = db.jdbc;
    }

    private static final RowMapper<Course> COURSE = (rs, row) -> new Course(
            rs.getLong("id"), rs.getString("name"), rs.getLong("teacher_id"),
            rs.getString("term"), rs.getString("status"), rs.getLong("version"));

    @Override
    public List<Course> courses(long accountId, boolean teacher, long offset, int limit) {
        if (!teacher) return jdbc.query("""
                SELECT c.* FROM course c WHERE EXISTS (
                    SELECT 1 FROM project p JOIN team t ON t.project_id=p.id
                    JOIN membership m ON m.team_id=t.id
                    WHERE p.course_id=c.id AND m.account_id=? AND m.left_at IS NULL)
                ORDER BY c.id DESC LIMIT ? OFFSET ?
                """, COURSE, accountId, limit, offset);
        return jdbc.query("SELECT c.* FROM course c WHERE c.teacher_id=? ORDER BY c.id DESC LIMIT ? OFFSET ?",
                COURSE, accountId, limit, offset);
    }

    @Override
    public Optional<Course> course(long id) {
        return jdbc.query("SELECT * FROM course WHERE id=?", COURSE, id).stream().findFirst();
    }

    @Override
    public long insertCourse(long teacherId, String name, String term) {
        return db.insert("INSERT INTO course (teacher_id,name,term) VALUES (?,?,?)", teacherId, name, term);
    }

    @Override
    public boolean updateCourse(long id, long version, String name, String term) {
        return jdbc.update("UPDATE course SET name=?,term=?,version=version+1 WHERE id=? AND version=?",
                name, term, id, version) == 1;
    }

    private final RowMapper<Project> projectRow = (rs, row) -> new Project(
            rs.getLong("id"), rs.getLong("course_id"), rs.getString("name"), rs.getString("goal"),
            rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
            rs.getString("status"), rs.getLong("version"), List.of());

    private Project withMilestones(Project p) {
        var items = jdbc.query("""
                SELECT name,due_date FROM project_milestone
                WHERE project_id=? AND project_version=? ORDER BY due_date,id
                """, (rs, row) -> new Project.Milestone(rs.getString(1), rs.getObject(2, LocalDate.class)),
                p.id(), p.version());
        return new Project(p.id(), p.courseId(), p.name(), p.goal(), p.startDate(), p.endDate(),
                p.status(), p.version(), items);
    }

    @Override
    public List<Project> projects(long courseId, long accountId, boolean teacher, long offset, int limit) {
        if (!teacher) return jdbc.query("""
                SELECT p.* FROM project p WHERE p.course_id=? AND EXISTS (
                    SELECT 1 FROM team t JOIN membership m ON m.team_id=t.id
                    WHERE t.project_id=p.id AND m.account_id=? AND m.left_at IS NULL)
                ORDER BY p.id DESC LIMIT ? OFFSET ?
                """, projectRow, courseId, accountId, limit, offset).stream().map(this::withMilestones).toList();
        return jdbc.query("""
                SELECT p.* FROM project p JOIN course c ON c.id=p.course_id
                WHERE p.course_id=? AND c.teacher_id=? ORDER BY p.id DESC LIMIT ? OFFSET ?
                """, projectRow, courseId, accountId, limit, offset).stream().map(this::withMilestones).toList();
    }

    @Override
    public boolean isParticipant(long accountId, long projectId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM team t JOIN membership m ON m.team_id=t.id
                    WHERE t.project_id=? AND m.account_id=? AND m.left_at IS NULL)
                """, Boolean.class, projectId, accountId));
    }

    @Override
    public Optional<Project> project(long id, boolean lock) {
        return jdbc.query("SELECT * FROM project WHERE id=?" + (lock ? " FOR UPDATE" : ""), projectRow, id)
                .stream().findFirst().map(this::withMilestones);
    }

    @Override
    public long save(Project p) {
        long id = p.id();
        if (id == 0) {
            id = db.insert("""
                    INSERT INTO project (course_id,name,goal,start_date,end_date) VALUES (?,?,?,?,?)
                    """, p.courseId(), p.name(), p.goal(), p.startDate(), p.endDate());
        } else {
            int updated = jdbc.update("""
                    UPDATE project SET name=?,goal=?,start_date=?,end_date=?,status=?,version=version+1
                    WHERE id=? AND version=? AND status='ACTIVE'
                    """, p.name(), p.goal(), p.startDate(), p.endDate(), p.status(), id, p.version());
            if (updated == 0) return 0;
        }
        for (var item : p.milestones()) {
            jdbc.update("""
                    INSERT INTO project_milestone (project_id,project_version,name,due_date) VALUES (?,?,?,?)
                    """, id, p.version() + 1, item.name(), item.dueDate());
        }
        return id;
    }

    @Override
    public void recordChange(long operatorId, String action, long objectId, String detail) {
        jdbc.update("""
                INSERT INTO collaboration_change (operator_id,action_name,object_id,detail) VALUES (?,?,?,?)
                """, operatorId, action, objectId, detail);
    }
}
