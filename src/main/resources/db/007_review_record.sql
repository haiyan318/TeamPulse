-- UC-08 · 图 3-16、3-30、3-41、3-43。审核与复核记录按操作追加，关联明确成果版本与任务版本。
CREATE TABLE IF NOT EXISTS review_record (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    evidence_id BIGINT NOT NULL,
    evidence_version BIGINT NOT NULL,
    action VARCHAR(16) NOT NULL,
    reviewer_id BIGINT NOT NULL,
    comment VARCHAR(500) NOT NULL DEFAULT '',
    quality_score TINYINT NULL,
    task_row_version BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CHECK (action IN ('SUBMIT','APPROVE','REJECT','REOPEN')),
    CHECK (quality_score IS NULL OR quality_score BETWEEN 1 AND 5),
    FOREIGN KEY (task_id) REFERENCES task(id),
    FOREIGN KEY (evidence_id) REFERENCES evidence(id),
    FOREIGN KEY (reviewer_id) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
