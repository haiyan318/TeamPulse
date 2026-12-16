package org.example.teampulse.application.collaboration;

import java.util.List;
import org.example.teampulse.domain.Team;
import org.example.teampulse.domain.TaskStatus;
import org.example.teampulse.application.auth.AccountProfile;

/** R04 提供在办责任，R05 在离组事务内校验完整性、执行交接并留存原分工。 */
public interface TaskHandover {
    record Transfer(long taskId, long successorMemberId, long taskVersion) {}
    record Responsibility(long taskId, String name, long taskVersion, TaskStatus status) {}
    record Preview(long version, List<Responsibility> tasks) {}
    record Leave(long version, List<Transfer> assignments) {}
    Preview preview(AccountProfile actor, long projectId, long teamId, long memberId);
    Team leave(AccountProfile actor, long projectId, long teamId, long memberId, Leave command);
}
