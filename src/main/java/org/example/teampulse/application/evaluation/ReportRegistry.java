package org.example.teampulse.application.evaluation;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.example.teampulse.domain.Contribution;
import org.springframework.stereotype.Component;

/**
 * D20 · R15 受控报告的内存适配器。
 * R15 只交付「受控报告取数返回 fixedReference」与「按 reportId 的 FIXED 重读」契约；
 * 真实报告持久化由 R18 负责，故此处用内存存储，进程内有效。
 */
@Component
public class ReportRegistry {

    public record Stored(Contribution.FixedReference reference, List<Contribution.PublicationEntry> entries) {}

    private final Map<String, Stored> store = new ConcurrentHashMap<>();

    public void save(Contribution.FixedReference reference, List<Contribution.PublicationEntry> entries) {
        store.put(reference.reportId(), new Stored(reference, List.copyOf(entries)));
    }

    public Optional<Stored> find(String reportId) {
        return reportId == null ? Optional.empty() : Optional.ofNullable(store.get(reportId));
    }
}
