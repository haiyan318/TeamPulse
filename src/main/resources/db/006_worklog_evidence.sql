-- UC-07、UC-08 · 图 3-15、3-30、3-41。工作记录修订与核对留痕，成果按版本追加。
CREATE TABLE IF NOT EXISTS work_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    author_id BIGINT NOT NULL,
    content TEXT NOT NULL,
    hours_spent DECIMAL(5,1) NOT NULL,
    problems TEXT NOT NULL,
    next_plan TEXT NOT NULL,
    current_version BIGINT NOT NULL DEFAULT 1,
    verify_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    verified_by BIGINT NULL,
    verified_at DATETIME(6) NULL,
    verify_note VARCHAR(255) NOT NULL DEFAULT '',
    request_key VARCHAR(80) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT uk_work_log_request UNIQUE (task_id, author_id, request_key),
    CHECK (hours_spent >= 0),
    CHECK (verify_status IN ('PENDING','VERIFIED','INVALID')),
    FOREIGN KEY (task_id) REFERENCES task(id),
    FOREIGN KEY (author_id) REFERENCES user_account(id),
    FOREIGN KEY (verified_by) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS work_log_revision (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    work_log_id BIGINT NOT NULL,
    version_no BIGINT NOT NULL,
    content TEXT NOT NULL,
    hours_spent DECIMAL(5,1) NOT NULL,
    problems TEXT NOT NULL,
    next_plan TEXT NOT NULL,
    editor_id BIGINT NOT NULL,
    edited_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (work_log_id, version_no),
    CHECK (hours_spent >= 0),
    FOREIGN KEY (work_log_id) REFERENCES work_log(id),
    FOREIGN KEY (editor_id) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS work_log_verification (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    work_log_id BIGINT NOT NULL,
    work_log_version BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    verifier_id BIGINT NOT NULL,
    note VARCHAR(255) NOT NULL DEFAULT '',
    verified_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CHECK (status IN ('VERIFIED','INVALID')),
    FOREIGN KEY (work_log_id) REFERENCES work_log(id),
    FOREIGN KEY (verifier_id) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS evidence (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    version_no BIGINT NOT NULL,
    submitter_id BIGINT NOT NULL,
    title VARCHAR(128) NOT NULL,
    summary TEXT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    link_url VARCHAR(512) NULL,
    file_name VARCHAR(255) NULL,
    storage_key VARCHAR(255) NULL,
    file_size BIGINT NULL,
    content_type VARCHAR(128) NULL,
    file_sha256 CHAR(64) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    request_key VARCHAR(80) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    submitted_at DATETIME(6) NULL,
    UNIQUE (task_id, version_no),
    UNIQUE (task_id, submitter_id, request_key),
    CHECK (kind IN ('FILE','LINK')),
    CHECK (status IN ('DRAFT','SUBMITTED','APPROVED','REJECTED')),
    FOREIGN KEY (task_id) REFERENCES task(id),
    FOREIGN KEY (submitter_id) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
