package org.example.teampulse.repository;

import java.time.LocalDateTime;
import java.util.Map;

/** R18 周期报告取数：按报告期间冻结存量、期间发生量和风险依据，不使用当前看板值。 */
public interface ReportSnapshotRepository {
    Map<String, Object> progress(long projectId, Long teamId, LocalDateTime periodStart, LocalDateTime periodEnd);

    Map<String, Object> risks(long projectId, Long teamId, LocalDateTime asOf);
}
