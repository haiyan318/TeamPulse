-- UC-03 · 以成员关系 ID 标识组长。先建小组，再创建成员关系并设置组长。
CREATE TABLE IF NOT EXISTS team (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    name VARCHAR(32) NOT NULL,
    leader_id BIGINT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    FOREIGN KEY (project_id) REFERENCES project(id),
    UNIQUE (project_id, name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS membership (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    account_id BIGINT NOT NULL,
    team_id BIGINT NOT NULL,
    group_role VARCHAR(16) NOT NULL DEFAULT 'MEMBER',
    joined_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    left_at DATETIME(6) NULL,
    CHECK (group_role IN ('MEMBER','LEADER')),
    FOREIGN KEY (team_id) REFERENCES team(id),
    FOREIGN KEY (account_id) REFERENCES user_account(id),
    UNIQUE (team_id, account_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
