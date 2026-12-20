-- UC-12 · R14 评价范围、结果版本、分项与修正记录；R15 发布表见 015。
CREATE TABLE IF NOT EXISTS evaluation_scope (
    project_id BIGINT NOT NULL,
    cycle_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    current_work_result_id BIGINT NULL,
    version_seq BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (project_id, cycle_id, member_id),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (cycle_id) REFERENCES review_cycle(id),
    FOREIGN KEY (member_id) REFERENCES membership(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS contribution_result (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    cycle_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    version_no BIGINT NOT NULL,
    input_snapshot_id BIGINT NOT NULL,
    result_status VARCHAR(24) NOT NULL,
    ref_score DECIMAL(5,2) NULL,
    display_score DECIMAL(4,1) NULL,
    reason_code VARCHAR(64) NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    UNIQUE (project_id, cycle_id, member_id, version_no),
    CHECK (result_status IN ('DATA_INSUFFICIENT','DRAFT','PUBLISHED','ARCHIVED')),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (cycle_id) REFERENCES review_cycle(id),
    FOREIGN KEY (member_id) REFERENCES membership(id),
    FOREIGN KEY (input_snapshot_id) REFERENCES input_snapshot(id),
    FOREIGN KEY (created_by) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS indicator_score (
    result_id BIGINT NOT NULL,
    indicator_code VARCHAR(32) NOT NULL,
    raw_value DECIMAL(20,8) NULL,
    score DECIMAL(10,4) NULL,
    weight DECIMAL(5,4) NOT NULL,
    score_state VARCHAR(20) NOT NULL,
    reason VARCHAR(255) NOT NULL DEFAULT '',
    numerator VARCHAR(64) NOT NULL DEFAULT '',
    denominator VARCHAR(64) NOT NULL DEFAULT '',
    PRIMARY KEY (result_id, indicator_code),
    CHECK (score_state IN ('VALID','NOT_APPLICABLE','MISSING')),
    FOREIGN KEY (result_id) REFERENCES contribution_result(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS result_revision (
    new_result_id BIGINT PRIMARY KEY,
    base_result_id BIGINT NOT NULL,
    mode VARCHAR(16) NOT NULL,
    origin_appeal_id BIGINT NULL,
    operator_id BIGINT NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    delta_json TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CHECK (mode IN ('DELTA','REBASE')),
    FOREIGN KEY (new_result_id) REFERENCES contribution_result(id),
    FOREIGN KEY (base_result_id) REFERENCES contribution_result(id),
    FOREIGN KEY (operator_id) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
