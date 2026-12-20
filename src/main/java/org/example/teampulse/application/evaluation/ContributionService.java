package org.example.teampulse.application.evaluation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.CollaborationException;
import org.example.teampulse.application.collaboration.ProjectService;
import org.example.teampulse.domain.Contribution;
import org.example.teampulse.domain.Membership;
import org.example.teampulse.domain.PeerReview;
import org.example.teampulse.repository.ContributionRepository;
import org.example.teampulse.repository.MembershipRepository;
import org.example.teampulse.repository.PeerReviewRepository;
import org.example.teampulse.repository.ResultRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

/** UC-12 贡献评价：规则版本、互评汇总、冻结输入、试算、复核与发布。 */
@Service
@Transactional(readOnly = true)
public class ContributionService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal ONE = new BigDecimal("1.0000");

    private final ProjectService projectService;
    private final ContributionRepository repo;
    private final MembershipRepository memberships;
    private final PeerReviewRepository reviews;
    private final ResultRepository results;
    private final JsonMapper mapper;

    public ContributionService(ProjectService projectService, ContributionRepository repo,
                               MembershipRepository memberships, PeerReviewRepository reviews,
                               ResultRepository results, JsonMapper mapper) {
        this.projectService = projectService;
        this.repo = repo;
        this.memberships = memberships;
        this.reviews = reviews;
        this.results = results;
        this.mapper = mapper;
    }

    public record RuleInput(String name, long cycleId, String algorithmVersion, String dataCutoff,
                            Map<String, BigDecimal> weights, String paramsJson) {}
    public record SnapshotInput(long ruleVersionId, long cycleId, long memberId, String dataCutoff) {}
    public record GenerateInput(long ruleVersionId, long cycleId, long memberId, String dataCutoff,
                                String requestKey) {}

    // ==================== R13 规则版本与冻结输入 ====================

    @Transactional
    public Contribution.RuleVersion saveRule(AccountProfile actor, long projectId, RuleInput input) {
        projectService.lockOwnedProject(actor, projectId);
        check(input != null, "请提供规则配置");
        String name = required(input.name(), 64, "规则名称");
        String algorithm = input.algorithmVersion() == null ? Contribution.ALGORITHM_P4_V1 : input.algorithmVersion();
        check(Set.of(Contribution.ALGORITHM_P4_V1).contains(algorithm), "不支持的算法版本：" + algorithm);

        var cycle = reviews.findCycle(projectId, input.cycleId()).orElseThrow(CollaborationException::denied);
        // 算法兼容：候选算法要求四维等权、量表 1～5 整数。
        boolean compatible = new HashSet<>(cycle.indicators()).equals(new HashSet<>(Contribution.P4_V1_DIMENSIONS))
                && cycle.scaleMin() == 1 && cycle.scaleMax() == 5;
        check(compatible, "PEER_POLICY_INCOMPATIBLE：互评周期配置与算法 " + algorithm + " 不兼容");

        Map<String, BigDecimal> weights = normalizeWeights(input.weights());
        LocalDateTime cutoff = parse(input.dataCutoff(), "数据截止时间");
        check(!cutoff.isBefore(cycle.startAt()), "数据截止时间不得早于周期开始");

        String params = input.paramsJson() == null || input.paramsJson().isBlank() ? "{}" : input.paramsJson();
        long versionNo = repo.nextRuleVersion(projectId);
        LocalDateTime now = now();
        Contribution.RuleVersion rule = new Contribution.RuleVersion(0, projectId, input.cycleId(), versionNo,
                name, algorithm, cycle.policyFingerprint(), cycle.minValidReviews(), cutoff, params,
                "DRAFT", now, null, weights, actor.id(), now);
        long id = repo.saveRule(rule);
        return repo.rule(projectId, id).orElseThrow();
    }

    @Transactional
    public Contribution.RuleVersion activateRule(AccountProfile actor, long projectId, long ruleId) {
        projectService.lockOwnedProject(actor, projectId);
        if (!repo.activateRule(projectId, ruleId)) throw conflict();
        return repo.rule(projectId, ruleId).orElseThrow();
    }

    public List<Contribution.RuleVersion> rules(AccountProfile actor, long projectId) {
        projectService.detail(actor, projectId);
        return repo.rules(projectId);
    }

    /** 互评汇总：教师可按周期查看成员的完整有效汇总；成员仅见本人被评汇总。 */
    public Contribution.PeerFact peerSummary(AccountProfile actor, long projectId, long cycleId, long memberId) {
        var cycle = reviews.findCycle(projectId, cycleId).orElseThrow(CollaborationException::denied);
        long targetMember = resolveMember(actor, projectId, memberId);
        var agg = repo.peerAggregate(cycleId, targetMember, cycle.indicators().size());
        boolean sufficient = agg.validCount() >= cycle.minValidReviews();
        return new Contribution.PeerFact(agg.validCount(), cycle.minValidReviews(), sufficient,
                agg.averages(), agg.reviewerMeans(), true);
    }

    /** 冻结评分输入：读取截至 dataCutoff 的协作事实，写入只读快照。 */
    @Transactional
    public Contribution.InputSnapshot freeze(AccountProfile actor, long projectId, SnapshotInput input) {
        projectService.lockOwnedProject(actor, projectId);
        check(input != null && input.cycleId() > 0 && input.memberId() > 0, "请指定周期与成员");
        var rule = repo.rule(projectId, input.ruleVersionId()).orElseThrow(CollaborationException::denied);
        var cycle = reviews.findCycle(projectId, input.cycleId()).orElseThrow(CollaborationException::denied);
        check(rule.cycleId() == input.cycleId(), "规则版本与周期不匹配");
        long target = requireMemberOfProject(projectId, input.memberId());
        LocalDateTime cutoff = input.dataCutoff() == null ? rule.dataCutoff() : parse(input.dataCutoff(), "数据截止时间");
        String facts = repo.collectFacts(projectId, cycle.id(), target, cycle.startAt(), cutoff, rule.algorithmVersion());
        long snapshotId = repo.saveSnapshot(new Contribution.InputSnapshot(0, projectId, cycle.id(), rule.id(), target,
                cutoff, rule.algorithmVersion(), "S1", facts, now()));
        return repo.snapshot(snapshotId).orElseThrow();
    }

    // ==================== R14 试算与生成 ====================

    /** 生成/试算贡献结果。教师授权；同 requestKey 幂等；结果版本写入评价范围工作指针。 */
    @Transactional
    public Contribution.Generation generate(AccountProfile actor, long projectId, GenerateInput input) {
        projectService.lockOwnedProject(actor, projectId);
        check(input != null && input.ruleVersionId() > 0 && input.cycleId() > 0 && input.memberId() > 0,
                "请指定规则版本、周期与成员");
        String requestKey = required(input.requestKey(), 80, "请求键");
        var rule = repo.rule(projectId, input.ruleVersionId()).orElseThrow(CollaborationException::denied);
        check(rule.isActive(), "规则版本未激活，不能用于生成");
        check(rule.cycleId() == input.cycleId(), "规则版本与周期不匹配");
        var cycle = reviews.findCycle(projectId, input.cycleId()).orElseThrow(CollaborationException::denied);
        long target = requireMemberOfProject(projectId, input.memberId());

        LocalDateTime cutoff = input.dataCutoff() == null ? rule.dataCutoff() : parse(input.dataCutoff(), "数据截止时间");
        // 幂等载荷：规则+周期+成员+截止+规则指纹
        String payload = Hash.sha256(String.join("|", String.valueOf(rule.id()), String.valueOf(cycle.id()),
                String.valueOf(target), cutoff.toString(), rule.peerPolicyFingerprint()));
        var prior = results.receiptPayload(projectId, actor.id(), "CONTRIBUTION_GENERATE", requestKey);
        if (prior.isPresent()) {
            check(prior.get()[0].equals(payload), "相同请求键的载荷不一致，请使用新的请求键");
            JsonNode cached = mapper.readTree(prior.get()[1]);
            return cachedGeneration(cached);
        }

        // 采集冻结事实并写入不可变快照；相同输入范围复用已冻结快照。
        var existing = repo.findSnapshot(projectId, cycle.id(), rule.id(), target, cutoff);
        long snapshotId;
        String factsJson;
        if (existing.isPresent()) {
            snapshotId = existing.get().id();
            factsJson = existing.get().factsJson();
        } else {
            factsJson = repo.collectFacts(projectId, cycle.id(), target, cycle.startAt(), cutoff, rule.algorithmVersion());
            snapshotId = repo.saveSnapshot(new Contribution.InputSnapshot(0, projectId, cycle.id(), rule.id(),
                    target, cutoff, rule.algorithmVersion(), "S1", factsJson, now()));
        }
        Contribution.Facts facts = mapper.readValue(factsJson, new TypeReference<Contribution.Facts>() {});

        ContributionCalculator.Outcome outcome = ContributionCalculator.calculate(facts, rule.weights());
        List<Contribution.IndicatorScore> scores = new ArrayList<>();
        for (String code : Contribution.INDICATORS) {
            ContributionCalculator.Item it = outcome.items().get(code);
            scores.add(new Contribution.IndicatorScore(code, it.value(), it.state() == Contribution.ScoreState.VALID ? it.value() : null,
                    rule.weights().get(code), it.state(), it.reason(), it.numerator(), it.denominator()));
        }
        Contribution.ResultStatus status = outcome.publishable()
                ? Contribution.ResultStatus.DRAFT : Contribution.ResultStatus.DATA_INSUFFICIENT;
        results.ensureScope(projectId, cycle.id(), target);
        long version = results.nextVersion(projectId, cycle.id(), target);
        Contribution.Result result = new Contribution.Result(0, projectId, cycle.id(), target, version,
                snapshotId, status, outcome.refScore(), outcome.displayScore(), outcome.reasonCode(), now());
        long resultId = results.saveResult(result, scores, actor.id());
        results.updateWorkPointer(projectId, cycle.id(), target, resultId);

        Contribution.Generation gen = new Contribution.Generation(
                new Contribution.Result(resultId, projectId, cycle.id(), target, version, snapshotId, status,
                        outcome.refScore(), outcome.displayScore(), outcome.reasonCode(), result.createdAt()),
                scores, outcome.publishable(), outcome.reasonCode());
        Map<String, Object> responseBody = new LinkedHashMap<>();
        responseBody.put("resultId", resultId);
        responseBody.put("versionNo", version);
        responseBody.put("status", status.name());
        responseBody.put("refScore", outcome.refScore() == null ? null : outcome.refScore().toPlainString());
        responseBody.put("displayScore", outcome.displayScore() == null ? null : outcome.displayScore().toPlainString());
        responseBody.put("publishable", outcome.publishable());
        responseBody.put("reasonCode", outcome.reasonCode());
        String response = mapper.writeValueAsString(responseBody);
        results.writeReceipt(projectId, actor.id(), "CONTRIBUTION_GENERATE", requestKey, payload, response, now());
        return gen;
    }

    /** 复核：教师查看指定版本或当前工作版明细与工作指针。 */
    public Contribution.Generation review(AccountProfile actor, long projectId, long cycleId,
                                          long memberId, Long resultId) {
        projectService.detail(actor, projectId);
        long target = requireMemberOfProject(projectId, memberId);
        Contribution.Result r;
        if (resultId != null) {
            r = results.result(resultId).orElseThrow(CollaborationException::denied);
            check(r.projectId() == projectId && r.cycleId() == cycleId && r.memberId() == target,
                    "指定版本不属于该范围");
        } else {
            var scope = results.scope(projectId, cycleId, target);
            if (scope.currentWorkResultId() == null) {
                return new Contribution.Generation(null, List.of(), false, "尚未生成当前工作版");
            }
            r = results.result(scope.currentWorkResultId()).orElseThrow();
        }
        List<Contribution.IndicatorScore> scores = results.scores(r.id());
        boolean publishable = r.status() == Contribution.ResultStatus.DRAFT;
        return new Contribution.Generation(r, scores, publishable, r.reasonCode());
    }

    /** 独立发布：仅当前 DRAFT 且为当前工作版、满足门槛可发布；并发只成功一次。 */
    @Transactional
    public Contribution.Publication publish(AccountProfile actor, long projectId, long cycleId,
                                            long resultId, String requestKey) {
        return publish(actor, projectId, cycleId, resultId, null, requestKey);
    }

    /**
     * 独立发布。memberId 非空时校验结果确属该成员，防止「切换成员后误发上一名成员成绩」。
     */
    @Transactional
    public Contribution.Publication publish(AccountProfile actor, long projectId, long cycleId,
                                            long resultId, Long memberId, String requestKey) {
        projectService.lockOwnedProject(actor, projectId);
        String key = required(requestKey, 80, "请求键");
        var r = results.result(resultId).orElseThrow(CollaborationException::denied);
        check(r.projectId() == projectId && r.cycleId() == cycleId, "结果不属于该项目/周期");
        if (memberId != null) {
            long target = requireMemberOfProject(projectId, memberId);
            check(r.memberId() == target, "结果不属于当前所选成员，请重新复核后再发布");
        }
        // DATA_INSUFFICIENT 结果不会进入 DRAFT，故状态为 DRAFT 即已通过门槛。
        if (r.status() != Contribution.ResultStatus.DRAFT) throw conflict();
        check(results.isCurrentWork(projectId, cycleId, r.memberId(), resultId), "不是当前工作版，请刷新后重试");

        String payload = Hash.sha256(String.join("|", String.valueOf(resultId), String.valueOf(cycleId)));
        var prior = results.receiptPayload(projectId, actor.id(), "CONTRIBUTION_PUBLISH", key);
        if (prior.isPresent()) {
            check(prior.get()[0].equals(payload), "相同请求键的载荷不一致，请使用新的请求键");
            long publishedId = Long.parseLong(mapper.readTree(prior.get()[1]).get("resultId").asString());
            return results.publication(publishedId).orElseThrow(CollaborationException::denied);
        }
        LocalDateTime at = now();
        if (!results.publish(resultId, projectId, cycleId, r.memberId(), actor.id(), at)) {
            throw conflict();
        }
        results.markPublished(resultId);
        Contribution.Publication pub = results.publication(resultId).orElseThrow();
        String response = mapper.writeValueAsString(Map.of("resultId", String.valueOf(resultId)));
        results.writeReceipt(projectId, actor.id(), "CONTRIBUTION_PUBLISH", key, payload, response, at);
        return pub;
    }

    /** 已发布集合查询：CURRENT 按当前授权与范围读取。 */
    public Contribution.PublicationSet publicationSet(AccountProfile actor, long projectId,
                                                      long cycleId, Long teamId) {
        projectService.detail(actor, projectId);
        if (actor.role() != org.example.teampulse.domain.UserAccount.Role.TEACHER) {
            // 学生仅限本人所在小组
            var own = memberships.teams(projectId, actor.id(), 0, 100).stream().findFirst()
                    .orElseThrow(CollaborationException::denied);
            teamId = own.id();
        }
        final Long scopeTeam = teamId;
        List<Contribution.Result> published = results.publishedResults(projectId, cycleId, scopeTeam);
        // 分母：范围内有效成员数（按成员关系 ID）。
        var teams = scopeTeam == null ? memberships.teams(projectId, null, 0, 1000)
                : memberships.teams(projectId, null, 0, 1000).stream().filter(t -> t.id() == scopeTeam).toList();
        int denominator = (int) teams.stream().flatMap(t -> t.members().stream())
                .filter(m -> m.active()).count();
        List<Contribution.PublicationEntry> entries = new ArrayList<>();
        // 同一成员可能存在多个已发布版本（复核/申诉后重发），集合视图只取最新版本。
        Map<Long, Contribution.Result> latestByMember = new LinkedHashMap<>();
        for (Contribution.Result r : published) {
            latestByMember.merge(r.memberId(), r, (a, b) -> b.versionNo() >= a.versionNo() ? b : a);
        }
        for (Contribution.Result r : latestByMember.values()) {
            var pub = results.publication(r.id());
            entries.add(new Contribution.PublicationEntry(r.memberId(), r.id(), r.versionNo(),
                    r.displayScore(), pub.map(Contribution.Publication::publishedAt).orElse(null)));
        }
        entries.sort(Comparator.comparingLong(Contribution.PublicationEntry::memberId));
        String setId = Hash.sha256(String.join("|", String.valueOf(projectId), String.valueOf(cycleId),
                String.valueOf(scopeTeam), entries.stream().map(e -> e.resultId() + ":" + e.versionNo()).collect(java.util.stream.Collectors.joining(","))));
        return new Contribution.PublicationSet(setId, projectId, scopeTeam, cycleId, denominator, entries, now().toString());
    }

    /** 成员本人已发布结果查询。 */
    public Optional<Contribution.MyResult> myResult(AccountProfile actor, long projectId, long cycleId) {
        var ownTeams = memberships.teams(projectId, actor.id(), 0, 100);
        long memberId = ownTeams.stream().flatMap(t -> t.members().stream())
                .filter(m -> m.accountId() == actor.id()).findFirst().orElseThrow(CollaborationException::denied).id();
        return results.resultsFor(projectId, cycleId, memberId).stream()
                .filter(r -> r.status() == Contribution.ResultStatus.PUBLISHED)
                .max(Comparator.comparingLong(Contribution.Result::versionNo))
                .map(r -> new Contribution.MyResult(r.id(), cycleId, r.versionNo(), r.displayScore(),
                        results.publication(r.id()).map(Contribution.Publication::publishedAt).orElse(null),
                        results.scores(r.id())));
    }

    private Contribution.Generation cachedGeneration(JsonNode cached) {
        long resultId = cached.get("resultId").asLong();
        Contribution.Result r = results.result(resultId).orElseThrow(CollaborationException::denied);
        return new Contribution.Generation(r, results.scores(resultId),
                cached.get("publishable").asBoolean(), cached.get("reasonCode").asString());
    }

    // ==================== 内部工具 ====================

    private Map<String, BigDecimal> normalizeWeights(Map<String, BigDecimal> weights) {
        check(weights != null && weights.size() == Contribution.INDICATORS.size(), "必须配置全部六项指标权重");
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        BigDecimal sum = BigDecimal.ZERO;
        for (String code : Contribution.INDICATORS) {
            BigDecimal w = weights.get(code);
            check(w != null, "缺少指标权重：" + code);
            check(w.compareTo(BigDecimal.ZERO) >= 0 && w.compareTo(ONE) <= 0, "权重须在 0～1：" + code);
            out.put(code, w);
            sum = sum.add(w);
        }
        check(sum.compareTo(ONE) == 0, "六项权重合计须为 1.0000，当前为 " + sum.toPlainString());
        return out;
    }

    private long resolveMember(AccountProfile actor, long projectId, long memberId) {
        if (actor.role() == org.example.teampulse.domain.UserAccount.Role.TEACHER) {
            projectService.detail(actor, projectId);
            return requireMemberOfProject(projectId, memberId);
        }
        // 学生仅可查看本人被评汇总：memberId 必须是本人在本项目中的成员关系。
        var ownTeams = memberships.teams(projectId, actor.id(), 0, 100);
        boolean isSelf = ownTeams.stream().flatMap(t -> t.members().stream())
                .anyMatch(m -> m.id() == memberId && m.accountId() == actor.id());
        if (!isSelf) throw denied();
        return memberId;
    }

    private long requireMemberOfProject(long projectId, long memberId) {
        var teams = memberships.teams(projectId, null, 0, 1000);
        boolean exists = teams.stream().flatMap(t -> t.members().stream()).anyMatch(m -> m.id() == memberId);
        if (!exists) throw denied();
        return memberId;
    }

    private LocalDateTime parse(String text, String field) {
        check(text != null && !text.isBlank(), "请填写" + field);
        try {
            return LocalDateTime.parse(text.trim().replace(' ', 'T'));
        } catch (Exception e) {
            throw new CollaborationException(CollaborationException.Code.INVALID_INPUT, field + "格式应为 yyyy-MM-dd HH:mm:ss");
        }
    }

    static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
