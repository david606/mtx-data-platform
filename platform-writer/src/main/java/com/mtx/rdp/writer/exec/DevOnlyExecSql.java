package com.mtx.rdp.writer.exec;

/**
 * 设计文档第 9 节之外、第 4 到第 6 节已经写明的语句。
 * 表名都带库名。领取锁定之后另读原文引用，因为锁定语句只返回 task_id。
 */
final class DevOnlyExecSql {

    static final String TASK = "mtx_rdp_dev_only.dev_only_exec_task";

    static final String ATTEMPT = "mtx_rdp_dev_only.dev_only_exec_attempt";

    static final int DUPLICATE_KEY = 1062;

    static final String SELECT_BY_REQUEST_KEY = """
            SELECT task_id, task_type, raw_payload_ref
            FROM mtx_rdp_dev_only.dev_only_exec_task
            WHERE request_key = ?""";

    static final String INSERT_TASK = """
            INSERT INTO mtx_rdp_dev_only.dev_only_exec_task (
                task_id, request_key, task_type, status, raw_payload_ref, created_at
            ) VALUES (?, ?, ?, 'PENDING', ?, ?)""";

    static final String LOCK_PENDING = """
            SELECT task_id
            FROM mtx_rdp_dev_only.dev_only_exec_task
            WHERE status = 'PENDING'
            ORDER BY created_at, task_id
            LIMIT 1
            FOR UPDATE SKIP LOCKED""";

    static final String LOCK_PENDING_BY_REQUEST_KEY = """
            SELECT task_id
            FROM mtx_rdp_dev_only.dev_only_exec_task
            WHERE status = 'PENDING'
              AND request_key = ?
            ORDER BY created_at, task_id
            LIMIT 1
            FOR UPDATE SKIP LOCKED""";

    static final String SELECT_TASK_STATE = """
            SELECT task_id, status, worker_id, failure_category, failure_detail
            FROM mtx_rdp_dev_only.dev_only_exec_task
            WHERE request_key = ?""";

    static final String SELECT_ATTEMPT_STATE = """
            SELECT outcome, failure_category, pipeline_outcome, payload_length, payload_sha256
            FROM mtx_rdp_dev_only.dev_only_exec_attempt
            WHERE task_id = ?""";

    static final String SELECT_RUNNING = """
            SELECT task.task_id, task.worker_id, task.started_at,
                   attempt.attempt_id, attempt.worker_id, attempt.started_at
            FROM mtx_rdp_dev_only.dev_only_exec_task task
            LEFT JOIN mtx_rdp_dev_only.dev_only_exec_attempt attempt
                ON attempt.task_id = task.task_id
               AND attempt.finished_at IS NULL
               AND attempt.outcome IS NULL
            WHERE task.status = 'RUNNING'
            ORDER BY task.started_at, task.task_id""";

    static final String SELECT_PAYLOAD_REF = """
            SELECT raw_payload_ref
            FROM mtx_rdp_dev_only.dev_only_exec_task
            WHERE task_id = ?""";

    static final String MARK_RUNNING = """
            UPDATE mtx_rdp_dev_only.dev_only_exec_task
            SET status = 'RUNNING', worker_id = ?, started_at = ?
            WHERE task_id = ? AND status = 'PENDING'""";

    static final String INSERT_ATTEMPT = """
            INSERT INTO mtx_rdp_dev_only.dev_only_exec_attempt (
                attempt_id, task_id, worker_id, started_at
            ) VALUES (?, ?, ?, ?)""";

    static final String COMPLETE_TASK = """
            UPDATE mtx_rdp_dev_only.dev_only_exec_task
            SET status = ?, finished_at = ?, failure_category = ?, failure_detail = ?
            WHERE task_id = ? AND status = 'RUNNING' AND worker_id = ?""";

    static final String COMPLETE_ATTEMPT = """
            UPDATE mtx_rdp_dev_only.dev_only_exec_attempt
            SET finished_at = ?,
                outcome = ?,
                failure_category = ?,
                failure_detail = ?,
                pipeline_outcome = ?,
                payload_length = ?,
                payload_sha256 = ?
            WHERE task_id = ?
              AND worker_id = ?
              AND finished_at IS NULL
              AND outcome IS NULL""";

    private DevOnlyExecSql() {
    }
}
