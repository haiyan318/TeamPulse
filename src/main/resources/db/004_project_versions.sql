SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='project' AND column_name='dep_version'),
    'SELECT 1', 'ALTER TABLE project ADD dep_version BIGINT NOT NULL DEFAULT 0');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;
SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='project' AND column_name='current_plan_version_id'),
    'SELECT 1', 'ALTER TABLE project ADD current_plan_version_id BIGINT NULL');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;
SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='project' AND column_name='schedule_state_version'),
    'SELECT 1', 'ALTER TABLE project ADD schedule_state_version BIGINT NOT NULL DEFAULT 0');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;
