package org.example.teampulse.application.evaluation;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.math.BigDecimal;
import org.example.teampulse.application.collaboration.CollaborationException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.ProjectService;
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.Membership;
import org.example.teampulse.domain.PeerReview;
import org.example.teampulse.domain.Team;
import org.example.teampulse.domain.UserAccount;
import org.example.teampulse.repository.MembershipRepository;
import org.example.teampulse.repository.PeerReviewRepository;
import org.example.teampulse.repository.ProjectRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** UC-11 组内互评：教师配置/开放周期，成员在窗口内提交，requestKey 幂等。 */
@Service
@Transactional(readOnly = true)
public class PeerReviewService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String ALGORITHM_VERSION = "P4_V1";

    private final ProjectService projectService;
    private final ProjectRepository projects;
    private final MembershipRepository memberships;
    private final PeerReviewRepository reviews;
    private final JsonMapper mapper;
    private final AuditRecorder audit;

    public PeerReviewService(ProjectService projectService, ProjectRepository projects,
                             MembershipRepository memberships, PeerReviewRepository reviews, JsonMapper mapper,
                             AuditRecorder audit) {
        this.projectService = projectService;
        this.projects = projects;
        this.memberships = memberships;
        this.reviews = reviews;
        this.mapper = mapper;
        this.audit = audit;
    }

    public record CycleInput(String name, String startAt, String endAt, List<Long> teamIds,
                             List<String> indicators, Integer scaleMin, Integer scaleMax,
                             Integer minValidReviews, String visibility, BigDecimal scoreStep) {}
    public record ScoreEntry(String indicatorCode, BigDecimal score) {}
    public record SubmitInput(long cycleId, Long teamId, long revieweeId, String comment,
                              String requestKey, List<ScoreEntry> scores) {}

    @Transactional
    public PeerReview.Cycle createCycle(AccountProfile actor, long projectId, CycleInput input) {
        projectService.lockOwnedProject(actor, projectId);
        check(input != null, "请提供互评周期配置");
        String name = required(input.name(), 64, "周期名称");
        LocalDateTime start = parse(input.startAt(), "周期开始时间");
        LocalDateTime end = parse(input.endAt(), "周期结束时间");
        check(start.isBefore(end), "周期开始须早于结束");
        check(input.teamIds() != null && !input.teamIds().isEmpty(), "请选择适用的小组");
        for (Long t : input.teamIds()) {
            check(t != null && memberships.team(projectId, t).isPresent(), "存在无效的小组");
        }
        List<String> indicators = normalizeIndicators(input.indicators());
        int scaleMin = input.scaleMin() == null ? 1 : input.scaleMin();
        int scaleMax = input.scaleMax() == null ? 5 : input.scaleMax();
        check(scaleMin >= 0 && scaleMax > scaleMin, "量表上下限不合法");
        // D10：周期必须明确评分步长并冻结；独立量表可保留小数步长，整数策略要求步长为 1。
        BigDecimal step = input.scoreStep() == null ? BigDecimal.ONE : input.scoreStep().stripTrailingZeros();
        check(step.compareTo(BigDecimal.ZERO) > 0, "评分步长须为正数");
        check(step.stripTrailingZeros().scale() <= 4, "评分步长精度不合法");
        int minValid = input.minValidReviews() == null ? 1 : input.minValidReviews();
        check(minValid >= 1 && minValid <= 50, "最低有效份数须为 1～50");
        String visibility = input.visibility() == null ? "TEACHER" : input.visibility();
        check(Set.of("TEACHER", "MEMBER").contains(visibility), "可见范围不合法");
        long id = reviews.createCycle(projectId, name, start, end,
                mapper.writeValueAsString(input.teamIds()), mapper.writeValueAsString(indicators),
                scaleMin, scaleMax, minValid, visibility, actor.id(), now(), step);
        projects.recordChange(actor.id(), "REVIEW_CYCLE_CREATED", id, "project=" + projectId + ", name=" + name);
        var created = reviews.findCycle(projectId, id).orElseThrow();
        audit.record(projectId, null, "REVIEW_CYCLE", id, "REVIEW_CYCLE_CREATED", actor.id(), null, created, name);
        return created;
    }

    @Transactional
    public PeerReview.Cycle openCycle(AccountProfile actor, long projectId, long cycleId) {
        projectService.lockOwnedProject(actor, projectId);
        var cycle = reviews.findCycle(projectId, cycleId).orElseThrow(CollaborationException::denied);
        check(cycle.status() == PeerReview.Cycle.Status.DRAFT, "仅草稿周期可以开放");
        // 冻结策略：以当前配置生成指纹，开放后不可变（含评分步长）。
        String policy = mapper.writeValueAsString(Map.of(
                "teamIds", cycle.teamIds(), "indicators", cycle.indicators(),
                "scaleMin", cycle.scaleMin(), "scaleMax", cycle.scaleMax(),
                "minValidReviews", cycle.minValidReviews(), "visibility", cycle.visibility(),
                "scoreStep", cycle.scoreStep() == null ? BigDecimal.ONE : cycle.scoreStep()));
        String fingerprint = Hash.sha256(policy);
        if (!reviews.openCycle(projectId, cycleId, policy, fingerprint)) throw conflict();
        projects.recordChange(actor.id(), "REVIEW_CYCLE_OPENED", cycleId, "project=" + projectId);
        var opened = reviews.findCycle(projectId, cycleId).orElseThrow();
        audit.record(projectId, null, "REVIEW_CYCLE", cycleId, "REVIEW_CYCLE_OPENED", actor.id(),
                cycle, opened, "");
        return opened;
    }

    public List<PeerReview.Cycle> listCycles(AccountProfile actor, long projectId) {
        projectService.detail(actor, projectId);
        return reviews.listCycles(projectId);
    }

    @Transactional
    public PeerReview.Receipt submit(AccountProfile actor, long projectId, SubmitInput input) {
        check(input != null && input.cycleId() > 0, "请指定互评周期");
        // D11：先锁定周期行串行化本周期提交，后续锁定读才能看到并发事务已提交的回执。
        reviews.lockCycle(projectId, input.cycleId());
        var cycle = reviews.findCycle(projectId, input.cycleId()).orElseThrow(CollaborationException::denied);
        check(input.teamId() != null && input.teamId() > 0, "请指定所在小组");
        Team team = memberships.team(projectId, input.teamId())
                .filter(t -> t.members().stream().anyMatch(m -> m.accountId() == actor.id() && m.active()))
                .orElseThrow(CollaborationException::denied);
        MemberPair pair = members(team, actor.id(), input.revieweeId());
        check(pair.reviewer().id() != pair.reviewee().id(), "不能对自己互评");
        check(cycle.teamIds().contains(team.id()), "本组不在该互评周期的适用范围");

        String requestKey = required(input.requestKey(), 80, "请求键");
        String payload = payloadHash(cycle.id(), pair.reviewer().id(), pair.reviewee().id(), input.scores(), input.comment());

        // D11/D12：原键重放——该请求键已成功即返回原提交号与时间，不受窗口是否已关闭影响。
        var prior = reviews.receiptForUpdate(cycle.id(), pair.reviewer().id(), requestKey);
        if (prior.isPresent()) {
            var existing = reviews.findSubmissionForUpdate(cycle.id(), pair.reviewer().id(), pair.reviewee().id())
                    .orElseThrow(CollaborationException::denied);
            if (!existing.payloadHash().equals(payload)) throw requestKeyConflict();
            return new PeerReview.Receipt(existing.id(), cycle.id(), "SUBMITTED", existing.submittedAt());
        }

        // D24：新键不得按内容复用旧提交。窗口与业务唯一性都必须重新校验。
        LocalDateTime now = now();
        check(cycle.isOpen(now), "互评窗口未开放或已结束");
        check(reviews.findSubmissionForUpdate(cycle.id(), pair.reviewer().id(), pair.reviewee().id()).isEmpty(),
                "你已经评价过该成员");

        Map<String, BigDecimal> scores = validateScores(cycle, input.scores());
        String comment = optional(input.comment(), 2000, "评语");
        long id = reviews.insertSubmission(cycle.id(), projectId, pair.reviewer().id(), pair.reviewee().id(),
                comment, requestKey, payload, now, scores);
        String response = mapper.writeValueAsString(Map.of("submissionId", id, "cycleId", cycle.id(), "status", "SUBMITTED"));
        reviews.writeReceipt(projectId, actor.id(), "PEER_REVIEW_SUBMIT", requestKey, payload, response, now);
        projects.recordChange(actor.id(), "PEER_REVIEW_SUBMITTED", id, "cycle=" + cycle.id() + ", reviewee=" + pair.reviewee().id());
        audit.record(projectId, team.id(), "PEER_REVIEW", id, "PEER_REVIEW_SUBMITTED", actor.id(), null,
                Map.of("cycleId", cycle.id(), "revieweeId", pair.reviewee().id(), "scores", scores), comment);
        return new PeerReview.Receipt(id, cycle.id(), "SUBMITTED", now);
    }

    /** D11：同键异载荷按设计返回 REQUEST_KEY_CONFLICT。 */
    private CollaborationException requestKeyConflict() {
        return new CollaborationException(Code.INVALID_INPUT, "REQUEST_KEY_CONFLICT",
                "相同请求键的载荷不一致，请使用新的请求键", null);
    }

    private record MemberPair(Membership reviewer, Membership reviewee) {}

    private MemberPair members(Team team, long actorAccount, long revieweeMemberId) {
        Membership reviewer = team.members().stream()
                .filter(m -> m.accountId() == actorAccount && m.active()).findFirst()
                .orElseThrow(CollaborationException::denied);
        Membership reviewee = team.members().stream()
                .filter(m -> m.id() == revieweeMemberId && m.active()).findFirst()
                .orElseThrow(CollaborationException::denied);
        return new MemberPair(reviewer, reviewee);
    }

    private List<String> normalizeIndicators(List<String> indicators) {
        check(indicators != null && !indicators.isEmpty(), "请配置至少一个互评维度");
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String code : indicators) {
            String c = required(code, 32, "维度码");
            check(set.add(c), "维度码重复：" + c);
        }
        return List.copyOf(set);
    }

    private Map<String, BigDecimal> validateScores(PeerReview.Cycle cycle, List<ScoreEntry> entries) {
        check(entries != null && !entries.isEmpty(), "请填写各项评分");
        Map<String, BigDecimal> scores = new LinkedHashMap<>();
        for (ScoreEntry e : entries) {
            check(e != null && e.indicatorCode() != null, "评分维度无效");
            check(cycle.indicators().contains(e.indicatorCode()), "存在不在周期配置中的维度：" + e.indicatorCode());
            check(scores.put(e.indicatorCode(), e.score()) == null, "维度重复评分：" + e.indicatorCode());
        }
        for (String code : cycle.indicators()) check(scores.containsKey(code), "缺少必填维度：" + code);
        for (var e : scores.entrySet()) {
            BigDecimal v = e.getValue();
            check(v != null && v.stripTrailingZeros().scale() <= 4, "评分精度不合法");
            check(v.compareTo(BigDecimal.valueOf(cycle.scaleMin())) >= 0
                    && v.compareTo(BigDecimal.valueOf(cycle.scaleMax())) <= 0,
                    "评分须在 " + cycle.scaleMin() + "～" + cycle.scaleMax() + " 之间");
            // D10：冻结步长校验，整数策略在提交时拒绝小数。
            check(cycle.stepAligned(v), "评分须为量表下限加步长 "
                    + (cycle.scoreStep() == null ? "1" : cycle.scoreStep().stripTrailingZeros().toPlainString())
                    + " 的整数倍");
        }
        return scores;
    }

    private String payloadHash(long cycleId, long reviewerId, long revieweeId,
                               List<ScoreEntry> entries, String comment) {
        List<String> parts = new ArrayList<>();
        parts.add(String.valueOf(cycleId));
        parts.add(String.valueOf(reviewerId));
        parts.add(String.valueOf(revieweeId));
        parts.add(comment == null ? "" : comment.strip());
        if (entries != null) {
            entries.stream().sorted(Comparator.comparing(ScoreEntry::indicatorCode))
                    .forEach(e -> parts.add(e.indicatorCode() + "=" + (e.score() == null ? "" : e.score().stripTrailingZeros().toPlainString())));
        }
        return Hash.sha256(String.join("|", parts));
    }

    private LocalDateTime parse(String text, String field) {
        check(text != null && !text.isBlank(), "请填写" + field);
        try {
            return LocalDateTime.parse(text.trim().replace(' ', 'T'));
        } catch (Exception e) {
            throw new CollaborationException(Code.INVALID_INPUT, field + "格式应为 yyyy-MM-dd HH:mm:ss");
        }
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
