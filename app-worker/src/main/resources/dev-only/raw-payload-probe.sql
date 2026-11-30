-- DEV_ONLY 原文容量探针。不是正式表，不代表已选定的正文列类型。
-- payload_bytes 使用 LONGBLOB，只为避免把列类型上限误当成链路实测上限。
CREATE TABLE IF NOT EXISTS __DEV_ONLY_DATABASE__.dev_only_raw_payload_probe (
    raw_payload_ref BINARY(16) NOT NULL,
    payload_bytes LONGBLOB NOT NULL,
    PRIMARY KEY (raw_payload_ref)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
