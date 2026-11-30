# DEV_ONLY Task / Worker 本机闭环设计与 DDL 草案

- 状态：草案，待审查。不是 ADR，不是已批准的正式执行权模型。
- 基线：`c0ddb6a7292fcebf584bf628fefd4f266e9f44c5`
- 日期：2026-11-30
- 本轮只修订文档中的 SQL 库名限定。未改 Java 业务代码，未改 Maven 依赖，未连接数据库，未执行 SQL 或 DDL。

范围只限本机库 `mtx_rdp_dev_only`。表名使用 `dev_only_exec_` 前缀。不复用 `dev_only_task`、`dev_only_task_run`、`dev_only_raw_message` 和 `dev_only_raw_payload_probe`。不创建正式原文表，不把原文正文写入任务表，不决定 SC-1 正文列类型。不引入 `CURRENT`、`RETRY_WAITING`、租约、代次或自动重试。不增加 `spring-boot-starter-web`，不新增 Maven 模块。现有 Pipeline 四阶段规则保持不变。

DEV_ONLY JDBC 连接在发送任何 Task 或 Attempt 语句之前，必须确认目标数据库是 `mtx_rdp_dev_only`。目标不匹配就立即停止，不发 SQL。所有运行语句和 DDL 都写出 `mtx_rdp_dev_only.dev_only_exec_task` 或 `mtx_rdp_dev_only.dev_only_exec_attempt`，不依赖连接当前的默认数据库。不允许执行 `USE` 切换默认库，也不允许用切换默认库绕过上述校验。不允许连接生产数据库。

[调度边界](../architecture/scheduling.md) 写明：进入实现前，Worker 执行权仍要单独的 ADR。本文不充当那份 ADR。`SKIP LOCKED` 只描述本机 DEV_ONLY 领取语句，不表示正式执行权已经实现。

## 1. 能力盘点

| 能力 | 当前实现 | 缺失内容 | 本草案处理 |
| --- | --- | --- | --- |
| Task Core 契约 | 无 Task 类型 | 标识、状态、流转、失败分类 | 以后放在 `platform-core`。本轮不写 Java |
| Task 持久化 | 夹具表不能条件更新 | 独立任务行 | 新表 `dev_only_exec_task` |
| Task 状态机 | 无 | 非法状态可能被写入 | 只有 `PENDING`、`RUNNING`、`SUCCEEDED`、`FAILED` |
| 执行者身份 | 无 | 固定名称会被另一个进程复用 | 每次进程启动生成新的 UUIDv4 实例 ID |
| 原子领取 | 无 | 两个 Worker 可能领到同一行 | 同一事务内锁定、条件更新、插入 Attempt |
| Worker 生命周期 | 启动类没有执行循环 | 停机边界 | 以后做显式循环，不进默认启动。本轮不写代码 |
| Pipeline | `SinglePassPipeline` 已有四阶段 | 没有 Task 驱动 | 只有领取事务明确提交成功后才调用 |
| 执行记录 | 夹具运行表 | 不能和任务终态绑在同一事务 | 新表 `dev_only_exec_attempt`。一个任务本轮只一行 |
| 失败处理 | Pipeline 有阶段结果 | 未落库 | Pipeline 阶段失败写成 `FAILED` 并记下实际 `PipelineOutcome`。读取或摘要失败也写成 `FAILED`，但 `pipeline_outcome` 为空。提交结果未知不写成 `FAILED` |
| 进程重启 | 无 | 崩溃后的 `RUNNING` 没有归属 | 不自动重领，不自动重放 |
| SC-1 引用 | `RawPayloadRef.toBytes()` | 任务表还没有这一列 | `raw_payload_ref BINARY(16)`，字节序与现有引用相同 |
| 创建幂等 | 无 | 重复请求可能插两行 | `request_key` 使用 `utf8mb4_0900_bin`。大小写和尾部空格都参与比较 |
| Admin | 无 Web，也无任务入口 | 创建和查询 | 以后用 Java 入口。本轮不加 Web 依赖 |

来源系统和接入时间没有已确认的持久化字段。收口草案排除把它们放进原文表。本草案不新增这两列。`PipelineInput.sourceName` 仍只留在内存调用里。

Attempt 每个 Task 仅一行，是本轮 DEV_ONLY 单次执行约束。它不是正式平台已经确定的重试模型。

## 2. 状态

允许的流转只有：

1. `PENDING` → `RUNNING`
2. `RUNNING` → `SUCCEEDED`
3. `RUNNING` → `FAILED`

其他流转在应用层拒绝。数据库 `CHECK` 再拒绝不符合形态的行。

| 状态 | Task 必须满足 |
| --- | --- |
| `PENDING` | 没有 `worker_id`、`started_at`、`finished_at`、`failure_category`、`failure_detail` |
| `RUNNING` | 有 `worker_id` 和 `started_at`。没有 `finished_at` 和失败信息 |
| `SUCCEEDED` | 有 `worker_id`、`started_at`、`finished_at`。没有失败信息 |
| `FAILED` | 有非空 `worker_id`、`started_at`、`finished_at` 和非空 `failure_category` |

| Attempt | 必须满足 |
| --- | --- |
| 未完成 | `finished_at`、`outcome`、`failure_category`、`failure_detail`、`pipeline_outcome` 都为空 |
| `SUCCEEDED` | 有 `finished_at`，`outcome='SUCCEEDED'`，没有失败信息，`pipeline_outcome='SUCCEEDED'` |
| `FAILED`，Pipeline 已执行 | 有 `finished_at`，`outcome='FAILED'`，`failure_category` 非空，`pipeline_outcome` 是这次调用实际返回的非成功结果 |
| `FAILED`，Pipeline 未执行 | 有 `finished_at`，`outcome='FAILED'`，`failure_category` 非空，`pipeline_outcome` 为空 |

失败不一定发生在 Pipeline 内。四种终态来源如下。

| 情况 | Task | Attempt.`pipeline_outcome` |
| --- | --- | --- |
| 原文读取失败 | `FAILED`，失败分类非空 | 空。此时没有 `PipelineOutcome` |
| 原文摘要或长度校验失败 | `FAILED`，失败分类非空 | 空。校验发生在调用 Pipeline 之前 |
| Pipeline 阶段执行失败 | `FAILED`，失败分类与实际结果对应 | 写入 `SinglePassPipeline` 实际返回的 `PipelineOutcome` 名称 |
| Pipeline 成功 | `SUCCEEDED` | 必须是实际成功结果，当前枚举名是 `SUCCEEDED` |

`pipeline_outcome` 只记录已经产生的结果。读取失败、摘要失败或长度校验失败不得填写任何占位值，也不得把成功结果写进去凑约束。`CHECK` 只能限制空值形态，不能证明某个非空值确实来自一次 Pipeline 调用。这一条由完成事务的写入方保证。

读回后的 `payload_length` 和 `payload_sha256` 可以在 Attempt 仍未完成时写入。它们不是终态字段。

Task 与 Attempt 的终态和失败分类必须在同一个完成事务里一起提交。`CHECK` 不能跨表，所以这条例由事务保证，不写成跨表约束。任一条更新的影响行数不是 1，就回滚整个完成事务。

## 3. Worker 实例 ID

`worker_id` 是进程实例标识，不是配置里的固定名称。

- 进程启动时生成一个新的 UUIDv4。
- 文本使用与 `RawPayloadRef.text()` 相同的 36 字符小写形式，放进 `VARCHAR(64)`。
- 同一进程内的多个线程共享这一个值。
- 进程再次启动必须生成另一个值。
- 完成更新的条件仍然是 `status='RUNNING' AND worker_id=?`。

这个方案能区分两个同时活着的进程，避免只用同一个配置名时互相完成对方的任务。它不能解决这些事：

- 进程崩溃后，新的实例 ID 对不上旧行，所以不能把那一行写成终态，也不能把旧行交还给别人。
- 没有租约和代次，超时不会自动换执行者。
- 不检测同一份 ID 被错误复制到另一个进程。
- 不构成 [调度边界](../architecture/scheduling.md) 所要求的正式执行权 ADR。

## 4. 创建请求

`request_key` 只用于创建请求幂等。它不是业务事件身份，不是原文去重键，也不能代替 `raw_payload_ref`。

比较语义是精确匹配。大小写不同视为不同键，尾部空格也参与比较。应用层使用 `String.equals`，不调用 `trim`，不转成小写，也不做 Unicode 规范化。只有字符完全相同才算同一个键。

列类型保持 `VARCHAR(64)`，显式使用 `utf8mb4_0900_bin`，不继承库或表的默认排序规则。MySQL 8.0 参考手册写明：`utf8mb4_bin` 的 `PAD_ATTRIBUTE` 是 `PAD SPACE`，比较时忽略尾部空格；`utf8mb4_0900_bin` 从 8.0.17 起提供，`PAD_ATTRIBUTE` 是 `NO PAD`，尾部空格和其他字符一样参与比较。ADR-0005 的服务器版本是 8.0.46，手册范围内包含这个排序规则。本轮没有连接数据库，也没有查询 `INFORMATION_SCHEMA.COLLATIONS`。获准实施时必须先确认该排序规则存在且 `PAD_ATTRIBUTE` 为 `NO PAD`。不是这个值就停止，不退回 `utf8mb4_bin`。

唯一索引 `uq_dev_only_exec_task_request` 使用列自身的排序规则。因此 `Key-A` 与 `key-a` 是两个键，`Key-A` 与末尾带一个空格的 `Key-A ` 也是两个键。读回后的值必须与原字符串 `String.equals` 为真，包括尾部空格。列必须是 `VARCHAR`，不能改成 `CHAR`。`CHAR` 在读出时会去掉尾部空格，读回值会和原键不一致。

不选用 `VARBINARY`。`utf8mb4_0900_bin` 已经同时满足区分大小写和保留尾部空格。改成二进制列还要另外规定 UTF-8 编码、非法字节和 64 字符与字节长度的转换，本草案不引入这套规则。

键超过 64 个字符时不得截断后再参与幂等比较。实施时如果服务器会静默截断超长键，必须停止。

`worker_id`、`status`、`outcome`、`failure_category` 和 `pipeline_outcome` 也使用 `utf8mb4_0900_bin`。完成条件里的执行者比较，以及 `CHECK` 里的状态字面量，都不沿用库默认排序规则，也不把带尾部空格的状态当成同一个状态。

创建参数在本草案里是 `task_type` 与 `raw_payload_ref`。`created_at` 不参与比较。`task_type` 不在唯一索引里，冲突比较由应用层对读回值做 `String.equals`。

| 请求 | 结果 |
| --- | --- |
| 新的 `request_key` | 插入 `PENDING` 任务并返回 |
| 相同 `request_key`，并且 `task_type`、`raw_payload_ref` 都相同 | 返回已有任务，不插入第二行 |
| 相同 `request_key`，但上述参数有任一不同 | 拒绝，返回明确冲突。不把旧任务当作本次成功结果 |

并发插入撞上唯一键时，后到的一方读取已提交行再做上面的比较。只看到唯一键冲突，不能直接当成成功。

幂等查询只按 `request_key` 定位。`task_type` 与 `raw_payload_ref` 仍由应用层比较，不放进 `WHERE`：

```sql
SELECT task_id, task_type, raw_payload_ref
FROM mtx_rdp_dev_only.dev_only_exec_task
WHERE request_key = ?;
```

没有已提交行时插入一条 `PENDING` 任务。其余列留空，以符合未领取形态：

```sql
INSERT INTO mtx_rdp_dev_only.dev_only_exec_task (
    task_id, request_key, task_type, status, raw_payload_ref, created_at
) VALUES (?, ?, ?, 'PENDING', ?, ?);
```

插入因唯一键冲突失败时，用上面同一条查询读取已提交行。`task_type` 与 `raw_payload_ref` 都相同则返回该任务。任一不同则返回冲突，不把旧任务当作本次成功。不使用 `ON DUPLICATE KEY UPDATE`。

## 5. 领取事务

变更前没有 Task 领取链路。下面是草案，数据库表仍未创建。

```mermaid
sequenceDiagram
    participant Worker as Worker 进程[规划中]
    participant Db as mtx_rdp_dev_only[外部][规划中]
    participant Pipe as SinglePassPipeline[复用]

    Worker->>Db: 开始领取事务
    Worker->>Db: 锁定一条 PENDING
    Worker->>Db: 条件更新为 RUNNING 并插入 Attempt
    alt 提交前失败
        Worker->>Db: 回滚
        Db-->>Worker: 任务仍是 PENDING
    else commit 明确成功
        Worker->>Pipe: 才允许执行
        Pipe-->>Worker: 阶段结果
        Worker->>Db: 另起完成事务
    else commit 抛错
        Worker-->>Worker: 结果未知，关闭连接
        Note over Pipe: 不执行 Pipeline
    end
```

| 节点 | 模块 | 职责 |
| --- | --- | --- |
| Worker 进程 [规划中] | app-worker | 生成实例 ID，领取、执行、完成。本轮没有代码 |
| mtx_rdp_dev_only [外部][规划中] | 本机开发库 | 保存任务和尝试。DDL 未执行 |
| SinglePassPipeline [复用] | platform-pipeline | 现有四阶段。领取提交成功后才调用 |

对现有 Kafka 消费、默认启动和正式表没有影响。

领取语句：

```sql
SELECT task_id
FROM mtx_rdp_dev_only.dev_only_exec_task
WHERE status = 'PENDING'
ORDER BY created_at, task_id
LIMIT 1
FOR UPDATE SKIP LOCKED;
```

然后在同一事务中：

```sql
UPDATE mtx_rdp_dev_only.dev_only_exec_task
SET status = 'RUNNING', worker_id = ?, started_at = ?
WHERE task_id = ? AND status = 'PENDING';
```

影响行数必须是 1。不是 1 就回滚，Attempt 也不留下。影响行数是 1 时才插入未完成的 Attempt。未完成列不写入，保持为空：

```sql
INSERT INTO mtx_rdp_dev_only.dev_only_exec_attempt (
    attempt_id, task_id, worker_id, started_at
) VALUES (?, ?, ?, ?);
```

锁定、更新、插入要么一起提交，要么一起回滚。

`SKIP LOCKED` 只用来跳过别人已经锁住的候选行。真正的领取是否成功，看条件更新的影响行数和事务是否明确提交。它不是执行权 ADR。

伪代码：

```text
开始领取事务
从 mtx_rdp_dev_only.dev_only_exec_task 按 created_at, task_id 锁定一条 PENDING
如果没有行
  提交空结果并返回未领到
把该行更新为 RUNNING，写入本进程实例 ID 和开始时间
如果影响行数不是 1
  回滚并返回未领到
向 mtx_rdp_dev_only.dev_only_exec_attempt 插入未完成 Attempt
如果插入失败
  回滚
提交
只有提交正常返回之后，才执行 Pipeline
```

Pipeline 不放在领取事务里面，避免执行期间一直占着行锁。

## 6. 完成事务

Pipeline 返回之后另起一个事务。成功和失败都使用同一条条件：

```sql
UPDATE mtx_rdp_dev_only.dev_only_exec_task
SET status = ?, finished_at = ?, failure_category = ?, failure_detail = ?
WHERE task_id = ? AND status = 'RUNNING' AND worker_id = ?;
```

影响行数不是 1，就回滚整个事务，不覆盖其他结果。同一事务里只更新尚未完成、且执行者相同的 Attempt：

```sql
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
  AND outcome IS NULL;
```

`outcome` 只能是 `SUCCEEDED` 或 `FAILED`，并且与 Task 的终态、失败分类相同。`pipeline_outcome` 按上面的四种来源赋值：Pipeline 实际返回了结果才写入该枚举名，否则绑定 `NULL`。这条更新的影响行数也必须是 1。Task 或 Attempt 任一影响行数不是 1，回滚整个完成事务，两条语句的修改都不保留。然后才 `commit`。`commit` 抛错时按第 7 节处理，不再发下一条语句。

停机时不再领取新任务。领取已经明确提交、进程仍在运行时，可以把当前任务做完并提交完成事务。进程消失后，行保持 `RUNNING`，不自动改回 `PENDING`，也不重放 Pipeline。

## 7. 提交结果未知

两条事务分开处理。未知结果都不是明确失败。不得在同一条已经不确定的连接上再执行语句。核查信息写进调用结果和进程日志，不在那条连接上再插入数据库行。是否另建持久核查表，仍未决定。

| 事务 | 提交前失败 | commit 明确成功 | commit 抛错 |
| --- | --- | --- | --- |
| 领取 | 回滚。任务保持 `PENDING`，没有 Attempt | 任务为 `RUNNING`。之后才可以执行 Pipeline | 结果未知。不执行 Pipeline，不立即再次领取，不改成 `FAILED`。关闭连接。若库里实际已经提交，任务保持 `RUNNING`，不自动恢复 |
| 完成 | 回滚。任务仍是 `RUNNING`，Attempt 仍未完成 | 两条记录一起进入相同终态 | 结果未知。不重放 Pipeline，不再次更新。关闭连接。不把未知写成 `FAILED` 或 `SUCCEEDED` |

数据库语句在提交前抛错，按“提交前失败”处理。`commit()` 自己抛错，才是提交结果未知。不用随后的查询去证明上一次已经回滚。

## 8. 时间与 UUID

所有 `DATETIME(3)` 表示 UTC 墙上时间，不表示会话所在地的本地时间。应用层用 `java.time.Instant` 生成时刻。DEV_ONLY JDBC URL 必须带 `connectionTimeZone=UTC`，与现有 `DevOnlyMysqlStore` 的 URL 约定相同。不依赖 JVM 默认时区去解释这些字段。

`task_id`、`attempt_id` 和 `raw_payload_ref` 都是 UUIDv4 的 `BINARY(16)`。字节序与 `RawPayloadRef.toBytes()` 相同：下标 0 到 7 是 `mostSigBits`，下标 8 到 15 是 `leastSigBits`，均为大端。不另写一套编码。

已有固定向量：

| 文本 | 字节 |
| --- | --- |
| `00112233-4455-4677-8899-aabbccddeeff` | `00 11 22 33 44 55 46 77 88 99 aa bb cc dd ee ff` |

`worker_id` 不存成第二套二进制。它保存同一种 UUIDv4 的规范文本。

## 9. DDL 草案

只允许库 `mtx_rdp_dev_only`。审查通过之前不执行。

```sql
CREATE TABLE IF NOT EXISTS mtx_rdp_dev_only.dev_only_exec_task (
    task_id BINARY(16) NOT NULL,
    request_key VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    task_type VARCHAR(32) NOT NULL,
    status VARCHAR(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    raw_payload_ref BINARY(16) NOT NULL,
    worker_id VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL,
    created_at DATETIME(3) NOT NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    failure_category VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL,
    failure_detail VARCHAR(500) NULL,
    PRIMARY KEY (task_id),
    UNIQUE KEY uq_dev_only_exec_task_request (request_key),
    KEY idx_dev_only_exec_task_status_created (status, created_at, task_id),
    CONSTRAINT chk_dev_only_exec_task_shape CHECK (
        (status = 'PENDING'
            AND worker_id IS NULL
            AND started_at IS NULL
            AND finished_at IS NULL
            AND failure_category IS NULL
            AND failure_detail IS NULL)
        OR (status = 'RUNNING'
            AND worker_id IS NOT NULL
            AND worker_id <> ''
            AND started_at IS NOT NULL
            AND finished_at IS NULL
            AND failure_category IS NULL
            AND failure_detail IS NULL)
        OR (status = 'SUCCEEDED'
            AND worker_id IS NOT NULL
            AND worker_id <> ''
            AND started_at IS NOT NULL
            AND finished_at IS NOT NULL
            AND failure_category IS NULL
            AND failure_detail IS NULL)
        OR (status = 'FAILED'
            AND worker_id IS NOT NULL
            AND worker_id <> ''
            AND started_at IS NOT NULL
            AND finished_at IS NOT NULL
            AND failure_category IS NOT NULL
            AND failure_category <> '')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mtx_rdp_dev_only.dev_only_exec_attempt (
    attempt_id BINARY(16) NOT NULL,
    task_id BINARY(16) NOT NULL,
    worker_id VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    started_at DATETIME(3) NOT NULL,
    finished_at DATETIME(3) NULL,
    outcome VARCHAR(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL,
    failure_category VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL,
    failure_detail VARCHAR(500) NULL,
    payload_length INT UNSIGNED NULL,
    payload_sha256 BINARY(32) NULL,
    pipeline_outcome VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL,
    PRIMARY KEY (attempt_id),
    UNIQUE KEY uq_dev_only_exec_attempt_task (task_id),
    CONSTRAINT fk_dev_only_exec_attempt_task
        FOREIGN KEY (task_id) REFERENCES mtx_rdp_dev_only.dev_only_exec_task (task_id)
        ON DELETE RESTRICT
        ON UPDATE RESTRICT,
    CONSTRAINT chk_dev_only_exec_attempt_shape CHECK (
        (worker_id IS NOT NULL
            AND worker_id <> ''
            AND finished_at IS NULL
            AND outcome IS NULL
            AND failure_category IS NULL
            AND failure_detail IS NULL
            AND pipeline_outcome IS NULL)
        OR (worker_id IS NOT NULL
            AND worker_id <> ''
            AND finished_at IS NOT NULL
            AND outcome IS NOT NULL
            AND outcome = 'SUCCEEDED'
            AND failure_category IS NULL
            AND failure_detail IS NULL
            AND pipeline_outcome IS NOT NULL
            AND pipeline_outcome = 'SUCCEEDED')
        OR (worker_id IS NOT NULL
            AND worker_id <> ''
            AND finished_at IS NOT NULL
            AND outcome IS NOT NULL
            AND outcome = 'FAILED'
            AND failure_category IS NOT NULL
            AND failure_category <> ''
            AND (pipeline_outcome IS NULL
                OR (pipeline_outcome IS NOT NULL
                    AND pipeline_outcome <> ''
                    AND pipeline_outcome <> 'SUCCEEDED')))
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

任务表没有 `payload_bytes`。外键写成 `mtx_rdp_dev_only.dev_only_exec_task (task_id)`。没有指向原文表的外键。

本轮不提供任务删除。外键使用 `ON DELETE RESTRICT` 和 `ON UPDATE RESTRICT`，不级联删除 Attempt。主键不更新。以后若有人直接删除仍有 Attempt 的任务行，数据库拒绝该删除。

`CREATE TABLE IF NOT EXISTS` 在同名表已经存在时不会修改字段、索引、`CHECK` 或外键。实施前必须先检查两张目标表是否已经存在，并确认 `utf8mb4_0900_bin` 的 `PAD_ATTRIBUTE` 是 `NO PAD`。不存在才允许按本节创建。已经存在时，对照本节核对字段、类型、排序规则、索引、`CHECK` 和外键。有任何不一致就停止。不自动 `DROP`，不自动 `ALTER`，也不覆盖。本轮不连接数据库，这项检查留到获准实施时做。

### 9.1 MySQL 8.0.46 的 CHECK

MySQL 8.0 参考手册写明：从 8.0.16 起，`CHECK` 在 `INSERT`、`UPDATE`、`REPLACE` 和 `LOAD DATA` 时强制执行；8.0.16 之前只解析、不执行。ADR-0005 接受的服务器版本是 8.0.46，晚于 8.0.16。本轮没有连接数据库，也没有在本机实例上执行 `SELECT VERSION()` 或试插非法行。

手册还限制：`CHECK` 表达式不能包含子查询、参数、变量、存储函数或用户定义函数，并且必须确定。因此这里只用空值判断和状态字面量。跨表一致不能放进 `CHECK`。`CHECK` 失败只拒绝该语句，不产生本项目的业务错误码。

MySQL 的 `CHECK` 只在结果为 `FALSE` 时拒绝行。结果为 `UNKNOWN` 时约束仍然通过。`outcome` 允许为空，所以单独写 `outcome = 'SUCCEEDED'` 时，`NULL` 比较得到的是 `UNKNOWN`，不是 `FALSE`。旧表达式里，`finished_at` 已有值而 `outcome` 为空会变成 `FALSE OR UNKNOWN OR UNKNOWN`，也就是 `UNKNOWN`，约束不会拒绝这行。

修订后，未完成分支要求 `finished_at IS NULL AND outcome IS NULL`。两个终态分支都先要求 `finished_at IS NOT NULL AND outcome IS NOT NULL`，再比较 `SUCCEEDED` 或 `FAILED`。`NULL IS NOT NULL` 的结果是 `FALSE`。因此下面两行的整个 `CHECK` 都是 `FALSE`，会被拒绝：

- `finished_at` 有值且 `outcome` 为空。
- `finished_at` 为空且 `outcome` 有值。

成功分支要求失败信息为空，并要求 `pipeline_outcome IS NOT NULL AND pipeline_outcome = 'SUCCEEDED'`。`pipeline_outcome` 为空时，`IS NOT NULL` 已经是 `FALSE`，后面的等值比较即使是 `UNKNOWN`，整个成功分支仍是 `FALSE`。

失败分支要求 `failure_category IS NOT NULL AND failure_category <> ''`。`failure_category` 为空时，前一个判断是 `FALSE`，空字符串比较带来的 `UNKNOWN` 不会让分支通过。`pipeline_outcome` 允许为空：`IS NULL` 为 `TRUE`。若它非空，则必须不是空字符串，也不是 `SUCCEEDED`。空字符串或成功结果使这个子表达式为 `FALSE`。因此读取失败和摘要失败可以不写 `pipeline_outcome`，不需要伪造一个结果来通过约束。

Task 的 `status` 列是 `NOT NULL`，状态字面量比较不会因为 `NULL` 变成 `UNKNOWN`。Task 的失败分支同样先写 `failure_category IS NOT NULL`，再排除空字符串。Task 和 Attempt 凡是要求执行者的分支，都先写 `worker_id IS NOT NULL`，再写 `worker_id <> ''`。`NULL` 时前一个判断是 `FALSE`。

成功状态带上失败分类，或失败状态没有失败分类，结果都是 `FALSE`。未完成、带成功结果的 `SUCCEEDED`、`pipeline_outcome` 为空的 `FAILED`、带实际非成功结果的 `FAILED`，分别使对应分支为 `TRUE`。`CHECK` 不证明非空的 `pipeline_outcome` 来自真实调用。

## 10. 测试清单

这些测试留到 DDL 审查通过并开始实现之后。本轮没有编写，也没有连接数据库。

1. 进程启动生成新的 `worker_id`。两次启动的值不同。同一进程的两个线程使用同一个值。配置里的固定名称不会被当作实例 ID。
2. 创建新 `request_key` 得到 `PENDING` 任务。
3. 相同 `request_key` 且 `task_type`、`raw_payload_ref` 相同，返回已有任务，不插入第二行。
4. 相同 `request_key` 但引用或类型不同，返回冲突，响应里不把旧任务当作成功结果。
5. 不同 `request_key` 即使引用相同，也创建另一条任务。
6. `Key-A` 与 `key-a` 是两个键。两者都可以插入，不会被唯一索引当成同一个请求。
7. `Key-A` 与末尾带一个空格的 `Key-A ` 是两个键。读回值保留这个空格，并且与原字符串 `String.equals` 为真。
8. 只有大小写和尾部空格都相同的键才走已有任务或冲突比较。
9. 非法状态流转在写入前被拒绝。
10. `PENDING` 带执行者、`RUNNING` 带结束时间、`FAILED` 没有失败分类或失败分类为空字符串，都违反对应 `CHECK`。
11. Attempt 约束必须实际拒绝这些行，不能只凭文字说明：`finished_at` 有值而 `outcome` 为空；`finished_at` 为空而 `outcome` 有值；`outcome='SUCCEEDED'` 且 `failure_category` 非空；`outcome='FAILED'` 且 `failure_category` 为空；`outcome='SUCCEEDED'` 且 `pipeline_outcome` 为空；`outcome='FAILED'` 且 `pipeline_outcome` 为空字符串；`outcome='FAILED'` 且 `pipeline_outcome='SUCCEEDED'`。
12. 三种合法 Attempt 可以写入：未完成且 `pipeline_outcome` 为空；`SUCCEEDED` 且 `pipeline_outcome='SUCCEEDED'`；`FAILED`、失败分类非空且 `pipeline_outcome` 为空。
13. Pipeline 实际返回非成功结果时，`FAILED` 行可以写入该结果，例如 `WRITER_FAILED`。这个值必须来自该次调用，测试不得为了通过约束另造一个名字。
14. 领取使用 `created_at, task_id` 顺序，只锁一条 `PENDING`。
15. 条件更新影响行数不是 1 时，领取事务回滚，Attempt 行不存在。
16. 两个 Worker 并发领取同一条任务，只有一方提交成功。
17. 领取事务提交前失败，任务仍是 `PENDING`。
18. 领取 `commit` 抛错：不调用 Pipeline，不立即再领，不写成 `FAILED`，连接关闭，调用结果标成待人工核查。
19. 只有领取提交明确成功后，Pipeline 才执行一次。
20. Pipeline 成功后，任务和 Attempt 在同一事务写成 `SUCCEEDED`，Attempt 的 `pipeline_outcome` 为 `SUCCEEDED`。
21. 原文读取失败后，两边都写成 `FAILED`，Attempt 的 `pipeline_outcome` 为空。不调用 Pipeline。
22. 原文摘要或长度校验失败后，两边都写成 `FAILED`，Attempt 的 `pipeline_outcome` 为空。不调用 Pipeline。
23. Pipeline 阶段失败后，两边都写成 `FAILED`，`pipeline_outcome` 等于该次 `PipelineOutcome`，不得改成另一个枚举名。
24. 完成事务里，Task 条件是 `status='RUNNING' AND worker_id=?`。Attempt 条件是 `task_id=? AND worker_id=? AND finished_at IS NULL AND outcome IS NULL`。任一条影响行数不是 1，整个事务回滚。
25. 完成 `commit` 抛错：不重放 Pipeline，不再次更新，不把未知结果改写成终态，连接关闭。
26. Worker 停机后不再领取。已经提交领取且进程仍在时，当前任务可以完成。
27. 进程退出后留下的 `RUNNING` 在重启后不被自动重领，Pipeline 不自动重放。
28. 按 `raw_payload_ref` 读取原文。任务表不保存正文。长度和 SHA-256 记在 Attempt 上。
29. `task_id` 与 `raw_payload_ref` 使用固定向量 `00112233-4455-4677-8899-aabbccddeeff`，字节为 `00 11 22 33 44 55 46 77 88 99 aa bb cc dd ee ff`。
30. 固定 `Instant` 写入 `DATETIME(3)` 时按 UTC 解释，不随 JVM 默认时区增减小时。
31. 删除仍有 Attempt 的任务被 `RESTRICT` 拒绝。没有删除任务的业务入口。外键引用的是 `mtx_rdp_dev_only.dev_only_exec_task(task_id)`。
32. 创建查询、创建插入、领取查询、领取更新、Attempt 插入、两条完成更新都带库名 `mtx_rdp_dev_only`。连接目标不是该库时停止。不执行 `USE`，不连接生产库。

默认测试不连接生产库。连接本机库的测试必须单独打开，并且只允许 `mtx_rdp_dev_only`。

## 11. 未决事项

1. Worker 正式执行权仍要独立 ADR。[调度边界](../architecture/scheduling.md) 的这句话没有被本文关闭。`SKIP LOCKED`、实例 ID 和条件更新都不是那份 ADR。
2. 崩溃后留下的 `RUNNING` 由谁、在什么条件下人工改写，还没有操作规程。
3. 提交结果未知的持久核查表没有选定。当前只要求调用结果和进程日志，不能在不确定的连接上再写。
4. SC-1 正式库名、正式表名、正文列类型和 C 仍未定。本文不决定它们。
5. 来源系统与接入时间没有已确认字段，所以没有放进表。
6. `app-admin` 没有 Web 依赖。创建和查询的 HTTP 接口不在本草案里。
7. Attempt 单行约束只属于这次 DEV_ONLY 单次执行，不能外推成正式重试模型。
8. 现有 Pipeline 仍拒绝空原文，Transform 仍要求 UTF-8。非 UTF-8 原文会在阶段失败，本草案不改这四阶段。
9. 读取失败和摘要失败的 `failure_category` 还没有已接受的正式错误码。本文只要求非空，不新增错误码。
10. `CHECK` 不能证明非空 `pipeline_outcome` 来自真实的 Pipeline 调用。写入方不得伪造。
11. 本轮没有在 MySQL 8.0.46 上查询 `utf8mb4_0900_bin` 的 `PAD_ATTRIBUTE`。实施前仍要核对，不一致就停止。

## 12. DDL 审查清单

获准实施前逐项核对。本轮没有执行。

1. 目标库只有 `mtx_rdp_dev_only`。
2. 表名是 `dev_only_exec_task` 与 `dev_only_exec_attempt`，不复用夹具表。
3. 任务表没有原文正文，也没有原文表外键。
4. `request_key` 的排序规则是 `utf8mb4_0900_bin`，`PAD_ATTRIBUTE` 是 `NO PAD`。`worker_id`、`status`、`outcome`、`failure_category` 和 `pipeline_outcome` 相同。
5. 唯一索引按精确值约束。`Key-A`、`key-a` 和末尾多一个空格的 `Key-A ` 互不相同。
6. Attempt.`task_id` 外键指向 `mtx_rdp_dev_only.dev_only_exec_task(task_id)`，删除和更新都是 `RESTRICT`。
7. Attempt.`CHECK` 对 `outcome IS NULL` 的已完成行结果为 `FALSE`，不是 `UNKNOWN`。`SUCCEEDED` 必须有 `pipeline_outcome='SUCCEEDED'`。`FAILED` 允许 `pipeline_outcome` 为空。
8. 同名表已存在且结构不一致时停止，不 `DROP`，不 `ALTER`。
9. 时间列是 UTC 的 `DATETIME(3)`。`task_id`、`attempt_id` 和 `raw_payload_ref` 使用 `RawPayloadRef.toBytes()` 的大端 16 字节。
10. 领取或完成的 `commit` 抛错仍是结果未知，不改写成终态，也不在该连接上继续执行。
11. 创建、领取、完成和 DDL 中的 Task / Attempt 对象都写成 `mtx_rdp_dev_only.dev_only_exec_task` 或 `mtx_rdp_dev_only.dev_only_exec_attempt`。连接目标不匹配时停止。禁止 `USE`，禁止生产库。
12. 本文仍然不是 Worker 执行权 ADR。
