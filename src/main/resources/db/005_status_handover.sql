-- 图 3-14、3-39、3-41。旧任务从创建时刻开始追溯。
CREATE TABLE IF NOT EXISTS task_status_history (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    from_status VARCHAR(16) NULL,
    to_status VARCHAR(16) NOT NULL,
    reason VARCHAR(255) NOT NULL,
    operator_id BIGINT NOT NULL,
    changed_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    row_version BIGINT NOT NULL,
    evidence_id BIGINT NULL,
    UNIQUE (task_id,row_version),
    FOREIGN KEY (task_id) REFERENCES task(id),
    FOREIGN KEY (operator_id) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO task_status_history (task_id,from_status,to_status,reason,operator_id,changed_at,row_version)
SELECT t.id,NULL,'NOT_STARTED','创建任务',t.created_by,t.created_at,1 FROM task t
WHERE NOT EXISTS (SELECT 1 FROM task_status_history h WHERE h.task_id=t.id AND h.row_version=1);

CREATE TABLE IF NOT EXISTS task_handover (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    from_member_id BIGINT NOT NULL,
    to_member_id BIGINT NOT NULL,
    operator_id BIGINT NOT NULL,
    task_version BIGINT NOT NULL,
    changed_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (task_id,task_version),
    FOREIGN KEY (task_id) REFERENCES task(id),
    FOREIGN KEY (from_member_id) REFERENCES membership(id),
    FOREIGN KEY (to_member_id) REFERENCES membership(id),
    FOREIGN KEY (operator_id) REFERENCES user_account(id),
    CHECK (from_member_id <> to_member_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- R08 负责关系维护，R05 只读检查已经登记的前置任务。
CREATE TABLE IF NOT EXISTS task_dependency (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    pre_task_id BIGINT NOT NULL,
    task_id BIGINT NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT uk_dep_project_task_pre UNIQUE (project_id, task_id, pre_task_id),
    CHECK (task_id <> pre_task_id),
    FOREIGN KEY (project_id,task_id) REFERENCES task(project_id,id),
    FOREIGN KEY (project_id,pre_task_id) REFERENCES task(project_id,id),
    FOREIGN KEY (created_by) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
