-- UC-12 · R15 发布记录与发布集合。result_publication 与结果版本一一对应。
CREATE TABLE IF NOT EXISTS result_publication (
    result_id BIGINT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    cycle_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    publisher_id BIGINT NOT NULL,
    published_at DATETIME(6) NOT NULL,
    FOREIGN KEY (result_id) REFERENCES contribution_result(id),
    FOREIGN KEY (project_id) REFERENCES project(id),
    FOREIGN KEY (cycle_id) REFERENCES review_cycle(id),
    FOREIGN KEY (member_id) REFERENCES membership(id),
    FOREIGN KEY (publisher_id) REFERENCES user_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE INDEX IF NOT EXISTS ix_publication_scope
    ON result_publication(project_id, cycle_id, member_id);
