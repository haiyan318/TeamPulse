package org.example.teampulse.application.reporting;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.CollaborationException;
import org.example.teampulse.application.collaboration.ProjectService;
import org.example.teampulse.domain.Audit;
import org.example.teampulse.domain.Team;
import org.example.teampulse.domain.UserAccount;
import org.example.teampulse.repository.AuditRepository;
import org.example.teampulse.repository.MembershipRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** UC-15 审计查询。教师可查全项目；组长只能查自己小组的留痕。 */
@Service
@Transactional(readOnly = true)
public class AuditService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ProjectService projectService;
    private final MembershipRepository memberships;
    private final AuditRepository audits;

    public AuditService(ProjectService projectService, MembershipRepository memberships, AuditRepository audits) {
        this.projectService = projectService;
        this.memberships = memberships;
        this.audits = audits;
    }

    public Audit.Page query(AccountProfile actor, long projectId, Audit.Query input) {
        projectService.detail(actor, projectId);
        int page = input.pageNum() == null ? 1 : input.pageNum();
        int size = input.pageSize() == null ? 20 : input.pageSize();
        check(page > 0 && size > 0 && size <= 100, "页码应为正数，每页 1～100 条");
        if (input.from() != null && input.to() != null && input.from().isAfter(input.to())) {
            throw new CollaborationException(Code.INVALID_INPUT, "开始时间不能晚于结束时间");
        }
        Long team = input.teamId();
        if (actor.role() != UserAccount.Role.TEACHER) {
            List<Team> led = new ArrayList<>();
            for (Team t : memberships.teams(projectId, actor.id(), 0, 200)) {
                if (t.isLeader(actor.id())) led.add(t);
            }
            if (led.isEmpty()) throw denied();
            if (team != null) {
                long requested = team;
                if (led.stream().noneMatch(t -> t.id() == requested)) throw denied();
            } else if (led.size() == 1) {
                team = led.get(0).id();
            } else {
                throw new CollaborationException(Code.INVALID_INPUT, "你管理多个小组，请选择要查询的小组");
            }
        }
        long offset = (page - 1L) * size;
        List<Audit.Entry> rows = audits.query(projectId, team, input.objectType(), input.objectId(),
                input.operatorId(), input.action(), input.from(), input.to(), offset, size + 1);
        return new Audit.Page(rows.stream().limit(size).toList(), rows.size() > size);
    }
}
