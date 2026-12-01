# Doris 结构化结果 Writer 实现报告

状态：实现已进入仓库，自动化测试已通过。Company Doris 未连接，建议 DDL 未执行。

基线是 `6aa5e82475dc4de8160fcfd8bf40e99662708198`。本轮只增加默认关闭的 Doris Stream Load Writer，不扩展 DEV_ONLY 的停机、恢复或任务状态。

## 1. 边界

| 组件 | 职责 |
| --- | --- |
| `InMemoryRecordWriter` | 单元测试和本地模拟。回执以 `memory:` 开头。不连接 Doris。DEV_ONLY Worker 和 Kafka 消费仍使用它 |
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

## 3. 时序

变更前没有 Doris Writer。DEV_ONLY 和 Kafka 都把 `InMemoryRecordWriter` 交给 `SinglePassPipeline`。Pipeline 不访问 Doris。

```mermaid
sequenceDiagram
    participant Caller as DEV_ONLY 或 Kafka [复用]
    participant Pipeline as SinglePassPipeline [复用]
    participant Writer as InMemoryRecordWriter [复用]
    Caller->>Pipeline: execute
    Pipeline->>Writer: write
    Writer-->>Pipeline: memory 回执
    Note over Writer: 不连接 Doris [外部]
```

变更后，上述链路保持不变。新的 Writer 只有在配置打开或验收入口被调用时才存在。

```mermaid
sequenceDiagram
    participant Caller as 验收入口或显式装配 [新增]
    participant Writer as DorisStructuredRecordWriter [新增]
    participant FE as Doris FE HTTP [外部]
    participant BE as 允许名单内的 BE [外部]
    Caller->>Writer: write 或 writeBatch
    Writer->>Writer: 映射指纹，不包含正文
    Writer->>FE: 一次 PUT Stream Load [新增]
    alt FE 返回允许的 HTTP 重定向
        FE-->>Writer: 307 Location
        Writer->>BE: 同一次加载的第二次发送 [新增]
        BE-->>Writer: JSON 状态
    else FE 直接返回
        FE-->>Writer: JSON 状态
    end
    Writer-->>Caller: Succeeded、Failed、Partial 或 Unknown
    Note over Writer: Partial 或 Unknown 后不再发送
```

对既有 DEV_ONLY 和 Kafka 链路没有影响。它们继续使用内存 Writer。Admin 进程不创建这个 Writer。Company 配置文件和 Admin 保持相同文本，Admin 不绑定该前缀。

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

以下语句是待授权草案。本轮没有执行，也没有连接 Company Doris 核对副本数。`replication_num` 必须先对照现有集群再填写。不要在 `trade_warehouse` 或 `mtx_rdp_dev_only` 中建这张表。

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

1. 确认 Company Doris 4.0.7 的账号有权创建独立库 `mtx_rdp`，并且该库目前不存在或不含业务数据。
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
| 源码确认 | Writer、配置、验收入口和失败语义已写入仓库 |
| 测试源码确认 | 本地 HTTP 端点覆盖正常写入、批量、字段映射、类型转换、明确失败、超时、传输中断、Publish Timeout、Label Already Exists、部分成功、关闭、禁止重放和重定向名单 |
| 自动化测试实际执行确认 | `./mvnw -B clean verify` 在 JDK 25.0.5.1 上 `BUILD SUCCESS` |
| 真实 Doris 验证 | 未执行 |
| 尚未验证 | Company 表是否存在、真实副本数、真实 BE 重定向、真实 Publish Timeout，以及正文列 |

`./mvnw -B clean verify` 于 2026-12-01 执行，结果 `BUILD SUCCESS`，失败 0。各模块测试数：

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
| app-worker | 152 | 2 |
| 合计 | 359 | 3 |

跳过的三项是既有 Kafka 实连测试、既有 DEV_ONLY 原文实连测试，以及本轮 Company Doris 验收测试。前两项本来就不是 Doris Writer。第三项跳过是因为验收开关未打开。

本轮新增且已通过的自动测试：

- `DorisStructuredRecordWriterTest`：15
- `DorisWriterPipelineTest`：5
- `DorisWriterAcceptanceTest`：7，其中 1 个 Company 用例跳过

这些 HTTP 测试使用本机 `ServerSocket`，不是 Mockito。它们证明协议和结果分类，不证明 Company Doris 已经接受数据。

## 10. 剩余阻断

1. 需要授权后才能创建 `mtx_rdp` 和 `pipeline_structured_record`。本轮没有 DDL 权限，也没有执行。
2. 需要授权后才能用第 8 节连接 `192.168.1.50`。本轮没有连接。
3. 正文不能写入 Doris，除非新的决策明确当前结构化文本不再属于 ADR-0005 的原始报文正文，或转换阶段产生了独立于原文的列。
4. Writer 还没有接进 DEV_ONLY 或 Kafka。默认 Worker 启动不会写入 Doris。
5. 没有做两阶段提交、安全加固、性能或高可用改造。结果未知时不能靠新标签掩盖上一次是否已经发布。
