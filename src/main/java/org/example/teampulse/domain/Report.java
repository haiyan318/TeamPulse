package org.example.teampulse.domain;

import java.time.LocalDate;
import java.time.LocalDateTime;
import tools.jackson.databind.JsonNode;

/** UC-14 报告：异步任务、固定引用与下载文件的持久化视图。 */
public final class Report {
    private Report() {}

    public enum Type { WEEKLY, FINAL }

    public enum Status { PENDING, GENERATING, SUCCEEDED, FAILED }

    /** 数据库任务行。 */
    public record Job(
            long id, String reportId, long projectId, long cycleId, Long teamId,
            Type reportType, LocalDate periodStart, LocalDate periodEnd, String dataRange,
            String title, long requestedBy, String requestKey, String payloadHash,
            Status status, String errorMessage, String progressJson, String riskJson, String reportPayloadJson,
            String fileKey, String fileName, Long fileSize, String fileSha256,
            LocalDateTime createdAt, LocalDateTime startedAt, LocalDateTime completedAt, LocalDateTime generatedAt) {}

    /** 列表视图，不携带报告内容。 */
    public record Summary(
            long id, String reportId, long projectId, long cycleId, Long teamId,
            String reportType, LocalDate periodStart, LocalDate periodEnd, String dataRange,
            String title, String status, String errorMessage, LocalDateTime createdAt,
            LocalDateTime completedAt, LocalDateTime generatedAt, String fileName, Long fileSize,
            boolean downloadable) {}

    /** 前端查询视图：不暴露存储键；未成功时 downloadable=false。 */
    public record View(
            long id, String reportId, long projectId, long cycleId, Long teamId,
            String reportType, LocalDate periodStart, LocalDate periodEnd, String dataRange,
            String title, String status, String errorMessage,
            LocalDateTime createdAt, LocalDateTime startedAt, LocalDateTime completedAt,
            LocalDateTime generatedAt, String fileName, Long fileSize, String fileSha256,
            boolean downloadable, Contribution.FixedReport fixedReport, JsonNode content, JsonNode risks) {}

    public record CreateInput(long cycleId, Long teamId, String reportType, LocalDate periodStart,
                              LocalDate periodEnd, String dataRange, String title, String requestKey) {}

    public record Download(String fileName, String contentType, byte[] bytes) {}
}
