-- PR #7 · D10：互评周期冻结评分步长。
-- 步长用于在提交时校验原始分是否为量表下限的整数倍；P4_V1 整数策略要求步长为 1。
SET @tp_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='review_cycle' AND column_name='score_step'),
    'SELECT 1', 'ALTER TABLE review_cycle ADD COLUMN score_step DECIMAL(10,4) NOT NULL DEFAULT 1.0000');
PREPARE tp_stmt FROM @tp_ddl;
EXECUTE tp_stmt;
DEALLOCATE PREPARE tp_stmt;
