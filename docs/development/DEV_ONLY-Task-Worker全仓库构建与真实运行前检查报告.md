# DEV_ONLY Task / Worker 全仓库构建与真实运行前检查报告

- 检查时间：2026-11-30 20:57 +0800
- HEAD：`b56abb509d319429f2ab0d721b5d59c8c4057b60`
- 结论：全仓库 `./mvnw -B clean verify` 通过。本轮只做了只读数据库检查，没有启动 Worker，没有执行真实 Pipeline，没有写入数据库
- 真实运行：前置条件尚未全部满足，本报告只给出下一阶段方案

## 1. 全仓库构建

命令：

```bash
./mvnw -B clean verify
```

结束时间：2026-11-30 20:57:46 +0800。结果：`BUILD SUCCESS`，总耗时 1 分 17 秒。十个模块和根 POM 都参与构建，没有失败模块。

| 模块 | 结果 | 测试 |
| --- | --- | --- |
| `platform-common` | SUCCESS | 31 通过，0 跳过 |
| `platform-core` | SUCCESS | 25 通过，0 跳过 |
| `platform-messaging` | SUCCESS | 6 条中 5 通过、1 跳过 |
| `platform-connector` | SUCCESS | 12 通过，0 跳过 |
| `platform-transform` | SUCCESS | 5 通过，0 跳过 |
| `platform-quality` | SUCCESS | 3 通过，0 跳过 |
| `platform-writer` | SUCCESS | 42 通过，0 跳过 |
| `platform-pipeline` | SUCCESS | 18 通过，0 跳过 |
| `app-admin` | SUCCESS | 29 通过，0 跳过 |
| `app-worker` | SUCCESS | 95 条中 94 通过、1 跳过 |

合计 266 条测试，264 通过，0 失败，2 跳过。跳过的是既有活体测试，环境变量没有打开：

- `DevOnlyKafkaLiveTest` 需要 `MTX_RDP_DEV_KAFKA_LIVE=true`
- `DevOnlyRawPayloadProbeLiveTest` 需要 `MTX_RDP_DEV_PAYLOAD_PROBE=true`

没有为了通过而跳过测试或关闭检查。根 POM 仍只有上述十个模块。

构建前 `git status --short` 为空，`git diff --check` 退出码为 0。构建没有修改已跟踪源码。

## 2. 依赖与启动边界

依赖过滤命令：

```bash
./mvnw -B -pl platform-core,platform-writer,app-worker,app-admin -am dependency:tree -Dincludes=com.baomidou:mybatis-plus-spring-boot3-starter,org.springframework:spring-jdbc,org.springframework.boot:spring-boot-starter-jdbc,com.zaxxer:HikariCP,org.springframework:spring-tx
```

过滤结果为空。MyBatis-Plus 仍只出现在根 POM 的 `dependencyManagement`。类路径上没有 MyBatis-Plus、Spring JDBC、HikariCP 或 Spring 事务模块。

`application-local.yml` 写了 `pool.maximum-size`，但没有对应的连接池实现进入类路径。DEV_ONLY 执行入口使用调用方传入的单条 JDBC 连接，不从该配置创建连接池。

`DevOnlyExecEntry`、`DevOnlyExecWorker` 和 `DevOnlyExecLaunchGuard` 没有 Spring 注解。`WorkerApplication` 不引用它们。默认 Spring Boot 启动不会领取任务。

Kafka 消费链路的源码没有相对 HEAD 的改动。本次 verify 中 `PipelineMessageHandlerTest` 5 通过，`WorkerKafkaConsumptionTest` 10 通过。

## 3. 数据库拓扑

本机 `127.0.0.1:3306` 不是 SSH 隧道。`lsof` 显示监听进程是 Docker。容器是 `dp-study-mysql`，镜像 `mysql:8.0.46`，端口映射 `0.0.0.0:3306->3306/tcp` 和 `[::]:3306->3306/tcp`。

因此回环地址连到的是本机 Docker 发布的 MySQL 8.0.46，不是另一台机器上的实例。端口同时发布在所有 IPv4 和 IPv6 接口上。Worker 入口仍只接受回环 URL，但数据库进程本身不是只绑定回环。

只读连接使用：

```text
jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC
```

连接建立后设置 `setReadOnly(true)`。凭据只从权限 `0600` 的 `.env` 读取。本报告不记录密码。

| 项目 | 结果 |
| --- | --- |
| `Connection.getCatalog()` | `mtx_rdp_dev_only` |
| `SELECT DATABASE()` | `mtx_rdp_dev_only` |
| `SELECT VERSION()` | `8.0.46` |
| `@@version_comment` | `MySQL Community Server - GPL` |
| `@@session.time_zone` | `SYSTEM` |
| `@@system_time_zone` | `CST` |
| URL 时区参数 | `connectionTimeZone=UTC` |
| `utf8mb4_0900_bin` | `PAD_ATTRIBUTE=NO PAD` |

没有执行 `USE`，也没有执行 `INSERT`、`UPDATE` 或 `DELETE`。

## 4. 账号与权限

当前账号是 `mtx_rdp_dev`@`%`。`SHOW GRANTS` 只有两条：

- `USAGE ON *.*`
- `ALL PRIVILEGES ON mtx_rdp_dev_only.*`

`information_schema.user_privileges` 只有 `USAGE`，并且 `IS_GRANTABLE=NO`。`schema_privileges` 只出现 `mtx_rdp_dev_only`，其中包含 `SELECT`、`INSERT`、`UPDATE`，也包含 `DELETE`、`DROP`、`ALTER`、`CREATE`。没有表级单独授权，因为库级权限已经覆盖。

当前服务器 `information_schema.SCHEMATA` 只有 `information_schema`、`performance_schema` 和 `mtx_rdp_dev_only`。没有看到其他业务库，也没有看到对其他业务库的写入授权。按这次只读结果，不能把该账号写成拥有生产库写入权限。生产库写入不构成“无法证明”的阻断。

账号权限仍宽于真实运行所需的 `SELECT`、`INSERT`、`UPDATE`。它可以从任意主机匹配 `%`，并能对整个 `mtx_rdp_dev_only` 执行 `DELETE` 和 `DROP`。下一阶段的操作清单不得使用这些语句。清理没有单独授权时，禁止 `DELETE`。

## 5. 表与原文

`mtx_rdp_dev_only` 里有三张表，都是 InnoDB、`utf8mb4_0900_ai_ci`：

| 表 | 行数 | 结构核对 |
| --- | --- | --- |
| `dev_only_exec_task` | 0 | 列、`utf8mb4_0900_bin` 的 `request_key`、唯一键 `uq_dev_only_exec_task_request`、二级索引 `idx_dev_only_exec_task_status_created` 和 `chk_dev_only_exec_task_shape` 仍在 |
| `dev_only_exec_attempt` | 0 | 唯一键 `uq_dev_only_exec_attempt_task`、外键 `fk_dev_only_exec_attempt_task` 的 `DELETE` 和 `UPDATE` 都是 `RESTRICT`，`chk_dev_only_exec_attempt_shape` 仍允许失败时 `pipeline_outcome` 为空 |
| `dev_only_raw_payload_probe` | 0 | 只有 `raw_payload_ref binary(16)` 和 `payload_bytes longblob`。没有 SHA-256 列 |

`status = 'RUNNING'` 的任务行数是 0。计划中的请求键 `dev-only-accept-b56abb5-20261130-01` 当前行数是 0。

原文存储没有可引用的正文，也没有库存摘要。`PayloadDigestCheck` 的预期值必须由验收程序根据已知字节计算后传入，不能从任务表或原文表读取。这是真实运行前尚未满足的条件。

## 6. 启动保护

公开执行方法仍是 `DevOnlyExecEntry.runOnce`。它先核对显式启用、`LOCAL`、`DEV_ONLY` 和声明地址，再读取 Worker 所持 `DevOnlyExecTaskStore` 的同一条连接。连接必须未关闭，catalog 与 JDBC URL 中的数据库都必须是 `mtx_rdp_dev_only`，URL 主机必须是 `127.0.0.1`、`localhost` 或方括号中的 `::1`，端口必须是 `3306`。许可绑定这条连接。默认启动不会调用该入口。

本次没有调用 `runOnce`，也没有打开 Worker 进程。

## 7. 尚未满足的真实运行条件

- 原文表为空。没有可交给 Worker 的 `raw_payload_ref`，也没有可信的 SHA-256 来源。
- 验收程序必须显式调用 `DevOnlyExecEntry.runOnce`，并自己计算预期摘要。当前没有这样一个已授权的运行入口进程。
- 账号拥有 `DELETE` 和 `DROP`。运行步骤必须避开它们，清理需要另一次授权。
- Docker 把 3306 发布到所有接口。运行时 JDBC URL 仍必须使用回环地址，并带 `connectionTimeZone=UTC`。会话时区现在是 `SYSTEM/CST`。

## 8. 下一阶段真实运行方案

本方案不在本轮执行。每一步失败都停止，不继续后面的写入，也不把未知提交改写成成功或失败。

1. 单独获得原文保存授权。向 `mtx_rdp_dev_only.dev_only_raw_payload_probe` 保存一条已知正文，使用 `RawPayloadRef.toBytes()`。保存后用同一连接读回，计算长度和 SHA-256。读回字节与原文不一致时停止。预期摘要只留在验收程序内存中。
2. 再次只读确认 `request_key = 'dev-only-accept-b56abb5-20261130-01'` 的行数仍是 0，并且没有 `RUNNING`。任一不为 0 时停止并更换键，不复用旧任务。
3. 用该键、固定 `task_type` 和上一步的 `raw_payload_ref` 创建一条 `PENDING` 任务。查询：

```sql
SELECT task_id, task_type, status, raw_payload_ref
FROM mtx_rdp_dev_only.dev_only_exec_task
WHERE request_key = 'dev-only-accept-b56abb5-20261130-01'
```

预期是一行，状态 `PENDING`，类型和引用与创建参数相同。行数不是 1 时停止。
4. 用相同键和相同参数再创建一次。预期返回已有任务，行数仍是 1。再用相同键但不同 `task_type` 或不同引用创建一次。预期是冲突，不新增行。出现第二行时停止。
5. 显式构造 Worker，连接必须是 `127.0.0.1:3306/mtx_rdp_dev_only` 且 `connectionTimeZone=UTC`。调用 `DevOnlyExecEntry.runOnce(true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only", worker)`。保护拒绝或提交结果未知时停止，不重领，不重放 Pipeline。
6. 领取成功后、Pipeline 完成前，可以只读核对 Attempt 已插入且 `outcome` 为空。若这一步观察不到窗口，则以完成后的 Attempt 行作为证据。预期最终有一条 Attempt，`worker_id` 与本次进程生成的 UUIDv4 文本相同。
7. Worker 读取原文并与第 1 步的长度和 SHA-256 比较。不一致时预期任务和 Attempt 都是 `FAILED`，`failure_category` 为 `PAYLOAD_DIGEST`，`pipeline_outcome` 为空，并且 Pipeline 没有被调用。摘要一致时才调用现有 `SinglePassPipeline`。
8. 完成后查询：

```sql
SELECT status, worker_id, failure_category, failure_detail
FROM mtx_rdp_dev_only.dev_only_exec_task
WHERE request_key = 'dev-only-accept-b56abb5-20261130-01'
```

```sql
SELECT outcome, failure_category, pipeline_outcome, payload_length, payload_sha256
FROM mtx_rdp_dev_only.dev_only_exec_attempt
WHERE task_id = ? AND worker_id = ?
```

Pipeline 成功时，任务状态是 `SUCCEEDED`，Attempt 的 `outcome` 和 `pipeline_outcome` 都是 `SUCCEEDED`，长度与 SHA-256 等于第 1 步。Pipeline 返回失败时，两边都是 `FAILED`，`pipeline_outcome` 等于实际 `PipelineOutcome.name()`。出现 `RUNNING` 且完成提交结果未知时停止，不再次更新。
9. 再用错误 catalog、非回环 URL 或未显式启用调用入口。预期 `LAUNCH_REJECTED`，任务行数不变。
10. 数据保留。成功或失败的任务行、Attempt 行和原文行都留下，供审查。禁止在本方案中执行 `DELETE`、`DROP` 或 `TRUNCATE`。需要清理时另开授权，授权前停止。
