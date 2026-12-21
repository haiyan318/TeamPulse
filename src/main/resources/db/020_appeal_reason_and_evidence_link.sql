-- PR #9 审查修复：
-- 1) 申诉证据补 handle_id，明确补证材料与处理记录关联（初始材料 handle_id 为 NULL）。
-- 2) 审计与修正记录理由上限统一为 2000 字，兼容已升级到 019 的库。
SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='appeal_evidence' AND column_name='handle_id'),
    'SELECT 1', 'ALTER TABLE appeal_evidence ADD COLUMN handle_id BIGINT NULL');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;

SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.table_constraints
    WHERE table_schema=DATABASE() AND table_name='appeal_evidence' AND constraint_name='fk_appeal_evidence_handle'),
    'SELECT 1', 'ALTER TABLE appeal_evidence ADD CONSTRAINT fk_appeal_evidence_handle FOREIGN KEY (handle_id) REFERENCES appeal_handle(id)');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;

ALTER TABLE result_revision MODIFY COLUMN reason VARCHAR(2000) NOT NULL;
ALTER TABLE audit_log MODIFY COLUMN reason VARCHAR(2000) NOT NULL DEFAULT '';
