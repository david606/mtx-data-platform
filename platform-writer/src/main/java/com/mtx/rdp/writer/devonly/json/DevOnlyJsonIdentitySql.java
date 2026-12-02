package com.mtx.rdp.writer.devonly.json;

/**
 * DEV_ONLY JSON 观察与标准化的显式 SQL。只有 SQL 文本，本轮没有 DDL。
 */
final class DevOnlyJsonIdentitySql {

    static final String OBSERVATION = "mtx_rdp_dev_only.dev_only_json_observation";

    static final String NORMALIZATION = "mtx_rdp_dev_only.dev_only_json_normalization";

    static final String INSERT_OBSERVATION = """
            INSERT INTO mtx_rdp_dev_only.dev_only_json_observation (
                raw_payload_ref, snapshot_id, contract_version_id, field_path,
                execution_status, content_digest, task_id, observed_at,
                presence, raw_text, mapping_version_id, conflict_decision_id, proposed_type
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";

    static final String LOCK_OBSERVATION = """
            SELECT raw_payload_ref, snapshot_id, contract_version_id, field_path,
                   execution_status, content_digest
            FROM mtx_rdp_dev_only.dev_only_json_observation
            WHERE raw_payload_ref = ? AND snapshot_id = ? AND contract_version_id = ? AND field_path = ?
            FOR UPDATE""";

    static final String INSERT_NORMALIZATION = """
            INSERT INTO mtx_rdp_dev_only.dev_only_json_normalization (
                raw_payload_ref, snapshot_id, contract_version_id, field_path,
                normalization_rule_status, normalization_rule_version,
                conversion_rule_status, conversion_rule_version,
                content_digest, task_id
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";

    static final String LOCK_NORMALIZATION = """
            SELECT raw_payload_ref, snapshot_id, contract_version_id, field_path,
                   normalization_rule_status, normalization_rule_version,
                   conversion_rule_status, conversion_rule_version,
                   content_digest
            FROM mtx_rdp_dev_only.dev_only_json_normalization
            WHERE raw_payload_ref = ? AND snapshot_id = ? AND contract_version_id = ? AND field_path = ?
              AND normalization_rule_status = ? AND normalization_rule_version = ?
              AND conversion_rule_status = ? AND conversion_rule_version = ?
            FOR UPDATE""";

    private DevOnlyJsonIdentitySql() {
    }
}
