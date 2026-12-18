-- UC-09 · 图 3-17、3-27、3-36。五类风险规则版本、风险事件去重、证据变更历史与处置留痕。
CREATE TABLE IF NOT EXISTS risk_rule_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    version_no BIGINT NOT NULL,
    upcoming_days INT NOT NULL DEFAULT 3,
    stale_days INT NOT NULL DEFAULT 5,
    imbalance_ratio DECIMAL(4,2) NOT NULL DEFAULT 0.60,
    min_tasks_for_imbalance INT NOT NULL DEFAULT 3,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (project_id, version_no),
    CHECK (upcoming_days >= 1 AND stale_days >= 1 AND min_tasks_for_imbalance >= 2),
    CHECK (imbalance_ratio > 0.30 AND imbalance_ratio <= 1.00),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (created_by) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS risk_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    team_id BIGINT NOT NULL,
    rule_version_id BIGINT NULL,
    risk_type VARCHAR(24) NOT NULL,
    level VARCHAR(16) NOT NULL,
    fingerprint VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    primary_task_id BIGINT NULL,
    affected_tasks_json TEXT NOT NULL,
    trigger_rule VARCHAR(128) NOT NULL,
    evidence_json TEXT NOT NULL,
    suggestion VARCHAR(255) NOT NULL,
    detected_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    resolved_at DATETIME(6) NULL,
    UNIQUE (project_id, risk_type, fingerprint),
    CHECK (risk_type IN ('OVERDUE','UPCOMING','DEP_BLOCKED','STALE_UPDATE','IMBALANCE')),
    CHECK (level IN ('LOW','MEDIUM','HIGH')),
    CHECK (status IN ('OPEN','HANDLING','RESOLVED')),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (team_id) REFERENCES team(id),
    FOREIGN KEY (rule_version_id) REFERENCES risk_rule_config(id),
    FOREIGN KEY (primary_task_id) REFERENCES task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS risk_event_task (
    risk_event_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    PRIMARY KEY (risk_event_id, task_id),
    FOREIGN KEY (risk_event_id) REFERENCES risk_event(id),
    FOREIGN KEY (task_id) REFERENCES task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS risk_event_history (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    risk_event_id BIGINT NOT NULL,
    level VARCHAR(16) NOT NULL,
    evidence_json TEXT NOT NULL,
    affected_tasks_json TEXT NOT NULL,
    recorded_at DATETIME(6) NOT NULL,
    FOREIGN KEY (risk_event_id) REFERENCES risk_event(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS risk_handling_record (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    risk_event_id BIGINT NOT NULL,
    status_before VARCHAR(16) NOT NULL,
    status_after VARCHAR(16) NOT NULL,
    action_note VARCHAR(500) NOT NULL,
    operator_id BIGINT NOT NULL,
    handled_at DATETIME(6) NOT NULL,
    FOREIGN KEY (risk_event_id) REFERENCES risk_event(id),
    FOREIGN KEY (operator_id) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
