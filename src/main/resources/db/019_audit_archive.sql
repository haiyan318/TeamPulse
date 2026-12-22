-- UC-15 · R19 审计记录与归档记录。归档不改写业务历史；归档期间通过项目只读状态阻止写入。
CREATE TABLE IF NOT EXISTS audit_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    team_id BIGINT NULL,
    object_type VARCHAR(40) NOT NULL,
    object_id BIGINT NOT NULL,
    action VARCHAR(60) NOT NULL,
    operator_id BIGINT NOT NULL,
    before_json LONGTEXT NULL,
    after_json LONGTEXT NULL,
    reason VARCHAR(1000) NOT NULL DEFAULT '',
    created_at DATETIME(6) NOT NULL,
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (team_id) REFERENCES team(id),
    FOREIGN KEY (operator_id) REFERENCES user_account(id),
    INDEX ix_audit_project_time (project_id, created_at),
    INDEX ix_audit_object (project_id, object_type, object_id),
    INDEX ix_audit_operator (project_id, operator_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS archive_record (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    previous_status VARCHAR(16) NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    integrity_json LONGTEXT NOT NULL,
    archived_by BIGINT NOT NULL,
    archived_at DATETIME(6) NOT NULL,
    released_by BIGINT NULL,
    released_at DATETIME(6) NULL,
    release_reason VARCHAR(1000) NULL,
    CHECK (previous_status IN ('ACTIVE','CLOSED')),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (archived_by) REFERENCES user_account(id),
    FOREIGN KEY (released_by) REFERENCES user_account(id),
    INDEX ix_archive_active (project_id, released_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
