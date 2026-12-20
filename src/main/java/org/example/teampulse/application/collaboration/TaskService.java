package org.example.teampulse.application.collaboration;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.ProjectService.Page;
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.*;
import org.example.teampulse.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class TaskService {
    private final GroupService groups;
    private final ProjectRepository projects;
    private final TaskRepository tasks;
    private final AuditRecorder audit;

    public TaskService(GroupService groups, ProjectRepository projects, TaskRepository tasks,
                       AuditRecorder audit) {
        this.groups = groups;
        this.projects = projects;
        this.tasks = tasks;
        this.audit = audit;
    }

    public record Command(String name, String description, LocalDate startDate, LocalDate dueDate,
                          BigDecimal priority, BigDecimal difficulty, BigDecimal estHours, BigDecimal plannedDays,
                          Long ownerId, List<Long> participants, String requestKey, Long rowVersion) {}

    public Page<Task> board(AccountProfile user, long project, long team, int pageNum, int pageSize) {
        groups.visibleTeam(user, project, team);
        return Page.of(tasks.board(team, ProjectService.offset(pageNum, pageSize), pageSize + 1), pageSize);
    }

    public List<Long> openTaskIds(AccountProfile user, long project, long team, long memberId) {
        groups.requireActiveMember(user, project, team, memberId);
        return tasks.openTaskIds(team, memberId);
    }

    public List<Task.Assignment> assignmentsAt(AccountProfile user, long project, long team,
                                                long taskId, LocalDateTime at) {
        groups.visibleTeam(user, project, team);
        return tasks.assignmentsAt(team, taskId, at);
    }

    @Transactional
    public Task save(AccountProfile user, long projectId, long teamId, Long taskId, Command input) {
        // 行锁必须在首次一致性读之前获取，确保并发重试能读到已提交的回执。
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        var team = groups.visibleTeam(user, projectId, teamId);
        if (user.role() != UserAccount.Role.TEACHER && !team.isLeader(user.id())) throw denied();
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        var details = validate(input);
        var members = assignments(input, team);
        boolean create = taskId == null;
        boolean planChanged = create;
        Task beforeTask = null;
        if (!create) {
            beforeTask = tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
            planChanged = !beforeTask.details().samePlan(details);
        }
        long revision;
        if (create) {
            String key = required(input.requestKey(), 80, "提交请求号");
            check(key.matches("[A-Za-z0-9_-]+"), "提交请求号格式错误");
            var hash = fingerprint(details, members);
            String opaqueKey = digest(key);
            var prior = tasks.receipt(teamId, user.id(), opaqueKey);
            if (prior.isPresent()) {
                if (!prior.get().hash().equals(hash)) {
                    throw new CollaborationException(Code.CONFLICT, "该请求号已用于不同内容，请刷新看板核对");
                }
                return tasks.find(teamId, prior.get().taskId()).orElseThrow();
            }
            taskId = tasks.create(projectId, teamId, user.id(), opaqueKey, hash, details, input.ownerId());
            revision = 1;
        } else {
            check(input.rowVersion() != null && input.rowVersion() > 0, "请提供任务版本");
            if (!tasks.edit(taskId, teamId, input.rowVersion(), details, input.ownerId())) throw conflict();
            revision = input.rowVersion() + 1;
        }
        tasks.appendRevision(projectId, taskId, user.id(), revision, members, details.difficulty(), create, planChanged);
        Task saved = tasks.find(teamId, taskId).orElseThrow();
        audit.record(projectId, teamId, "TASK", taskId, create ? "TASK_CREATED" : "TASK_UPDATED",
                user.id(), beforeTask, saved, "");
        return saved;
    }

    private Task.Details validate(Command c) {
        var name = required(c.name(), 128, "任务名称");
        var description = required(c.description(), 16000, "任务描述");
        check(c.ownerId() != null && c.ownerId() > 0, "请选择主要负责人");
        check(c.startDate() != null && c.dueDate() != null, "请选择开始与截止日期");
        int priority = level(c.priority(), 3, "优先级");
        int difficulty = level(c.difficulty(), 5, "难度");
        var hours = c.estHours();
        check(hours != null && hours.signum() > 0 && hours.compareTo(BigDecimal.valueOf(10000)) < 0
                && hours.stripTrailingZeros().scale() <= 1, "预计工时须为 0.1～9999.9 小时，最多一位小数");
        Integer days = c.plannedDays() == null ? null : level(c.plannedDays(), Integer.MAX_VALUE, "工期（工作日）");
        check(c.startDate().getYear() >= 1000 && c.dueDate().getYear() <= 9999
                && !c.startDate().isAfter(c.dueDate()), "开始日期不能晚于截止日期");
        return new Task.Details(name, description, priority, difficulty, hours.setScale(1),
                c.startDate(), c.dueDate(), days);
    }

    private int level(BigDecimal value, int max, String label) {
        check(value != null && value.signum() > 0 && value.compareTo(BigDecimal.valueOf(max)) <= 0
                && value.stripTrailingZeros().scale() <= 0, label + "须为 1～" + max + " 的整数");
        return value.intValueExact();
    }

    private List<Long> assignments(Command c, Team team) {
        Set<Long> active = team.activeMemberIds();
        check(active.contains(c.ownerId()), "负责人须为本组有效成员");
        var participants = new TreeSet<Long>();
        if (c.participants() != null) {
            for (var member : c.participants()) {
                check(active.contains(member), "参与人须为本组有效成员");
                check(!member.equals(c.ownerId()) && participants.add(member), "负责人和参与人不能重复");
            }
        }
        var result = new ArrayList<Long>();
        result.add(c.ownerId());
        result.addAll(participants);
        return result;
    }

    private String fingerprint(Task.Details d, List<Long> members) {
        return digest(d.name().length() + ":" + d.name() + d.description().length() + ":" + d.description()
                + "|" + d.startDate() + "|" + d.dueDate() + "|" + d.estHours() + "|" + d.difficulty()
                + "|" + d.priority() + "|" + d.plannedDays() + "|" + members);
    }

    private String digest(String value) {
        try {
            var bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
