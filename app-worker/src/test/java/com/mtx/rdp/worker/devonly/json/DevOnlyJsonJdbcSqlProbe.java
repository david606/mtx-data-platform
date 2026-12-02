package com.mtx.rdp.worker.devonly.json;

/**
 * 与 writer 包内 SQL 文本对齐的探测，避免跨包访问 package-private 常量。
 */
final class DevOnlyJsonJdbcSqlProbe {

    static final int DUPLICATE_KEY = 1062;

    private DevOnlyJsonJdbcSqlProbe() {
    }

    static boolean insertObservation(String sql) {
        return sql.contains("INSERT INTO") && sql.contains("dev_only_json_observation");
    }

    static boolean lockObservation(String sql) {
        return sql.contains("dev_only_json_observation") && sql.contains("FOR UPDATE");
    }

    static boolean insertNormalization(String sql) {
        return sql.contains("INSERT INTO") && sql.contains("dev_only_json_normalization");
    }

    static boolean lockNormalization(String sql) {
        return sql.contains("dev_only_json_normalization") && sql.contains("FOR UPDATE");
    }

    static boolean insertTask(String sql) {
        return sql.contains("INSERT INTO") && sql.contains("dev_only_json_field_task");
    }

    static boolean insertContract(String sql) {
        return sql.contains("dev_only_json_field_task_contract");
    }

    static boolean insertMapping(String sql) {
        return sql.contains("dev_only_json_field_task_mapping");
    }

    static boolean lockPending(String sql) {
        return sql.contains("PENDING") && sql.contains("FOR UPDATE");
    }

    static boolean markRunning(String sql) {
        return sql.contains("SET status = 'RUNNING'");
    }

    static boolean lockRunning(String sql) {
        return sql.contains("dev_only_json_field_task") && sql.contains("FOR UPDATE");
    }

    static boolean selectTask(String sql) {
        return sql.contains("FROM mtx_rdp_dev_only.dev_only_json_field_task") && !sql.contains("FOR UPDATE");
    }

    static boolean selectContracts(String sql) {
        return sql.contains("dev_only_json_field_task_contract");
    }

    static boolean selectMappings(String sql) {
        return sql.contains("dev_only_json_field_task_mapping");
    }

    static boolean completeTask(String sql) {
        return sql.contains("extraction_status");
    }

    static boolean failTask(String sql) {
        return sql.contains("status = 'FAILED'");
    }

    static boolean taskExists(String sql) {
        return sql.contains("LIMIT 1") && sql.contains("dev_only_json_field_task");
    }
}