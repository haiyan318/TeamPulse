package org.example.teampulse.application.collaboration;

import java.util.*;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.*;
import org.example.teampulse.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static org.example.teampulse.application.collaboration.CollaborationException.*;

@Service
public class TaskHandoverService implements TaskHandover {
    private final ProjectService projects;
    private final MembershipRepository groups;
    private final TaskRepository tasks;
    private final ProjectRepository audit;
    private final AuditRecorder auditTrail;

    public TaskHandoverService(ProjectService projects, MembershipRepository groups,
                               TaskRepository tasks, ProjectRepository audit, AuditRecorder auditTrail) {
        this.projects = projects;
        this.groups = groups;
        this.tasks = tasks;
        this.audit = audit;
        this.auditTrail = auditTrail;
    }

    private Team get(long projectId, long teamId, long memberId) {
        Team team = groups.team(projectId, teamId).orElseThrow(CollaborationException::denied);
        check(team.members().stream().anyMatch(m -> m.id() == memberId), "请重新读取成员名单");
        return team;
    }

    @Override
    @Transactional(readOnly = true)
    public Preview preview(AccountProfile actor, long projectId, long teamId, long memberId) {
        projects.requireOwner(actor, projects.detail(actor, projectId).courseId());
        var team = get(projectId, teamId, memberId);
        var rows = tasks.openTaskIds(teamId, memberId).stream()
                .map(id -> tasks.find(teamId, id).orElseThrow(CollaborationException::conflict))
                .map(t -> new Responsibility(t.id(), t.details().name(), t.rowVersion(), t.status())).toList();
        return new Preview(team.version(), rows);
    }

    @Override
    @Transactional
    public Team leave(AccountProfile actor, long projectId, long teamId, long memberId, Leave command) {
        projects.lockOwnedProject(actor, projectId);
        var team = get(projectId, teamId, memberId);
        if (team.version() != command.version()) throw conflict();
        var expected = new HashSet<>(tasks.openTaskIds(teamId, memberId));
        var remaining = team.activeMemberIds();
        remaining.remove(memberId);
        var transfers = command.assignments() == null ? List.<Transfer>of() : command.assignments();
        for (var transfer : transfers) {
            check(transfer != null && expected.remove(transfer.taskId()), "交接清单含重复或非本人在办任务，请重新查询");
            long to = transfer.successorMemberId();
            check(remaining.contains(to), "承接人须为本组其他有效成员");
        }
        check(expected.isEmpty(), "尚有在办任务未指定承接人，请重新读取交接清单");
        for (var transfer : transfers) {
            var task = tasks.find(teamId, transfer.taskId()).orElseThrow(CollaborationException::conflict);
            if (task.rowVersion() != transfer.taskVersion()) throw conflict();
            tasks.reviseAssignments(task, task.retainedAssignments(transfer.successorMemberId(), remaining), actor.id());
            var after = tasks.find(teamId, transfer.taskId()).orElseThrow(CollaborationException::conflict);
            auditTrail.record(projectId, teamId, "TASK", transfer.taskId(), "TASK_HANDOVER", actor.id(),
                    task, after, "member=" + memberId + " -> " + transfer.successorMemberId());
        }
        // 仅参与的任务无需教师指定承接人，同一事务追加分工版本，保留离组前的分工。
        for (long id : tasks.participatingTaskIds(teamId, memberId)) {
            var task = tasks.find(teamId, id).orElseThrow(CollaborationException::conflict);
            tasks.reviseAssignments(task, task.retainedAssignments(task.ownerId(), remaining), actor.id());
            var after = tasks.find(teamId, id).orElseThrow(CollaborationException::conflict);
            auditTrail.record(projectId, teamId, "TASK", id, "TASK_PARTICIPANT_REMOVED", actor.id(),
                    task, after, "member=" + memberId + " left team");
        }
        Long leader = Objects.equals(team.leaderId(), memberId) ? null : team.leaderId();
        if (!groups.change(teamId, command.version(), leader) || !groups.deactivate(teamId, memberId)) throw conflict();
        audit.recordChange(actor.id(), "MEMBER_LEFT", teamId, "member=" + memberId + ", transfers=" + transfers.size());
        var afterTeam = groups.team(projectId, teamId).orElseThrow();
        auditTrail.record(projectId, teamId, "MEMBERSHIP", memberId, "MEMBER_LEFT", actor.id(),
                team, afterTeam, "transfers=" + transfers.size());
        return afterTeam;
    }
}
