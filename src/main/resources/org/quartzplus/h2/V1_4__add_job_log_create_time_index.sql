--
-- Index on the finish time of the execution log (H2), as PostgreSQL has had since V1_3: execution statistics, the
-- time filters and newest-first paging of the logs, and the cleanup job all select runs by createTime.
--

CREATE INDEX IF NOT EXISTS IDX_${executionLogTablePrefix}JOB_EXEC_LOG_TIME ON ${executionLogTablePrefix}JOB_EXECUTION_LOG (createTime);
