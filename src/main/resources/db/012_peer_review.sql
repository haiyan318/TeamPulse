-- UC-11 · R12 互评周期、冻结策略、互评提交与写入回执。评分输入与贡献结果在 R13~R15 追加。
CREATE TABLE IF NOT EXISTS review_cycle (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    name VARCHAR(64) NOT NULL,
    start_at DATETIME(6) NOT NULL,
    end_at DATETIME(6) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    team_ids_json TEXT NOT NULL,
    indicators_json TEXT NOT NULL,
    scale_min INT NOT NULL DEFAULT 1,
    scale_max INT NOT NULL DEFAULT 5,
    min_valid_reviews INT NOT NULL DEFAULT 1,
    visibility VARCHAR(16) NOT NULL DEFAULT 'TEACHER',
    policy_json TEXT NOT NULL,
    policy_fingerprint CHAR(64) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    UNIQUE (project_id, id),
    CHECK (status IN ('DRAFT','OPEN','CLOSED')),
    CHECK (start_at < end_at),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (created_by) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS peer_review_submission (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    cycle_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    reviewer_id BIGINT NOT NULL,
    reviewee_id BIGINT NOT NULL,
    comment VARCHAR(2000) NOT NULL DEFAULT '',
    request_key VARCHAR(80) NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    submitted_at DATETIME(6) NOT NULL,
    UNIQUE (cycle_id, reviewer_id, reviewee_id),
    UNIQUE (cycle_id, reviewer_id, request_key),
    FOREIGN KEY (cycle_id) REFERENCES review_cycle(id),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (reviewer_id) REFERENCES membership(id),
    FOREIGN KEY (reviewee_id) REFERENCES membership(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS peer_review (
    submission_id BIGINT NOT NULL,
    indicator_code VARCHAR(32) NOT NULL,
    score DECIMAL(10,4) NOT NULL,
    PRIMARY KEY (submission_id, indicator_code),
    FOREIGN KEY (submission_id) REFERENCES peer_review_submission(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS evaluation_write_request (
    project_id BIGINT NOT NULL,
    operator_id BIGINT NOT NULL,
    operation VARCHAR(32) NOT NULL,
    request_key VARCHAR(80) NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    response_json TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (project_id, operator_id, operation, request_key),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (operator_id) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
