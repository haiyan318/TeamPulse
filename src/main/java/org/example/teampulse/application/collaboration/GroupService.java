package org.example.teampulse.application.collaboration;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.util.HashSet;
import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.auth.AuthService;
import org.example.teampulse.application.collaboration.ProjectService.Page;
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.Membership;
import org.example.teampulse.domain.Team;
import org.example.teampulse.domain.UserAccount.Role;
import org.example.teampulse.repository.MembershipRepository;
import org.example.teampulse.repository.ProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class GroupService {
    private final ProjectService projects;
    private final MembershipRepository groups;
    private final AuthService auth;
    private final ProjectRepository changes;
    private final AuditRecorder audit;

    public GroupService(ProjectService projects, MembershipRepository groups, AuthService auth,
                        ProjectRepository changes, AuditRecorder audit) {
        this.projects = projects;
        this.groups = groups;
        this.auth = auth;
        this.changes = changes;
        this.audit = audit;
    }

    public record Create(String name, List<String> usernames) {}
    public record Add(String username, long version) {}
    public record Assign(long memberId, long version) {}

    public Page<Team> list(AccountProfile actor, long projectId, int num, int size) {
        projects.detail(actor, projectId);
        Long participant = actor.role() == Role.STUDENT ? actor.id() : null;
        return Page.of(groups.teams(projectId, participant, ProjectService.offset(num, size), size + 1), size);
    }

    public Team visibleTeam(AccountProfile actor, long projectId, long teamId) {
        projects.detail(actor, projectId);
        Team team = get(projectId, teamId);
        if (actor.role() == Role.STUDENT && team.members().stream()
                .noneMatch(m -> m.accountId() == actor.id() && m.active())) throw denied();
        return team;
    }

    public Membership requireActiveMember(AccountProfile actor, long projectId, long teamId, long memberId) {
        return active(visibleTeam(actor, projectId, teamId), memberId);
    }

    private Membership active(Team team, long memberId) {
        return team.members().stream().filter(m -> m.id() == memberId && m.active())
                .findFirst().orElseThrow(CollaborationException::denied);
    }

    private Team get(long projectId, long teamId) {
        return groups.team(projectId, teamId).orElseThrow(CollaborationException::denied);
    }

    private long student(String username) {
        String name = required(username, 64, "学生用户名");
        check(name.codePoints().noneMatch(Character::isISOControl), "学生用户名不能包含控制字符");
        return auth.activeStudent(name).orElseThrow(() ->
                new CollaborationException(Code.INVALID_INPUT, "请核对用户名，成员须为已启用的学生")).id();
    }

    @Transactional
    public Team createTeam(AccountProfile actor, long projectId, Create input) {
        projects.lockOwnedProject(actor, projectId);
        long id = groups.create(projectId, required(input.name(), 32, "小组名称"));
        var accounts = new HashSet<Long>();
        if (input.usernames() != null) {
            for (String username : input.usernames()) {
                long accountId = student(username);
                check(accounts.add(accountId), "成员名单重复");
                groups.add(id, accountId);
            }
        }
        changes.recordChange(actor.id(), "TEAM_CREATED", id, "project=" + projectId + ", accounts=" + accounts);
        var created = get(projectId, id);
        audit.record(projectId, id, "TEAM", id, "TEAM_CREATED", actor.id(), null, created, "");
        return created;
    }

    @Transactional
    public Team addMember(AccountProfile actor, long projectId, long id, Add input) {
        projects.lockOwnedProject(actor, projectId);
        var team = get(projectId, id);
        if (team.version() != input.version()) throw conflict();
        long account = student(input.username());
        check(team.members().stream().noneMatch(m -> m.accountId() == account), "该学生已经在本组");
        long member = groups.add(id, account);
        if (!groups.change(id, input.version(), team.leaderId())) throw conflict();
        changes.recordChange(actor.id(), "MEMBER_ADDED", id, "member=" + member + ", account=" + account);
        var updated = get(projectId, id);
        audit.record(projectId, id, "MEMBERSHIP", member, "MEMBER_ADDED", actor.id(), team, updated,
                "account=" + account);
        return updated;
    }

    @Transactional
    public Team assignLeader(AccountProfile actor, long projectId, long id, Assign input) {
        projects.lockOwnedProject(actor, projectId);
        var team = get(projectId, id);
        if (team.version() != input.version()) throw conflict();
        var leader = active(team, input.memberId());
        if (leader.isLeader()) return team;
        if (!groups.change(id, input.version(), leader.id())) throw conflict();
        changes.recordChange(actor.id(), "LEADER_ASSIGNED", id, "from=" + team.leaderId() + ", to=" + leader.id());
        var updated = get(projectId, id);
        audit.record(projectId, id, "TEAM", id, "LEADER_ASSIGNED", actor.id(), team, updated,
                "from=" + team.leaderId() + ", to=" + leader.id());
        return updated;
    }
}
