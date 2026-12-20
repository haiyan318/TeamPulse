package org.example.teampulse.application.evaluation;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Contribution;
import org.example.teampulse.repository.ReportRepository;
import org.springframework.stereotype.Component;

/**
 * D20/R18 受控报告引用存储。R15 的内存适配器已替换为数据库持久化：
 * 报告 ID、固定范围、逐人版本与分母在进程重启后仍可按 FIXED 语义重读。
 */
@Component
public class ReportRegistry {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public record Stored(Contribution.FixedReference reference, List<Contribution.PublicationEntry> entries) {}

    private final ReportRepository reports;

    public ReportRegistry(ReportRepository reports) {
        this.reports = reports;
    }

    public void save(Contribution.FixedReference reference, List<Contribution.PublicationEntry> entries) {
        reports.saveReference(reference, List.copyOf(entries),
                LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS));
    }

    public Optional<Stored> find(String reportId) {
        return reports.reference(reportId).map(r -> new Stored(r.reference(), r.entries()));
    }
}
