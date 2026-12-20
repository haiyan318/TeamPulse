package org.example.teampulse.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Contribution;
import org.example.teampulse.domain.Report;
import org.example.teampulse.repository.ReportRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class JdbcReportRepository implements ReportRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;

    JdbcReportRepository(CollaborationJdbc db, JsonMapper mapper) {
        this.db = db;
        this.jdbc = db.jdbc;
        this.mapper = mapper;
    }

    @Override
    public void saveReference(Contribution.FixedReference reference,
                              List<Contribution.PublicationEntry> entries, LocalDateTime at) {
        jdbc.update("""
                INSERT INTO report_reference(report_id,project_id,cycle_id,team_id,fixed_reference_json,entries_json,created_at)
                VALUES (?,?,?,?,?,?,?)
                """, reference.reportId(), reference.projectId(), reference.cycleId(), reference.teamId(),
                mapper.writeValueAsString(reference), mapper.writeValueAsString(entries), at);
    }

    @Override
    public Optional<Reference> reference(String reportId) {
        return jdbc.query("SELECT * FROM report_reference WHERE report_id=?", (rs, i) -> new Reference(
                mapper.readValue(rs.getString("fixed_reference_json"), Contribution.FixedReference.class),
                mapper.readValue(rs.getString("entries_json"), new TypeReference<List<Contribution.PublicationEntry>>() {})),
                reportId).stream().findFirst();
    }

    @Override
    public long insertJob(Report.Job j) {
        return db.insert("""
                INSERT INTO report_job(report_id,project_id,cycle_id,team_id,report_type,period_start,period_end,
                    data_range,title,requested_by,request_key,payload_hash,status,error_message,progress_json,
                    risk_json,report_payload_json,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, j.reportId(), j.projectId(), j.cycleId(), j.teamId(), j.reportType().name(),
                j.periodStart(), j.periodEnd(), j.dataRange(), j.title(), j.requestedBy(), j.requestKey(),
                j.payloadHash(), j.status().name(), j.errorMessage(), j.progressJson(), j.riskJson(),
                j.reportPayloadJson(), j.createdAt());
    }

    @Override
    public Optional<Report.Job> job(long projectId, long jobId) {
        return jdbc.query("SELECT * FROM report_job WHERE project_id=? AND id=?", (rs, i) -> mapJob(rs),
                projectId, jobId).stream().findFirst();
    }

    @Override
    public Optional<Report.Job> jobByReportId(long projectId, String reportId) {
        return jdbc.query("SELECT * FROM report_job WHERE project_id=? AND report_id=?", (rs, i) -> mapJob(rs),
                projectId, reportId).stream().findFirst();
    }

    @Override
    public Optional<Report.Job> jobByRequestKey(long projectId, long requestedBy, String requestKey) {
        return jdbc.query("""
                SELECT * FROM report_job WHERE project_id=? AND requested_by=? AND request_key=?
                """, (rs, i) -> mapJob(rs), projectId, requestedBy, requestKey).stream().findFirst();
    }

    @Override
    public List<Report.Job> jobs(long projectId, Long cycleId, Long teamId) {
        StringBuilder sql = new StringBuilder("SELECT * FROM report_job WHERE project_id=?");
        List<Object> args = new ArrayList<>();
        args.add(projectId);
        if (cycleId != null) {
            sql.append(" AND cycle_id=?");
            args.add(cycleId);
        }
        if (teamId != null) {
            sql.append(" AND team_id=?");
            args.add(teamId);
        }
        sql.append(" ORDER BY id DESC");
        return jdbc.query(sql.toString(), (rs, i) -> mapJob(rs), args.toArray());
    }

    @Override
    public boolean start(long jobId) {
        return jdbc.update("""
                UPDATE report_job SET status='GENERATING',started_at=?,error_message=''
                WHERE id=? AND status='PENDING'
                """, LocalDateTime.now(), jobId) == 1;
    }

    @Override
    public boolean succeed(long jobId, String fileKey, String fileName, long fileSize, String fileSha256,
                           LocalDateTime at) {
        return jdbc.update("""
                UPDATE report_job SET status='SUCCEEDED',file_key=?,file_name=?,file_size=?,file_sha256=?,
                    completed_at=?,generated_at=?,error_message='' WHERE id=? AND status='GENERATING'
                """, fileKey, fileName, fileSize, fileSha256, at, at, jobId) == 1;
    }

    @Override
    public boolean fail(long jobId, String message, LocalDateTime at) {
        String error = message == null ? "报告生成失败" : message;
        if (error.length() > 1000) error = error.substring(0, 1000);
        return jdbc.update("""
                UPDATE report_job SET status='FAILED',error_message=?,completed_at=? WHERE id=? AND status='GENERATING'
                """, error, at, jobId) == 1;
    }

    @Override
    public boolean requeue(long jobId) {
        return jdbc.update("""
                UPDATE report_job SET status='PENDING',error_message='',started_at=NULL,completed_at=NULL
                WHERE id=? AND status='FAILED'
                """, jobId) == 1;
    }

    @Override
    public void interruptUnfinished() {
        jdbc.update("""
                UPDATE report_job SET status='FAILED',error_message='服务重启导致生成中断，请点击重试',
                    completed_at=? WHERE status IN ('PENDING','GENERATING')
                """, LocalDateTime.now());
    }

    private Report.Job mapJob(ResultSet rs) throws SQLException {
        return new Report.Job(rs.getLong("id"), rs.getString("report_id"), rs.getLong("project_id"),
                rs.getLong("cycle_id"), rs.getObject("team_id", Long.class),
                Report.Type.valueOf(rs.getString("report_type")),
                rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class),
                rs.getString("data_range"), rs.getString("title"), rs.getLong("requested_by"),
                rs.getString("request_key"), rs.getString("payload_hash"), Report.Status.valueOf(rs.getString("status")),
                rs.getString("error_message"), rs.getString("progress_json"), rs.getString("risk_json"),
                rs.getString("report_payload_json"), rs.getString("file_key"), rs.getString("file_name"),
                rs.getObject("file_size", Long.class), rs.getString("file_sha256"),
                rs.getObject("created_at", LocalDateTime.class), rs.getObject("started_at", LocalDateTime.class),
                rs.getObject("completed_at", LocalDateTime.class), rs.getObject("generated_at", LocalDateTime.class));
    }
}
