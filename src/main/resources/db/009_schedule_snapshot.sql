-- UC-05 · R09 关键路径固化快照与计划版本变更说明（schedule_plan_version/item 已在 004 创建）。
CREATE TABLE IF NOT EXISTS schedule_plan_change_note (
    plan_version_id BIGINT PRIMARY KEY,
    change_reason VARCHAR(255) NOT NULL DEFAULT '',
    FOREIGN KEY (plan_version_id) REFERENCES schedule_plan_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS critical_path_snapshot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    dep_version BIGINT NOT NULL,
    plan_version_id BIGINT NOT NULL,
    schedule_state_version BIGINT NOT NULL,
    snapshot_status VARCHAR(20) NOT NULL,
    calc_status VARCHAR(24) NOT NULL,
    total_days INT NULL,
    topo_order_json TEXT NOT NULL,
    critical_paths_json TEXT NOT NULL,
    node_metrics_json TEXT NOT NULL,
    paused_task_ids_json TEXT NOT NULL,
    paused_on_critical_json TEXT NOT NULL,
    cancelled_blocking_json TEXT NOT NULL,
    missing_task_ids_json TEXT NOT NULL,
    computed_at DATETIME(6) NOT NULL,
    UNIQUE (project_id, dep_version, plan_version_id, schedule_state_version),
    CHECK (snapshot_status IN ('VALID','EXPIRED','PENDING_REFRESH')),
    CHECK (calc_status IN ('COMPUTED','MISSING_PLAN','NO_ACTIVE_TASKS')),
    FOREIGN KEY (project_id) REFERENCES project(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
