-- UC-05 · R08 依赖维护策略（task_dependency 已在 005 创建）。默认限本组前置，项目可显式开启同项目跨组只读引用。
CREATE TABLE IF NOT EXISTS project_dependency_setting (
    project_id BIGINT PRIMARY KEY,
    allow_cross_team_ref BOOLEAN NOT NULL DEFAULT FALSE,
    updated_by BIGINT NOT NULL,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (updated_by) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
