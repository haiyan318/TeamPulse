-- UC-11/UC-12 · R13 互评汇总、评分规则版本与冻结评分输入快照。
-- 规则版本冻结权重、算法版本与互评配置指纹；快照一经写入只读。
CREATE TABLE IF NOT EXISTS rule_version (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    version_no BIGINT NOT NULL,
    cycle_id BIGINT NOT NULL,
    name VARCHAR(64) NOT NULL,
    algorithm_version VARCHAR(16) NOT NULL DEFAULT 'P4_V1',
    peer_policy_fingerprint CHAR(64) NOT NULL,
    min_valid_reviews INT NOT NULL,
    data_cutoff DATETIME(6) NOT NULL,
    params_json TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    effective_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    UNIQUE (project_id, version_no),
    CHECK (status IN ('DRAFT','ACTIVE','DISABLED')),
    CHECK (min_valid_reviews >= 1),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (cycle_id) REFERENCES review_cycle(id),
    FOREIGN KEY (created_by) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS indicator_weight (
    rule_version_id BIGINT NOT NULL,
    indicator_code VARCHAR(32) NOT NULL,
    weight DECIMAL(5,4) NOT NULL,
    PRIMARY KEY (rule_version_id, indicator_code),
    CHECK (weight >= 0 AND weight <= 1),
    FOREIGN KEY (rule_version_id) REFERENCES rule_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS input_snapshot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    cycle_id BIGINT NOT NULL,
    rule_version_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    data_cutoff DATETIME(6) NOT NULL,
    algorithm_version VARCHAR(16) NOT NULL,
    schema_version VARCHAR(16) NOT NULL DEFAULT 'S1',
    facts_json TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    UNIQUE (project_id, cycle_id, rule_version_id, member_id, data_cutoff),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (cycle_id) REFERENCES review_cycle(id),
    FOREIGN KEY (rule_version_id) REFERENCES rule_version(id),
    FOREIGN KEY (member_id) REFERENCES membership(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
