package com.mtx.rdp.writer.devonly.json;

/**
 * DEV_ONLY JSON 字段任务及快照副本的显式 SQL。表名带库名。本轮无正式 DDL。
 */
final class DevOnlyJsonTaskSql {

    static final String TASK = "mtx_rdp_dev_only.dev_only_json_field_task";

    static final String CONTRACT = "mtx_rdp_dev_only.dev_only_json_field_task_contract";

    static final String MAPPING = "mtx_rdp_dev_only.dev_only_json_field_task_mapping";

    static final int DUPLICATE_KEY = 1062;

    static final String SELECT_TASK_EXISTS = """
            SELECT 1
            FROM mtx_rdp_dev_only.dev_only_json_field_task
            WHERE task_id = ?
            LIMIT 1""";

    static final String INSERT_TASK = """
            INSERT INTO mtx_rdp_dev_only.dev_only_json_field_task (
                task_id, dev_only, raw_payload_ref, raw_payload, field_path, observed_at,
                snapshot_id, snapshot_revision, contract_family_id,
                external_version_not_provided, external_version_text,
                status, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)""";

    static final String INSERT_CONTRACT = """
            INSERT INTO mtx_rdp_dev_only.dev_only_json_field_task_contract (
                task_id, seq_no, snapshot_id, contract_version_id,
                contract_family_id, external_version_not_provided, external_version_text
            ) VALUES (?, ?, ?, ?, ?, ?, ?)""";

    static final String INSERT_MAPPING = """
            INSERT INTO mtx_rdp_dev_only.dev_only_json_field_task_mapping (
                task_id, seq_no, source_field_path, proposed_type, mapping_version_id, allows_normalization
            ) VALUES (?, ?, ?, ?, ?, ?)""";

    static final String LOCK_PENDING = """
            SELECT task_id
            FROM mtx_rdp_dev_only.dev_only_json_field_task
            WHERE status = 'PENDING'
            ORDER BY created_at, task_id
            LIMIT 1
            FOR UPDATE SKIP LOCKED""";

    static final String MARK_RUNNING = """
            UPDATE mtx_rdp_dev_only.dev_only_json_field_task
            SET status = 'RUNNING', worker_id = ?, claimed_at = ?
            WHERE task_id = ? AND status = 'PENDING'""";

    static final String SELECT_TASK = """
            SELECT task_id, dev_only, raw_payload_ref, raw_payload, field_path, observed_at,
                   status, worker_id, created_at, claimed_at, finished_at,
                   snapshot_id, snapshot_revision, contract_family_id,
                   external_version_not_provided, external_version_text
            FROM mtx_rdp_dev_only.dev_only_json_field_task
            WHERE task_id = ?""";

    static final String LOCK_RUNNING = SELECT_TASK + "\n            FOR UPDATE";

    static final String SELECT_CONTRACTS = """
            SELECT snapshot_id, contract_version_id, contract_family_id,
                   external_version_not_provided, external_version_text
            FROM mtx_rdp_dev_only.dev_only_json_field_task_contract
            WHERE task_id = ?
            ORDER BY seq_no""";

    static final String SELECT_MAPPINGS = """
            SELECT source_field_path, proposed_type, mapping_version_id, allows_normalization
            FROM mtx_rdp_dev_only.dev_only_json_field_task_mapping
            WHERE task_id = ?
            ORDER BY seq_no""";

    static final String COMPLETE_TASK = """
            UPDATE mtx_rdp_dev_only.dev_only_json_field_task
            SET status = ?, finished_at = ?, extraction_status = ?, rejection_reason = ?, failure_reason = ?
            WHERE task_id = ? AND status = 'RUNNING' AND worker_id = ?""";

    static final String FAIL_TASK = """
            UPDATE mtx_rdp_dev_only.dev_only_json_field_task
            SET status = 'FAILED', finished_at = ?, failure_reason = ?
            WHERE task_id = ? AND status = 'RUNNING' AND worker_id = ?""";

    private DevOnlyJsonTaskSql() {
    }
}