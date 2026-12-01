# ODS 第一阶段模型与持久化链路实施报告

状态：代码和自动化测试已完成。Company Doris 只完成了连通性检查，非 root 账号认证失败。下面的 DDL 是待授权草案，没有执行。没有实写。

基线是 `e59843eceb6d514e5520f2deadc9bbb57955ff19`。ADR-0005 仍只接受 MySQL 8.0.46 与 Doris 4.0.7 的服务器版本，不包含已批准物理表。本报告不把草案写成已批准模型，也不把原始正文写入 Doris。

## 1. 已实现与未实现

| 分类 | 内容 |
| --- | --- |
| 已实现代码 | ODS 原文模型、MySQL 仓库、Doris 索引 Writer、可选 Kafka 摄取。默认关闭 |
| 已通过自动化测试 | `./mvnw -B clean verify` 在 Temurin 25.0.5.1+2 上 `BUILD SUCCESS`，384 个测试，0 失败，3 个跳过 |
| Company 环境已验证 | `192.168.1.50:9030` 与 `:8030` 可连接。未认证 `GET /` 返回 `HTTP/1.1 200 OK` |
| 需要 DBA 授权 | 非 root 账号从 `192.168.1.85` 登录返回 `1045`。库、表、BE 和副本数都未读到。第 6 节 SQL 未执行 |
| 尚未完成 | Company 实写、FE 版本读取、`SHOW DATABASES`、`SHOW BACKENDS`、物理库表、Offset 提交和后台持续消费 |

既有 Pipeline、DEV_ONLY 和 Kafka 消费仍按原路径工作。ODS 不替换它们，也不提交 Offset，也不启动后台循环。

## 2. 时序

变更前，Kafka 只进入现有单次 Pipeline。原文正文没有独立 ODS 库，Doris 只在 Writer 开关打开时接收结构化指纹。

```mermaid
sequenceDiagram
    participant Kafka as Kafka Consumer [复用]
    participant Pipeline as SinglePassPipeline [复用]
    participant Memory as InMemoryRecordWriter [复用]
    Kafka->>Pipeline: pollOnce，不提交 Offset
    Pipeline->>Memory: write 一次
    Note over Memory: 默认不连接 Doris [外部]
```

变更后，ODS 开关关闭时上面的链路不变。开关打开后，调用方显式 `pollOnce` 才走下面这条链路。

```mermaid
sequenceDiagram
    participant Kafka as OdsKafkaIngestion [新增]
    participant Model as OdsRawMessage [新增]
    participant MySQL as MysqlOdsRawRepository [新增]
    participant Doris as DorisOdsIndexWriter [新增]
    participant FE as Doris FE HTTP [外部]
    Kafka->>Model: 校验信封并生成 ingestion_id
    Kafka->>MySQL: 插入完整正文、长度、格式和 SHA-256
    alt MySQL 明确失败、提交未知或正文冲突
        MySQL-->>Kafka: 停止，不调用 Doris
    else 已索引或索引结果未知
        MySQL-->>Kafka: 返回已有 ingestion_id，不重放
    else 正文已提交且允许发布
        Kafka->>Doris: 用同一个 ingestion_id 写索引 [新增]
        Doris->>FE: 一次 Stream Load，不含正文
        Doris-->>MySQL: 写回 INDEXED、INDEX_FAILED 或 INDEX_UNKNOWN
    end
```

节点：

| 节点 | 状态 | 模块与职责 |
| --- | --- | --- |
| `OdsRawMessage`、`OdsIngestionId`、`OdsRawRepository` | 新增 | `platform-core`。原文模型和持久化边界，不依赖 JDBC |
| `MysqlOdsRawRepository`、`OdsIngestion` | 新增 | `platform-writer`。MySQL 正文和摄取编排 |
| `DorisOdsIndexWriter`、`DorisStreamLoadSupport` | 新增，支撑类同时被既有 Writer 使用 | `platform-writer`。索引 Stream Load，不写正文 |
| `DorisStructuredRecordWriter` | 修改 | 加载过程改走共用的 Stream Load 分类，对外结果不变 |
| `OdsIngestionConfiguration`、`OdsKafkaIngestion` | 新增 | `app-worker`。默认关闭。只在显式拉取时运行 |
| `NonCommittingKafkaPoller`、`SinglePassPipeline` | 复用 | 不提交 Offset，原 Pipeline 阶段不变 |
| MySQL 与 Doris | 外部 | 只在 ODS 开关打开且参数完整时连接 |

对既有 DEV_ONLY 和默认 Kafka Pipeline 没有影响。

## 3. 身份与重复边界

`ingestion_id` 是 `ods-` 加上 `source_system`、换行、`source_message_id` 的 SHA-256 小写十六进制。它不是 Pipeline 执行 UUID，也不包含 `source_event_id`。

重复边界是 `source_system + source_message_id`：

- 摘要和正文一致：返回已有行，不覆盖。
- 已是 `INDEXED`：不再调用 Doris。
- 已是 `INDEX_UNKNOWN`：禁止换新身份重放。
- 是 `BODY_STORED` 或 `INDEX_FAILED`：仍用原来的 `ingestion_id` 作为 Stream Load 标签。
- 摘要不一致：冲突，不覆盖，不调用 Doris。

MySQL 没有成功提交时不调用 Doris。Doris 明确失败时正文保留，状态改为 `INDEX_FAILED`。结果未知或部分成功改为 `INDEX_UNKNOWN`。状态写回本身未知时，本次不再发送第二次请求。

## 4. Kafka 信封

这是本阶段实现格式，不是已批准外部契约。持久化字节是 `payloadText` 的 UTF-8，不是整段 JSON。本阶段只接受 `payloadFormat=utf-8`。

```json
{
  "sourceSystem": "pos",
  "sourceMessageId": "msg-1",
  "sourceEventId": "evt-1",
  "storeId": "store-1",
  "messageType": "order.created",
  "receivedAt": "2026-12-01T02:03:04.005Z",
  "payloadFormat": "utf-8",
  "payloadText": "甲"
}
```

关联查询按 `ingestion_id` 从 MySQL 读出正文、摘要、长度、格式、`raw_payload_reference` 和恢复状态。Doris 行使用同一个 `ingestion_id` 和 `raw_payload_reference`，不保存正文。

开关是 `mtx.rdp.ods.ingestion.enabled`，默认 `false`。MySQL 库、账号、密码、Doris 索引表和 Kafka 地址都来自配置或环境变量。Company profile 的 MySQL 主机沿用 `192.168.1.50:3306`，Kafka 沿用 `192.168.1.51:9092`，Doris FE 与 BE 沿用现有 Writer 配置。库名不默认写成 `mtx_rdp_dev_only`。

## 5. 建议 DDL

以下语句未执行。字符集、排序规则和副本数都还不是 ADR-0005 已接受项。Doris 服务器版本以 ADR-0005 的 4.0.7 为草案依据，本轮没有从 FE 读到版本。`replication_num` 必须等 `SHOW BACKENDS` 后再填。不要在 `trade_flow`、`trade_warehouse`、`trade_analytics` 或 `mtx_rdp_dev_only` 中建这些对象。

```sql
CREATE DATABASE IF NOT EXISTS mtx_rdp_ods
    DEFAULT CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS mtx_rdp_ods.ods_raw_message (
    ingestion_id VARCHAR(68) NOT NULL,
    source_system VARCHAR(64) NOT NULL,
    source_message_id VARCHAR(128) NOT NULL,
    source_event_id VARCHAR(128) NOT NULL,
    store_id VARCHAR(64) NOT NULL,
    message_type VARCHAR(64) NOT NULL,
    received_at DATETIME(3) NOT NULL,
    payload_format VARCHAR(32) NOT NULL,
    payload_byte_length BIGINT NOT NULL,
    payload_sha256 CHAR(64) NOT NULL,
    payload_body LONGBLOB NOT NULL,
    ingestion_status VARCHAR(32) NOT NULL,
    PRIMARY KEY (ingestion_id),
    UNIQUE KEY uk_ods_source_message (source_system, source_message_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
```

```sql
CREATE DATABASE IF NOT EXISTS mtx_rdp;

CREATE TABLE IF NOT EXISTS mtx_rdp.ods_raw_message_index (
    ingestion_id VARCHAR(68) NOT NULL,
    source_system VARCHAR(64) NOT NULL,
    source_message_id VARCHAR(128) NOT NULL,
    source_event_id VARCHAR(128) NOT NULL,
    store_id VARCHAR(64) NOT NULL,
    message_type VARCHAR(64) NOT NULL,
    received_at DATETIME(3) NOT NULL,
    payload_format VARCHAR(32) NOT NULL,
    payload_byte_length BIGINT NOT NULL,
    payload_sha256 CHAR(64) NOT NULL,
    raw_payload_reference VARCHAR(256) NOT NULL,
    ingestion_status VARCHAR(32) NOT NULL
)
DUPLICATE KEY(ingestion_id)
PARTITION BY RANGE(received_at) ()
DISTRIBUTED BY HASH(ingestion_id) BUCKETS 8
PROPERTIES (
    "replication_num" = "<SHOW BACKENDS 后填写>",
    "dynamic_partition.enable" = "true",
    "dynamic_partition.time_unit" = "DAY",
    "dynamic_partition.start" = "-30",
    "dynamic_partition.end" = "3",
    "dynamic_partition.prefix" = "p",
    "dynamic_partition.buckets" = "8"
);
```

动态分区和 8 个分桶没有在当前集群上验证。BE 少于副本数时不能按这个占位符建表。

## 6. 需要 DBA 执行的最小授权

本轮没有修改账号权限。观察到的客户端地址是 `192.168.1.85`。账号不能是 root，密码由 DBA 保管。

只读核验账号需要能执行 `SHOW DATABASES` 和 `SHOW BACKENDS`。Doris 的 `SHOW BACKENDS` 需要 `ADMIN_PRIV`，因此核验账号与写入账号分开：

```sql
CREATE USER 'mtx_rdp_check'@'192.168.1.85' IDENTIFIED BY '<由 DBA 保管>';
GRANT SELECT_PRIV ON *.*.* TO 'mtx_rdp_check'@'192.168.1.85';
GRANT ADMIN_PRIV ON *.*.* TO 'mtx_rdp_check'@'192.168.1.85';
```

原文写入只授予独立库上的查询、插入和更新：

```sql
CREATE USER 'mtx_rdp_ods'@'192.168.1.85' IDENTIFIED BY '<由 DBA 保管>';
GRANT SELECT, INSERT, UPDATE ON mtx_rdp_ods.ods_raw_message TO 'mtx_rdp_ods'@'192.168.1.85';
```

Doris 索引写入只授予目标表的 `LOAD_PRIV`：

```sql
CREATE USER 'mtx_rdp_ods_index'@'192.168.1.85' IDENTIFIED BY '<由 DBA 保管>';
GRANT LOAD_PRIV ON mtx_rdp.ods_raw_message_index TO 'mtx_rdp_ods_index'@'192.168.1.85';
```

现有 `MTX_RDP_DEV_DORIS_USER` 登录 `9030` 返回 `1045`，`using password: YES`。不要用 root 绕过。

## 7. 测试证据

| 类别 | 结果 |
| --- | --- |
| 模型与 JDBC 仓库 | `OdsRawMessageTest` 2 个，`MysqlOdsRawRepositoryTest` 5 个。覆盖完整正文、UTF-8、SHA-256、重复、冲突、明确失败和提交未知。使用脚本化 JDBC，没有连接 Company MySQL |
| 摄取编排 | `OdsIngestionTest` 3 个。MySQL 失败不发布，Doris 明确失败保留正文，结果未知不重放，关联查询返回同一引用 |
| 本地 Doris HTTP | `DorisOdsIndexWriterTest` 2 个，外加既有 `DorisStructuredRecordWriterTest` 15 个。索引请求不含正文，Publish Timeout 禁止重放 |
| Kafka 重复消费 | `OdsKafkaIngestionTest` 3 个。同一消息两次 `pollOnce` 只产生一次索引请求，`commitSync` 与 `commitAsync` 次数为 0。无效消息不入库。开关关闭不创建 Bean |
| Company Doris 实写 | 未执行。既有验收测试继续跳过 |

`./mvnw -B clean verify` 于 2026-12-01 执行，`BUILD SUCCESS`。模块计数：platform-common 31，platform-core 27，platform-messaging 6 跳过 1，platform-connector 12，platform-transform 5，platform-quality 3，platform-writer 88，platform-pipeline 18，app-admin 29，app-worker 165 跳过 2。合计 384，跳过 3。跳过项仍是 Kafka 实连、DEV_ONLY 原文实连和未打开的 Company Doris 验收。

## 8. 尚未完成

1. DBA 授权后才能读取数据库列表、V2 库表、BE 存活和副本数，并决定是否执行第 5 节 DDL。
2. Company MySQL 与 Company Doris 都还没有实写。
3. Kafka Offset 提交策略未决，后台持续消费没有开启。
4. 原文正文仍然不能进入 Doris。
