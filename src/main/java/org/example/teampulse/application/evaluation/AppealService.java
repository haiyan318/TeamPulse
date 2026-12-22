package org.example.teampulse.application.evaluation;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.CollaborationException;
import org.example.teampulse.application.collaboration.ProjectService;
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.Appeal;
import org.example.teampulse.domain.Contribution;
import org.example.teampulse.domain.Membership;
import org.example.teampulse.domain.Project;
import org.example.teampulse.domain.Team;
import org.example.teampulse.domain.UserAccount;
import org.example.teampulse.repository.AppealRepository;
import org.example.teampulse.repository.FileStorage;
import org.example.teampulse.repository.MembershipRepository;
import org.example.teampulse.repository.ProjectRepository;
import org.example.teampulse.repository.ResultRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** UC-13 申诉：申请、受理、补证、裁决与修正版发布的衔接。 */
@Service
@Transactional(readOnly = true)
public class AppealService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Set<String> BLOCKED_EXT = Set.of(
            ".exe", ".bat", ".cmd", ".sh", ".ps1", ".msi", ".dll", ".com", ".scr", ".vbs", ".js");
    private static final long MAX_FILE_BYTES = 20L * 1024 * 1024;
    private static final int MAX_MATERIALS = 10;

    private final ProjectService projectService;
    private final ProjectRepository projects;
    private final MembershipRepository memberships;
    private final ResultRepository results;
    private final AppealRepository appeals;
    private final ContributionService contributions;
    private final FileStorage files;
    private final JsonMapper mapper;
    private final AuditRecorder audit;

    public AppealService(ProjectService projectService, ProjectRepository projects,
                         MembershipRepository memberships, ResultRepository results,
                         AppealRepository appeals, ContributionService contributions,
                         FileStorage files, JsonMapper mapper, AuditRecorder audit) {
        this.projectService = projectService;
        this.projects = projects;
        this.memberships = memberships;
        this.results = results;
        this.appeals = appeals;
        this.contributions = contributions;
        this.files = files;
        this.mapper = mapper;
        this.audit = audit;
    }

    public record MaterialInput(String kind, String title, String content, String linkUrl) {}
    public record CreateInput(Long originalResultId, String disputeType, String indicatorCode, String reason,
                              List<MaterialInput> materials, String requestKey) {}
    public record TransitionInput(String comment, Long expectedStatusVersion, String requestKey) {}
    public record RequestInfoInput(String comment, String requiredMaterials, String dueAt,
                                   Long expectedStatusVersion, String requestKey) {}
    public record SupplementInput(String comment, List<MaterialInput> materials,
                                  Long expectedStatusVersion, String requestKey) {}
    public record FileSupplementInput(String title, String comment, Long expectedStatusVersion,
                                      String requestKey, String fileName, String contentType, byte[] bytes) {}
    public record DecisionInput(String decision, String reason, Long expectedStatusVersion,
                                Long expectedBaseResultId, String requestKey, List<Appeal.Adjustment> adjustments,
                                List<Long> overrideAppealIds, Boolean rebase, String dataCutoff,
                                List<Appeal.RebaseDecision> rebaseDecisions) {}
    public record PolicyInput(Integer appealWindowDays, String policyRef, String contactName, String contactEntry) {}

    // ==================== 策略 ====================

    public Appeal.Policy policy(AccountProfile actor, long projectId) {
        projectService.detail(actor, projectId);
        return effectivePolicy(projectId);
    }

    @Transactional
    public Appeal.Policy updatePolicy(AccountProfile actor, long projectId, PolicyInput input) {
        projectService.lockOwnedProject(actor, projectId);
        check(input != null, "请提供申诉策略");
        int days = input.appealWindowDays() == null ? 7 : input.appealWindowDays();
        check(days >= 1 && days <= 90, "申诉窗口须为 1～90 天");
        String ref = optional(input.policyRef(), 255, "规则说明");
        if (ref.isEmpty()) ref = "申诉窗口：原结果最近发布后 " + days + " 天内";
        String contactName = optional(input.contactName(), 64, "联系人显示名");
        if (contactName.isEmpty()) contactName = appeals.courseTeacherName(projectId);
        String contactEntry = required(input.contactEntry(), 255, "课程公开联系入口");
        LocalDateTime now = now();
        Appeal.Policy p = new Appeal.Policy(projectId, days, ref, contactName, contactEntry, actor.id(), now);
        appeals.savePolicy(p);
        audit.record(projectId, null, "PROJECT", projectId, "APPEAL_POLICY_UPDATED", actor.id(),
                null, Map.of("appealWindowDays", days, "policyRef", ref, "contactName", contactName,
                        "contactEntry", contactEntry), "");
        return p;
    }

    /** 未配置时提供可核对的默认值：窗口 7 天，联系入口为课程任课教师。 */
    private Appeal.Policy effectivePolicy(long projectId) {
        return appeals.policy(projectId).orElseGet(() -> new Appeal.Policy(projectId, 7,
                "申诉窗口：原结果最近发布后 7 天内", appeals.courseTeacherName(projectId),
                "请在课程内联系任课教师", null, null));
    }

    // ==================== 申请与查询 ====================

    @Transactional
    public Appeal.View create(AccountProfile actor, long projectId, CreateInput input) {
        var project = lockProject(actor, projectId, false);
        check(input != null && input.originalResultId() != null, "请选择本人已发布的结果");
        String requestKey = key(input.requestKey());
        List<Membership> mine = ownMemberships(projectId, actor.id());
        check(!mine.isEmpty(), "请先加入项目小组");
        var result = results.result(input.originalResultId()).orElseThrow(CollaborationException::denied);
        long membershipId = mine.stream().map(Membership::id).filter(id -> id == result.memberId()).findFirst()
                .orElseThrow(CollaborationException::denied);
        check(result.projectId() == projectId, "申诉结果不属于该项目");
        check(result.status() == Contribution.ResultStatus.PUBLISHED, "只能对本人已发布结果发起申诉");
        var publication = results.publication(result.id()).orElseThrow(CollaborationException::denied);
        String reason = required(input.reason(), 2000, "申诉理由");
        String disputeType = input.disputeType() == null ? (input.indicatorCode() == null ? "OVERALL" : "INDICATOR")
                : input.disputeType().strip().toUpperCase();
        check(Set.of("OVERALL", "INDICATOR").contains(disputeType), "争议类型只能为整体或单项指标");
        String indicator = null;
        if ("INDICATOR".equals(disputeType)) {
            indicator = required(input.indicatorCode(), 32, "争议指标");
            check(Contribution.INDICATORS.contains(indicator), "争议指标不合法");
        }
        String disputeKey = "OVERALL".equals(disputeType) ? "OVERALL" : "INDICATOR:" + indicator;
        List<MaterialInput> materials = normalizeMaterials(input.materials(), true);
        String payload = Hash.sha256(String.join("|", String.valueOf(result.id()), disputeKey, reason,
                canonicalMaterials(materials)));
        // D 侧幂等表：先查回执；同键同载荷返回冻结响应，同键异载荷严格拒绝。
        var prior = results.receiptPayload(projectId, actor.id(), "APPEAL_CREATE", requestKey);
        if (prior.isPresent()) {
            if (!prior.get()[0].equals(payload)) throw requestKeyConflict();
            return viewFromReceipt(prior.get()[1]);
        }
        // 新键命中同一争议时只打开原工单，不追加材料；即使新建窗口已关闭也可查询。
        var existing = appeals.findByDispute(result.id(), membershipId, disputeKey);
        if (existing.isPresent()) {
            return view(actor, project, existing.get());
        }

        Appeal.Policy policy = effectivePolicy(projectId);
        LocalDateTime now = now();
        LocalDateTime windowEndsAt = publication.publishedAt().plusDays(policy.appealWindowDays());
        if (now.isAfter(windowEndsAt)) {
            throw new CollaborationException(Code.CONFLICT, "APPEAL_WINDOW_CLOSED",
                    "本次申诉已超过课程规定的申诉窗口", Map.of("appealPolicy", policy,
                    "contactEntry", Map.of("name", policy.contactName(), "entry", policy.contactEntry())));
        }
        long teamId = mine.stream().filter(m -> m.id() == membershipId).findFirst().map(Membership::teamId)
                .orElseThrow(CollaborationException::denied);
        Appeal.Row row = new Appeal.Row(0, projectId, result.cycleId(), result.id(), membershipId,
                actor.id(), actor.username(), disputeKey, Appeal.DisputeType.valueOf(disputeType), indicator,
                reason, policy.policyRef(), policy.appealWindowDays(), policy.contactName(), policy.contactEntry(),
                Appeal.Status.PENDING, 1, "", null, null, null, null, now, now);
        long appealId;
        try {
            appealId = appeals.insertAppeal(row);
        } catch (DuplicateKeyException race) {
            // 项目行锁通常已串行化；仍保留唯一键兜底，返回已存在的原工单。
            return view(actor, project, appeals.findByDispute(result.id(), membershipId, disputeKey)
                    .orElseThrow(CollaborationException::conflict));
        }
        // 初始材料在申请时写入，handle_id 为空；只有后续受理/补证/裁决动作进入处理记录。
        for (MaterialInput m : materials) {
            insertMaterial(appealId, m, null, actor, now);
        }
        Appeal.Row saved = appeals.find(projectId, appealId).orElseThrow();
        audit.record(projectId, teamId, "APPEAL", appealId, "APPEAL_CREATED", actor.id(), null,
                Map.of("originalResultId", result.id(), "disputeKey", disputeKey, "status", "PENDING"), reason);
        Appeal.View view = view(actor, project, saved);
        results.writeReceipt(projectId, actor.id(), "APPEAL_CREATE", requestKey, payload,
                mapper.writeValueAsString(view), now);
        return view;
    }

    public List<Appeal.View> list(AccountProfile actor, long projectId, Long cycleId, Long memberId,
                                  Appeal.Status status) {
        var project = projectService.detail(actor, projectId);
        List<Appeal.Row> rows = appeals.list(projectId, cycleId, null, status);
        boolean teacher = actor.role() == UserAccount.Role.TEACHER;
        List<Long> mine = ownMemberships(projectId, actor.id()).stream().map(Membership::id).toList();
        if (!teacher) {
            if (memberId != null) {
                check(mine.contains(memberId), "只能查看本人的申诉记录");
            }
            rows = rows.stream().filter(r -> r.applicantAccountId() == actor.id()).toList();
        } else if (memberId != null) {
            final Long filter = memberId;
            rows = rows.stream().filter(r -> r.memberId() == filter).toList();
        }
        List<Appeal.View> out = new ArrayList<>();
        for (Appeal.Row r : rows) out.add(view(actor, project, r));
        return out;
    }

    public Appeal.View detail(AccountProfile actor, long projectId, long appealId) {
        var project = projectService.detail(actor, projectId);
        var row = appeals.find(projectId, appealId).orElseThrow(CollaborationException::denied);
        authorizeDetail(project, row, actor);
        return view(actor, project, row);
    }

    private void authorizeDetail(Project project, Appeal.Row row, AccountProfile actor) {
        if (actor.role() == UserAccount.Role.TEACHER) return;
        if (row.applicantAccountId() != actor.id()) throw denied();
    }

    // ==================== 受理、要求补证、补证 ====================

    @Transactional
    public Appeal.View accept(AccountProfile actor, long projectId, long appealId, TransitionInput input) {
        var project = lockProject(actor, projectId, true);
        var row = appeals.lock(projectId, appealId).orElseThrow(CollaborationException::denied);
        checkTeacher(actor, row);
        String requestKey = key(input == null ? null : input.requestKey());
        String comment = optional(input == null ? null : input.comment(), 2000, "受理意见");
        long expected = expectedVersion(input == null ? null : input.expectedStatusVersion());
        String payload = Hash.sha256("ACCEPT|" + appealId + "|" + expected + "|" + comment);
        var receipt = receipt(projectId, actor, "APPEAL_ACCEPT", requestKey, payload);
        if (receipt != null) return receipt;
        checkVersion(row, expected);
        check(row.status() == Appeal.Status.PENDING, "仅待处理工单可以受理");
        long next = expected + 1;
        if (!appeals.updateStatus(appealId, expected, Appeal.Status.PROCESSING, "", null, now())) throw conflict();
        appeals.insertHandle(appealId, Appeal.HandleAction.ACCEPT, Appeal.Status.PENDING,
                Appeal.Status.PROCESSING, comment, "", next, actor.id(), now());
        audit.record(projectId, teamIdOf(projectId, row.memberId()), "APPEAL", appealId, "APPEAL_ACCEPTED",
                actor.id(), Map.of("status", row.status().name()), Map.of("status", "PROCESSING"), comment);
        Appeal.View view = view(actor, project, appeals.find(projectId, appealId).orElseThrow());
        writeReceipt(projectId, actor, "APPEAL_ACCEPT", requestKey, payload, view, now());
        return view;
    }

    @Transactional
    public Appeal.View requestInfo(AccountProfile actor, long projectId, long appealId, RequestInfoInput input) {
        var project = lockProject(actor, projectId, true);
        var row = appeals.lock(projectId, appealId).orElseThrow(CollaborationException::denied);
        checkTeacher(actor, row);
        check(input != null, "请提供补证要求");
        String requestKey = key(input.requestKey());
        long expected = expectedVersion(input.expectedStatusVersion());
        String comment = required(input.comment(), 2000, "要求补证理由");
        String requiredMaterials = required(input.requiredMaterials(), 1000, "所需材料");
        LocalDateTime due = parse(input.dueAt(), "补证期限");
        LocalDateTime now = now();
        check(due.isAfter(now), "补证期限须晚于当前时间");
        check(!due.isAfter(now.plusDays(365)), "补证期限不能超过一年");
        String payload = Hash.sha256("REQUEST_INFO|" + appealId + "|" + expected + "|" + comment + "|"
                + requiredMaterials + "|" + due);
        var receipt = receipt(projectId, actor, "APPEAL_REQUEST_INFO", requestKey, payload);
        if (receipt != null) return receipt;
        checkVersion(row, expected);
        if (row.status() != Appeal.Status.PENDING && row.status() != Appeal.Status.PROCESSING) {
            throw new CollaborationException(Code.CONFLICT, "APPEAL_STATUS_CONFLICT",
                    "当前状态不能要求补证", Map.of("currentStatus", row.status().name(),
                    "currentStatusVersion", row.statusVersion()));
        }
        long next = expected + 1;
        if (!appeals.updateStatus(appealId, expected, Appeal.Status.NEEDS_INFO, requiredMaterials, due, now)) {
            throw conflict();
        }
        appeals.insertHandle(appealId, Appeal.HandleAction.REQUEST_INFO, row.status(),
                Appeal.Status.NEEDS_INFO, comment, requiredMaterials, next, actor.id(), now);
        audit.record(projectId, teamIdOf(projectId, row.memberId()), "APPEAL", appealId,
                "APPEAL_INFO_REQUESTED", actor.id(), Map.of("status", row.status().name()),
                Map.of("status", "NEEDS_INFO", "supplementDueAt", due.toString(), "requiredMaterials", requiredMaterials),
                comment);
        Appeal.View view = view(actor, project, appeals.find(projectId, appealId).orElseThrow());
        writeReceipt(projectId, actor, "APPEAL_REQUEST_INFO", requestKey, payload, view, now);
        return view;
    }

    @Transactional
    public Appeal.View supplement(AccountProfile actor, long projectId, long appealId, SupplementInput input) {
        var project = lockProject(actor, projectId, false);
        var row = appeals.lock(projectId, appealId).orElseThrow(CollaborationException::denied);
        checkApplicant(actor, row);
        check(input != null, "请提供补证材料");
        String requestKey = key(input.requestKey());
        long expected = expectedVersion(input.expectedStatusVersion());
        String comment = optional(input.comment(), 2000, "补证说明");
        List<MaterialInput> materials = normalizeMaterials(input.materials(), true);
        String payload = Hash.sha256("SUPPLEMENT|" + appealId + "|" + expected + "|" + comment + "|"
                + canonicalMaterials(materials));
        var receipt = receipt(projectId, actor, "APPEAL_SUPPLEMENT", requestKey, payload);
        if (receipt != null) return receipt;
        checkVersion(row, expected);
        check(row.status() == Appeal.Status.NEEDS_INFO, "仅待补充工单可以补交材料");
        LocalDateTime now = now();
        if (row.supplementDueAt() == null || now.isAfter(row.supplementDueAt())) {
            throw new CollaborationException(Code.CONFLICT, "APPEAL_SUPPLEMENT_EXPIRED",
                    "补证期限已到，当前工单不能继续补交材料", Map.of("supplementDueAt",
                    row.supplementDueAt() == null ? "" : row.supplementDueAt().toString()));
        }
        long next = expected + 1;
        long handleId = appeals.insertHandle(appealId, Appeal.HandleAction.SUPPLEMENT,
                Appeal.Status.NEEDS_INFO, Appeal.Status.PROCESSING, comment, "", next, actor.id(), now);
        for (MaterialInput m : materials) insertMaterial(appealId, m, handleId, actor, now);
        if (!appeals.updateStatus(appealId, expected, Appeal.Status.PROCESSING, "", null, now())) throw conflict();
        audit.record(projectId, teamIdOf(projectId, row.memberId()), "APPEAL", appealId,
                "APPEAL_SUPPLEMENTED", actor.id(), Map.of("status", "NEEDS_INFO"),
                Map.of("status", "PROCESSING", "materials", materials.size()), comment);
        Appeal.View view = view(actor, project, appeals.find(projectId, appealId).orElseThrow());
        writeReceipt(projectId, actor, "APPEAL_SUPPLEMENT", requestKey, payload, view, now);
        return view;
    }

    @Transactional
    public Appeal.View supplementFile(AccountProfile actor, long projectId, long appealId,
                                      FileSupplementInput input) {
        var project = lockProject(actor, projectId, false);
        var row = appeals.lock(projectId, appealId).orElseThrow(CollaborationException::denied);
        checkApplicant(actor, row);
        check(input != null, "请选择补证文件");
        String requestKey = key(input.requestKey());
        long expected = expectedVersion(input.expectedStatusVersion());
        String title = required(input.title(), 128, "材料标题");
        String comment = optional(input.comment(), 2000, "补证说明");
        check(input.bytes() != null && input.bytes().length > 0, "请上传非空补证文件");
        check(input.bytes().length <= MAX_FILE_BYTES, "补证文件不能超过 20 MB");
        String fileName = required(input.fileName(), 255, "文件名");
        String lower = fileName.toLowerCase();
        for (String ext : BLOCKED_EXT) check(!lower.endsWith(ext), "不支持上传可执行脚本文件");
        String contentType = input.contentType() == null || input.contentType().isBlank()
                ? "application/octet-stream" : input.contentType().strip();
        String payload = Hash.sha256("SUPPLEMENT_FILE|" + appealId + "|" + expected + "|" + comment + "|"
                + title + "|" + fileName + "|" + Hash.sha256(new String(input.bytes(), java.nio.charset.StandardCharsets.ISO_8859_1)));
        var receipt = receipt(projectId, actor, "APPEAL_SUPPLEMENT", requestKey, payload);
        if (receipt != null) return receipt;
        checkVersion(row, expected);
        check(row.status() == Appeal.Status.NEEDS_INFO, "仅待补充工单可以补交材料");
        LocalDateTime now = now();
        if (row.supplementDueAt() == null || now.isAfter(row.supplementDueAt())) {
            throw new CollaborationException(Code.CONFLICT, "APPEAL_SUPPLEMENT_EXPIRED",
                    "补证期限已到，当前工单不能继续补交材料", Map.of("supplementDueAt",
                    row.supplementDueAt() == null ? "" : row.supplementDueAt().toString()));
        }
        var stored = files.store("appeal", projectId, fileName, contentType, input.bytes());
        try {
            long next = expected + 1;
            long handleId = appeals.insertHandle(appealId, Appeal.HandleAction.SUPPLEMENT,
                    Appeal.Status.NEEDS_INFO, Appeal.Status.PROCESSING, comment, "", next, actor.id(), now);
            insertFile(appealId, handleId, title, stored, actor, now);
            if (!appeals.updateStatus(appealId, expected, Appeal.Status.PROCESSING, "", null, now())) throw conflict();
            audit.record(projectId, teamIdOf(projectId, row.memberId()), "APPEAL", appealId,
                    "APPEAL_SUPPLEMENTED", actor.id(), Map.of("status", "NEEDS_INFO"),
                    Map.of("status", "PROCESSING", "fileName", fileName), comment);
            Appeal.View view = view(actor, project, appeals.find(projectId, appealId).orElseThrow());
            writeReceipt(projectId, actor, "APPEAL_SUPPLEMENT", requestKey, payload, view, now);
            return view;
        } catch (RuntimeException e) {
            files.deleteQuietly(stored.storageKey());
            throw e;
        }
    }

    // ==================== 裁决 ====================

    @Transactional
    public Appeal.View decide(AccountProfile actor, long projectId, long appealId, DecisionInput input) {
        var project = lockProject(actor, projectId, true);
        Appeal.Row initial = appeals.find(projectId, appealId).orElseThrow(CollaborationException::denied);
        checkTeacher(actor, initial);
        check(input != null, "请提供裁决内容");
        String requestKey = key(input.requestKey());
        long expected = expectedVersion(input.expectedStatusVersion());
        String reason = required(input.reason(), 2000, "裁决理由");
        String decision = input.decision() == null ? "" : input.decision().strip().toUpperCase();
        check(Set.of("ACCEPT", "REJECT").contains(decision), "裁决只能为接受或驳回");
        List<Appeal.Adjustment> adjustments = input.adjustments() == null ? List.of() : input.adjustments();
        List<Long> overrides = input.overrideAppealIds() == null ? List.of() : input.overrideAppealIds();
        boolean rebase = Boolean.TRUE.equals(input.rebase());
        String dataCutoff = input.dataCutoff();
        List<Appeal.RebaseDecision> rebaseDecisions = input.rebaseDecisions() == null ? List.of()
                : input.rebaseDecisions();
        String base = "DECISION|" + appealId + "|" + decision + "|" + expected + "|"
                + (input.expectedBaseResultId() == null ? "" : input.expectedBaseResultId())
                + "|" + reason + "|" + canonicalAdjustments(adjustments)
                + "|" + overrides + "|" + rebase + "|" + dataCutoff;
        String payload = Hash.sha256(base + "|" + canonicalRebaseDecisions(rebaseDecisions));
        String legacyPayload = rebaseDecisions.isEmpty() ? Hash.sha256(base) : null;
        var receipt = decisionReceipt(projectId, actor, requestKey, payload, legacyPayload);
        if (receipt != null) return receipt;

        // 先读取工单取得范围，再按「评价范围 → 工单」顺序加锁，锁内复验回执与版本。
        results.lockScope(projectId, initial.cycleId(), initial.memberId());
        Appeal.Row row = appeals.lock(projectId, appealId).orElseThrow(CollaborationException::denied);
        receipt = decisionReceipt(projectId, actor, requestKey, payload, legacyPayload);
        if (receipt != null) return receipt;
        checkTeacher(actor, row);
        checkVersion(row, expected);
        LocalDateTime now = now();
        boolean expiredNeedsInfo = row.status() == Appeal.Status.NEEDS_INFO
                && row.supplementDueAt() != null && now.isAfter(row.supplementDueAt());
        if ("REJECT".equals(decision)) {
            check(row.status() == Appeal.Status.PROCESSING || expiredNeedsInfo,
                    "仅处理中或补证超期工单可以驳回");
        } else {
            check(row.status() == Appeal.Status.PROCESSING, "仅处理中工单可以接受并修正");
        }

        long next = expected + 1;
        if ("REJECT".equals(decision)) {
            check(adjustments.isEmpty(), "驳回时不能修改分项");
            if (!appeals.decide(appealId, expected, Appeal.Status.REJECTED, null, null, now)) throw conflict();
            appeals.insertHandle(appealId, Appeal.HandleAction.REJECT_APPEAL, row.status(),
                    Appeal.Status.REJECTED, reason, "", next, actor.id(), now);
            audit.record(projectId, teamIdOf(projectId, row.memberId()), "APPEAL", appealId,
                    "APPEAL_REJECTED", actor.id(), Map.of("status", row.status().name()),
                    Map.of("status", "REJECTED", "reason", reason), reason);
            Appeal.View view = view(actor, project, appeals.find(projectId, appealId).orElseThrow());
            writeReceipt(projectId, actor, "APPEAL_DECISION", requestKey, payload, view, now);
            return view;
        }

        check(input.expectedBaseResultId() != null, "接受申诉须提供当前工作基线");
        var scope = results.scope(projectId, row.cycleId(), row.memberId());
        if (scope.currentWorkResultId() == null || !scope.currentWorkResultId().equals(input.expectedBaseResultId())) {
            throw new CollaborationException(Code.CONFLICT, "BASE_VERSION_CONFLICT",
                    "当前工作基线已变化，请刷新复核后再提交", baseConflictDetail(scope.currentWorkResultId()));
        }
        long baseId = input.expectedBaseResultId();
        // 先落本次裁决处理记录，修正版本才能在 delta_json 中引用明确的 handleId。
        long handleId = appeals.insertHandle(appealId, Appeal.HandleAction.ACCEPT_APPEAL,
                Appeal.Status.PROCESSING, Appeal.Status.ACCEPTED, reason, "", next, actor.id(), now);
        Contribution.Result revised = contributions.applyAppealRevision(actor, projectId, row.cycleId(),
                row.memberId(), baseId, appealId, reason, adjustments, overrides, rebase, dataCutoff,
                rebaseDecisions, handleId);
        if (!appeals.decide(appealId, expected, Appeal.Status.ACCEPTED, baseId, revised.id(), now)) {
            throw conflict();
        }
        audit.record(projectId, teamIdOf(projectId, row.memberId()), "APPEAL", appealId,
                "APPEAL_ACCEPTED_BY_DECISION", actor.id(), Map.of("status", "PROCESSING"),
                Map.of("status", "ACCEPTED", "newResultId", revised.id(), "baseResultId", baseId,
                        "handleId", handleId, "resultStatus", revised.status().name()), reason);
        Appeal.View view = view(actor, project, appeals.find(projectId, appealId).orElseThrow());
        writeReceipt(projectId, actor, "APPEAL_DECISION", requestKey, payload, view, now);
        return view;
    }

    // ==================== 文件与辅助 ====================

    public Appeal.Download downloadEvidence(AccountProfile actor, long projectId, long appealId, long evidenceId) {
        var project = projectService.detail(actor, projectId);
        var row = appeals.find(projectId, appealId).orElseThrow(CollaborationException::denied);
        authorizeDetail(project, row, actor);
        var evidence = appeals.evidence(projectId, appealId, evidenceId)
                .orElseThrow(CollaborationException::denied);
        check(evidence.kind() == Appeal.EvidenceKind.FILE, "只有文件材料可以下载");
        byte[] bytes = files.read(evidence.storageKey());
        return new Appeal.Download(evidence.fileName(), evidence.contentType(), bytes);
    }

    private Project lockProject(AccountProfile actor, long projectId, boolean teacherOnly) {
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        projectService.detail(actor, projectId);
        if (teacherOnly && actor.role() != UserAccount.Role.TEACHER) throw denied();
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        return project;
    }

    private void checkTeacher(AccountProfile actor, Appeal.Row row) {
        if (actor.role() != UserAccount.Role.TEACHER) throw denied();
        if (row.applicantAccountId() == actor.id()) throw new CollaborationException(Code.FORBIDDEN,
                "教师不得裁决本人申请");
    }

    private void checkApplicant(AccountProfile actor, Appeal.Row row) {
        if (row.applicantAccountId() != actor.id()) throw denied();
    }

    private List<Membership> ownMemberships(long projectId, long accountId) {
        List<Membership> out = new ArrayList<>();
        for (Team t : memberships.teams(projectId, accountId, 0, 100)) {
            for (Membership m : t.members()) {
                if (m.active() && m.accountId() == accountId) out.add(m);
            }
        }
        return out;
    }

    private Long teamIdOf(long projectId, long memberId) {
        for (Team t : memberships.teams(projectId, null, 0, 1000)) {
            if (t.members().stream().anyMatch(m -> m.id() == memberId)) return t.id();
        }
        return null;
    }

    private List<MaterialInput> normalizeMaterials(List<MaterialInput> raw, boolean required) {
        check(raw != null && !raw.isEmpty(), "请至少提供一项申诉材料");
        check(raw.size() <= MAX_MATERIALS, "每次最多提交 " + MAX_MATERIALS + " 项材料");
        List<MaterialInput> out = new ArrayList<>();
        for (MaterialInput m : raw) {
            check(m != null, "材料不能为空");
            String kind = m.kind() == null ? "TEXT" : m.kind().strip().toUpperCase();
            String title = required(m.title(), 128, "材料标题");
            String content = null;
            String link = null;
            if ("TEXT".equals(kind)) {
                content = required(m.content(), 4000, "材料内容");
            } else if ("LINK".equals(kind)) {
                link = required(m.linkUrl(), 512, "材料链接");
                validateUrl(link);
            } else {
                throw new CollaborationException(Code.INVALID_INPUT, "材料类型只能为 TEXT 或 LINK");
            }
            out.add(new MaterialInput(kind, title, content, link));
        }
        return out;
    }

    private void insertMaterial(long appealId, MaterialInput m, Long handleId, AccountProfile actor,
                                LocalDateTime now) {
        Appeal.Evidence e = new Appeal.Evidence(0, appealId, handleId, Appeal.EvidenceKind.valueOf(m.kind()),
                m.title(), "TEXT".equals(m.kind()) ? m.content() : null,
                "LINK".equals(m.kind()) ? m.linkUrl() : null,
                null, null, null, null, null, actor.id(), actor.username(), now);
        appeals.insertEvidence(appealId, e);
    }

    private void insertFile(long appealId, Long handleId, String title, FileStorage.Stored stored,
                            AccountProfile actor, LocalDateTime now) {
        Appeal.Evidence e = new Appeal.Evidence(0, appealId, handleId, Appeal.EvidenceKind.FILE, title,
                null, null, stored.storageKey(), stored.fileName(), stored.contentType(), stored.size(),
                stored.sha256(), actor.id(), actor.username(), now);
        appeals.insertEvidence(appealId, e);
    }

    private Appeal.View view(AccountProfile actor, Project project, Appeal.Row row) {
        boolean teacher = actor.role() == UserAccount.Role.TEACHER;
        boolean applicant = row.applicantAccountId() == actor.id();
        LocalDateTime now = now();
        var original = results.result(row.originalResultId()).orElse(null);
        var publication = results.publication(row.originalResultId()).orElse(null);
        LocalDateTime windowEndsAt = publication == null ? null
                : publication.publishedAt().plusDays(row.appealWindowDays());
        List<Appeal.Evidence> evidence = appeals.evidence(row.id());
        List<Appeal.Handle> handles = appeals.handles(row.id());
        Appeal.Policy policy = new Appeal.Policy(row.projectId(), row.appealWindowDays(), row.policyRef(),
                row.contactName(), row.contactEntry(), null, null);
        return new Appeal.View(row.id(), row.projectId(), row.cycleId(), row.originalResultId(), row.memberId(),
                row.applicantName(), row.disputeKey(), row.disputeType(), row.indicatorCode(), row.reason(),
                row.policyRef(), row.status(), row.statusVersion(), row.requiredMaterials(),
                row.supplementDueAt(), row.createdAt(), row.updatedAt(),
                teacher ? row.acceptedBaseResultId() : null, row.latestAppealRevisionId(),
                row.publishedAppealResultId(), summary(row.originalResultId(), false),
                summary(row.latestAppealRevisionId(), !teacher),
                summary(row.publishedAppealResultId(), false),
                policy, windowEndsAt != null && !now.isAfter(windowEndsAt), windowEndsAt,
                evidence, handles,
                teacher ? contributions.currentAppealResolutions(row.projectId(), row.cycleId(), row.memberId())
                        : List.of(),
                applicant && row.status() == Appeal.Status.NEEDS_INFO && row.supplementDueAt() != null
                        && !now.isAfter(row.supplementDueAt()),
                teacher && (row.status() == Appeal.Status.PENDING || row.status() == Appeal.Status.PROCESSING),
                teacher && (row.status() == Appeal.Status.PROCESSING
                        || (row.status() == Appeal.Status.NEEDS_INFO && row.supplementDueAt() != null
                        && now.isAfter(row.supplementDueAt()))),
                teacher ? currentWork(row) : null);
    }

    private Contribution.CurrentWork currentWork(Appeal.Row row) {
        var scope = results.scope(row.projectId(), row.cycleId(), row.memberId());
        if (scope.currentWorkResultId() == null) return new Contribution.CurrentWork(null, null, null, false);
        var r = results.result(scope.currentWorkResultId()).orElse(null);
        if (r == null) return new Contribution.CurrentWork(null, null, null, false);
        return new Contribution.CurrentWork(r.id(), r.versionNo(), r.status(),
                r.status() == Contribution.ResultStatus.DRAFT);
    }

    private Appeal.ResultSummary summary(Long resultId, boolean hideUnpublished) {
        if (resultId == null) return null;
        var r = results.result(resultId).orElse(null);
        if (r == null) return null;
        var pub = results.publication(resultId).orElse(null);
        BigDecimal score = r.displayScore();
        if (hideUnpublished && r.status() != Contribution.ResultStatus.PUBLISHED) score = null;
        return new Appeal.ResultSummary(r.id(), r.versionNo(), r.status().name(), score,
                pub == null ? null : pub.publishedAt(), r.createdAt());
    }

    private Map<String, Object> baseConflictDetail(Long currentWorkResultId) {
        Map<String, Object> detail = new LinkedHashMap<>();
        if (currentWorkResultId == null) {
            detail.put("currentWorkResultId", null);
            detail.put("currentWorkVersionNo", null);
            detail.put("currentWorkStatus", null);
            detail.put("currentWorkPublishable", false);
            return detail;
        }
        var r = results.result(currentWorkResultId).orElse(null);
        detail.put("currentWorkResultId", currentWorkResultId);
        detail.put("currentWorkVersionNo", r == null ? null : r.versionNo());
        detail.put("currentWorkStatus", r == null ? null : r.status().name());
        detail.put("currentWorkPublishable", r != null && r.status() == Contribution.ResultStatus.DRAFT);
        return detail;
    }

    /**
     * U02：旧版裁决回执末尾没有空 rebaseDecisions 分隔符。仅在本次规范化决定列表为空时，
     * 额外接受旧格式哈希；当前格式仍照常匹配，非同载荷继续拒绝。
     */
    private Appeal.View decisionReceipt(long projectId, AccountProfile actor, String requestKey,
                                        String payload, String legacyPayload) {
        var prior = results.receiptPayload(projectId, actor.id(), "APPEAL_DECISION", requestKey);
        if (prior.isEmpty()) return null;
        String[] row = prior.get();
        boolean currentMatch = payload.equals(row[0]);
        boolean oldMatch = legacyPayload != null && legacyPayload.equals(row[0]);
        if (!currentMatch && !oldMatch) throw requestKeyConflict();
        return viewFromReceipt(row[1]);
    }

    private Appeal.View receipt(long projectId, AccountProfile actor, String operation, String requestKey,
                                String payload) {
        var prior = results.receiptPayload(projectId, actor.id(), operation, requestKey);
        if (prior.isPresent()) {
            if (!prior.get()[0].equals(payload)) throw requestKeyConflict();
            return viewFromReceipt(prior.get()[1]);
        }
        return null;
    }

    private void writeReceipt(long projectId, AccountProfile actor, String operation, String requestKey,
                              String payload, Appeal.View view, LocalDateTime now) {
        results.writeReceipt(projectId, actor.id(), operation, requestKey, payload,
                mapper.writeValueAsString(view), now);
    }

    private Appeal.View viewFromReceipt(String json) {
        return mapper.readValue(json, Appeal.View.class);
    }

    private void checkVersion(Appeal.Row row, long expected) {
        if (row.statusVersion() != expected) {
            throw new CollaborationException(Code.CONFLICT, "APPEAL_STATUS_CONFLICT",
                    "工单状态版本已变化，请重新读取后再操作", Map.of("currentStatus", row.status().name(),
                    "currentStatusVersion", row.statusVersion()));
        }
    }

    private static long expectedVersion(Long v) {
        check(v != null && v > 0, "请提供工单状态版本");
        return v;
    }

    private static String key(String raw) {
        String key = required(raw, 80, "请求键");
        check(KEY.matcher(key).matches(), "请求键格式错误");
        return key;
    }

    private static CollaborationException requestKeyConflict() {
        return new CollaborationException(Code.CONFLICT, "REQUEST_KEY_CONFLICT",
                "相同请求键的载荷不一致，请使用新的请求键", null);
    }

    private static String canonicalMaterials(List<MaterialInput> materials) {
        StringBuilder sb = new StringBuilder();
        for (MaterialInput m : materials) {
            sb.append(m.kind()).append(':').append(m.title()).append(':').append(m.content()).append(':')
                    .append(m.linkUrl()).append(';');
        }
        return sb.toString();
    }

    private static String canonicalAdjustments(List<Appeal.Adjustment> adjustments) {
        StringBuilder sb = new StringBuilder();
        for (Appeal.Adjustment a : adjustments) {
            sb.append(a.indicatorCode()).append(':').append(a.newScore()).append(':').append(a.reason()).append(';');
        }
        return sb.toString();
    }

    private static String canonicalRebaseDecisions(List<Appeal.RebaseDecision> decisions) {
        StringBuilder sb = new StringBuilder();
        for (Appeal.RebaseDecision d : decisions) {
            sb.append(d.appealId()).append(':').append(d.decision() == null ? "" : d.decision().toUpperCase())
                    .append(';');
        }
        return sb.toString();
    }

    private static void validateUrl(String raw) {
        try {
            URI uri = URI.create(raw);
            check(uri.getScheme() != null && Set.of("http", "https").contains(uri.getScheme().toLowerCase())
                    && uri.getHost() != null, "材料链接仅支持 http 或 https 地址");
        } catch (IllegalArgumentException e) {
            throw new CollaborationException(Code.INVALID_INPUT, "材料链接格式无效");
        }
    }

    private static LocalDateTime parse(String text, String field) {
        check(text != null && !text.isBlank(), "请填写" + field);
        try {
            return LocalDateTime.parse(text.strip().replace(' ', 'T'));
        } catch (Exception e) {
            throw new CollaborationException(Code.INVALID_INPUT, field + "格式应为 yyyy-MM-dd HH:mm:ss");
        }
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
