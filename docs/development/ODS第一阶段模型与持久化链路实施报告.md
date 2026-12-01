# ODS 第一阶段模型与持久化链路实施报告

状态：Company ODS 第一阶段验收已通过。2026-12-01 已给 `mtx_rdp_ods_index`@`192.168.1.85` 补上目标表 `SELECT_PRIV`，随后 `scripts/run-company-ods-once.sh` 退出码为 0。Kafka 合成消息进入 ODS，MySQL 原文可回读，Doris 索引可按同一 `ingestion_id` 查到，重复、冲突和 Offset 不提交均按既定语义通过。Offset 提交、后台持续消费和四个平台的业务身份仍未纳入本阶段。下面的 DDL 已经在 Company 执行，不是待授权草案。

本轮基线是 `714b88e91f1bd3dded080d31fa6a0c1630588387`。ADR-0005 仍只接受 MySQL 8.0.46 与 Doris 4.0.7 的服务器版本，不包含已批准物理表。本报告不把草案写成已批准模型，也不把原始正文写入 Doris。

## 1. 已实现与未实现

| 分类 | 内容 |
| --- | --- |
| 已实现代码 | ODS 原文模型、MySQL 仓库、Doris 索引 Writer、可选 Kafka 摄取。重复消息的索引使用已保存行。默认关闭 |
| 已通过自动化测试 | 见第 7 节。测试不连接 Company MySQL 或 Doris |
| Company 环境已验证 | 2026-12-01 已创建并验收 V2 库表和专用账号。MySQL 服务器实际是 `8.0.4-rc-log`，不是 ADR-0005 的 8.0.46。Doris FE 实际是 `doris-4.0.7-rc02` |
| 需要 DBA 授权 | V2 建库、建表和写入授权已经完成。2026-12-01 已为索引账号补上目标表 `SELECT_PRIV`，原 `LOAD_PRIV` 保留。业务库和业务账号没有修改 |
| 尚未完成 | Offset 提交和后台持续消费仍按设计关闭。MySQL 服务器版本、Doris 副本数和四个平台的业务消息身份仍待单独处理 |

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
    alt MySQL 明确失败、提交未知、正文冲突或元数据冲突
        MySQL-->>Kafka: 停止，不调用 Doris [修改]
    else 已索引或索引结果未知
        MySQL-->>Kafka: 返回已有 ingestion_id，不重放
    else 正文已提交且状态允许发布
        Kafka->>Doris: 用已保存行和同一个 ingestion_id 写索引 [修改]
        Doris->>FE: 一次 Stream Load，不含正文
        Doris-->>MySQL: 写回 INDEXED、INDEX_FAILED 或 INDEX_UNKNOWN
        Note over MySQL: 已经是 INDEX_FAILED 时，再次明确失败不更新状态
        Note over MySQL: 已知成功但状态未能记为 INDEXED 时，改为 INDEX_UNKNOWN，禁止下一次自动发布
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

## 3. 身份契约与重复边界

`ingestion_id` 的文本是 `ods-` 加上 64 位小写十六进制。输入是 `source_system`、一个换行、`source_message_id` 的 SHA-256。当前模型只接受 `[A-Za-z0-9_.:-]`，两边都不能包含换行，所以分隔符不能被其中一个字段吞掉。这只说明格式上不会因为拼接位置不同而算出同一个摘要。它不证明任何平台的消息号在业务上唯一或稳定。

这个身份不是 `source_event_id`，也不是 Pipeline `executionId`。`source_event_id`、`store_id`、`message_type` 和 `received_at` 只进入索引内容。它们变化不会生成新的 `ingestion_id`。

`source_message_id` 要作为身份，必须在同一个 `source_system` 内同时满足两条尚未被业务证据确认的条件：同一条业务消息每次投递都给出同一个值；不同业务消息不会复用这个值。仓库里的四个平台证据还没有确认这样的字段：

| 来源 | 现有证据 | 身份结论 |
| --- | --- | --- |
| 富智云，含 POS 堂食 | 旧存储来源编号 1。唯一键是来源加正文 SHA-256，不是消息号 | 未确认稳定消息身份 |
| 淘宝闪购 / 饿了么 | 旧存储来源编号 2。同一套来源加摘要唯一键 | 未确认稳定消息身份 |
| 美团外卖 | 旧存储来源编号 3。回调和订单详情查询不是同一份字节 | 未确认稳定消息身份 |
| 京东秒送 | 旧存储来源编号 4。回调表单和查询重序列化也不是同一份字节 | 未确认稳定消息身份 |

证据来自 `docs/investigation/sc-1/SC-1原始报文最大字节数C专项调查报告.md` 和 `docs/development/SC-1-最大报文字节数C专项调查.md`。那些文档确认的是旧系统来源编号和 `(source_system, payload_sha256)` 唯一键，没有确认可供 V2 使用的消息号。因此本阶段不把任何一个平台字段宣布为正式业务身份。调用方若自行填入 `source_message_id`，只表示它接受上面的稳定性条件。

重复边界仍是 `source_system + source_message_id`：

- 正文、摘要、事件号、门店、消息类型和接收时间都一致：返回已有行，不覆盖。接收时间只比较到毫秒。
- 正文相同但事件号、门店、消息类型或接收时间不同：返回 `CONFLICT`，不覆盖，不调用 Doris。同一个 `ingestion_id` 的索引内容保持为第一次成功保存的内容。
- 已是 `INDEXED`：不再调用 Doris。
- 已是 `INDEX_UNKNOWN`：禁止自动重放，包括不换新身份重放。
- 是 `BODY_STORED` 或 `INDEX_FAILED`：只沿用原来的 `ingestion_id` 发布。索引字段来自 MySQL 已保存行，不来自本次 Kafka 消息。
- 已经是 `INDEX_FAILED` 时再次明确失败：不把状态更新成它自己，直接返回 `INDEX_FAILED`。这是状态保持，不是未知结果。之后仍可用同一个身份重试。
- 正文摘要不一致：冲突，不覆盖，不调用 Doris。

允许的状态迁移只有：

| 当前状态 | 可以迁到 |
| --- | --- |
| `BODY_STORED` | `INDEXED`、`INDEX_FAILED`、`INDEX_UNKNOWN` |
| `INDEX_FAILED` | `INDEXED`、`INDEX_UNKNOWN` |
| `INDEXED` | 不能迁移 |
| `INDEX_UNKNOWN` | 不能迁移，也不能恢复成可重试状态 |

更新仍带当前状态条件。非法迁移直接拒绝，不改行。`INDEXED` 不能改回 `BODY_STORED` 或 `INDEX_FAILED`。

`OdsStoredRaw.payload()` 每次返回新的字节副本。构造时也会复制。改构造参数或改返回数组，都不会改到对象内部正文。

按 `ingestion_id` 读取和重复消息回读都会重算 SHA-256，并核对正文长度、记录长度和记录摘要。任一不一致就返回读取失败或明确的不覆盖失败，不返回有效原文，也不自动覆盖或重新插入。

MySQL 重复键只认错误码 1062 和 1586。其他 `SQLState 23000`，例如外键冲突，是明确写入失败，不读成已有行。

第一次 Doris 明确失败时正文保留，状态从 `BODY_STORED` 改为 `INDEX_FAILED`，以后只允许用原身份重试。连续明确失败保持 `INDEX_FAILED`。结果未知或部分成功改为 `INDEX_UNKNOWN`。索引已经成功但状态更新没有改到行时，再把状态写成 `INDEX_UNKNOWN`，下一次投递不再发布。状态提交结果未知时，本次调用不再发布第二次；如果那次提交实际没有生效，行仍可能停留在 `BODY_STORED`，另一次连接上的投递还会发布同一个 `ingestion_id`。这是已知限制。

两个 Worker 同时看到同一条来源消息时，唯一键能挡住第二次正文插入，但不能挡住两次已经读到 `BODY_STORED` 或 `INDEX_FAILED` 的 Stream Load。本实现没有分布式锁，也不用 JVM 锁代替它。后到的同标签加载会按既有分类变成结果未知，再进入 `INDEX_UNKNOWN`。这不能写成恰好一次。

没有新增自动恢复任务，没有自动换身份重放，也没有 Kafka Offset 提交。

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

开关是 `mtx.rdp.ods.ingestion.enabled`，默认 `false`。Company profile 启动不创建 ODS Kafka Bean，也没有后台循环。`scripts/start-company.sh` 只导出四个 DEV_ONLY 账号变量，不读取 ODS 账号；ODS 关闭时这不影响启动。打开 ODS 前必须另行提供完整环境变量。

ODS 的 Doris 地址、库、账号和表使用 `mtx.rdp.ods.ingestion` 自己的配置，不读取 `mtx.rdp.doris.writer.enabled`，也不复用 Pipeline Writer 的库、表和账号。Company profile 的主机仍是已有地址：MySQL `192.168.1.50:3306`，Kafka `192.168.1.51:9092`，Doris FE `192.168.1.50:8030`，BE `192.168.1.50:8040,192.168.1.51:8040,192.168.1.52:8040`。库名、Topic、消费组和账号默认留空。打开后缺少任一项，或账号是 root，启动失败。不使用业务库，也不使用 `mtx_rdp_dev_only`。ODS Consumer 单独设置 `auto.offset.reset=earliest`，共享的 Kafka 工具方法仍不设置这项。`enable.auto.commit` 保持 `false`，`pollOnce` 不调用 `commitSync` 或 `commitAsync`。

正文上限是模型常量 1048576 字节，也就是 1 MiB。配置没有另一个上限。MySQL 草案用同一数字做长度检查。

## 5. 建议 DDL

下面是本次在 Company 实际执行的结构。MySQL 服务器是 `8.0.4-rc-log`，检查约束没有保留。Doris 是 `4.0.7-rc02`，集群强制副本数为 1，实际分桶数是 3。动态分区没有启用。不要在 `trade_flow`、`trade_warehouse`、`trade_analytics` 或 `mtx_rdp_dev_only` 中建这些对象。

Java 仓库的插入、查询和状态更新列，与下面 MySQL 列顺序一致：`ingestion_id`、`source_system`、`source_message_id`、`source_event_id`、`store_id`、`message_type`、`received_at`、`payload_format`、`payload_byte_length`、`payload_sha256`、`payload_body`、`ingestion_status`。主键和来源唯一键与重复判定一致。长度与模型上限一致。`DATETIME(3)` 对应毫秒比较。`LONGBLOB` 能装下 1 MiB，但列类型本身比 1 MiB 大；1 MiB 由模型和下面的检查共同限制。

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
    UNIQUE KEY uk_ods_source_message (source_system, source_message_id),
    CONSTRAINT chk_ods_payload_length CHECK (payload_byte_length BETWEEN 1 AND 1048576)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
```

上面的 `CHECK` 已随建表语句提交，但 `8.0.4-rc` 的 `SHOW CREATE TABLE` 没有保留它。

Doris Writer 输出的 JSON 字段与下表列名一致，不包含 `payload_body`。`raw_payload_reference` 只有 `ods-raw:` 加 68 字符身份这一种写法，所以长度是 76。提交时写了 `replication_num=3`，服务器因 `force_olap_table_replication_num=1` 保存为 1 个副本。分桶数按 3 个存活 BE 写为 3。动态分区没有启用。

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
    raw_payload_reference VARCHAR(76) NOT NULL,
    ingestion_status VARCHAR(32) NOT NULL
)
DUPLICATE KEY(ingestion_id)
DISTRIBUTED BY HASH(ingestion_id) BUCKETS 3
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1"
);
```

## 6. Company V2 初始化结果

2026-12-01 在 `192.168.1.50` 完成 V2 资源初始化。管理连接只用于建库、授权和当时的冒烟清理。Worker 账号不是 root。密码只写在模式 `600` 且被 Git 忽略的 `.env`，不写入本报告。没有修改 `trade_flow`、`trade_analytics`、`trade_warehouse`、`mtx_rdp_dev_only` 或现有业务账号。没有改 Doris 全局副本配置。当时的冒烟行已按主键删除。第 9 节的 Worker 验收行按 `ingestion_id` 保留，没有清表。

MySQL 服务器实际版本是 `8.0.4-rc-log`，主机名 `dp`。这不是 ADR-0005 的 8.0.46。`CREATE TABLE` 语句里的 `CHECK` 被服务器接受后没有保留，`SHOW CREATE TABLE` 中没有检查约束，`information_schema.CHECK_CONSTRAINTS` 也不存在。1 MiB 上限仍只由 Java 模型执行。

已创建 `mtx_rdp_ods.ods_raw_message`。列顺序、类型、主键 `ingestion_id`、唯一键 `(source_system, source_message_id)`、字符集 `utf8mb4` 和排序规则 `utf8mb4_bin` 与仓库模型一致。`payload_body` 是 `LONGBLOB`，`received_at` 是 `DATETIME(3)`。

专用账号 `mtx_rdp_ods`@`192.168.1.85` 只有该表的 `SELECT`、`INSERT`、`UPDATE`。用这个账号验证：UTF-8 正文回读一致，状态从 `BODY_STORED` 更新为 `INDEX_FAILED`，重复来源键返回 `1062`，事务回滚后行不存在，创建数据库被拒绝，错误码 `1044`。

Doris FE 实际版本是 `doris-4.0.7-rc02-35854e7e92a`。三个 BE 都存活：`192.168.1.50:8040`、`192.168.1.51:8040`、`192.168.1.52:8040`。集群配置 `force_olap_table_replication_num = 1`，所以表属性最终是 `tag.location.default: 1`，分区副本数是 1，分桶数是 3。没有启用动态分区。建表语句中的 `replication_num=3` 没有被保留，也没有改全局配置去强行提高副本数。

已创建 `mtx_rdp.ods_raw_message_index`。12 个字段和长度与 Writer JSON 一致，没有 `payload_body`。`raw_payload_reference` 是 `VARCHAR(76)`。

专用账号 `mtx_rdp_ods_index`@`192.168.1.85` 对这张表有 `LOAD_PRIV`。Doris 同时显示该用户对 `internal.information_schema` 和 `internal.mysql` 有默认 `Select_priv`，没有业务库权限。Stream Load 返回 HTTP 200、`Status=Success`、加载 1 行、过滤 0 行。FE 重定向到 `192.168.1.52:8040`。原先 Company 允许名单只有前两台 BE，这次已把第三台写入两个应用的 `application-company.yml`。管理账号按 `ingestion_id` 查到同一行，随后删除。

ODS 默认开关仍是 `false`。`scripts/start-company.sh` 继续只读取四个 DEV_ONLY 账号变量。单次验收使用 `scripts/run-company-ods-once.sh`：它从模式 `600` 的 `.env` 加载 ODS 变量，显式打开 `MTX_RDP_CONFIG_LOCAL_FALLBACK=true` 和 ODS 开关，跑完后退出。结果见第 9 节。

下面的只读核验账号没有创建。Doris 的 `SHOW BACKENDS` 需要 `ADMIN_PRIV`，因此它与写入账号分开。这段 SQL 仍是草案：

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

这个 Doris 账号只给 ODS 索引，不复用 Pipeline Writer 账号。索引写入只授予目标表的 `LOAD_PRIV`：

```sql
CREATE USER 'mtx_rdp_ods_index'@'192.168.1.85' IDENTIFIED BY '<由 DBA 保管>';
GRANT LOAD_PRIV ON mtx_rdp.ods_raw_message_index TO 'mtx_rdp_ods_index'@'192.168.1.85';
```

2026-12-01 用 Doris 管理连接 `root`@`%` 连到 `192.168.1.50:9030`，确认库 `mtx_rdp`、表 `ods_raw_message_index` 和账号 `mtx_rdp_ods_index`@`192.168.1.85` 后，只执行了 `GRANT SELECT_PRIV ON mtx_rdp.ods_raw_message_index TO 'mtx_rdp_ods_index'@'192.168.1.85'`。执行后该表权限是 `Select_priv,Load_priv`。`information_schema` 与 `mysql` 上原有的 `Select_priv` 没有变化。没有授予全库 `SELECT`，没有授予全局权限，也没有修改其他账号。

现有 `MTX_RDP_DEV_DORIS_USER` 登录 `9030` 返回 `1045`，`using password: YES`。应用验收不使用 root。

## 7. 测试证据

| 类别 | 结果 |
| --- | --- |
| 模型与 JDBC 仓库 | `OdsRawMessageTest` 2 个，`OdsStoredRawTest` 2 个，`MysqlOdsRawRepositoryTest` 8 个。覆盖完整正文、UTF-8、SHA-256、相同元数据重复、元数据冲突、正文冲突、明确失败、提交未知，以及 `SQLState 23000` 但不是 1062 的完整性冲突。另覆盖允许和非法状态迁移、正文副本隔离、摘要或长度不符时的读取失败，以及损坏行不被重复消息覆盖。使用脚本化 JDBC，没有连接 Company MySQL |
| 摄取编排 | `OdsIngestionTest` 8 个。MySQL 失败和提交未知不发布。相同正文下门店、事件号、消息类型或接收时间不同返回冲突且不发布。已索引、索引失败、结果未知和部分成功都沿用原身份。连续三次明确失败都返回 `INDEX_FAILED`，第四次仍用同一身份写成 `INDEXED`。成功后的状态更新失败会改成禁止重放，下一次不再发布 |
| 本地 Doris HTTP | `DorisOdsIndexWriterTest` 2 个，外加既有 `DorisStructuredRecordWriterTest` 15 个。索引请求不含正文，Publish Timeout 禁止重放 |
| Kafka 重复消费 | `OdsKafkaIngestionTest` 4 个。同一消息两次 `pollOnce` 只产生一次索引请求，`commitSync` 与 `commitAsync` 次数为 0。无效消息不入库。开关关闭不创建 Bean。ODS Consumer 属性为 `enable.auto.commit=false` 且 `auto.offset.reset=earliest`。`CompanyOdsAcceptanceTest` 6 个，覆盖多次 runId、历史消息混入、本次消息缺失、重复投递、元数据冲突、Doris 权限不足、空结果、重复结果、MySQL 失败和已提交 Offset。这些测试不连接 Company |
| MySQL 专用账号 | 已用 `mtx_rdp_ods` 完成建表后的数据库操作验收，见第 6 节。这不是 Worker 端到端 |
| Doris 专用账号 Stream Load | 已用 `mtx_rdp_ods_index` 完成一次独立冒烟：HTTP 200、`Status=Success`、加载 1 行、过滤 0 行，随后按主键删除。这不是 Worker 端到端 |
| Worker 端到端 | 见第 9 节。2026-12-01 第三次 `pollOnce` 验收退出码为 0。MySQL 与 Doris 按同一 `ingestion_id` 对齐 |

`./mvnw -B clean verify` 于 2026-12-01 在 Temurin 25.0.5.1 上执行，发生在 Company 验收通过之后，`BUILD SUCCESS`，退出码 0。模块计数：platform-common 31，platform-core 29，platform-messaging 6 跳过 1，platform-connector 12，platform-transform 5，platform-quality 3，platform-writer 96，platform-pipeline 18，app-admin 29，app-worker 172 跳过 2。合计 401，失败 0，错误 0，跳过 3。跳过项仍是 Kafka 实连、DEV_ONLY 原文实连和未打开的 Company Doris Writer 验收。这次构建本身不连接 Company 数据库。Company 实写证据在第 9 节，不由这次构建代替。

## 8. 已知限制与后续恢复

1. Doris 索引账号 `mtx_rdp_ods_index`@`192.168.1.85` 现在可以查询 `mtx_rdp.ods_raw_message_index`。授权后用该应用账号确认 `CURRENT_USER()` 是 `mtx_rdp_ods_index`@`192.168.1.85`，全表计数和按既有 `ingestion_id` 查询都成功。`trade_flow`、`trade_analytics`、`trade_warehouse` 和 `mtx_rdp_dev_only` 的数据读取仍返回 `1105`。`SHOW TABLES` 能看到空结果，不代表取得了这些库的查询权限。
2. MySQL 服务器仍是 `8.0.4-rc-log`，不是 ADR-0005 的 8.0.46。这个偏差不是已批准的兼容性决策。Doris 实际副本数是 1，分桶数是 3。
3. Kafka 验收不提交 Offset，也没有后台持续消费。重复验收使用带 runId 的新 Topic，避免把历史消息当成本次结果。同一个验收 Topic 上的新消费者仍会重新读到该 Topic 的消息。
4. 原文正文仍然不能进入 Doris。
5. 状态提交未知时，不能证明 `INDEXED` 已经落库。另一次连接仍可能看到 `BODY_STORED` 并用原身份再发布一次。后续恢复应先按 `ingestion_id` 核对 MySQL 状态和 Doris 标签，再由人工决定是否重试。本阶段不自动做这件事。
6. 多个 Worker 并发发布同一个标签没有分布式锁。后续若要恰好一次，需要单独设计跨进程互斥，不能用进程内锁代替。
7. 四个平台的稳定消息身份仍待业务证据。在证据确认前，不把 `source_message_id` 写成正式业务主键。第 9 节的合成消息只证明工程处理，不证明真实平台身份。

## 9. Company Worker 单次验收

变更前，单次验收使用固定 Topic `mtx.rdp.ods.raw-message.company-dev`、固定消费组和 `earliest`，并且不提交 Offset。下一次运行会重新读到上一次的消息。变更后，每次运行生成 runId，并创建只含本次合成消息的 Topic。正式 ODS Consumer 的 Offset 设置没有改。`scripts/start-company.sh` 的 DEV_ONLY 启动方式不变。验收 Topic 不自动删除。

```mermaid
sequenceDiagram
    participant Script as run-company-ods-once.sh [复用]
    participant Runner as CompanyOdsOnceRunner [修改]
    participant Kafka as Company Kafka [外部]
    participant ODS as OdsKafkaIngestion.pollOnce [复用]
    participant MySQL as mtx_rdp_ods.ods_raw_message [外部]
    participant Doris as mtx_rdp.ods_raw_message_index [外部]
    Script->>Runner: company profile，ODS 开关 true
    Runner->>Kafka: 按 runId 创建新 Topic，写入本次合成消息 [修改]
    Runner->>ODS: 只对该 Topic pollOnce，不提交 Offset
    ODS->>MySQL: 保存正文
    ODS->>Doris: Stream Load 索引
    Runner->>MySQL: 专用账号按 ingestion_id 读取
    Runner->>Doris: 专用账号按 ingestion_id 查询
    alt 查询权限不足或结果不唯一
        Doris-->>Runner: 失败，进程以非 0 退出 [修改]
    else 一行索引与原文一致
        Doris-->>Runner: 通过，进程退出
    end
```

2026-12-01 第二次实际运行的 runId 是 `r0b1e8dd0feaa43f49d42a36c0f50d138`。Topic 是 `mtx.rdp.ods.raw-message.acceptance.r0b1e8dd0feaa43f49d42a36c0f50d138`，新建为 1 个分区、副本因子 1。消费组仍是 `mtx-rdp-ods-company-acceptance`。该组在这个 Topic 上的已提交 Offset 数量是 0。没有调用 `commitSync` 或 `commitAsync`。旧 Topic `mtx.rdp.ods.raw-message.company-dev` 没有删除，也没有被这次消费。

合成消息不是真实订单。`sourceMessageId=ods-acceptance-r0b1e8dd0feaa43f49d42a36c0f50d138`。首条在分区 0、Offset 0，冲突消息在分区 0、Offset 1。`ingestion_id=ods-ce6945ba361f1c71cfe715185fd4bd79e32df8b41427719c3cad4ffca8d8dd69`。

Worker 结果：

1. 首条 `INDEXED`，`dorisCalled=true`。
2. 元数据冲突 `CONFLICT`，`dorisCalled=false`。MySQL 门店仍是 `store-ods-acceptance`。
3. 同一 Topic 重新拉取得到 `ALREADY_INDEXED` 然后 `CONFLICT`，两次都没有调用 Doris。

`mtx_rdp_ods` 按这个 `ingestion_id` 读到 1 行。正文是 `ODS_COMPANY_ACCEPTANCE_ods-acceptance-r0b1e8dd0feaa43f49d42a36c0f50d138`，UTF-8 长度 71，SHA-256 是 `e9b5339cd53850e97b02723803092789908db4c661ba95e2d9194e30cc8c786c`，格式 `utf-8`，状态 `INDEXED`。来源、消息号、事件号、门店和消息类型与首条一致。

`mtx_rdp_ods_index` 查询同一 `ingestion_id` 返回 `1105`，状态 `PERMISSION_DENIED`。Runner 判定 `doris-permission`，进程退出码是 1。没有读到 Doris 行，关联核验没有完成。索引表结构仍是 12 列且没有 `payload_body`，但这是此前的表结构核验，不是本次查询结果。

上面这次查询被拒绝，不能算通过。目标表 `SELECT_PRIV` 补齐后，2026-12-01 又运行了一次 `scripts/run-company-ods-once.sh`，进程退出码是 0，判定 `result=pass`。

这次 runId 是 `r3657b8ec583843b7a45d9db16e25d9b4`。Topic 是 `mtx.rdp.ods.raw-message.acceptance.r3657b8ec583843b7a45d9db16e25d9b4`，新建为 1 个分区、副本因子 1。消费组仍是 `mtx-rdp-ods-company-acceptance`。该组在这个 Topic 上的已提交 Offset 数量是 0。没有调用 `commitSync` 或 `commitAsync`，重新加入时也显示该分区没有已提交 Offset。旧 Topic 和此前的验收行都没有删除。

合成消息不是真实订单。`sourceMessageId=ods-acceptance-r3657b8ec583843b7a45d9db16e25d9b4`。首条在分区 0、Offset 0，冲突消息在分区 0、Offset 1。`ingestion_id=ods-cbe5942a4fd3f100272629be21e7b9be65899dc11a20fdc9e4d4f5e2c6ac5e9f`。

Worker 结果：

1. 首条 `INDEXED`，`dorisCalled=true`。
2. 元数据冲突 `CONFLICT`，`dorisCalled=false`。MySQL 门店仍是 `store-ods-acceptance`。
3. 同一 Topic 重新拉取得到 `ALREADY_INDEXED` 然后 `CONFLICT`，两次都没有调用 Doris。

`mtx_rdp_ods` 按这个 `ingestion_id` 读到 1 行。正文与 `ODS_COMPANY_ACCEPTANCE_ods-acceptance-r3657b8ec583843b7a45d9db16e25d9b4` 一致，UTF-8 长度 71，SHA-256 是 `19842a6d0f1dc740fbdf522d11aabeae85bb5eb9aee61ff35d9fd9a66bee4cdc`，格式 `utf-8`，状态 `INDEXED`。来源、消息号、事件号、门店和消息类型与首条一致。

`mtx_rdp_ods_index` 按同一 `ingestion_id` 查到 1 行，状态 `ONE`。索引字段与 MySQL 一致：来源 `ods-acceptance`，消息号、事件号 `ods-acceptance-event`、门店 `store-ods-acceptance`、消息类型 `ods.acceptance`、格式 `utf-8`、长度 71、同一 SHA-256、引用 `ods-raw:ods-cbe5942a4fd3f100272629be21e7b9be65899dc11a20fdc9e4d4f5e2c6ac5e9f`、状态 `INDEXED`。查询结果没有原文正文。

这次没有制造 `INDEX_UNKNOWN`。该状态不自动重放仍只由自动化测试证明，不是这次 Company 运行的现场结果。验收行和新建 Topic 都保留。Company ODS 第一阶段所要求的 Kafka、MySQL、Doris 和关联证据已经通过。

单次验收脚本关闭 `configured-consumer`。正式 Worker 不写这个属性时，ODS 打开后仍创建配置 Topic 上的 Consumer。验收只为当次动态 Topic 创建 Consumer，并在结束时关闭它。
