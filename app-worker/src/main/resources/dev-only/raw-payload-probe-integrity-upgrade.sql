-- DEV_ONLY 探针表完整性列升级。不是正式原文表，也不回填已有正文。
-- 本文件不是可重复执行的幂等脚本。不要把检查和变更一次性整文件执行。
-- 本轮只新增文件，不连接 MySQL，不执行本文件。
--
-- 目标：
--   库 mtx_rdp_dev_only
--   表 dev_only_raw_payload_probe
-- 只允许增加：
--   payload_length INT UNSIGNED NULL
--   payload_sha256 BINARY(32) NULL
--
-- 执行入口必须先单独运行下面的检查语句，再按结果决定是否执行变更语句。
-- 不允许用 CREATE TABLE IF NOT EXISTS 代替这次升级。
-- 不允许脚本自动修复只存在一列或类型不匹配的结构。

-- ===== 检查：只读。执行入口先只运行这一条 =====
-- 期望只看到这两列。0 行表示都还没有。2 行且类型、空值属性都符合时视为已经升级。
-- 只有 1 行，或 COLUMN_TYPE / IS_NULLABLE 与下面的期望不一致时，停止并人工检查。
--
-- 已升级的期望结果恰好是：
--   payload_length | int unsigned | YES
--   payload_sha256 | binary(32)   | YES
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = 'mtx_rdp_dev_only'
  AND TABLE_NAME = 'dev_only_raw_payload_probe'
  AND COLUMN_NAME IN ('payload_length', 'payload_sha256')
ORDER BY COLUMN_NAME;

-- ===== 变更：仅当检查结果为 0 行时，由执行入口单独执行下面这一条 =====
-- 两列都已存在且类型正确时，不要执行。
-- 不要在这条语句前后追加 UPDATE、DELETE、DROP 或 TRUNCATE。
ALTER TABLE mtx_rdp_dev_only.dev_only_raw_payload_probe
    ADD COLUMN payload_length INT UNSIGNED NULL,
    ADD COLUMN payload_sha256 BINARY(32) NULL;
