# DEV_ONLY Task / Attempt 建表执行与结构验收报告

- 执行时间：2026-11-30 20:02 +0800
- 授权范围：只在本机 MySQL `127.0.0.1:3306` 的 `mtx_rdp_dev_only` 创建 `dev_only_exec_task` 与 `dev_only_exec_attempt`
- DDL 基线：`bb831bd03f67f5de61a975de91800bcfd394ff85`
- 设计文档第 9 节与该基线的 DDL 代码块一致。执行时工作区没有未审查的 DDL 改动
- 结论：**PASS**

本次建表不是正式 Worker 执行权 ADR，也不是生产环境建表许可。

## 1. 连接核验

专用 JDBC URL：

```text
jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC
```

凭据只从权限 `0600` 的本地 `.env` 读取。报告不记录用户名、密码或完整凭据。没有加载 `application-company.yml`，没有激活 production Profile，没有连接 Nacos。进程没有设置 `SPRING_PROFILES_ACTIVE`。`application-local.yml` 的主机、端口和库名与上述 URL 一致。

连接建立后的只读结果：

| 项目 | 结果 |
| --- | --- |
| 主机与端口 | `127.0.0.1:3306`，写在 URL 中 |
| `Connection.getCatalog()` | `mtx_rdp_dev_only` |
| `SELECT DATABASE()` | `mtx_rdp_dev_only` |
| `SELECT VERSION()` | `8.0.46` |
| `SELECT @@version_comment` | `MySQL Community Server - GPL` |
| `SELECT @@session.time_zone` | `SYSTEM` |
| `SELECT @@system_time_zone` | `CST` |
| URL 时区参数 | 包含 `connectionTimeZone=UTC` |

没有执行 `USE`，也没有切换默认库。版本与只读预检报告一致。

## 2. 执行前对象检查

`utf8mb4_0900_bin` 的 `PAD_ATTRIBUTE` 是 `NO PAD`。

`information_schema.TABLES` 在执行前没有 `dev_only_exec_task` 和 `dev_only_exec_attempt`，查询结果为 0 行。库中原有表只有 `dev_only_raw_payload_probe`。

## 3. DDL 执行

两条语句都从设计文档第 9 节原样提取，先 Task，后 Attempt。没有改字段、索引、`CHECK` 或外键。

| 顺序 | 语句 | 数据库结果 | MySQL `CREATE_TIME` |
| --- | --- | --- | --- |
| 1 | `CREATE TABLE IF NOT EXISTS mtx_rdp_dev_only.dev_only_exec_task` | 成功，`updateCount=0`，无警告 | `2026-11-30 20:02:08` |
| 2 | `CREATE TABLE IF NOT EXISTS mtx_rdp_dev_only.dev_only_exec_attempt` | 成功，`updateCount=0`，无警告 | `2026-11-30 20:02:36` |

`CREATE_TIME` 按服务器系统时区 `CST` 显示。第一条成功后，客户端保护误把外键中的 `ON UPDATE RESTRICT` 当成更新语句，第二条当时没有发到数据库。确认 MySQL 没有拒绝该语句后，只补发了同一条未执行的 Attempt 建表语句。没有 `DROP`，没有 `ALTER`，没有重建 Task 表。

## 4. SHOW CREATE TABLE

`dev_only_exec_task`：

```sql
CREATE TABLE `dev_only_exec_task` (
  `task_id` binary(16) NOT NULL,
  `request_key` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  `task_type` varchar(32) NOT NULL,
  `status` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  `raw_payload_ref` binary(16) NOT NULL,
  `worker_id` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `created_at` datetime(3) NOT NULL,
  `started_at` datetime(3) DEFAULT NULL,
  `finished_at` datetime(3) DEFAULT NULL,
  `failure_category` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `failure_detail` varchar(500) DEFAULT NULL,
  PRIMARY KEY (`task_id`),
  UNIQUE KEY `uq_dev_only_exec_task_request` (`request_key`),
  KEY `idx_dev_only_exec_task_status_created` (`status`,`created_at`,`task_id`),
  CONSTRAINT `chk_dev_only_exec_task_shape` CHECK ((((`status` = _utf8mb4'PENDING') and (`worker_id` is null) and (`started_at` is null) and (`finished_at` is null) and (`failure_category` is null) and (`failure_detail` is null)) or ((`status` = _utf8mb4'RUNNING') and (`worker_id` is not null) and (`worker_id` <> _utf8mb4'') and (`started_at` is not null) and (`finished_at` is null) and (`failure_category` is null) and (`failure_detail` is null)) or ((`status` = _utf8mb4'SUCCEEDED') and (`worker_id` is not null) and (`worker_id` <> _utf8mb4'') and (`started_at` is not null) and (`finished_at` is not null) and (`failure_category` is null) and (`failure_detail` is null)) or ((`status` = _utf8mb4'FAILED') and (`worker_id` is not null) and (`worker_id` <> _utf8mb4'') and (`started_at` is not null) and (`finished_at` is not null) and (`failure_category` is not null) and (`failure_category` <> _utf8mb4''))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
```

`dev_only_exec_attempt`：

```sql
CREATE TABLE `dev_only_exec_attempt` (
  `attempt_id` binary(16) NOT NULL,
  `task_id` binary(16) NOT NULL,
  `worker_id` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  `started_at` datetime(3) NOT NULL,
  `finished_at` datetime(3) DEFAULT NULL,
  `outcome` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `failure_category` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `failure_detail` varchar(500) DEFAULT NULL,
  `payload_length` int unsigned DEFAULT NULL,
  `payload_sha256` binary(32) DEFAULT NULL,
  `pipeline_outcome` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin DEFAULT NULL,
  PRIMARY KEY (`attempt_id`),
  UNIQUE KEY `uq_dev_only_exec_attempt_task` (`task_id`),
  CONSTRAINT `fk_dev_only_exec_attempt_task` FOREIGN KEY (`task_id`) REFERENCES `dev_only_exec_task` (`task_id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_dev_only_exec_attempt_shape` CHECK ((((`worker_id` is not null) and (`worker_id` <> _utf8mb4'') and (`finished_at` is null) and (`outcome` is null) and (`failure_category` is null) and (`failure_detail` is null) and (`pipeline_outcome` is null)) or ((`worker_id` is not null) and (`worker_id` <> _utf8mb4'') and (`finished_at` is not null) and (`outcome` is not null) and (`outcome` = _utf8mb4'SUCCEEDED') and (`failure_category` is null) and (`failure_detail` is null) and (`pipeline_outcome` is not null) and (`pipeline_outcome` = _utf8mb4'SUCCEEDED')) or ((`worker_id` is not null) and (`worker_id` <> _utf8mb4'') and (`finished_at` is not null) and (`outcome` is not null) and (`outcome` = _utf8mb4'FAILED') and (`failure_category` is not null) and (`failure_category` <> _utf8mb4'') and ((`pipeline_outcome` is null) or ((`pipeline_outcome` is not null) and (`pipeline_outcome` <> _utf8mb4'') and (`pipeline_outcome` <> _utf8mb4'SUCCEEDED'))))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
```

MySQL 展示时会补上表级 `COLLATE=utf8mb4_0900_ai_ci`，把可空列写成 `DEFAULT NULL`，并把字符串字面量写成 `_utf8mb4'...'`。这是同一条语句的存储展示，不是另一套字段或约束。

## 5. 结构核验

两张表的引擎都是 `InnoDB`，字符集都是 `utf8mb4`。`information_schema.TABLES.TABLE_ROWS` 为 0。`SELECT COUNT(*)` 对两张表都返回 0。

Task 字段顺序、类型和空值属性与草案一致：

| 顺序 | 字段 | 类型 | 空值 | 排序规则 |
| --- | --- | --- | --- | --- |
| 1 | `task_id` | `binary(16)` | 否 | 无 |
| 2 | `request_key` | `varchar(64)` | 否 | `utf8mb4_0900_bin` |
| 3 | `task_type` | `varchar(32)` | 否 | `utf8mb4_0900_ai_ci` |
| 4 | `status` | `varchar(16)` | 否 | `utf8mb4_0900_bin` |
| 5 | `raw_payload_ref` | `binary(16)` | 否 | 无 |
| 6 | `worker_id` | `varchar(64)` | 是 | `utf8mb4_0900_bin` |
| 7 | `created_at` | `datetime(3)` | 否 | 无 |
| 8 | `started_at` | `datetime(3)` | 是 | 无 |
| 9 | `finished_at` | `datetime(3)` | 是 | 无 |
| 10 | `failure_category` | `varchar(32)` | 是 | `utf8mb4_0900_bin` |
| 11 | `failure_detail` | `varchar(500)` | 是 | `utf8mb4_0900_ai_ci` |

`task_type` 和 `failure_detail` 在草案中没有单独指定排序规则，因此使用 `utf8mb4` 的默认 `utf8mb4_0900_ai_ci`。

Task 索引与约束：

- 主键 `task_id`
- 唯一索引 `uq_dev_only_exec_task_request(request_key)`
- 普通索引 `idx_dev_only_exec_task_status_created(status, created_at, task_id)`
- `chk_dev_only_exec_task_shape`，`ENFORCED=YES`

Attempt 字段顺序、类型和空值属性与草案一致：

| 顺序 | 字段 | 类型 | 空值 | 排序规则 |
| --- | --- | --- | --- | --- |
| 1 | `attempt_id` | `binary(16)` | 否 | 无 |
| 2 | `task_id` | `binary(16)` | 否 | 无 |
| 3 | `worker_id` | `varchar(64)` | 否 | `utf8mb4_0900_bin` |
| 4 | `started_at` | `datetime(3)` | 否 | 无 |
| 5 | `finished_at` | `datetime(3)` | 是 | 无 |
| 6 | `outcome` | `varchar(16)` | 是 | `utf8mb4_0900_bin` |
| 7 | `failure_category` | `varchar(32)` | 是 | `utf8mb4_0900_bin` |
| 8 | `failure_detail` | `varchar(500)` | 是 | `utf8mb4_0900_ai_ci` |
| 9 | `payload_length` | `int unsigned` | 是 | 无 |
| 10 | `payload_sha256` | `binary(32)` | 是 | 无 |
| 11 | `pipeline_outcome` | `varchar(32)` | 是 | `utf8mb4_0900_bin` |

Attempt 索引与约束：

- 主键 `attempt_id`
- 唯一索引 `uq_dev_only_exec_attempt_task(task_id)`
- 外键 `fk_dev_only_exec_attempt_task`
- 外键目标 `mtx_rdp_dev_only.dev_only_exec_task(task_id)`
- `DELETE_RULE=RESTRICT`，`UPDATE_RULE=RESTRICT`
- `chk_dev_only_exec_attempt_shape`，`ENFORCED=YES`

`SHOW CREATE TABLE` 把同库外键显示为 ``REFERENCES `dev_only_exec_task` (`task_id`)``。`information_schema.KEY_COLUMN_USAGE` 记录的引用库是 `mtx_rdp_dev_only`。

没有其他新建对象。库表现在是这三张：

| 表 | `CREATE_TIME` | `UPDATE_TIME` |
| --- | --- | --- |
| `dev_only_exec_attempt` | `2026-11-30 20:02:36` | 空 |
| `dev_only_exec_task` | `2026-11-30 20:02:08` | 空 |
| `dev_only_raw_payload_probe` | `2026-11-30 17:17:24` | `2026-11-30 17:18:54` |

探针表的创建和更新时间都早于本次建表，本次没有修改它。没有执行测试插入，也没有用非法行验证 `CHECK`。

## 6. 偏差

没有发现需要修复的结构偏差，因此没有执行 `ALTER` 或 `DROP`。

MySQL 对已执行语句的展示差异只包括：省略 `IF NOT EXISTS`、可空列写成 `DEFAULT NULL`、字面量带 `_utf8mb4` 前缀，以及未显式指定的表级排序规则显示为 `utf8mb4_0900_ai_ci`。字段、索引、外键动作和 `CHECK` 条件与第 9 节一致。

## 7. 边界声明

没有连接公司、测试或生产数据库。没有对其他数据库执行 DDL 或 DML。没有修改 Java、Maven、模块、配置或 DDL 草案。没有启动 Worker，没有领取任务，没有执行 Pipeline。没有把本次建表写成正式执行权 ADR。

结论：**PASS**。两张表都已创建，结构核验通过。下一阶段仍需先审查本报告，再决定是否实现 Java 最小闭环。
