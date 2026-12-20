package org.example.teampulse.application.collaboration;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.time.LocalDate;
import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.Course;
import org.example.teampulse.domain.Project;
import org.example.teampulse.domain.UserAccount.Role;
import org.example.teampulse.repository.ProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class ProjectService {
    private final ProjectRepository repo;
    private final AuditRecorder audit;

    public ProjectService(ProjectRepository repo, AuditRecorder audit) {
        this.repo = repo;
        this.audit = audit;
    }

    public record CourseInput(String name, String term, Long version) {}
    public record ProjectInput(String name, String goal, LocalDate startDate, LocalDate endDate,
                               List<Project.Milestone> milestones, Long version) {}
    public record Page<T>(List<T> items, boolean hasMore) {
        public static <T> Page<T> of(List<T> rows, int size) {
            return new Page<>(rows.stream().limit(size).toList(), rows.size() > size);
        }
    }

    static long offset(int num, int size) {
        check(num > 0 && size > 0 && size <= 100, "页码应为正数，每页 1～100 条");
        return (num - 1L) * size;
    }

    public Page<Course> courses(AccountProfile user, int num, int size) {
        if (user.role() == Role.ADMIN) throw denied();
        return Page.of(repo.courses(user.id(), user.role() == Role.TEACHER, offset(num, size), size + 1), size);
    }

    public Page<Project> projects(AccountProfile user, long courseId, int num, int size) {
        if (user.role() != Role.STUDENT) requireOwner(user, courseId);
        return Page.of(repo.projects(courseId, user.id(), user.role() == Role.TEACHER,
                offset(num, size), size + 1), size);
    }

    public void requireOwner(AccountProfile user, long courseId) {
        if (user.role() != Role.TEACHER || repo.course(courseId).filter(c -> c.isOwner(user.id())).isEmpty()) {
            throw denied();
        }
    }

    public Project detail(AccountProfile user, long id) {
        var project = repo.project(id, false).orElseThrow(CollaborationException::denied);
        if (user.role() != Role.STUDENT || !repo.isParticipant(user.id(), id)) requireOwner(user, project.courseId());
        return project;
    }

    // 持有项目行锁至调用方事务结束，关闭与后续业务写入相互串行。
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Project lockOwnedProject(AccountProfile user, long id) {
        var project = repo.project(id, true).orElseThrow(CollaborationException::denied);
        requireOwner(user, project.courseId());
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        return project;
    }

    @Transactional
    public Course saveCourse(AccountProfile user, Long id, CourseInput input) {
        if (user.role() != Role.TEACHER) throw denied();
        if (id != null) requireOwner(user, id);
        String name = required(input.name(), 64, "课程名称");
        String term = required(input.term(), 16, "学期");
        boolean create = id == null;
        if (create) id = repo.insertCourse(user.id(), name, term);
        else if (input.version() == null || !repo.updateCourse(id, input.version(), name, term)) throw conflict();
        var course = repo.course(id).orElseThrow();
        repo.recordChange(user.id(), create ? "COURSE_CREATED" : "COURSE_UPDATED", id, course.toString());
        return course;
    }

    @Transactional
    public Project create(AccountProfile user, long courseId, ProjectInput input) {
        requireOwner(user, courseId);
        return persist(user, validate(0, courseId, input, 0), "PROJECT_CREATED", null);
    }

    @Transactional
    public Project update(AccountProfile user, long id, ProjectInput input) {
        var before = lockOwnedProject(user, id);
        if (input.version() == null || before.version() != input.version()) throw conflict();
        return persist(user, validate(id, before.courseId(), input, before.version()), "PROJECT_UPDATED", before);
    }

    @Transactional
    public Project close(AccountProfile user, long id, long version) {
        var p = lockOwnedProject(user, id);
        if (p.version() != version) throw conflict();
        return persist(user, new Project(id, p.courseId(), p.name(), p.goal(), p.startDate(),
                p.endDate(), "CLOSED", version, p.milestones()), "PROJECT_CLOSED", p);
    }

    private Project persist(AccountProfile user, Project data, String action, Project before) {
        long id = repo.save(data);
        if (id == 0) throw conflict();
        var result = repo.project(id, false).orElseThrow();
        repo.recordChange(user.id(), action, id, result.toString());
        audit.record(id, null, "PROJECT", id, action, user.id(), before, result,
                "PROJECT_CLOSED".equals(action) ? "项目关闭" : "");
        return result;
    }

    private Project validate(long id, long courseId, ProjectInput input, long version) {
        String name = required(input.name(), 64, "项目名称");
        String goal = required(input.goal(), 16000, "项目目标");
        var start = input.startDate();
        var end = input.endDate();
        check(start != null && end != null, "请填写开始日期和结束日期");
        check(start.getYear() >= 1000 && end.getYear() <= 9999 && !start.isAfter(end), "请检查项目起止日期");
        List<Project.Milestone> entries = input.milestones() == null ? List.of() : input.milestones();
        var items = entries.stream().map(m -> {
            check(m != null && m.dueDate() != null, "请填写里程碑日期");
            check(!m.dueDate().isBefore(start) && !m.dueDate().isAfter(end), "里程碑日期须在项目周期内");
            return new Project.Milestone(required(m.name(), 64, "里程碑名称"), m.dueDate());
        }).toList();
        return new Project(id, courseId, name, goal, start, end, "ACTIVE", version, items);
    }
}
