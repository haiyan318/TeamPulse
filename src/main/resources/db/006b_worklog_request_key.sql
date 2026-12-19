-- 为既有 R06 数据库补齐工作记录幂等字段与唯一约束，支持重复执行。
SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='work_log' AND column_name='request_key'),
    'SELECT 1', 'ALTER TABLE work_log ADD COLUMN request_key VARCHAR(80) NOT NULL DEFAULT ''''');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;

SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='work_log' AND column_name='request_hash'),
    'SELECT 1', 'ALTER TABLE work_log ADD COLUMN request_hash CHAR(64) NOT NULL DEFAULT ''''');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;

UPDATE work_log
SET request_key = CONCAT('legacy-', id),
    request_hash = SHA2(CONCAT(CHAR_LENGTH(content), ':', content, '|', hours_spent), 256)
WHERE request_key = '' OR request_hash = '';

SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics
    WHERE table_schema=DATABASE() AND table_name='work_log' AND column_name='request_key'),
    'SELECT 1', 'ALTER TABLE work_log ADD UNIQUE KEY uk_work_log_request (task_id, author_id, request_key)');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;
