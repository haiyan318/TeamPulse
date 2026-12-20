-- UC-10 · R11 进度看板统计快照。按项目、统计范围与版本三元组缓存六状态计数与完成率。
CREATE TABLE IF NOT EXISTS statistics_snapshot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    scope_key VARCHAR(64) NOT NULL,
    team_id BIGINT NULL,
    dep_version BIGINT NOT NULL DEFAULT 0,
    plan_version_id BIGINT NOT NULL DEFAULT 0,
    schedule_state_version BIGINT NOT NULL DEFAULT 0,
    not_started_count INT NOT NULL DEFAULT 0,
    in_progress_count INT NOT NULL DEFAULT 0,
    reviewing_count INT NOT NULL DEFAULT 0,
    done_count INT NOT NULL DEFAULT 0,
    paused_count INT NOT NULL DEFAULT 0,
    cancelled_count INT NOT NULL DEFAULT 0,
    active_total INT NOT NULL DEFAULT 0,
    completion_rate DECIMAL(5,2) NULL,
    computed_at DATETIME(6) NOT NULL,
    UNIQUE (project_id, scope_key, dep_version, plan_version_id, schedule_state_version),
    FOREIGN KEY (project_id) REFERENCES project(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
