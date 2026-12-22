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
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.Appeal;
import org.example.teampulse.domain.Contribution;
import org.example.teampulse.domain.Membership;
import org.example.teampulse.domain.PeerReview;
import org.example.teampulse.repository.AppealRepository;
import org.example.teampulse.repository.ContributionRepository;
import org.example.teampulse.repository.MembershipRepository;
import org.example.teampulse.repository.PeerReviewRepository;
import org.example.teampulse.repository.ProjectRepository;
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
    private final AppealRepository appeals;
    private final ProjectRepository projects;
    private final ReportRegistry reports;
    private final JsonMapper mapper;
    private final AuditRecorder audit;

    public ContributionService(ProjectService projectService, ContributionRepository repo,
                               MembershipRepository memberships, PeerReviewRepository reviews,
                               ResultRepository results, AppealRepository appeals, ProjectRepository projects,
                               ReportRegistry reports, JsonMapper mapper, AuditRecorder audit) {
        this.projectService = projectService;
        this.repo = repo;
        this.memberships = memberships;
        this.reviews = reviews;
        this.results = results;
        this.appeals = appeals;
        this.projects = projects;
        this.reports = reports;
        this.mapper = mapper;
        this.audit = audit;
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
        // 算法兼容：候选算法要求四维等权、量表 1～5 整数，且周期步长必须为 1（D10）。
        boolean compatible = new HashSet<>(cycle.indicators()).equals(new HashSet<>(Contribution.P4_V1_DIMENSIONS))
                && cycle.scaleMin() == 1 && cycle.scaleMax() == 5
                && cycle.scoreStep().compareTo(BigDecimal.ONE) == 0;
        check(compatible, "PEER_POLICY_INCOMPATIBLE：互评周期配置与算法 " + algorithm + " 不兼容");

        Map<String, BigDecimal> weights = normalizeWeights(input.weights());
        LocalDateTime cutoff = parse(input.dataCutoff(), "数据截止时间");
        check(!cutoff.isBefore(cycle.startAt()), "数据截止时间不得早于周期开始");

        // D17：规则参数必须按算法版本校验必需键与取值，非法参数不得保存。
        String params = normalizeParams(input.paramsJson(), algorithm);
        long versionNo = repo.nextRuleVersion(projectId);
        LocalDateTime now = now();
        Contribution.RuleVersion rule = new Contribution.RuleVersion(0, projectId, input.cycleId(), versionNo,
                name, algorithm, cycle.policyFingerprint(), cycle.minValidReviews(), cutoff, params,
                "DRAFT", now, null, weights, actor.id(), now);
        long id = repo.saveRule(rule);
        audit.record(projectId, null, "RULE_VERSION", id, "CONTRIBUTION_RULE_CREATED", actor.id(),
                null, Map.of("cycleId", input.cycleId(), "algorithm", algorithm, "weights", weights), name);
        return repo.rule(projectId, id).orElseThrow();
    }

    @Transactional
    public Contribution.RuleVersion activateRule(AccountProfile actor, long projectId, long ruleId) {
        projectService.lockOwnedProject(actor, projectId);
        var rule = repo.rule(projectId, ruleId).orElseThrow(CollaborationException::denied);
        // D17：生效前再次按算法版本校验必需参数，参数缺失的规则不得生效。
        normalizeParams(rule.paramsJson(), rule.algorithmVersion());
        // D04：同一范围同一时点最多一套有效规则，旧版原子失效并保留历史。
        if (!repo.activateRule(projectId, ruleId, now())) throw conflict();
        audit.record(projectId, null, "RULE_VERSION", ruleId, "CONTRIBUTION_RULE_ACTIVATED", actor.id(),
                Map.of("status", rule.status()), Map.of("status", "ACTIVE"), "");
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
                agg.averages(), agg.reviewerMeans(), agg.integral());
    }

    /** 冻结评分输入：读取截至 dataCutoff 的协作事实，写入只读快照。 */
    @Transactional
    public Contribution.InputSnapshot freeze(AccountProfile actor, long projectId, SnapshotInput input) {
        projectService.lockOwnedProject(actor, projectId);
        check(input != null && input.cycleId() > 0 && input.memberId() > 0, "请指定周期与成员");
        var rule = repo.rule(projectId, input.ruleVersionId()).orElseThrow(CollaborationException::denied);
        var cycle = reviews.findCycle(projectId, input.cycleId()).orElseThrow(CollaborationException::denied);
        check(rule.cycleId() == input.cycleId(), "规则版本与周期不匹配");
        requireRuleUsable(rule);
        long target = requireMemberOfProject(projectId, input.memberId());
        LocalDateTime cutoff = input.dataCutoff() == null ? rule.dataCutoff() : parse(input.dataCutoff(), "数据截止时间");
        String facts = repo.collectFacts(projectId, cycle.id(), target, cycle.startAt(), cutoff, rule);
        requirePeerCompatible(facts);
        long snapshotId = repo.saveSnapshot(new Contribution.InputSnapshot(0, projectId, cycle.id(), rule.id(), target,
                cutoff, rule.algorithmVersion(), "S1", facts, now()));
        audit.record(projectId, null, "INPUT_SNAPSHOT", snapshotId, "CONTRIBUTION_SNAPSHOT_FROZEN", actor.id(),
                null, Map.of("memberId", target, "cycleId", cycle.id(), "ruleVersionId", rule.id(),
                        "dataCutoff", cutoff.toString()), "");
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
        requireRuleUsable(rule);
        check(rule.cycleId() == input.cycleId(), "规则版本与周期不匹配");
        var cycle = reviews.findCycle(projectId, input.cycleId()).orElseThrow(CollaborationException::denied);
        long target = requireMemberOfProject(projectId, input.memberId());

        LocalDateTime cutoff = input.dataCutoff() == null ? rule.dataCutoff() : parse(input.dataCutoff(), "数据截止时间");
        // 幂等载荷：规则+周期+成员+截止+规则指纹
        String payload = Hash.sha256(String.join("|", String.valueOf(rule.id()), String.valueOf(cycle.id()),
                String.valueOf(target), cutoff.toString(), rule.peerPolicyFingerprint()));
        // D05：复验当前授权后先查已成功的回执。该请求键既已成功，就返回首次成功时的完整响应，
        // 不随后续规则替换、发布或工作指针变化而改变，也不再因载荷不同而报错。
        var prior = results.receiptPayload(projectId, actor.id(), "CONTRIBUTION_GENERATE", requestKey);
        if (prior.isPresent()) {
            return generationFromPayload(mapper.readTree(prior.get()[1]));
        }

        // D05：已有工作指针时换键、换截止一律返回已有版本，不新增版本；
        // 重新取数必须走带基线与理由的修正流程。
        var scope = results.scope(projectId, cycle.id(), target);
        if (scope.currentWorkResultId() != null) {
            var cur = results.result(scope.currentWorkResultId()).orElse(null);
            if (cur != null) {
                Contribution.Generation existing = buildGeneration(cur, results.scores(cur.id()),
                        false, "已有当前工作版，未新增版本；重新取数请走带基线与理由的修正流程");
                results.writeReceipt(projectId, actor.id(), "CONTRIBUTION_GENERATE", requestKey, payload,
                        mapper.writeValueAsString(generationPayload(existing)), now());
                return existing;
            }
        }

        // 采集冻结事实并写入不可变快照；相同输入范围复用已冻结快照。
        var existing = repo.findSnapshot(projectId, cycle.id(), rule.id(), target, cutoff);
        long snapshotId;
        String factsJson;
        if (existing.isPresent()) {
            snapshotId = existing.get().id();
            factsJson = existing.get().factsJson();
        } else {
            factsJson = repo.collectFacts(projectId, cycle.id(), target, cycle.startAt(), cutoff, rule);
            snapshotId = repo.saveSnapshot(new Contribution.InputSnapshot(0, projectId, cycle.id(), rule.id(),
                    target, cutoff, rule.algorithmVersion(), "S1", factsJson, now()));
        }
        requirePeerCompatible(factsJson);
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

        Contribution.Result saved = new Contribution.Result(resultId, projectId, cycle.id(), target, version,
                snapshotId, status, outcome.refScore(), outcome.displayScore(), outcome.reasonCode(),
                result.createdAt());
        Contribution.Generation gen = buildGeneration(saved, scores, outcome.publishable(), outcome.reasonCode());
        results.writeReceipt(projectId, actor.id(), "CONTRIBUTION_GENERATE", requestKey, payload,
                mapper.writeValueAsString(generationPayload(gen)), now());
        audit.record(projectId, null, "CONTRIBUTION_RESULT", resultId, "CONTRIBUTION_RESULT_GENERATED",
                actor.id(), null, Map.of("cycleId", cycle.id(), "memberId", target, "versionNo", version,
                        "status", status.name(), "refScore", outcome.refScore() == null ? "" : outcome.refScore()),
                outcome.reasonCode() == null ? "" : outcome.reasonCode());
        return gen;
    }

    /** 复核：教师查看指定版本或当前工作版明细，并同时返回当前工作指针（D18）。 */
    public Contribution.Generation review(AccountProfile actor, long projectId, long cycleId,
                                          long memberId, Long resultId) {
        projectService.detail(actor, projectId);
        long target = requireMemberOfProject(projectId, memberId);
        var scope = results.scope(projectId, cycleId, target);
        Contribution.CurrentWork current = currentWork(scope.currentWorkResultId());
        Contribution.Result r;
        if (resultId != null) {
            r = results.result(resultId).orElseThrow(CollaborationException::denied);
            check(r.projectId() == projectId && r.cycleId() == cycleId && r.memberId() == target,
                    "指定版本不属于该范围");
        } else {
            if (scope.currentWorkResultId() == null) {
                return new Contribution.Generation(null, List.of(), false, "尚未生成当前工作版", null);
            }
            r = results.result(scope.currentWorkResultId()).orElseThrow();
        }
        List<Contribution.IndicatorScore> scores = results.scores(r.id());
        // D18：旧版不得呈现为可发布目标，只有当前工作版且为 DRAFT 才可发布。
        boolean isCurrent = scope.currentWorkResultId() != null && scope.currentWorkResultId() == r.id();
        boolean publishable = isCurrent && r.status() == Contribution.ResultStatus.DRAFT;
        return new Contribution.Generation(r, scores, publishable, r.reasonCode(), current);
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

        String payload = Hash.sha256(String.join("|", String.valueOf(resultId), String.valueOf(cycleId)));
        // D06：复验授权后先查回执，重放原发布编号与时间；不得先因状态已变更而返回 409。
        var prior = results.receiptPayload(projectId, actor.id(), "CONTRIBUTION_PUBLISH", key);
        if (prior.isPresent()) {
            check(prior.get()[0].equals(payload), "相同请求键的载荷不一致，请使用新的请求键");
            return publicationFromPayload(mapper.readTree(prior.get()[1]));
        }

        // DATA_INSUFFICIENT 结果不会进入 DRAFT，故状态为 DRAFT 即已通过门槛。
        if (r.status() != Contribution.ResultStatus.DRAFT) throw conflict();
        check(results.isCurrentWork(projectId, cycleId, r.memberId(), resultId), "不是当前工作版，请刷新后重试");

        LocalDateTime at = now();
        if (!results.publish(resultId, projectId, cycleId, r.memberId(), actor.id(), at)) {
            throw conflict();
        }
        results.markPublished(resultId);
        // R17：只标记在本版累计结论中仍然 ACTIVE 的申诉，已被显式取代的旧结论不再指向新版。
        List<Long> activeAppeals = resolutions(resultId).stream()
                .filter(x -> "ACTIVE".equals(String.valueOf(x.get("status"))))
                .map(x -> ((Number) x.get("appealId")).longValue()).toList();
        appeals.markPublished(projectId, cycleId, r.memberId(), activeAppeals, resultId);
        Contribution.Publication pub = results.publication(resultId).orElseThrow();
        results.writeReceipt(projectId, actor.id(), "CONTRIBUTION_PUBLISH", key, payload,
                mapper.writeValueAsString(publicationPayload(pub)), at);
        audit.record(projectId, null, "CONTRIBUTION_RESULT", resultId, "CONTRIBUTION_RESULT_PUBLISHED",
                actor.id(), Map.of("status", r.status().name()),
                Map.of("status", "PUBLISHED", "memberId", r.memberId(), "versionNo", r.versionNo()), "");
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
        var teams = scopeTeam == null ? memberships.teams(projectId, null, 0, 1000)
                : memberships.teams(projectId, null, 0, 1000).stream().filter(t -> t.id() == scopeTeam).toList();
        // 分母：范围内有效成员（按成员关系 ID，升序）。
        List<Long> denominatorMembers = teams.stream().flatMap(t -> t.members().stream())
                .filter(Membership::active).map(Membership::id).sorted().toList();
        int denominator = denominatorMembers.size();

        // D19：取最新已提交发布记录，按精确 publishedAt、resultId 稳定判序（不按版本号）。
        Map<Long, Contribution.Publication> latestByMember = new LinkedHashMap<>();
        for (Contribution.Result r : published) {
            var pub = results.publication(r.id()).orElse(null);
            if (pub == null) continue;
            latestByMember.merge(r.memberId(), pub, (a, b) -> isLater(b, a) ? b : a);
        }
        List<Contribution.PublicationEntry> entries = new ArrayList<>();
        for (var e : latestByMember.entrySet()) {
            var r = results.result(e.getValue().resultId()).orElseThrow();
            entries.add(new Contribution.PublicationEntry(r.memberId(), r.id(), r.versionNo(),
                    r.displayScore(), e.getValue().publishedAt()));
        }
        entries.sort(Comparator.comparingLong(Contribution.PublicationEntry::memberId));

        // D07：标识纳入有序分母成员及发布版本；分母变化必须改变标识。
        String setId = Hash.sha256(String.join("|", String.valueOf(projectId), String.valueOf(cycleId),
                String.valueOf(scopeTeam),
                denominatorMembers.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")),
                entries.stream().map(e -> e.resultId() + ":" + e.versionNo())
                        .collect(java.util.stream.Collectors.joining(","))));

        // D07：覆盖率与教师当前工作状态计数。分母 0 时覆盖率为空；正分母空发布为 0。
        BigDecimal coverage = denominator == 0 ? null
                : BigDecimal.valueOf(entries.size()).divide(BigDecimal.valueOf(denominator), 4, RoundingMode.HALF_UP);
        Map<String, Integer> statistics = new LinkedHashMap<>();
        statistics.put("DENOMINATOR", denominator);
        statistics.put("PUBLISHED_MEMBERS", entries.size());
        for (Contribution.ResultStatus s : Contribution.ResultStatus.values()) statistics.put(s.name(), 0);
        for (Long mid : denominatorMembers) {
            var scope = results.scope(projectId, cycleId, mid);
            if (scope.currentWorkResultId() == null) continue;
            var cur = results.result(scope.currentWorkResultId()).orElse(null);
            if (cur == null) continue;
            statistics.merge(cur.status().name(), 1, Integer::sum);
        }
        return new Contribution.PublicationSet(setId, projectId, scopeTeam, cycleId, denominator, entries,
                now().toString(), coverage, statistics);
    }

    /**
     * D20：受控报告取数，返回固定引用（FIXED 重读入口）。
     * 引用必须携带同一读视图的完整汇总：原范围标识、逐人结果清单（含各自实际所用规则与数据截止）、
     * 分母成员、聚合版本，而不是只带第一个人的 resultId 或当前 ACTIVE 规则。
     */
    @Transactional
    public Contribution.FixedReference createReport(AccountProfile actor, long projectId, long cycleId, Long teamId) {
        // D04：原有 /contributions/reports 入口也必须与 /reports 一致，归档/关闭后不得新增报告引用。
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        projectService.detail(actor, projectId);
        if (!project.isEditable()) {
            throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，不能生成新报告引用");
        }
        if (actor.role() != org.example.teampulse.domain.UserAccount.Role.TEACHER) {
            if (teamId == null) throw denied();
            boolean leader = memberships.teams(projectId, actor.id(), 0, 100).stream()
                    .anyMatch(t -> t.id() == teamId && t.isLeader(actor.id()));
            if (!leader) throw denied();
        }
        var set = publicationSet(actor, projectId, cycleId, teamId);
        List<Long> denominatorMembers = denominatorMembers(projectId, set.teamId());
        List<Contribution.MemberResult> members = set.entries().stream().map(this::memberResultOf).toList();
        // 汇总配置取「已发布结果实际所用的规则」，而非当前 ACTIVE 规则（切换规则后旧结果仍来自旧规则）。
        long headRuleId = members.isEmpty() ? 0 : members.get(0).ruleVersionId();
        var rule = headRuleId == 0 ? null : repo.rule(projectId, headRuleId).orElse(null);
        String scopeKey = String.valueOf(set.teamId()) + "@" + cycleId;
        var ref = new Contribution.FixedReference(UUID.randomUUID().toString(), "FIXED", projectId,
                set.teamId(), cycleId, scopeKey, set.denominator(), denominatorMembers, members,
                members.isEmpty() ? 0 : members.get(0).resultId(),
                members.isEmpty() ? 0 : members.get(0).versionNo(),
                rule == null ? 0 : rule.id(), rule == null ? null : rule.algorithmVersion(),
                rule == null ? Map.of() : rule.weights(), rule == null ? "{}" : rule.paramsJson(),
                set.publicationSetId(), Contribution.AGGREGATION_VERSION,
                set.sourceReadAt(), now().toString());
        reports.save(ref, set.entries());
        return ref;
    }

    /** D20/R18：按 reportId 做 FIXED 重读，验证原范围、分母、版本、配置并重新授权。 */
    public Contribution.FixedReport readReport(AccountProfile actor, long projectId, String reportId) {
        projectService.detail(actor, projectId);
        var stored = reports.find(reportId).orElseThrow(CollaborationException::denied);
        check(stored.reference().projectId() == projectId, "报告不属于该项目");
        // 重新授权：教师须当前负责课程；组长须当前仍是报告小组的有效组长；逐发布版仍存在发布记录。
        if (actor.role() != org.example.teampulse.domain.UserAccount.Role.TEACHER) {
            Long teamId = stored.reference().teamId();
            if (teamId == null) throw denied();
            boolean stillLeader = memberships.teams(projectId, actor.id(), 0, 100).stream()
                    .anyMatch(t -> t.id() == teamId && t.isLeader(actor.id()));
            if (!stillLeader) throw denied();
        }
        for (var mr : stored.reference().results()) {
            var r = results.result(mr.resultId()).orElseThrow(CollaborationException::denied);
            check(r.projectId() == projectId && r.cycleId() == stored.reference().cycleId()
                    && r.memberId() == mr.memberId(), "报告固定引用与结果版本不一致");
            if (results.publication(mr.resultId()).isEmpty()) throw new CollaborationException(
                    Code.CONFLICT, "报告固定引用的发布版已不可用");
        }
        projectService.detail(actor, projectId);
        return new Contribution.FixedReport(stored.reference(), stored.entries(), true, now().toString());
    }

    /** 成员本人已发布结果查询。 */
    public Optional<Contribution.MyResult> myResult(AccountProfile actor, long projectId, long cycleId) {
        var ownTeams = memberships.teams(projectId, actor.id(), 0, 100);
        long memberId = ownTeams.stream().flatMap(t -> t.members().stream())
                .filter(m -> m.accountId() == actor.id()).findFirst().orElseThrow(CollaborationException::denied).id();
        // D19：按最新已提交发布记录判序，而非版本号。
        return results.resultsFor(projectId, cycleId, memberId).stream()
                .filter(r -> r.status() == Contribution.ResultStatus.PUBLISHED)
                .map(r -> Map.entry(r, results.publication(r.id()).orElse(null)))
                .filter(e -> e.getValue() != null)
                .max((a, b) -> isLater(b.getValue(), a.getValue()) ? -1 : 1)
                .map(e -> new Contribution.MyResult(e.getKey().id(), cycleId, e.getKey().versionNo(),
                        e.getKey().displayScore(), e.getValue().publishedAt(), results.scores(e.getKey().id())));
    }

    // ==================== R17 申诉修正 ====================

    /**
     * 在申诉裁决事务内生成新的贡献结果版本。DELTA 复用基线的快照与分项；REBASE 按新截止时点
     * 重新冻结事实并保留仍有效的已接受结论。原结果、原分项和原发布记录均不被覆盖。
     */
    public Contribution.Result applyAppealRevision(AccountProfile actor, long projectId, long cycleId,
                                                   long memberId, long baseResultId, long appealId,
                                                   String reason, List<Appeal.Adjustment> adjustments,
                                                   List<Long> overrideAppealIds, boolean rebase,
                                                   String dataCutoff, List<Appeal.RebaseDecision> rebaseDecisions,
                                                   long handleId) {
        check(actor.role() == org.example.teampulse.domain.UserAccount.Role.TEACHER, "仅授权教师可生成申诉修正版");
        var base = results.result(baseResultId).orElseThrow(CollaborationException::denied);
        check(base.projectId() == projectId && base.cycleId() == cycleId && base.memberId() == memberId,
                "修正基线不属于当前评价范围");
        check(results.isCurrentWork(projectId, cycleId, memberId, baseResultId),
                "修正基线已不是当前工作版，请刷新后重试");
        var baseSnapshot = repo.snapshot(base.inputSnapshotId()).orElseThrow(CollaborationException::denied);
        var rule = repo.rule(projectId, baseSnapshot.ruleVersionId()).orElseThrow(CollaborationException::denied);
        var cycle = reviews.findCycle(projectId, cycleId).orElseThrow(CollaborationException::denied);
        List<Appeal.Adjustment> current = normalizeAdjustments(adjustments);
        List<Map<String, Object>> resolutions = resolutions(baseResultId);
        Set<Long> overrides = overrideAppealIds == null ? Set.of() : new LinkedHashSet<>(overrideAppealIds);
        List<Appeal.RebaseDecision> decisions = normalizeRebaseDecisions(rebaseDecisions);
        if (rebase) {
            prepareRebaseDecisions(resolutions, current, decisions, appealId, handleId, actor.id());
        } else {
            check(decisions.isEmpty(), "仅 REBASE 可提交继承、撤销或调整/取代决定");
            resolveConflicts(resolutions, current, overrides, appealId, actor.id(), handleId);
        }

        long snapshotId = base.inputSnapshotId();
        String mode = rebase ? "REBASE" : "DELTA";
        List<Contribution.IndicatorScore> baseScores;
        if (rebase) {
            LocalDateTime cutoff = dataCutoff == null || dataCutoff.isBlank() ? baseSnapshot.dataCutoff()
                    : parse(dataCutoff, "数据截止时间");
            check(!cutoff.isBefore(cycle.startAt()), "数据截止时间不得早于周期开始");
            var existingSnapshot = repo.findSnapshot(projectId, cycleId, rule.id(), memberId, cutoff);
            String factsJson;
            if (existingSnapshot.isPresent()) {
                snapshotId = existingSnapshot.get().id();
                factsJson = existingSnapshot.get().factsJson();
            } else {
                factsJson = repo.collectFacts(projectId, cycleId, memberId, cycle.startAt(), cutoff, rule);
                snapshotId = repo.saveSnapshot(new Contribution.InputSnapshot(0, projectId, cycleId, rule.id(),
                        memberId, cutoff, rule.algorithmVersion(), "S1", factsJson, now()));
            }
            requirePeerCompatible(factsJson);
            Contribution.Facts facts = mapper.readValue(factsJson, new TypeReference<Contribution.Facts>() {});
            ContributionCalculator.Outcome outcome = ContributionCalculator.calculate(facts, rule.weights());
            baseScores = scoresFromOutcome(outcome, rule);
            // 只有本次明确确认 INHERIT 的旧结论会重新叠加；撤销和取代的旧结论不进入新事实。
            baseScores = applyAdjustments(baseScores, activeAdjustments(resolutions), rule);
        } else {
            baseScores = results.scores(baseResultId);
        }
        Map<String, Contribution.IndicatorScore> beforeCurrent = new LinkedHashMap<>();
        for (var s : baseScores) beforeCurrent.put(s.indicatorCode(), s);
        List<Contribution.IndicatorScore> finalScores = applyAdjustments(baseScores, current, rule);
        Recalculated recalculated = recalculate(finalScores);
        Contribution.ResultStatus status = recalculated.publishable()
                ? Contribution.ResultStatus.DRAFT : Contribution.ResultStatus.DATA_INSUFFICIENT;
        LocalDateTime at = now();
        results.ensureScope(projectId, cycleId, memberId);
        long version = results.nextVersion(projectId, cycleId, memberId);
        Contribution.Result result = new Contribution.Result(0, projectId, cycleId, memberId, version, snapshotId,
                status, recalculated.refScore(), recalculated.displayScore(),
                recalculated.publishable() ? "" : "APPEAL_DATA_INSUFFICIENT", at);
        long resultId = results.saveResult(result, finalScores, actor.id());

        List<Map<String, Object>> diff = new ArrayList<>();
        for (Appeal.Adjustment a : current) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("indicatorCode", a.indicatorCode());
            item.put("oldScore", beforeCurrent.get(a.indicatorCode()) == null ? null
                    : beforeCurrent.get(a.indicatorCode()).score());
            item.put("newScore", a.newScore());
            item.put("reason", a.reason());
            diff.add(item);
        }
        Map<String, Object> resolution = new LinkedHashMap<>();
        resolution.put("appealId", appealId);
        resolution.put("handleId", handleId);
        resolution.put("status", "ACTIVE");
        resolution.put("resultId", resultId);
        resolution.put("operatorId", actor.id());
        resolution.put("reason", reason);
        resolution.put("adjustments", diff);
        resolution.put("createdAt", at.toString());
        resolutions.add(resolution);
        Map<String, Object> delta = new LinkedHashMap<>();
        delta.put("mode", mode);
        delta.put("handleId", handleId);
        delta.put("baseResultId", baseResultId);
        delta.put("newResultId", resultId);
        delta.put("originAppealId", appealId);
        delta.put("snapshotId", snapshotId);
        delta.put("adjustments", diff);
        if (rebase) {
            delta.put("rebaseDecisions", decisions.stream().map(d -> Map.of("appealId", d.appealId(),
                    "decision", d.decision().toUpperCase())).toList());
        }
        delta.put("appealResolutions", resolutions);
        results.saveRevision(resultId, baseResultId, mode, appealId, actor.id(), reason,
                mapper.writeValueAsString(delta), at);
        results.updateWorkPointer(projectId, cycleId, memberId, resultId);
        return new Contribution.Result(resultId, projectId, cycleId, memberId, version, snapshotId, status,
                recalculated.refScore(), recalculated.displayScore(),
                recalculated.publishable() ? "" : "APPEAL_DATA_INSUFFICIENT", at);
    }

    private List<Contribution.IndicatorScore> scoresFromOutcome(ContributionCalculator.Outcome outcome,
                                                               Contribution.RuleVersion rule) {
        List<Contribution.IndicatorScore> scores = new ArrayList<>();
        for (String code : Contribution.INDICATORS) {
            ContributionCalculator.Item it = outcome.items().get(code);
            scores.add(new Contribution.IndicatorScore(code, it.value(),
                    it.state() == Contribution.ScoreState.VALID ? it.value() : null,
                    rule.weights().get(code), it.state(), it.reason(), it.numerator(), it.denominator()));
        }
        return scores;
    }

    private List<Appeal.Adjustment> normalizeAdjustments(List<Appeal.Adjustment> raw) {
        if (raw == null) return List.of();
        Set<String> seen = new LinkedHashSet<>();
        List<Appeal.Adjustment> out = new ArrayList<>();
        for (Appeal.Adjustment a : raw) {
            check(a != null, "修正分项不能为空");
            check(a.indicatorCode() != null && Contribution.INDICATORS.contains(a.indicatorCode()),
                    "修正指标不合法");
            check(seen.add(a.indicatorCode()), "同一指标不能重复修正");
            check(a.newScore() != null && a.newScore().compareTo(BigDecimal.ZERO) >= 0
                    && a.newScore().compareTo(BigDecimal.valueOf(100)) <= 0
                    && a.newScore().stripTrailingZeros().scale() <= 4,
                    "修正分须在 0～100 之间，最多四位小数");
            String why = optional(a.reason(), 255, "修正理由");
            out.add(new Appeal.Adjustment(a.indicatorCode(), a.newScore(), why));
        }
        return out;
    }

    private List<Contribution.IndicatorScore> applyAdjustments(List<Contribution.IndicatorScore> base,
                                                               List<Appeal.Adjustment> adjustments,
                                                               Contribution.RuleVersion rule) {
        Map<String, Contribution.IndicatorScore> byCode = new LinkedHashMap<>();
        for (var s : base) byCode.put(s.indicatorCode(), s);
        Map<String, Appeal.Adjustment> byAdjustment = new LinkedHashMap<>();
        for (var a : adjustments) byAdjustment.put(a.indicatorCode(), a);
        List<Contribution.IndicatorScore> out = new ArrayList<>();
        for (String code : Contribution.INDICATORS) {
            var original = byCode.get(code);
            check(original != null, "基线缺少指标分项：" + code);
            var change = byAdjustment.get(code);
            if (change != null) {
                out.add(new Contribution.IndicatorScore(code, change.newScore(), change.newScore(),
                        original.weight(), Contribution.ScoreState.VALID,
                        change.reason() == null || change.reason().isBlank() ? "申诉调整"
                                : "申诉调整：" + change.reason(),
                        original.numerator(), original.denominator()));
            } else {
                out.add(original);
            }
        }
        return out;
    }

    private Recalculated recalculate(List<Contribution.IndicatorScore> scores) {
        BigDecimal total = BigDecimal.ZERO;
        for (var s : scores) {
            if (s.weight() == null || s.weight().compareTo(BigDecimal.ZERO) <= 0) continue;
            if (s.state() != Contribution.ScoreState.VALID || s.score() == null) {
                return new Recalculated(false, null, null);
            }
            total = total.add(s.score().multiply(s.weight()));
        }
        return new Recalculated(true, total.setScale(2, RoundingMode.HALF_UP),
                total.setScale(1, RoundingMode.HALF_UP));
    }

    private record Recalculated(boolean publishable, BigDecimal refScore, BigDecimal displayScore) {}

    private List<Map<String, Object>> resolutions(long resultId) {
        String delta = results.revisionDelta(resultId);
        if (delta == null || delta.isBlank()) return new ArrayList<>();
        try {
            JsonNode root = mapper.readTree(delta);
            JsonNode list = root.get("appealResolutions");
            if (list == null || !list.isArray()) return new ArrayList<>();
            return mapper.readValue(list.toString(), new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            throw new CollaborationException(Code.CONFLICT, "修正累计结论已损坏，请检查结果版本链");
        }
    }

    private List<Appeal.Adjustment> activeAdjustments(List<Map<String, Object>> resolutions) {
        List<Appeal.Adjustment> out = new ArrayList<>();
        for (Map<String, Object> r : resolutions) {
            if (!"ACTIVE".equals(String.valueOf(r.get("status")))) continue;
            Object raw = r.get("adjustments");
            if (!(raw instanceof List<?> list)) continue;
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) continue;
                String code = String.valueOf(m.get("indicatorCode"));
                BigDecimal value = new BigDecimal(String.valueOf(m.get("newScore")));
                String reason = m.get("reason") == null ? "" : String.valueOf(m.get("reason"));
                out.add(new Appeal.Adjustment(code, value, reason));
            }
        }
        return out;
    }

    /**
     * 同一指标已有生效结论且新裁决值不同时，必须显式列出被取代的工单；
     * 否则返回 APPEAL_RESOLUTION_CONFLICT，避免教师无意覆盖历史裁决。
     */
    private void resolveConflicts(List<Map<String, Object>> resolutions, List<Appeal.Adjustment> current,
                                  Set<Long> overrides, long appealId, long operatorId, long handleId) {
        for (Map<String, Object> res : resolutions) {
            if (!"ACTIVE".equals(String.valueOf(res.get("status")))) continue;
            long priorAppealId = res.get("appealId") == null ? 0 : ((Number) res.get("appealId")).longValue();
            if (priorAppealId == appealId) continue;
            Object raw = res.get("adjustments");
            if (!(raw instanceof List<?> list)) continue;
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) continue;
                String code = String.valueOf(m.get("indicatorCode"));
                BigDecimal priorValue;
                try {
                    priorValue = new BigDecimal(String.valueOf(m.get("newScore")));
                } catch (Exception e) {
                    continue;
                }
                for (Appeal.Adjustment a : current) {
                    if (!a.indicatorCode().equals(code)) continue;
                    if (a.newScore().compareTo(priorValue) == 0) continue;
                    if (!overrides.contains(priorAppealId)) {
                        throw new CollaborationException(Code.UNPROCESSABLE, "APPEAL_RESOLUTION_CONFLICT",
                                "同一指标存在未明确取代的已接受结论，请在本次裁决中明确保留或调整哪条结论",
                                Map.of("indicatorCode", code, "conflictingAppealId", priorAppealId));
                    }
                    res.put("status", "SUPERSEDED");
                    res.put("supersededByAppealId", appealId);
                    res.put("supersededByHandleId", handleId);
                    res.put("supersededByOperatorId", operatorId);
                    res.put("supersededReason", "后续申诉裁决显式取代");
                }
            }
        }
    }

    /** REBASE 必须对每条生效旧结论明确选择继承、撤销或调整/取代；未确认不能自动继承。 */
    private void prepareRebaseDecisions(List<Map<String, Object>> resolutions, List<Appeal.Adjustment> current,
                                        List<Appeal.RebaseDecision> decisions, long appealId,
                                        long handleId, long operatorId) {
        Map<Long, String> byAppeal = new LinkedHashMap<>();
        for (Appeal.RebaseDecision d : decisions) {
            byAppeal.put(d.appealId(), d.decision());
        }
        Set<Long> active = new LinkedHashSet<>();
        for (Map<String, Object> res : resolutions) {
            if (!"ACTIVE".equals(String.valueOf(res.get("status")))) continue;
            long priorAppealId = res.get("appealId") == null ? 0 : ((Number) res.get("appealId")).longValue();
            if (priorAppealId != appealId) active.add(priorAppealId);
        }
        Set<Long> missing = new LinkedHashSet<>(active);
        missing.removeAll(byAppeal.keySet());
        if (!missing.isEmpty()) {
            throw new CollaborationException(Code.UNPROCESSABLE, "REBASE_CONFIRMATIONS_REQUIRED",
                    "REBASE 必须对每条既往生效结论选择继承、撤销或调整/取代", Map.of(
                    "requiredAppealIds", missing, "allowedDecisions", List.of("INHERIT", "REVOKE", "OVERRIDE")));
        }
        Set<Long> unknown = new LinkedHashSet<>(byAppeal.keySet());
        unknown.removeAll(active);
        if (!unknown.isEmpty()) {
            throw new CollaborationException(Code.INVALID_INPUT, "REBASE_UNKNOWN_APPEAL",
                    "提交了不存在或已失效的申诉工单决定", Map.of("appealIds", unknown));
        }
        Set<String> currentCodes = current.stream().map(Appeal.Adjustment::indicatorCode)
                .collect(java.util.stream.Collectors.toSet());
        for (Map<String, Object> res : resolutions) {
            if (!"ACTIVE".equals(String.valueOf(res.get("status")))) continue;
            long priorAppealId = res.get("appealId") == null ? 0 : ((Number) res.get("appealId")).longValue();
            if (priorAppealId == appealId) continue;
            String decision = byAppeal.get(priorAppealId);
            Set<String> priorCodes = resolutionIndicators(res);
            boolean overlap = priorCodes.stream().anyMatch(currentCodes::contains);
            if ("INHERIT".equals(decision)) {
                if (overlap) throw resolutionConflict("继承的旧结论不能同时被本次分项调整覆盖", ResolveDetail.of(priorAppealId, priorCodes));
                res.put("confirmedByHandleId", handleId);
                res.put("confirmedByOperatorId", operatorId);
            } else if ("REVOKE".equals(decision)) {
                if (overlap) throw resolutionConflict("撤销的旧结论不能同时被本次分项调整覆盖", ResolveDetail.of(priorAppealId, priorCodes));
                res.put("status", "REVOKED");
                res.put("revokedByAppealId", appealId);
                res.put("revokedByHandleId", handleId);
                res.put("revokedByOperatorId", operatorId);
                res.put("revokedReason", "后续 REBASE 裁决显式撤销");
            } else if ("OVERRIDE".equals(decision)) {
                if (!currentCodes.containsAll(priorCodes)) {
                    throw resolutionConflict("调整/取代旧结论时必须同时提交其全部指标的本次调整", ResolveDetail.of(priorAppealId, priorCodes));
                }
                res.put("status", "SUPERSEDED");
                res.put("supersededByAppealId", appealId);
                res.put("supersededByHandleId", handleId);
                res.put("supersededByOperatorId", operatorId);
                res.put("supersededReason", "后续 REBASE 裁决显式取代");
            }
        }
    }

    private record ResolveDetail(long appealId, Set<String> indicatorCodes) {
        static ResolveDetail of(long appealId, Set<String> codes) {
            return new ResolveDetail(appealId, codes);
        }
    }

    private static CollaborationException resolutionConflict(String message, ResolveDetail detail) {
        return new CollaborationException(Code.UNPROCESSABLE, "APPEAL_RESOLUTION_CONFLICT", message,
                Map.of("conflictingAppealId", detail.appealId(), "indicatorCodes", detail.indicatorCodes()));
    }

    private Set<String> resolutionIndicators(Map<String, Object> resolution) {
        Set<String> out = new LinkedHashSet<>();
        Object raw = resolution.get("adjustments");
        if (!(raw instanceof List<?> list)) return out;
        for (Object o : list) {
            if (o instanceof Map<?, ?> m) out.add(String.valueOf(m.get("indicatorCode")));
        }
        return out;
    }

    private List<Appeal.RebaseDecision> normalizeRebaseDecisions(List<Appeal.RebaseDecision> raw) {
        if (raw == null) return List.of();
        Set<Long> seen = new LinkedHashSet<>();
        List<Appeal.RebaseDecision> out = new ArrayList<>();
        for (Appeal.RebaseDecision d : raw) {
            check(d != null && d.appealId() != null && d.appealId() > 0, "继承/撤销/取代决定缺少工单标识");
            check(seen.add(d.appealId()), "同一工单不能重复提交继承/撤销/取代决定");
            String value = d.decision() == null ? "" : d.decision().strip().toUpperCase();
            check(Set.of("INHERIT", "REVOKE", "OVERRIDE").contains(value),
                    "决定只能为 INHERIT、REVOKE 或 OVERRIDE");
            out.add(new Appeal.RebaseDecision(d.appealId(), value));
        }
        return out;
    }

    /** 当前工作版累计结论，供申诉详情页让教师逐条确认。 */
    public List<Appeal.PriorResolution> currentAppealResolutions(long projectId, long cycleId, long memberId) {
        var scope = results.scope(projectId, cycleId, memberId);
        if (scope.currentWorkResultId() == null) return List.of();
        List<Appeal.PriorResolution> out = new ArrayList<>();
        for (Map<String, Object> r : resolutions(scope.currentWorkResultId())) {
            List<Appeal.PriorAdjustment> adjustments = new ArrayList<>();
            Object raw = r.get("adjustments");
            if (raw instanceof List<?> list) {
                for (Object o : list) {
                    if (!(o instanceof Map<?, ?> m)) continue;
                    adjustments.add(new Appeal.PriorAdjustment(String.valueOf(m.get("indicatorCode")),
                            decimalOrNull(m.get("oldScore")), decimalOrNull(m.get("newScore")),
                            m.get("reason") == null ? "" : String.valueOf(m.get("reason"))));
                }
            }
            out.add(new Appeal.PriorResolution(
                    r.get("appealId") == null ? 0 : ((Number) r.get("appealId")).longValue(),
                    r.get("handleId") == null ? null : ((Number) r.get("handleId")).longValue(),
                    r.get("resultId") == null ? null : ((Number) r.get("resultId")).longValue(),
                    String.valueOf(r.get("status")), String.valueOf(r.get("reason")),
                    r.get("createdAt") == null ? null : String.valueOf(r.get("createdAt")), adjustments));
        }
        return out;
    }

    private static BigDecimal decimalOrNull(Object value) {
        if (value == null) return null;
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 内部工具 ====================

    private List<Long> denominatorMembers(long projectId, Long teamId) {
        var teams = teamId == null ? memberships.teams(projectId, null, 0, 1000)
                : memberships.teams(projectId, null, 0, 1000).stream().filter(t -> t.id() == teamId).toList();
        return teams.stream().flatMap(t -> t.members().stream())
                .filter(Membership::active).map(Membership::id).sorted().toList();
    }

    private static boolean isLater(Contribution.Publication candidate, Contribution.Publication current) {
        if (candidate.publishedAt() == null) return false;
        if (current.publishedAt() == null) return true;
        int c = candidate.publishedAt().compareTo(current.publishedAt());
        return c > 0 || (c == 0 && candidate.resultId() > current.resultId());
    }

    private Contribution.CurrentWork currentWork(Long resultId) {
        if (resultId == null) return null;
        var r = results.result(resultId).orElse(null);
        if (r == null) return null;
        return new Contribution.CurrentWork(r.id(), r.versionNo(), r.status(),
                r.status() == Contribution.ResultStatus.DRAFT);
    }

    private Contribution.Generation buildGeneration(Contribution.Result r, List<Contribution.IndicatorScore> scores,
                                                   boolean publishable, String hint) {
        var scope = results.scope(r.projectId(), r.cycleId(), r.memberId());
        return new Contribution.Generation(r, scores, publishable, hint, currentWork(scope.currentWorkResultId()));
    }

    private boolean sameInputs(Contribution.Result r, long ruleId, LocalDateTime cutoff) {
        var snap = repo.snapshot(r.inputSnapshotId()).orElse(null);
        return snap != null && snap.ruleVersionId() == ruleId && Objects.equals(snap.dataCutoff(), cutoff);
    }

    /** D20：按已发布结果实际所用的规则与快照还原逐人依据（不取当前 ACTIVE 规则）。 */
    private Contribution.MemberResult memberResultOf(Contribution.PublicationEntry e) {
        var r = results.result(e.resultId()).orElseThrow();
        var snap = repo.snapshot(r.inputSnapshotId()).orElse(null);
        long ruleId = snap == null ? 0 : snap.ruleVersionId();
        return new Contribution.MemberResult(e.memberId(), e.resultId(), e.versionNo(), e.displayScore(),
                e.publishedAt(), ruleId, snap == null ? null : snap.dataCutoff(),
                snap == null ? null : snap.algorithmVersion());
    }

    private void requirePeerCompatible(String factsJson) {
        try {
            JsonNode root = mapper.readTree(factsJson);
            JsonNode peer = root.get("peer");
            if (peer != null && peer.has("compatible") && !peer.get("compatible").asBoolean()) {
                throw new CollaborationException(CollaborationException.Code.INVALID_INPUT,
                        "PEER_POLICY_INCOMPATIBLE：互评原始分含小数或量表与 P4_V1 整数策略不兼容");
            }
        } catch (CollaborationException e) {
            throw e;
        } catch (Exception ignored) {
            // 快照结构异常交由后续解析暴露
        }
    }

    /**
     * D17：规则参数必须按算法版本校验。
     * 省略参数、空对象或只含无关键的对象一律拒绝；取值必须落在该版本允许的口径内。
     */
    private String normalizeParams(String paramsJson, String algorithm) {
        String params = paramsJson == null || paramsJson.isBlank() ? "{}" : paramsJson.strip();
        JsonNode node;
        try {
            node = mapper.readTree(params);
        } catch (Exception e) {
            throw new CollaborationException(CollaborationException.Code.INVALID_INPUT,
                    "规则参数不是合法 JSON：" + params);
        }
        check(node != null && node.isObject(), "规则参数必须是 JSON 对象");
        List<String> required = Contribution.REQUIRED_PARAMS.getOrDefault(algorithm, List.of());
        Map<String, List<String>> allowed = Contribution.ALLOWED_PARAM_VALUES.getOrDefault(algorithm, Map.of());
        for (String key : required) {
            JsonNode v = node.get(key);
            check(v != null && v.isTextual() && !v.asString().isBlank(), "缺少必需规则参数：" + key);
            List<String> values = allowed.get(key);
            check(values == null || values.contains(v.asString()),
                    "规则参数取值不合法：" + key + "=" + v.asString());
        }
        return params;
    }

    /** D04/D17：规则必须处于有效期内且参数完整，才允许用于冻结与生成。 */
    private void requireRuleUsable(Contribution.RuleVersion rule) {
        LocalDateTime at = now();
        check(rule.isActive(), "规则版本未激活，不能用于生成");
        check(rule.effectiveAt() == null || !rule.effectiveAt().isAfter(at), "规则尚未生效，不能用于生成");
        check(rule.expiresAt() == null || at.isBefore(rule.expiresAt()), "规则已过有效期，不能用于生成");
        normalizeParams(rule.paramsJson(), rule.algorithmVersion());
    }

    private Map<String, Object> generationPayload(Contribution.Generation gen) {
        Map<String, Object> body = new LinkedHashMap<>();
        var r = gen.result();
        if (r != null) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("id", r.id());
            res.put("projectId", r.projectId());
            res.put("cycleId", r.cycleId());
            res.put("memberId", r.memberId());
            res.put("versionNo", r.versionNo());
            res.put("inputSnapshotId", r.inputSnapshotId());
            res.put("status", r.status().name());
            res.put("refScore", r.refScore() == null ? null : r.refScore().toPlainString());
            res.put("displayScore", r.displayScore() == null ? null : r.displayScore().toPlainString());
            res.put("reasonCode", r.reasonCode());
            res.put("createdAt", String.valueOf(r.createdAt()));
            body.put("result", res);
        } else {
            body.put("result", null);
        }
        List<Map<String, Object>> scores = new ArrayList<>();
        for (Contribution.IndicatorScore s : gen.scores()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("indicatorCode", s.indicatorCode());
            m.put("rawValue", s.rawValue() == null ? null : s.rawValue().toPlainString());
            m.put("score", s.score() == null ? null : s.score().toPlainString());
            m.put("weight", s.weight() == null ? null : s.weight().toPlainString());
            m.put("state", s.state().name());
            m.put("reason", s.reason());
            m.put("numerator", s.numerator());
            m.put("denominator", s.denominator());
            scores.add(m);
        }
        body.put("scores", scores);
        body.put("publishable", gen.publishable());
        body.put("hint", gen.hint());
        var cw = gen.currentWork();
        if (cw == null) {
            body.put("currentWork", null);
        } else {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("resultId", cw.resultId());
            m.put("versionNo", cw.versionNo());
            m.put("status", cw.status() == null ? null : cw.status().name());
            m.put("publishable", cw.publishable());
            body.put("currentWork", m);
        }
        return body;
    }

    /**
     * D25：兼容 d0a5f49 及更早的精简回执格式。
     * 旧版只保存 {resultId, versionNo, status, refScore, displayScore, publishable, reasonCode}，
     * 新读取器不得因缺少嵌套结构抛 NPE；缺字段时按 resultId 回库还原。
     */
    private Contribution.Generation generationFromPayload(JsonNode node) {
        if (node == null || !node.has("result")) {
            JsonNode legacyId = node == null ? null : node.get("resultId");
            if (legacyId == null || legacyId.isNull()) {
                return new Contribution.Generation(null, List.of(), false, "回执不含结果标识", null);
            }
            long rid = legacyId.asLong();
            var r = results.result(rid).orElse(null);
            if (r == null) {
                return new Contribution.Generation(null, List.of(), false, "回执指向的结果已不存在", null);
            }
            return buildGeneration(r, results.scores(rid),
                    node.has("publishable") && node.get("publishable").asBoolean(),
                    node.hasNonNull("reasonCode") ? node.get("reasonCode").asString() : "");
        }
        JsonNode res = node.get("result");
        Contribution.Result r = null;
        if (res != null && !res.isNull()) {
            r = new Contribution.Result(res.get("id").asLong(), res.get("projectId").asLong(),
                    res.get("cycleId").asLong(), res.get("memberId").asLong(), res.get("versionNo").asLong(),
                    res.get("inputSnapshotId").asLong(),
                    Contribution.ResultStatus.valueOf(res.get("status").asString()),
                    decimalOrNull(res.get("refScore")), decimalOrNull(res.get("displayScore")),
                    res.hasNonNull("reasonCode") ? res.get("reasonCode").asString() : null,
                    LocalDateTime.parse(res.get("createdAt").asString()));
        }
        List<Contribution.IndicatorScore> scores = new ArrayList<>();
        JsonNode scoreNode = node.get("scores");
        if (scoreNode != null && scoreNode.isArray()) {
            for (JsonNode s : scoreNode) {
                scores.add(new Contribution.IndicatorScore(text(s, "indicatorCode"),
                        decimalOrNull(s.get("rawValue")), decimalOrNull(s.get("score")), decimalOrNull(s.get("weight")),
                        Contribution.ScoreState.valueOf(s.get("state").asString()),
                        text(s, "reason"), text(s, "numerator"), text(s, "denominator")));
            }
        }
        JsonNode cw = node.get("currentWork");
        Contribution.CurrentWork current = null;
        if (cw != null && !cw.isNull()) {
            current = new Contribution.CurrentWork(cw.get("resultId").asLong(), cw.get("versionNo").asLong(),
                    Contribution.ResultStatus.valueOf(cw.get("status").asString()),
                    cw.get("publishable").asBoolean());
        }
        return new Contribution.Generation(r, scores,
                node.has("publishable") && node.get("publishable").asBoolean(),
                text(node, "hint"), current);
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() ? "" : v.asString();
    }

    private Map<String, Object> publicationPayload(Contribution.Publication pub) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("resultId", pub.resultId());
        m.put("projectId", pub.projectId());
        m.put("cycleId", pub.cycleId());
        m.put("memberId", pub.memberId());
        m.put("publisherId", pub.publisherId());
        m.put("publishedAt", String.valueOf(pub.publishedAt()));
        return m;
    }

    /**
     * D25：旧版发布回执只保存 {resultId}，缺字段时按 resultId 回库还原，不得抛 NPE。
     */
    private Contribution.Publication publicationFromPayload(JsonNode node) {
        long resultId = node.get("resultId").asLong();
        boolean complete = node.hasNonNull("projectId") && node.hasNonNull("cycleId")
                && node.hasNonNull("memberId") && node.hasNonNull("publisherId") && node.hasNonNull("publishedAt");
        if (!complete) {
            return results.publication(resultId).orElseThrow(CollaborationException::denied);
        }
        return new Contribution.Publication(resultId, node.get("projectId").asLong(),
                node.get("cycleId").asLong(), node.get("memberId").asLong(), node.get("publisherId").asLong(),
                LocalDateTime.parse(node.get("publishedAt").asString()));
    }

    private static BigDecimal decimalOrNull(JsonNode node) {
        return node == null || node.isNull() ? null : new BigDecimal(node.asString());
    }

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
