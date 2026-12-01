-- DEV_ONLY 原文容量探针。不是正式表，不代表已选定的正文列类型。
-- payload_bytes 使用 LONGBLOB，只为避免把列类型上限误当成链路实测上限。
-- payload_length 与 payload_sha256 允许 NULL，只为兼容升级前已经存在的行。
-- 新写入必须同时提供这两列的非空值。表已经存在时，本语句不会增加列。
-- 已有表的升级见 raw-payload-probe-integrity-upgrade.sql，并且必须先检查 information_schema。
CREATE TABLE IF NOT EXISTS __DEV_ONLY_DATABASE__.dev_only_raw_payload_probe (
    raw_payload_ref BINARY(16) NOT NULL,
    payload_bytes LONGBLOB NOT NULL,
    payload_length INT UNSIGNED NULL,
    payload_sha256 BINARY(32) NULL,
    PRIMARY KEY (raw_payload_ref)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
