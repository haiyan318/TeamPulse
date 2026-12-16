package org.example.teampulse.repository;

import java.util.List;
import org.example.teampulse.domain.*;

public interface HistoryRepository {
    List<TaskStatusHistory> history(long taskId);
    boolean blocked(long taskId);
    boolean transition(Task before, TaskStatus target, long operator, String reason, Long evidenceId);
}
