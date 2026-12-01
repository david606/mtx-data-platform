# Doris 结构化结果 Writer 实现报告

状态：默认关闭的 Doris Writer 已接入 Worker 的两处运行时 Pipeline。自动化测试已通过。Company FE 端口和 HTTP 可连通，现有非 root 账号认证失败，库表和 BE 状态未读到。建议 DDL 未执行，没有实写。

基线是 `1fe4d5a458bfe67c528776cb1b157f2e632e77f0`。本轮把已经实现的 `DorisStructuredRecordWriter` 接进 `app-worker` 的实际装配，不扩展 DEV_ONLY 的停机、恢复或任务状态。

## 1. 边界

| 组件 | 职责 |
| --- | --- |
| `InMemoryRecordWriter` | 默认 Writer。回执以 `memory:` 开头。不连接 Doris。`mtx.rdp.doris.writer.enabled` 为 false 或缺失时，DEV_ONLY Worker 和 Kafka 消费使用它 |
| `DorisStreamLoadWriter` | 既有 DEV_ONLY 探测客户端。本轮不修改它，也不把它当作平台 Writer |
| `DorisStructuredRecordWriter` | 新的平台 Writer。实现既有 `WriterStage`，并另有批量入口。只有显式打开配置或验收入口时才会创建 |

`platform-pipeline` 仍只依赖 `platform-common` 和 `platform-core`。`WriterStage.write` 与 `WriteResult` 没有改签名。`WriteResult` 仍然只有接受和失败。部分成功和结果未知放在 `DorisWriteOutcome`，再映射成带固定前缀的 `WriteResult.Failed`。

没有新增 Maven 模块，也没有新增 Doris JDBC 或官方 Java 客户端。ADR-0005 仍只锁定 Doris 服务器 4.0.7，客户端版本继续未锁定。这里使用 JDK `HttpClient` 调用官方 HTTP Stream Load。

## 2. 与 ADR-0005 的冲突

ADR-0005 规定 Doris 不承担原始报文正文。当前 `Utf8StructureTransform` 的结构化文本就是原文的 UTF-8。把 `structuredText` 或 `rawPayload` 写入 Doris，会把原文正文放进 Doris。

本轮因此不写入这两项。一条记录只包含：

| 列 | 来源 | 转换 |
| --- | --- | --- |
| `execution_id` | `PipelineExecutionContext.executionId` | 字符串，1 到 64 位，只允许字母、数字、下划线和连字符 |
| `source_name` | `TransformedPayload.sourceName` | 字符串，最长 128 |
| `structured_text_byte_length` | 结构化文本的 UTF-8 字节数 | JSON 数字。空文本不能形成记录，上限 1 MiB |
| `structured_text_sha256` | 结构化文本 UTF-8 的 SHA-256 | 64 位小写十六进制。计算失败则不发请求 |
| `accepted_at` | 调用方传入的 `Instant`，单条写入使用 Writer 的时钟 | UTC，格式 `yyyy-MM-dd HH:mm:ss.SSS` |

正文列需要单独决策后才能增加。本报告不把指纹写成原文已经保存。

## 3. 时序与实际装配

运行时只有两处创建 Pipeline：

| 入口 | 配置类 | 开关 | 阶段 |
| --- | --- | --- | --- |
| DEV_ONLY Worker | `WorkerTaskExecutionConfiguration` | `mtx.rdp.exec.enabled=true` | 连接、转换、质量、写入 |
| Kafka 消费 | `WorkerKafkaConsumptionConfiguration` | `mtx.rdp.kafka.consumer.enabled=true` | 同上 |

`WorkerApplication` 不调用 `DevOnlyExecAcceptanceMain`。该手动验收入口仍在自己的方法里 `new InMemoryRecordWriter()`，不进入上述两条运行链路。

Writer 选择只在 `DorisWriterConfiguration`。两个运行配置都 `@Import` 它，并注入唯一的 `WriterStage`。开关不进入转换、质量或任务完成代码。

- `enabled=false` 或缺失：只注册 `inMemoryRecordWriter`，不创建 Doris HTTP 客户端。
- `enabled=true`：只注册 `dorisStructuredRecordWriter`，`destroyMethod=close`。`DorisWriterProperties.toSettings()` 发现主机、库、表、账号、密码或 BE 名单不完整时抛出 `Doris Writer 配置不完整`，上下文启动失败，不回退内存 Writer。
- 两个条件互斥，同一次启动不会同时注册两个 Writer。

变更前，两处运行配置各自 `new InMemoryRecordWriter()`。即使 Doris Writer Bean 因配置打开而存在，运行 Pipeline 也不使用它。没有容器负责关闭内存 Writer。

```mermaid
sequenceDiagram
    participant Exec as WorkerTaskExecutionConfiguration [复用]
    participant Kafka as WorkerKafkaConsumptionConfiguration [复用]
    participant Pipeline as SinglePassPipeline [复用]
    participant Memory as InMemoryRecordWriter [复用]
    Exec->>Memory: 装配时直接 new
    Kafka->>Memory: 装配时直接 new
    Exec->>Pipeline: execute
    Kafka->>Pipeline: execute
    Pipeline->>Memory: write 一次
    Memory-->>Pipeline: memory 回执
    Note over Memory: 不连接 Doris [外部]
```

变更后，默认关闭时结果与变更前相同。打开且参数完整时，两条运行 Pipeline 使用同一个 Doris Writer。阶段顺序不变。质量拒绝发生在写入之前，不会发 Doris 请求。`SinglePassPipeline` 对一次执行只调用一次 Writer。`UNKNOWN` 和 `PARTIAL` 仍映射为 `DORIS_UNKNOWN:`、`DORIS_PARTIAL:`，`forbidsReplay` 为真，Writer 不再发送第二次请求。

```mermaid
sequenceDiagram
    participant Selector as DorisWriterConfiguration [新增]
    participant Exec as WorkerTaskExecutionConfiguration [修改]
    participant Kafka as WorkerKafkaConsumptionConfiguration [修改]
    participant Pipeline as SinglePassPipeline [复用]
    participant Writer as 唯一 WriterStage [修改]
    participant FE as Doris FE HTTP [外部]
    participant BE as 允许名单内的 BE [外部]
    Selector->>Writer: enabled=false 时内存 Writer，enabled=true 时 Doris Writer
    Exec->>Pipeline: 注入同一个 Writer
    Kafka->>Pipeline: 注入同一个 Writer
    Pipeline->>Pipeline: 转换后做质量检查 [复用]
    alt 质量拒绝
        Pipeline-->>Exec: QUALITY_REJECTED
        Note over Writer: 不调用 Writer
    else 质量通过且 Doris 打开
        Pipeline->>Writer: write 一次 [修改]
        Writer->>FE: 一次 PUT Stream Load
        opt FE 返回允许的 HTTP 重定向
            FE-->>Writer: 307 Location
            Writer->>BE: 同一次加载的第二次发送
        end
        Writer-->>Pipeline: 回执或 DORIS_FAILED、DORIS_PARTIAL、DORIS_UNKNOWN
    end
```

节点：

| 节点 | 状态 | 模块与职责 |
| --- | --- | --- |
| `DorisWriterConfiguration` | 新增 | `app-worker`。按开关提供唯一 Writer |
| `WorkerTaskExecutionConfiguration` | 修改 | `app-worker`。DEV_ONLY Pipeline 改为注入该 Writer |
| `WorkerKafkaConsumptionConfiguration` | 修改 | `app-worker`。Kafka Pipeline 改为注入该 Writer |
| `DorisStructuredRecordWriter` | 复用 | `platform-writer`。打开时执行一次 Stream Load |
| `InMemoryRecordWriter` | 复用 | `platform-writer`。关闭时保持原行为 |
| `SinglePassPipeline`、转换、质量、`DevOnlyExecWorker`、`PipelineMessageHandler` | 复用 | 阶段顺序、任务完成和消费处置不变 |
| `DevOnlyExecAcceptanceMain` | 复用 | 手动验收仍自己创建内存 Writer，不属于运行时装配 |
| Doris FE 与 BE | 外部 | 只有 Writer 打开且质量通过时才访问 |

DEV_ONLY 完成路径没有改。`DevOnlyExecWorker` 仍只调用一次 `pipeline.execute`，再按原有 `complete` 写任务和 Attempt。Pipeline 成功时任务和 Attempt 为 `SUCCEEDED`。其他结果仍把任务写成 `FAILED`，类别是 `PipelineOutcome` 名称，明细是 Pipeline 明细。Doris 明确失败、部分成功和结果未知因此都是 `WRITER_FAILED`，不会被记成 Pipeline 成功。Doris 结果不产生新的 `CommitUnknown`。`CommitUnknown` 仍只来自原有 JDBC 领取或完成。一条任务失败后不重放该任务的 Pipeline。

Kafka 仍由 `PipelineMessageHandler` 把成功、质量拒绝和其他失败分成原有 `ConsumptionDisposition`。不提交 Offset，也不因 Doris 结果重试。

默认 `enabled=false` 时，对既有 DEV_ONLY 和 Kafka 行为没有影响。Admin 不创建这个 Writer。Company 配置文件和 Admin 保持相同文本，Admin 不绑定该前缀。

## 4. 写入协议

目标是 Doris FE 的 HTTP Stream Load：

`PUT http://{fe-host}:{fe-http-port}/api/{database}/{table}/_stream_load`

请求头：

| 头 | 值 |
| --- | --- |
| `Authorization` | Basic。只放在请求头里，不进入异常、回执或配置的文本表示 |
| `Expect` | `100-continue`。JDK 默认禁止该头，Writer 类初始化时放开 |
| `Content-Type` | `application/json` |
| `format` | `json` |
| `strip_outer_array` | `true`。单条和批量都发送一个 JSON 数组 |
| `label` | 单条写入是 `wr-` 加执行标识。批量写入使用调用方标签 |
| `timeout` | 请求超时的整秒数，至少 1 秒。这是 Doris 服务端超时提示，不替代 HTTP 超时 |

重定向只跟随一次，并且只允许 `http`、配置中的 BE 主机和端口。比较时不解析 DNS。重定向前去掉 userinfo。名单外、HTTPS 或缺少 Location 都是明确失败，不会把认证发往该地址。这次跟随是 Stream Load 协议步骤，不是失败后的重放。

不设置 `two_phase_commit` 和 `max_filter_ratio`。不使用 JDBC，也不使用 MySQL 协议连接 9030。

## 5. 结果语义

| 情况 | `DorisWriteOutcome` | `WriteResult` | 是否允许调用方重放 |
| --- | --- | --- | --- |
| HTTP 200，`Success`，过滤行数为 0，加载行数等于提交行数 | `Succeeded` | `doris:{label}` | 不需要再写 |
| 参数、标签、空批、超限或 Writer 已关闭，请求未发出 | `Failed` | `DORIS_FAILED:` | 可以另作决定，本类不自动重试 |
| TCP 连接未建立 | `Failed`，说明是连接未建立 | `DORIS_FAILED:` | 同上 |
| HTTP 4xx，或 `Fail` 且加载行数为 0 | `Failed` | `DORIS_FAILED:` | 同上。再次尝试必须沿用原标签，并在得到未知结果后停止 |
| 加载行数大于 0，但过滤行数大于 0 或加载行数不等于提交行数 | `Partial` | `DORIS_PARTIAL:` | 禁止 |
| HTTP 超时、连接中断、HTTP 5xx、响应无法归类 | `Unknown` | `DORIS_UNKNOWN:` | 禁止 |
| Doris 状态为 `Publish Timeout` 或 `Label Already Exists` | `Unknown` | `DORIS_UNKNOWN:` | 禁止 |

`forbidsReplay` 对部分成功和结果未知返回真。Writer 内部没有重试循环。`SinglePassPipeline` 对失败结果只记录 `WRITER_FAILED`，不会再次调用 Writer。

验收入口看到部分成功或结果未知后直接返回，退出码是 4，不更换标签再发。明确失败的退出码是 3，同样只发送一次。开关未打开或目标库被拒绝时退出码是 2，请求数为 0。

## 6. 配置

前缀是 `mtx.rdp.doris.writer`，与 `mtx.rdp.dev.doris` 分开。默认 `enabled=false`。关闭时不创建 `HttpClient`，也不连接。

| 配置 | 环境变量 | 默认 |
| --- | --- | --- |
| `enabled` | 无对应启动开关 | `false` |
| `fe-host` | `MTX_RDP_DORIS_FE_HOST` | 空 |
| `fe-http-port` | `MTX_RDP_DORIS_FE_HTTP_PORT` | 常规文件为 `8030`，Java 默认是 0 |
| `be-allowlist` | `MTX_RDP_DORIS_BE_ALLOWLIST` | 空 |
| `database` | `MTX_RDP_DORIS_WRITER_DATABASE` | 空 |
| `table` | `MTX_RDP_DORIS_WRITER_TABLE` | 空 |
| `username` | `MTX_RDP_DORIS_WRITER_USER` | 空 |
| `password` | `MTX_RDP_DORIS_WRITER_PASSWORD` | 空 |
| `request-timeout` | `MTX_RDP_DORIS_WRITER_TIMEOUT` | `30s`，必须大于 0 且不超过 10 分钟 |
| `max-batch-rows` | `MTX_RDP_DORIS_WRITER_MAX_BATCH` | `500`，最大 10000 |

Company 开发环境的 FE 是 `192.168.1.50:8030`，BE 允许名单是 `192.168.1.50:8040,192.168.1.51:8040`。这些值只写在 Company profile。账号、密码、库名和表名仍来自环境变量。

拒绝写入的库名：`trade_warehouse`、`trade_flow`、`mysql`、`information_schema`、`mtx_rdp_dev_only`。因此这条链路不能写入现有业务库，也不能写入 DEV_ONLY 库。账号不能是 `root`。

## 7. 建议 DDL

以下语句是待授权草案。本轮没有执行。只读检查没能读到 BE 存活和现有副本数，`replication_num` 仍必须先对照 `SHOW BACKENDS` 再填写。不要在 `trade_warehouse` 或 `mtx_rdp_dev_only` 中建这张表。

```sql
CREATE DATABASE IF NOT EXISTS mtx_rdp;

CREATE TABLE IF NOT EXISTS mtx_rdp.pipeline_structured_record (
    execution_id VARCHAR(64) NOT NULL,
    source_name VARCHAR(128) NOT NULL,
    structured_text_byte_length BIGINT NOT NULL,
    structured_text_sha256 CHAR(64) NOT NULL,
    accepted_at DATETIME(3) NOT NULL
)
DUPLICATE KEY(execution_id)
DISTRIBUTED BY HASH(execution_id) BUCKETS 8
PROPERTIES ("replication_num" = "<对照现有集群后填写>");
```

执行计划：

1. 使用非 root 账号，并确认该账号的来源主机已被授权。当前 `MTX_RDP_DEV_DORIS_USER` 从本机连接 `192.168.1.50:9030` 返回 `1045`。建库需要该库上的建库权限。Writer 运行只需要 `mtx_rdp.pipeline_structured_record` 的 `LOAD_PRIV`，不需要业务库权限，也不使用 root。
2. 对照现有表的 `replication_num`，替换占位符。
3. 由获得授权的人执行上面的两条语句。本仓库不代为执行。
4. 设置第 6 节的环境变量。`MTX_RDP_DORIS_WRITER_DATABASE=mtx_rdp`，`MTX_RDP_DORIS_WRITER_TABLE=pipeline_structured_record`。
5. 先运行第 8 节的验收命令。验收只写入两条合成记录：`acc-1` 与 `acc-2`，来源是 `doris-acceptance`，不包含业务数据。
6. 若结果是 `Partial` 或 `Unknown`，停止。不要换一个新标签重跑同一批数据。

## 8. Company 验收入口

默认 `./mvnw -B clean verify` 不连接 Company Doris。入口是 `com.mtx.rdp.worker.doris.DorisWriterAcceptance`。

只有同时满足下面的条件才会发请求：

- `MTX_RDP_DORIS_WRITER_ACCEPTANCE=true`
- FE、BE 允许名单、库、表、账号和密码都已设置
- 库名不在第 6 节的拒绝列表中
- 目标表已经按第 7 节创建

JUnit 入口：

```bash
MTX_RDP_DORIS_WRITER_ACCEPTANCE=true \
MTX_RDP_DORIS_FE_HOST=192.168.1.50 \
MTX_RDP_DORIS_FE_HTTP_PORT=8030 \
MTX_RDP_DORIS_BE_ALLOWLIST=192.168.1.50:8040,192.168.1.51:8040 \
MTX_RDP_DORIS_WRITER_DATABASE=mtx_rdp \
MTX_RDP_DORIS_WRITER_TABLE=pipeline_structured_record \
MTX_RDP_DORIS_WRITER_USER=... \
MTX_RDP_DORIS_WRITER_PASSWORD=... \
./mvnw -pl app-worker -Dtest=DorisWriterAcceptanceTest#companyDorisIsOptIn test
```

该测试在开关不是 `true` 时跳过。本次 verify 没有设置该开关，测试被跳过。

命令行入口是同一个类的 `main`。退出码 0 表示 Doris 明确成功，2 表示未连接，3 表示明确失败，4 表示已停止且未重放。

## 9. 测试结果

证据等级：

| 等级 | 本次结论 |
| --- | --- |
| 源码确认 | Writer、配置、Worker 运行时装配和失败语义已写入仓库 |
| 本地 HTTP 测试 | `DorisStructuredRecordWriterTest` 和 `DorisWriterPipelineTest` 使用本机 `ServerSocket`。后者直接 `new SinglePassPipeline`，不是 Spring 装配 |
| 实际 Worker 装配测试 | `WorkerPipelineWriterAssemblyTest` 通过真实的 `WorkerKafkaConsumptionConfiguration` 和 `WorkerTaskExecutionConfiguration` 启动上下文。HTTP 仍是本机替身，没有连接 Company Doris |
| 自动化测试实际执行确认 | `./mvnw -B clean verify` 在 Temurin 25.0.5.1+2 上 `BUILD SUCCESS` |
| Company Doris 实写 | 未执行。`DorisWriterAcceptanceTest#companyDorisIsOptIn` 因验收开关未打开而跳过 |
| 尚未验证 | `mtx_rdp` 与目标表是否存在、BE 存活、真实副本数、真实 BE 重定向、真实 Publish Timeout，以及正文列 |

`./mvnw -B clean verify` 于 2026-12-01 执行，结果 `BUILD SUCCESS`，失败 0。运行时是 Temurin 25.0.5.1+2。各模块测试数：

| 模块 | 测试数 | 跳过 |
| --- | --- | --- |
| platform-common | 31 | 0 |
| platform-core | 25 | 0 |
| platform-messaging | 6 | 1 |
| platform-connector | 12 | 0 |
| platform-transform | 5 | 0 |
| platform-quality | 3 | 0 |
| platform-writer | 78 | 0 |
| platform-pipeline | 18 | 0 |
| app-admin | 29 | 0 |
| app-worker | 162 | 2 |
| 合计 | 369 | 3 |

跳过的三项是既有 Kafka 实连测试、既有 DEV_ONLY 原文实连测试，以及 Company Doris 验收测试。验收开关没有设置。

本轮装配测试是 `WorkerPipelineWriterAssemblyTest`，10 个全部通过。它覆盖：

1. 关闭时 Bean 是 `InMemoryRecordWriter`，本机 Doris 端口收到 0 次请求。
2. 关闭时上下文没有 `dorisStructuredRecordWriter`。
3. 打开时 Kafka 运行 Pipeline 的回执以 `doris:wr-` 开头，且没有内存 Writer Bean。
4. 打开但密码为空时，启动失败文本包含 `Doris Writer 配置不完整`，Consumer 未打开，请求数为 0。
5. 质量拒绝 `hello` 时 Doris 请求数为 0。Kafka 结果是 `PIPELINE_REJECTED`，DEV_ONLY 任务是 `FAILED`，Attempt 的 Pipeline 结果是 `QUALITY_REJECTED`。
6. Pipeline 成功时请求数是 1，正文 `order=1` 不在请求体中。
7. Doris `Fail` 且加载行数为 0 时，结果以 `DORIS_FAILED:` 开头，不以 `memory:` 开头，请求数是 1。
8. `Publish Timeout` 以 `DORIS_UNKNOWN:` 返回，`forbidsReplay` 为真，请求数是 1。
9. 加载 1 行、过滤 1 行以 `DORIS_PARTIAL:` 返回，`forbidsReplay` 为真，请求数是 1。
10. Doris 关闭时，DEV_ONLY 任务和 Attempt 都是 `SUCCEEDED`，Pipeline 结果是 `SUCCEEDED`，完成更新次数是 1。
11. Kafka 成功、拒绝和失败都不提交 Offset。
12. 上下文关闭后再次写入得到 `写入器已关闭`，请求数保持 1。

同一轮还通过 `WorkerApplicationTest`、`WorkerKafkaConsumptionTest` 和 `WorkerTaskExecutionTest`。Company profile 下 `mtx.rdp.doris.writer.enabled` 是 `false`，唯一 `WriterStage` 是 `InMemoryRecordWriter`，没有 Doris Writer Bean。

`DorisStructuredRecordWriterTest` 15 个、`DorisWriterPipelineTest` 5 个仍是本地 HTTP 或手工 Pipeline 测试。它们不代替上面的 Spring 装配测试，也不证明 Company Doris 已经接受数据。

## 10. Company Doris 只读检查

2026-12-01 从本机检查 `192.168.1.50`，没有执行 DDL 或 DML，没有查询业务表，没有使用 root。

| 检查 | 结果 |
| --- | --- |
| FE MySQL 协议 `9030` | TCP 可连接 |
| FE HTTP `8030` | TCP 可连接，未认证的 `GET /` 返回 `HTTP/1.1 200 OK` |
| 数据库列表 | 未读到 |
| `mtx_rdp` | 未知 |
| `pipeline_structured_record` | 未知 |
| BE 存活和副本 | 未知 |

`MTX_RDP_DORIS_WRITER_USER` 与密码没有配置。使用已有的非 root `MTX_RDP_DEV_DORIS_USER` 连接 `9030` 时，服务返回 `1045`，`using password: YES`。因此不能判断库和表是否已经存在，也不能判断两个配置中的 BE `192.168.1.50:8040`、`192.168.1.51:8040` 当前是否可写。

在读到 `SHOW BACKENDS` 之前，第 7 节的 `replication_num` 不能填写。需要建库、建表的结论也还不能下。最小权限仍是：非 root 账号、来源主机已授权、能够创建或使用空的 `mtx_rdp`，以及只对 `mtx_rdp.pipeline_structured_record` 持有 `LOAD_PRIV`。

## 11. 剩余阻断

1. 需要一个能从当前主机登录的非 root 账号，先完成库、表和 BE 只读核对，再决定是否执行第 7 节 DDL。本轮没有执行 DDL。
2. Company Doris 实写仍待授权。验收开关未打开，没有写入合成记录。
3. 正文不能写入 Doris，除非新的决策明确当前结构化文本不再属于 ADR-0005 的原始报文正文，或转换阶段产生了独立于原文的列。
4. 默认 Worker 启动不会写入 Doris。手动 `DevOnlyExecAcceptanceMain` 仍使用内存 Writer。
5. 没有做两阶段提交、安全加固、性能或高可用改造。结果未知时不能靠新标签掩盖上一次是否已经发布。
