-- UC-04 · 图 3-26、3-32、3-41 与 §3.5。状态流转由 R05 接入。
CREATE TABLE IF NOT EXISTS task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    team_id BIGINT NOT NULL,
    name VARCHAR(128) NOT NULL,
    description TEXT NOT NULL,
    priority TINYINT NOT NULL,
    difficulty TINYINT NOT NULL,
    est_hours DECIMAL(5,1) NOT NULL,
    start_date DATE NOT NULL,
    due_date DATE NOT NULL,
    planned_days INT NULL,
    owner_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'NOT_STARTED',
    row_version BIGINT NOT NULL DEFAULT 1,
    created_by BIGINT NOT NULL,
    request_key VARCHAR(80) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (team_id,created_by,request_key),
    UNIQUE (project_id,id),
    CHECK (start_date <= due_date AND est_hours > 0),
    CHECK (priority BETWEEN 1 AND 3 AND difficulty BETWEEN 1 AND 5),
    CHECK (status IN ('NOT_STARTED','IN_PROGRESS','REVIEWING','DONE','PAUSED','CANCELLED')),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (team_id,owner_id) REFERENCES membership(team_id,id),
    FOREIGN KEY (created_by) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS task_assignment (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    is_main BOOLEAN NOT NULL,
    est_hours DECIMAL(5,1) NULL,
    revision BIGINT NOT NULL,
    effective_at DATETIME(6) NOT NULL,
    operator_id BIGINT NOT NULL,
    difficulty TINYINT NOT NULL,
    UNIQUE (task_id,revision,member_id),
    FOREIGN KEY (task_id) REFERENCES task(id),
    FOREIGN KEY (member_id) REFERENCES membership(id),
    FOREIGN KEY (operator_id) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS schedule_plan_version (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    version_no BIGINT NOT NULL,
    calendar_mode VARCHAR(24) NOT NULL DEFAULT 'MON_FRI',
    effective_at DATETIME(6) NOT NULL,
    created_by BIGINT NOT NULL,
    UNIQUE (project_id,version_no),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (created_by) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS schedule_plan_item (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    plan_version_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    planned_start_date DATE NOT NULL,
    planned_due_date DATE NOT NULL,
    planned_days INT NULL,
    est_hours_snapshot DECIMAL(5,1) NOT NULL,
    UNIQUE (plan_version_id,task_id),
    FOREIGN KEY (plan_version_id) REFERENCES schedule_plan_version(id),
    FOREIGN KEY (project_id,task_id) REFERENCES task(project_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
