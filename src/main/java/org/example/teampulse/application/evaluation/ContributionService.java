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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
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
    private final JsonMapper mapper;

    public ContributionService(ProjectService projectService, ContributionRepository repo,
                               MembershipRepository memberships, PeerReviewRepository reviews, JsonMapper mapper) {
        this.projectService = projectService;
        this.repo = repo;
        this.memberships = memberships;
        this.reviews = reviews;
        this.mapper = mapper;
    }

    public record RuleInput(String name, long cycleId, String algorithmVersion, String dataCutoff,
                            Map<String, BigDecimal> weights, String paramsJson) {}
    public record SnapshotInput(long ruleVersionId, long cycleId, long memberId, String dataCutoff) {}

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
                agg.averages(), true);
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
