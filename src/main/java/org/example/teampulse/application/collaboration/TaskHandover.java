package org.example.teampulse.application.collaboration;

import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;

/** R04 提供在办责任，R05 在离组事务内校验完整性、执行交接并留存原分工。 */
public interface TaskHandover {
    record Transfer(long taskId, long successorMemberId, long taskVersion) {}
    List<Long> openTaskIds(long teamId, long memberId);
    void transfer(AccountProfile actor, long teamId, long memberId, List<Transfer> assignments);
}
