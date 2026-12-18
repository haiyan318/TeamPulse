package org.example.teampulse.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.CriticalPathResult;
import org.example.teampulse.domain.SchedulePlan;

public interface ScheduleRepository {
    record VersionTriple(long depVersion, long planVersionId, long scheduleStateVersion) {}

    VersionTriple versionTriple(long projectId);
    List<SchedulePlan.Version> listVersions(long projectId);
    Optional<SchedulePlan.Version> findVersion(long projectId, long versionId);
    long appendPlanVersion(long projectId, long actorId, String reason, LocalDateTime at);
    boolean updateTaskPlanDates(long taskId, long projectId, LocalDate startDate, LocalDate dueDate, Integer plannedDays);
    Optional<SchedulePlan.ResolvedBaseline> resolveLatestAtOrBefore(long projectId, long taskId, LocalDateTime queryAt);
    Optional<SchedulePlan.ResolvedBaseline> resolveFirstWithin(long projectId, long taskId, LocalDateTime windowEndAt);
    Optional<CriticalPathResult> findSnapshot(long projectId, VersionTriple triple);
    Optional<CriticalPathResult> findSnapshotById(long projectId, long snapshotId);
    long saveSnapshot(CriticalPathResult result);
    void expireSnapshots(long projectId);
}
