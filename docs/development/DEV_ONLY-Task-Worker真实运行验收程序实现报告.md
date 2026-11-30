# DEV_ONLY Task / Worker 真实运行验收程序实现报告

- 基线 HEAD：`d936aaa87736c1cdfc1c918b648c37701078090d`
- 完成时间：2026-11-30 21:17 +0800
- 结论：验收入口和离线测试已经写入 `app-worker`。本轮没有运行该入口，没有连接真实 MySQL，也没有启动 Worker

## 1. 变更前

变更前没有验收程序。`WorkerApplication` 启动 Spring 上下文，不调用 `DevOnlyExecEntry`。已有 Worker 的无请求键领取会锁定最早的一条 `PENDING` 任务。

```mermaid
sequenceDiagram
    actor Operator as 操作者 [外部]
    participant App as WorkerApplication [复用]
    participant Entry as DevOnlyExecEntry [复用]
    Operator->>App: 普通进程启动
    Note over App,Entry: 启动路径不调用执行入口
```

## 2. 变更后

手动入口是 `DevOnlyExecAcceptanceMain`。只有环境变量 `MTX_RDP_DEV_EXEC_ACCEPTANCE=true`，并且 placement、scope、地址和 catalog 都通过后才打开连接。验收只领取本次 `request_key`。

```mermaid
sequenceDiagram
    actor Operator as 操作者 [外部]
    participant Main as DevOnlyExecAcceptanceMain [新增]
    participant Accept as DevOnlyExecAcceptance [新增]
    participant Payload as MysqlRawPayloadStore [复用]
    participant Tasks as DevOnlyExecTaskStore [修改]
    participant Entry as DevOnlyExecEntry [修改]
    participant Worker as DevOnlyExecWorker [修改]
    participant Pipe as SinglePassPipeline [复用]
    Operator->>Main: 显式进程，不是 Spring 启动
    Main->>Accept: 传入原文、请求键和已有组件
    Accept->>Tasks: 只读确认请求键不存在
    Accept->>Payload: RawPayloadRoundTrip 保存并读回
    Accept->>Tasks: 创建、同参数再创建、不同参数冲突
    Accept->>Entry: runOnce 带本次 request_key
    Entry->>Worker: runAccepted
    Worker->>Tasks: 只锁定该键的 PENDING
    Worker->>Payload: 按引用读取
    Worker->>Pipe: 摘要一致才执行
    Worker->>Tasks: 完成同一条任务和尝试
    Accept->>Tasks: 只读观察最终状态
    Note over Accept,Tasks: 不执行 DELETE
```

| 节点 | 模块 | 职责 |
| --- | --- | --- |
| [新增] `DevOnlyExecAcceptanceMain` | `app-worker` | 读取显式环境变量，打开一条连接，调用验收。不是 Spring Bean |
| [新增] `DevOnlyExecAcceptance` | `app-worker` | 组织保存、幂等、冲突、带键执行和只读核对。不删除数据 |
| [新增] `DevOnlyExecAcceptanceSettings` | `app-worker` | 拒绝未打开的开关、非 LOCAL、非 DEV_ONLY、非回环、非 3306 和非 `mtx_rdp_dev_only` |
| [修改] `DevOnlyExecEntry` | `app-worker` | 新增带 `request_key` 的 `runOnce`。空键不会退回扫描其他任务 |
| [修改] `DevOnlyExecWorker` | `app-worker` | `runAccepted` 只把该键交给存储。原来的无键 `runOnce` 仍供既有调用使用 |
| [修改] `DevOnlyExecTaskStore` | `platform-writer` | 增加按请求键锁定和只读观察。不新增连接池或事务管理器 |
| [复用] `MysqlRawPayloadStore`、`RawPayloadRoundTrip`、`SinglePassPipeline` | 现有模块 | 保存、读回和四阶段编排沿用现有实现 |

对既有链路的影响：`WorkerApplication` 和 Kafka 消费配置没有修改。无请求键的领取语句保持原样。验收路径不调用它。

## 3. 保护

默认不执行。`DevOnlyExecAcceptanceMain` 在开关不是 `true` 时直接退出，不调用 `DriverManager`。

手动运行还要同时提供：

| 变量 | 要求 |
| --- | --- |
| `MTX_RDP_DEV_EXEC_ACCEPTANCE` | 精确等于 `true` |
| `MTX_RDP_DEV_EXEC_PLACEMENT` | `LOCAL` |
| `MTX_RDP_DEV_EXEC_SCOPE` | `DEV_ONLY` |
| `MTX_RDP_DEV_MYSQL_HOST` | `127.0.0.1`、`localhost` 或 `::1` |
| `MTX_RDP_DEV_MYSQL_PORT` | `3306` |
| `MTX_RDP_DEV_MYSQL_DATABASE` | `mtx_rdp_dev_only` |
| `MTX_RDP_DEV_MYSQL_USER` / `MTX_RDP_DEV_MYSQL_PASSWORD` | 非 root，口令不进入 `toString` |
| `MTX_RDP_DEV_EXEC_REQUEST_KEY` | 本次唯一键，不 trim |
| `MTX_RDP_DEV_EXEC_TASK_TYPE` | 本次任务类型 |
| `MTX_RDP_DEV_EXEC_PAYLOAD` | 明确给出的测试原文，按 UTF-8 字节使用 |

这些变量只是进程开关。它们不能代替数据库授权。

连接 URL 使用 `jdbc:mysql://回环:3306/mtx_rdp_dev_only`，并带 `connectionTimeZone=UTC`。`DevOnlyJdbcTarget` 读取这条执行连接的 catalog 和 URL。声明参数正确但连接指向其他库时，在保存原文之前拒绝。

请求键已经存在时停止，不覆盖、不复用。创建、同参数确认和冲突确认都成功后，才构造 Worker。领取或完成的提交结果未知时停止，不再次调用入口，也不再读快照去改写状态。

## 4. 原文、摘要和任务

原文写入现有 `dev_only_raw_payload_probe`。引用由 `MysqlRawPayloadStore.save` 内部的 `RawPayloadRef.generate()` 和 `RawPayloadRef.toBytes()` 生成。验收不另写插入语句。

`RawPayloadRoundTrip` 读回并逐字节比较。不一致时不创建任务。一致后，SHA-256 和长度只从这次输入字节在内存中计算，放进 `PayloadDigestCheck`。任务表和原文表都没有预期摘要列。摘要只对本次引用返回；其他引用返回 null，Worker 不会因此调用 Pipeline。

任务创建调用 `DevOnlyExecTaskStore.create`。同参数第二次必须返回已有任务。不同参数使用另一个 `task_type`，必须返回冲突。任一结果不是预期，或者提交结果未知，就不领取。

Worker 走 `DevOnlyExecEntry.runOnce(..., requestKey)`。锁定语句是带 `request_key = ?` 的 `FOR UPDATE SKIP LOCKED`，没有匹配行时返回空领取，不锁定其他 `PENDING`。Pipeline 使用现有的内存四阶段：`InMemoryMessageConnector`、`Utf8StructureTransform`、`RequiredStructureCheck`、`InMemoryRecordWriter`。这不是 Doris 写入，也不启动 Kafka。

完成后只执行 `SELECT` 观察任务状态、尝试结果、长度和 SHA-256。程序没有 `DELETE`、`DROP` 或 `TRUNCATE`。提交结果未知时不关闭连接，避免驱动在关闭时回滚。

## 5. 离线测试

命令：

```bash
./mvnw -B -pl app-worker -am test
```

结束时间：2026-11-30 21:17:52 +0800。结果：`BUILD SUCCESS`，耗时 43.250 秒。这条命令构建 Worker 及其依赖模块，不包含 `app-admin`。根 POM 的十个模块没有变化。

| 模块 | 测试 |
| --- | --- |
| `platform-common` | 31 通过 |
| `platform-core` | 25 通过 |
| `platform-messaging` | 6 条中 5 通过、1 跳过 |
| `platform-connector` | 12 通过 |
| `platform-transform` | 5 通过 |
| `platform-quality` | 3 通过 |
| `platform-writer` | 46 通过 |
| `platform-pipeline` | 18 通过 |
| `app-worker` | 108 条中 107 通过、1 跳过 |

失败数为 0。跳过的仍是未打开环境变量的活体测试：`DevOnlyKafkaLiveTest` 和 `DevOnlyRawPayloadProbeLiveTest`。本轮没有设置这两个变量，也没有设置 `MTX_RDP_DEV_EXEC_ACCEPTANCE`。

`DevOnlyExecAcceptanceTest` 13 个测试覆盖：未启用、错误 placement 或 catalog、读回不一致、摘要不一致且不调用 Pipeline、同参数必须返回已有任务、不同参数必须冲突、成功观察、Pipeline 失败记录实际结果、领取提交未知、完成提交未知且不重试、已存在请求键停止，以及结束时 `dataDeleted()` 为 false。测试使用 Mock 和 JDBC 替身，不连接 MySQL、Kafka、Doris 或 Nacos。

`git diff --check` 退出码为 0。`git status --short` 只显示本次 Java 文件。没有提交，也没有推送。

## 6. 真实运行前仍需授权

本轮没有执行真实验收。下一次运行前需要单独授权，至少包括：

- 允许向 `mtx_rdp_dev_only.dev_only_raw_payload_probe`、`dev_only_exec_task` 和 `dev_only_exec_attempt` 插入行。
- 运行前再次只读确认所选 `request_key` 不存在，并且没有需要处理的历史 `RUNNING`。程序发现已存在的键会停止。
- 明确测试原文。命令行环境变量只能提供 UTF-8 文本；任意二进制要由调用方把 `byte[]` 传给 `DevOnlyExecAcceptance.Command`。
- 使用已有 DEV_ONLY 账号。该账号目前拥有整个库的 `ALL PRIVILEGES`，包括 `DELETE` 和 `DROP`。验收程序不使用这些权限，但环境变量不能去掉它们。
- 不把这次运行交给 `WorkerApplication`，也不打开 Kafka、Doris 或 Nacos。
- 提交结果未知时停止人工处理，不自动重领、不自动重放。
- 数据保留到另一次清理授权。授权前不执行 `DELETE`。
