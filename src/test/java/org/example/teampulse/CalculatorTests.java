package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.example.teampulse.application.evaluation.ContributionCalculator;
import org.example.teampulse.domain.Contribution;
import org.junit.jupiter.api.Test;

class CalculatorTests {

    private Map<String, BigDecimal> canonicalWeights() {
        Map<String, BigDecimal> w = new LinkedHashMap<>();
        w.put("TASK_COMPLETION", new BigDecimal("0.25"));
        w.put("ONTIME_COMPLETION", new BigDecimal("0.20"));
        w.put("VALID_RECORD", new BigDecimal("0.15"));
        w.put("EVIDENCE_QUALITY", new BigDecimal("0.20"));
        w.put("PEER_REVIEW", new BigDecimal("0.10"));
        w.put("TASK_DIFFICULTY", new BigDecimal("0.10"));
        return w;
    }

    private Contribution.TaskFact task(long id, int difficulty, boolean completed, boolean onTime,
                                       boolean due, boolean validRecord, List<Integer> quality) {
        return new Contribution.TaskFact(id, "T" + id, difficulty, 1, completed ? "DONE" : "IN_PROGRESS",
                completed, onTime, due, null, "V1", true, validRecord, quality, "");
    }

    /** 说明书算例：六项 75/100/75/86.67/87.5/70，权重后未舍入 83.0833… → 83.08 / 83.1。 */
    @Test
    void designSpecExample() {
        List<Contribution.TaskFact> tasks = List.of(
                task(1, 2, true, true, true, true, List.of(4)),
                task(2, 3, true, true, true, true, List.of(4)),
                task(3, 4, true, false, false, true, List.of(5)),
                task(4, 5, false, false, false, false, List.of()));
        Map<String, BigDecimal> averages = new LinkedHashMap<>();
        averages.put("协作配合", new BigDecimal("5.0000"));
        averages.put("沟通响应", new BigDecimal("4.5000"));
        averages.put("成果质量", new BigDecimal("4.5000"));
        averages.put("责任承担", new BigDecimal("4.0000"));
        Contribution.PeerFact peer = new Contribution.PeerFact(2, 1, true, averages,
                List.of(new BigDecimal("4.5"), new BigDecimal("4.5")), true);
        Contribution.Facts facts = new Contribution.Facts(1, 1, "甲",
                LocalDateTime.parse("2026-10-01T00:00:00"), LocalDateTime.parse("2026-10-22T18:00:00"),
                LocalDateTime.parse("2026-10-22T18:00:00"), "Asia/Shanghai", "P4_V1", tasks, peer);

        ContributionCalculator.Outcome out = ContributionCalculator.calculate(facts, canonicalWeights());

        assertEquals(0, new BigDecimal("75.00000000").compareTo(out.items().get("TASK_COMPLETION").value()));
        assertEquals(0, new BigDecimal("100.00000000").compareTo(out.items().get("ONTIME_COMPLETION").value()));
        assertEquals(0, new BigDecimal("75.00000000").compareTo(out.items().get("VALID_RECORD").value()));
        assertEquals(0, new BigDecimal("86.66666667").compareTo(out.items().get("EVIDENCE_QUALITY").value()));
        assertEquals(0, new BigDecimal("87.50000000").compareTo(out.items().get("PEER_REVIEW").value()));
        assertEquals(0, new BigDecimal("70.00000000").compareTo(out.items().get("TASK_DIFFICULTY").value()));
        assertTrue(out.publishable());
        assertEquals(0, new BigDecimal("83.08").compareTo(out.refScore()));
        assertEquals(0, new BigDecimal("83.1").compareTo(out.displayScore()));
    }

    /** 精度验收：74.345 → 入库 74.35、展示 74.3（HALF_UP，取未舍入值）。 */
    @Test
    void roundingFromUnrounded() {
        BigDecimal unrounded = new BigDecimal("74.345");
        assertEquals(0, new BigDecimal("74.35").compareTo(unrounded.setScale(2, java.math.RoundingMode.HALF_UP)));
        assertEquals(0, new BigDecimal("74.3").compareTo(unrounded.setScale(1, java.math.RoundingMode.HALF_UP)));
    }

    /** 有效零分：全部责任任务完成但无一按期，按时完成记有效 0（非缺失）。 */
    @Test
    void validZeroIsNotMissing() {
        List<Contribution.TaskFact> tasks = List.of(
                task(1, 3, true, false, true, true, List.of(4)));
        Contribution.PeerFact peer = new Contribution.PeerFact(1, 1, true,
                Map.of("协作配合", new BigDecimal("4")), List.of(new BigDecimal("4")), true);
        Contribution.Facts facts = new Contribution.Facts(1, 1, "甲",
                LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now(), "Asia/Shanghai", "P4_V1", tasks, peer);
        ContributionCalculator.Outcome out = ContributionCalculator.calculate(facts, canonicalWeights());
        assertEquals(Contribution.ScoreState.VALID, out.items().get("ONTIME_COMPLETION").state());
        assertEquals(0, BigDecimal.ZERO.compareTo(out.items().get("ONTIME_COMPLETION").value()));
    }

    /** 正权重项缺失：互评份数不足 → 整份 DATA_INSUFFICIENT，参考总分为空。 */
    @Test
    void insufficientPeerBlocksComposition() {
        List<Contribution.TaskFact> tasks = List.of(task(1, 3, true, true, true, true, List.of(4)));
        Contribution.PeerFact peer = new Contribution.PeerFact(0, 1, false, Map.of(), List.of(), true);
        Contribution.Facts facts = new Contribution.Facts(1, 1, "甲",
                LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now(), "Asia/Shanghai", "P4_V1", tasks, peer);
        ContributionCalculator.Outcome out = ContributionCalculator.calculate(facts, canonicalWeights());
        assertFalse(out.publishable());
        assertNull(out.refScore());
        assertEquals(Contribution.ScoreState.MISSING, out.items().get("PEER_REVIEW").state());
    }

    /** 无到期任务：按时项不适用，正权重时阻断合成。 */
    @Test
    void noDueTaskBlocks() {
        List<Contribution.TaskFact> tasks = List.of(task(1, 3, true, false, false, true, List.of(4)));
        Contribution.PeerFact peer = new Contribution.PeerFact(1, 1, true,
                Map.of("协作配合", new BigDecimal("4")), List.of(new BigDecimal("4")), true);
        Contribution.Facts facts = new Contribution.Facts(1, 1, "甲",
                LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now(), "Asia/Shanghai", "P4_V1", tasks, peer);
        ContributionCalculator.Outcome out = ContributionCalculator.calculate(facts, canonicalWeights());
        assertFalse(out.publishable());
        assertEquals(Contribution.ScoreState.NOT_APPLICABLE, out.items().get("ONTIME_COMPLETION").state());
    }
}
