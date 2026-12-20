package org.example.teampulse.application.evaluation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.example.teampulse.domain.Contribution;

/**
 * 六项贡献指标计算（表3-1 候选口径，算法版本 P4_V1）。
 * 纯函数：输入冻结事实与权重，输出各项分值、状态与可发布性。
 *
 * 区分：有效值（含真实 0）、不适用（NOT_APPLICABLE）、缺失（MISSING）。
 * 严格门槛：正权重项均可算，且存在有效责任任务与成果；否则参考总分为空。
 */
public final class ContributionCalculator {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal TWENTY = BigDecimal.valueOf(20);

    private ContributionCalculator() {}

    /** 单项结果。 */
    public record Item(BigDecimal value, Contribution.ScoreState state, String reason,
                       String numerator, String denominator) {
        boolean computable() { return state == Contribution.ScoreState.VALID; }
        boolean blocking(BigDecimal weight) {
            return weight.compareTo(BigDecimal.ZERO) > 0 && state != Contribution.ScoreState.VALID;
        }
    }

    /** 计算结果。 */
    public record Outcome(Map<String, Item> items, BigDecimal refScore, BigDecimal displayScore,
                          boolean publishable, String reasonCode) {}

    public static Outcome calculate(Contribution.Facts facts, Map<String, BigDecimal> weights) {
        List<Contribution.TaskFact> tasks = facts.tasks() == null ? List.of() : facts.tasks();
        Map<String, Item> items = new LinkedHashMap<>();

        // 有效责任任务：排除 CANCELLED（采集时已排除），暂停保留。
        List<Contribution.TaskFact> responsible = tasks.stream().filter(t -> t.status() != null
                && !"CANCELLED".equals(t.status())).toList();
        int total = responsible.size();

        // D13：分工、状态或核对历史在截止时无法确认时，不得按当前值出分，相关项必须记缺失。
        boolean sourceComplete = responsible.stream().allMatch(Contribution.TaskFact::recordSourceComplete);
        // D02：任一应评分对象缺计划基线，按时性即无法判定（不得忽略缺失任务后照常出分）。
        boolean planGap = responsible.stream().anyMatch(Contribution.TaskFact::planHistoryMissing);

        // TASK_COMPLETION 任务完成 = 100 × 有效完成数 ÷ 有效责任任务数
        long done = responsible.stream().filter(t -> t.completed()).count();
        if (!sourceComplete) {
            items.put("TASK_COMPLETION", new Item(null, Contribution.ScoreState.MISSING,
                    "分工或状态历史在数据截止时无法确认：缺失", "", ""));
        } else {
            items.put("TASK_COMPLETION", ratio(HUNDRED, done, total,
                    total == 0 ? "无有效责任任务：不适用" : "", total == 0 ? Contribution.ScoreState.NOT_APPLICABLE : null));
        }

        // ONTIME_COMPLETION 按时完成 = 100 × 已到期且按期完成数 ÷ 已到期应完成数
        List<Contribution.TaskFact> due = responsible.stream().filter(t -> t.due()).toList();
        long onTime = due.stream().filter(t -> t.onTime()).count();
        if (!sourceComplete) {
            items.put("ONTIME_COMPLETION", new Item(null, Contribution.ScoreState.MISSING,
                    "分工或状态历史在数据截止时无法确认：缺失", "", ""));
        } else if (planGap) {
            items.put("ONTIME_COMPLETION", new Item(null, Contribution.ScoreState.MISSING,
                    "存在应评分对象缺少计划基线，按时性无法判定：缺失", "", ""));
        } else if (due.isEmpty()) {
            items.put("ONTIME_COMPLETION", new Item(null, Contribution.ScoreState.NOT_APPLICABLE,
                    "无到期任务：不适用", "", "0"));
        } else {
            items.put("ONTIME_COMPLETION", ratio(HUNDRED, onTime, due.size(), "", null));
        }

        // VALID_RECORD 有效记录 = 100 × 有有效记录的任务数 ÷ 应记录任务数
        long recorded = responsible.stream().filter(t -> t.hasValidRecord()).count();
        if (!sourceComplete || total == 0 && responsible.isEmpty()) {
            items.put("VALID_RECORD", new Item(null, Contribution.ScoreState.MISSING,
                    "记录来源不完整或版本不明：缺失", "", ""));
        } else {
            items.put("VALID_RECORD", ratio(HUNDRED, recorded, total, "", null));
        }

        // EVIDENCE_QUALITY 成果质量 = 20 × 有效质量分均值（每任务多成果先等权，再按任务等权）
        List<BigDecimal> perTaskQuality = new ArrayList<>();
        boolean qualityGap = false;
        for (Contribution.TaskFact t : responsible) {
            // D15：逐个必需评分对象检查。同一任务有多项获准成果时，任一缺质量分都必须阻断，
            // 不能因为「还有别的成果有分」就照常出分。
            if (t.qualityMissing()) qualityGap = true;
            if (t.qualityScores() != null && !t.qualityScores().isEmpty()) {
                BigDecimal sum = BigDecimal.ZERO;
                for (int q : t.qualityScores()) sum = sum.add(BigDecimal.valueOf(q));
                perTaskQuality.add(sum.divide(BigDecimal.valueOf(t.qualityScores().size()), 8, RoundingMode.HALF_UP));
            }
        }
        BigDecimal qualityWeight = weights.getOrDefault("EVIDENCE_QUALITY", BigDecimal.ZERO);
        if (qualityGap && qualityWeight.compareTo(BigDecimal.ZERO) > 0) {
            items.put("EVIDENCE_QUALITY", new Item(null, Contribution.ScoreState.MISSING,
                    "应评分对象缺少必需质量分：缺失", "", ""));
        } else if (perTaskQuality.isEmpty()) {
            items.put("EVIDENCE_QUALITY", new Item(null, Contribution.ScoreState.NOT_APPLICABLE,
                    "无有效成果或质量分：不适用", "", "0"));
        } else {
            BigDecimal sum = BigDecimal.ZERO;
            for (BigDecimal q : perTaskQuality) sum = sum.add(q);
            // 先乘后除，避免中间舍入：20×Σ任务均分÷任务数（取未舍入值）。
            BigDecimal value = TWENTY.multiply(sum).divide(BigDecimal.valueOf(perTaskQuality.size()), 8, RoundingMode.HALF_UP);
            items.put("EVIDENCE_QUALITY", new Item(value, Contribution.ScoreState.VALID, "",
                    "20×(" + join(perTaskQuality) + ")", String.valueOf(perTaskQuality.size())));
        }

        // PEER_REVIEW 协作评价 = 100 × (有效评价均值 − 1) ÷ 4；低于门槛记缺失
        Contribution.PeerFact peer = facts.peer();
        if (peer == null || !peer.sufficient() || peer.reviewerMeans() == null || peer.reviewerMeans().isEmpty()) {
            items.put("PEER_REVIEW", new Item(null, Contribution.ScoreState.MISSING,
                    "有效评价份数低于冻结门槛：缺失", "", ""));
        } else {
            // 每位评价者四维等权（仓储已算其均值），再对评价者等权；评价数即分母。
            BigDecimal sum = BigDecimal.ZERO;
            for (BigDecimal v : peer.reviewerMeans()) sum = sum.add(v);
            BigDecimal mean = sum.divide(BigDecimal.valueOf(peer.reviewerMeans().size()), 8, RoundingMode.HALF_UP);
            BigDecimal score = HUNDRED.multiply(mean.subtract(BigDecimal.ONE)).divide(BigDecimal.valueOf(4), 8, RoundingMode.HALF_UP);
            items.put("PEER_REVIEW", new Item(score, Contribution.ScoreState.VALID, "",
                    "100×(" + mean.toPlainString() + "-1)÷4", String.valueOf(peer.validCount())));
        }

        // TASK_DIFFICULTY 任务难度 = 20 × 有效责任任务难度均值
        if (responsible.isEmpty()) {
            items.put("TASK_DIFFICULTY", new Item(null, Contribution.ScoreState.NOT_APPLICABLE,
                    "无有效责任任务：不适用", "", "0"));
        } else {
            BigDecimal sum = BigDecimal.ZERO;
            for (Contribution.TaskFact t : responsible) sum = sum.add(BigDecimal.valueOf(t.difficulty()));
            BigDecimal value = TWENTY.multiply(sum).divide(BigDecimal.valueOf(responsible.size()), 8, RoundingMode.HALF_UP);
            items.put("TASK_DIFFICULTY", new Item(value, Contribution.ScoreState.VALID, "",
                    "20×" + sum.toPlainString() + "÷" + responsible.size(), String.valueOf(responsible.size())));
        }

        // 严格门槛：正权重项均可算；零权重缺项只保留说明，不阻断也不参与合成（D16）。
        boolean hasResponsible = !responsible.isEmpty();
        boolean hasEvidence = !perTaskQuality.isEmpty();
        List<String> blocked = new ArrayList<>();
        for (String code : Contribution.INDICATORS) {
            BigDecimal w = weights.getOrDefault(code, BigDecimal.ZERO);
            Item it = items.get(code);
            if (it.blocking(w)) blocked.add(code + "(" + it.state() + ")");
        }
        boolean needResponsible = weights.getOrDefault("TASK_COMPLETION", BigDecimal.ZERO).compareTo(BigDecimal.ZERO) > 0
                || weights.getOrDefault("TASK_DIFFICULTY", BigDecimal.ZERO).compareTo(BigDecimal.ZERO) > 0;
        boolean needEvidence = qualityWeight.compareTo(BigDecimal.ZERO) > 0;
        boolean publishable = blocked.isEmpty()
                && (!needResponsible || hasResponsible)
                && (!needEvidence || hasEvidence);

        if (!publishable) {
            String code = !blocked.isEmpty() ? "BLOCKED:" + String.join(",", items.keySet().stream()
                            .filter(k -> items.get(k).blocking(weights.getOrDefault(k, BigDecimal.ZERO)))
                            .limit(3).toList())
                    : (!hasResponsible ? "NO_RESPONSIBLE_TASK" : "NO_EVIDENCE");
            return new Outcome(items, null, null, false, code.length() > 64 ? code.substring(0, 64) : code);
        }

        // 按原权重加权（不重分权重），从未舍入总分直接得到两种精度；零权重项不参与合成。
        BigDecimal totalScore = BigDecimal.ZERO;
        for (String code : Contribution.INDICATORS) {
            BigDecimal w = weights.getOrDefault(code, BigDecimal.ZERO);
            if (w.compareTo(BigDecimal.ZERO) <= 0) continue;
            BigDecimal v = items.get(code).value();
            if (v == null) continue;
            totalScore = totalScore.add(v.multiply(w));
        }
        BigDecimal ref = totalScore.setScale(2, RoundingMode.HALF_UP);
        BigDecimal display = totalScore.setScale(1, RoundingMode.HALF_UP);
        return new Outcome(items, ref, display, true, "");
    }

    private static Item ratio(BigDecimal factor, long numerator, int denominator,
                              String overrideReason, Contribution.ScoreState overrideState) {
        if (overrideState != null) return new Item(null, overrideState, overrideReason, "", String.valueOf(denominator));
        if (denominator == 0) return new Item(null, Contribution.ScoreState.NOT_APPLICABLE,
                "分母为零：不适用", String.valueOf(numerator), "0");
        // 分子为 0 且来源完整 → 有效 0 分
        BigDecimal value = factor.multiply(BigDecimal.valueOf(numerator))
                .divide(BigDecimal.valueOf(denominator), 8, RoundingMode.HALF_UP);
        return new Item(value, Contribution.ScoreState.VALID,
                numerator == 0 ? "有效零分" : "", String.valueOf(numerator), String.valueOf(denominator));
    }

    private static String join(List<BigDecimal> xs) {
        StringJoiner sj = new StringJoiner("+");
        for (BigDecimal x : xs) sj.add(x.stripTrailingZeros().toPlainString());
        return sj.toString();
    }
}
