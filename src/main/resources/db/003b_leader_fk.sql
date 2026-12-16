-- 在成员表创建后追加复合外键，支持已初始化的开发库重复执行。
SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics
    WHERE table_schema=DATABASE() AND table_name='membership' AND index_name='uk_team_relation'),
    'SELECT 1', 'ALTER TABLE membership ADD UNIQUE KEY uk_team_relation (team_id, id)');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;
SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.table_constraints
    WHERE table_schema=DATABASE() AND table_name='team' AND constraint_name='fk_team_leader'),
    'SELECT 1', 'ALTER TABLE team ADD CONSTRAINT fk_team_leader FOREIGN KEY (id, leader_id) REFERENCES membership(team_id, id)');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;
