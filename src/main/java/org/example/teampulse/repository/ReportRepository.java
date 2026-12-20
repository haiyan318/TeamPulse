package org.example.teampulse.repository;

import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Contribution;
import org.example.teampulse.domain.Report;

public interface ReportRepository {
    void saveReference(Contribution.FixedReference reference, List<Contribution.PublicationEntry> entries,
                       java.time.LocalDateTime at);
    Optional<Reference> reference(String reportId);
    record Reference(Contribution.FixedReference reference, List<Contribution.PublicationEntry> entries) {}

    long insertJob(Report.Job job);
    Optional<Report.Job> job(long projectId, long jobId);
    Optional<Report.Job> jobByReportId(long projectId, String reportId);
    Optional<Report.Job> jobByRequestKey(long projectId, long requestedBy, String requestKey);
    List<Report.Job> jobs(long projectId, Long cycleId, Long teamId);
    boolean start(long jobId);
    boolean succeed(long jobId, String fileKey, String fileName, long fileSize, String fileSha256,
                    java.time.LocalDateTime at);
    boolean fail(long jobId, String message, java.time.LocalDateTime at);
    boolean requeue(long jobId);
    void interruptUnfinished();
}
