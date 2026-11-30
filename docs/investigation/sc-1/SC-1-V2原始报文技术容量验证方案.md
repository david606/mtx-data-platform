# SC-1 V2 原始报文技术容量验证方案

- 状态：B 阶段方案，并在 2026-11-30 补充了本机 DEV_ONLY 探针实测。不决定 C，不选择正式列类型
- V2 基线：`ad359460105e3bc4de542fa08bf51e1b4f0ce1e5`（`main`）
- 调查日期：2026-11-30
- 早期调查只读。随后的落地只在本机 `127.0.0.1` 的 `mtx_rdp_dev_only` 上创建并清空探针表。未连生产库，未改正式 DDL，未 commit / push

本文件回答：当前实现里原文从何处到 MySQL（若有）、各层容量约束、以及如何做可重复的技术容量验证。A / B / C 分离以 [容量证据矩阵](SC-1-V2样本核验与容量证据矩阵.md) 为准。正式引用模型以 [决策收口草案](../../development/SC-1-原始报文持久化决策收口草案.md) 为准。

## 1. 调查范围与环境

| 项 | 本轮实际结果 |
| --- | --- |
| 代码范围 | `platform-core` / `connector` / `transform` / `quality` / `writer` / `pipeline` / `messaging`，`app-worker`，`app-admin` |
| 正式 SC-1 原文表 | `sql/` 与仓库内无 `raw_payload_ref` / `payload_bytes` DDL |
| LOCAL 开发 MySQL | `application-local.yml`：`127.0.0.1:3306` / `mtx_rdp_dev_only`。本轮用非 root 账号只读登录成功 |
| COMPANY 开发 MySQL | `application-company.yml`：`192.168.1.50:3306` / `mtx_rdp_dev_only`。端口可达；本机账号认证失败（`1045`）。未改服务器、未改密码、未连 trade-flow |
| JDK | Temurin `25.0.5.1+2`（本机 `java -version`） |
| Connector/J | `app-worker` 依赖 `com.mysql:mysql-connector-j`，`./mvnw dependency:tree` 解析为 `9.7.0` |
| Worker / Admin 启动脚本 | `scripts/start-local.sh`、`scripts/start-company.sh` 无 `-Xmx` / `-Xms` / `MaxRAMPercentage` |

LOCAL 只读查询（不输出凭据）：

| 查询 | 结果 |
| --- | --- |
| `SELECT VERSION()` | `8.0.46` |
| `CURRENT_USER()` | `mtx_rdp_dev@%` |
| `DATABASE()` | `mtx_rdp_dev_only` |
| `@@global.max_allowed_packet` / `@@session.max_allowed_packet` | `67108864` / `67108864` |
| `character_set_server` / `collation_server` | `utf8mb4` / `utf8mb4_0900_ai_ci` |
| `SHOW TABLES` | 空（0 张表） |
| `SHOW GRANTS` | `USAGE ON *.*`；`ALL PRIVILEGES ON mtx_rdp_dev_only.*` |

`max_allowed_packet = 67108864` 只是服务器变量，不是 B 的最终技术容量，也不能代替写入 / 读回 / 堆实测。

## 2. 当前实现调用链

目标链路（设计期望）：

```text
外部报文接收 → Connector → 原始字节 → Pipeline → Writer → MySQL → 读回 → 逐字节 / SHA-256
```

仓库里**没有**一条已实现、符合 SC-1 正式模型（`raw_payload_ref BINARY(16)` + `payload_bytes`）的端到端链路。下面三条是实际存在的相关路径。

### 2.1 正式 Kafka 消费 → 单次内存 Pipeline（无 MySQL）

```mermaid
sequenceDiagram
    participant Kafka as Kafka[复用]
    participant Poller as NonCommittingKafkaPoller[复用]
    participant Handler as PipelineMessageHandler[复用]
    participant Pipe as SinglePassPipeline[复用]
    participant Conn as InMemoryMessageConnector[复用]
    participant Tx as Utf8StructureTransform[复用]
    participant Q as RequiredStructureCheck[复用]
    participant W as InMemoryRecordWriter[复用]

    Kafka->>Poller: ConsumerRecord value byte[]
    Poller->>Handler: PolledValue(clone)
    Handler->>Pipe: PipelineInput(clone, sourceName)
    Pipe->>Conn: receive
    Conn->>Tx: IngestedPayload(clone)
    Tx->>Q: TransformedPayload(raw clone + UTF-8 text)
    Q->>W: passed payload
    W-->>Handler: memory receipt
    Note over W: 不写 MySQL / Doris
```

| 环节 | 路径 | 类 / 方法 | 输入 → 输出 | 字符集 / JSON | 完整 byte[] 复制 | 截断风险 | 异常 | 自动化测试 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Kafka 拉取 | `platform-messaging/.../NonCommittingKafkaPoller.java` | `poll` | `ConsumerRecord` → `PolledValue` | 无；`ByteArrayDeserializer` | `PolledValue` 构造与读取均 `clone` | 无应用层长度上限；受 Broker / 客户端消息大小约束（本轮未测 Broker） | 关闭后不可再 poll | `NonCommittingKafkaPollerTest` |
| 消费处理 | `app-worker/.../PipelineMessageHandler.java` | `handle` | `byte[]` → `ConsumptionHandling` | 无 | 交给 `PipelineInput` 再复制 | **空数组 / null 直接拒绝**（与 SC-1「空数组合法」正式决定不一致；此为现有消费入口行为） | Runtime → `adapterFailed` | `PipelineMessageHandlerTest` |
| 编排 | `platform-pipeline/.../SinglePassPipeline.java` | `execute` | `PipelineInput` → `PipelineExecutionResult` | 无 | 阶段间通过记录复制 | 输入 `length==0` 拒绝 | 阶段失败不吞异常 | `SinglePassPipelineTest` |
| Connector | `platform-connector/.../InMemoryMessageConnector.java` | `receive` | `PipelineInput` → `IngestedPayload` | 无解析 | `IngestedPayload` 构造 / 读取 `clone` | 空拒绝 | 返回 `Failed` | `InMemoryMessageConnectorTest` |
| Transform | `platform-transform/.../Utf8StructureTransform.java` | `transform` | `IngestedPayload` → `TransformedPayload` | **UTF-8 解码（REPORT）**；非法字节失败；空白失败 | 保留 `ingested.rawPayload()` 副本；另建 `String text` | 非 UTF-8 不能通过 | `Failed` | `Utf8StructureTransformTest` |
| Quality | `platform-quality/.../RequiredStructureCheck.java` | `check` | 结构化文本须含 `字段=非空值` | 只看文本 | 透传 raw | 结构不符则 `Rejected` | 输入 null 抛 IAE | `RequiredStructureCheckTest` |
| Writer | `platform-writer/.../InMemoryRecordWriter.java` | `write` | `TransformedPayload` → 内存回执 | 同时存文本 | 再 `clone` | 无 DB | `Failed` | `InMemoryRecordWriterTest` |
| MySQL | — | — | — | — | — | — | — | **NOT_IMPLEMENTED** |
| 读回比对 | — | — | — | — | — | — | — | **NOT_IMPLEMENTED**（正式） |

### 2.2 DEV_ONLY 夹具链路（有 MySQL LONGBLOB，但不是 SC-1 正式模型）

```mermaid
sequenceDiagram
    participant Src as FictionalMessageSource[复用]
    participant K as DevOnly Kafka 收发[复用]
    participant M as DevOnlyMysqlStore[复用]
    participant P as DevOnlySingleExecution[复用]
    participant D as DorisStreamLoadWriter[复用]

    Src->>K: UTF-8 虚构报文 clone
    K->>K: 收发后 Arrays.equals
    K->>M: insertRaw setBytes(payload)
    M->>P: claim / beginRun
    P->>D: JSON Stream Load
    Note over M: findRaw 不 SELECT payload
    Note over M: raw_message_ref 为 VARCHAR 字符串，非 BINARY(16)
```

| 环节 | 路径 | 要点 |
| --- | --- | --- |
| 虚构源 | `FictionalMessageSource.message` | 固定 UTF-8 文本；`clone` 返回 |
| 标记校验 | `DevOnlyPayload.marked` | `new String(payload, UTF_8)` 后查 `"DEV_ONLY"` 与 `"虚构数据"`。**任意合法字节序列不能通过** |
| MySQL 写入 | `DevOnlyMysqlStore.insertRaw` | `PreparedStatement.setBytes(2, payload)` → 列 `payload LONGBLOB`（`dev-only/mysql-schema.sql`） |
| JDBC URL | `DevOnlyMysqlStore.open` | `jdbc:mysql://host:port/?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC`。**未设置** `maxAllowedPacket` 连接属性 |
| 连接方式 | 同上 | `DriverManager`，**未使用**配置里的 pool |
| 引用 | `raw` + runId / `task` + runId | **不是** UUIDv4 → `BINARY(16)` |
| 读回正文 | `findRaw` | 只读 ref / kafka 位点，**不读 `payload`**，故现有链路**没有** MySQL 正文逐字节验收 |
| 位点幂等 | `uq_dev_only_raw_position` | 同 Kafka 位点不插第二行。这与 SC-1「同正文两次仍两个引用」不是同一规则 |

DEV_ONLY 表名与库名不得当作正式 SC-1 命名（收口草案第 0 节）。`LONGBLOB` 出现在 DEV_ONLY 脚本，**不是**已批准的正式正文类型。

### 2.3 进程内原文暂存（非持久化）

`InMemoryRawMessageStore.put/read`：`byte[]` 克隆进出；引用形如 `mem-N`；关闭后不可恢复。不是 MySQL，不是 `raw_payload_ref`。

## 3. 各层容量限制（分类）

### A. MySQL 协议及服务端

| 限制 | 证据 | 能否当作最终 B |
| --- | --- | --- |
| LOCAL `max_allowed_packet` = 67108864 | 本轮 `@@global` / `@@session` | 否。只证明包变量 |
| 协议包过大关连接 | MySQL 手册（证据验证第 5 节已引） | 否。未做大包写入试验 |
| COMPANY 库包大小 | 本轮认证失败，未读到 | 未知 |

### B. JDBC 驱动与连接器

| 限制 | 证据 | 说明 |
| --- | --- | --- |
| Connector/J 9.7.0 | Maven 解析 | `app-worker` 进入类路径 |
| `setBytes` → `MysqlType.BINARY` | C 专项调查已引驱动源码路径 | 本轮未再打开 jar 复述 |
| 连接属性 `maxAllowedPacket` | DEV_ONLY URL 未设置；指南默认行为见证据验证 | 会话实测未做发送侧压测 |
| 连接池 | yml `maximum-size: 2` | 仅绑定在 `DevInfrastructure`。`MysqlRawPayloadStore` 使用调用方传入的 `Connection`，不使用该池，也不自己建连 |

### C. Java 数组及 JVM 堆

| 限制 | 证据 | 说明 |
| --- | --- | --- |
| `byte[]` 理论长度 | JDK 数组长度上限 | 远大于业务；实际先撞堆 |
| 多次 `clone` | `PipelineInput` / `IngestedPayload` / `TransformedPayload` / `InMemoryRecordWriter` / `PolledValue` | 端到端可产生**多份**完整副本，峰值约为报文大小的若干倍 |
| Worker 堆配置 | 启动脚本无 `-Xmx` | 本机裸 `java` ergonomics：`MaxHeapSize≈4GiB`（`MaxRAMPercentage=25`）。**不能**写成已配置的 Worker 运行堆，也不能外推生产 |

### D. 应用自身请求体与业务校验

| 限制 | 证据 |
| --- | --- |
| 空报文拒绝 | `PipelineMessageHandler`、`SinglePassPipeline.acceptable`、`InMemoryMessageConnector` |
| 必须合法非空白 UTF-8 | `Utf8StructureTransform` |
| 结构化 `k=v` | `RequiredStructureCheck` |
| DEV_ONLY 标记 | `DevOnlyPayload.marked` |
| 无配置化「最大报文字节」项 | 检索配置与 Java：未见 SC-1 超限阈值实现 |

### E. 数据库字段类型

| 对象 | 状态 |
| --- | --- |
| 正式 `payload_bytes` 类型 | **未选定**（取决于 C） |
| 正式表 | **不存在**（LOCAL 库 `SHOW TABLES` 为空；`sql/` 无正式 DDL） |
| DEV_ONLY `payload LONGBLOB` | 仅测试夹具脚本；类型上限手册值，不是 C，也不是已测 B |

### F. 实际测试环境资源

| 项 | 状态 |
| --- | --- |
| LOCAL MySQL | 可达、账号可用、库空 |
| COMPANY MySQL | 主机端口可达，本轮账号 `1045` |
| Kafka / Doris | 本轮未为 B 做写入或消费压测 |
| 并发 Worker | 无部署级堆与副本配置证据 |

## 4. 未实现环节清单

| 能力 | 状态 |
| --- | --- |
| UUIDv4 → 16 字节（`mostSigBits`/`leastSigBits` 大端）与往返测试 | Java 已实现：`RawPayloadRef`。单元测试使用固定向量 `00112233-4455-4677-8899-aabbccddeeff`。不是数据库往返 |
| 正式表 `raw_payload_ref BINARY(16)` + `payload_bytes` | **NOT_IMPLEMENTED**（无 DDL、无表）。列名只出现在 JDBC SQL 文本中 |
| `platform-writer` MySQL 事务写入 / 按引用读取 | Java 已实现：`MysqlRawPayloadStore`。表名由调用方传入。单元测试使用 JDBC 替身，没有连接数据库 |
| `app-worker` 正式串行保存 → 读回 → 逐字节比较 | Java 已实现：`RawPayloadRoundTrip`。显式调用，不进入默认启动。测试使用内存替身 |
| 事务前超限失败（按批准的 C） | **NOT_IMPLEMENTED**（C 未批准） |
| 同正文两次保存生成两个独立引用（正式） | Java 路径每次保存生成新的 UUIDv4。数据库两行尚未写入 |
| 透明保存任意合法字节（含非 UTF-8、`0x00`）的正式路径 | 保存契约与 JDBC 绑定按 `byte[]` 实现，并由替身测试覆盖。现有 Pipeline Transform / DEV_ONLY 标记仍依赖 UTF-8，容量测试不走那条路径。数据库字节一致尚未实测 |
| 正式空数组（length 0）落库 | Java 路径允许长度为 0，并在替身测试中读回。数据库落库尚未执行。现有 Pipeline 入口仍拒绝空数组 |

结论（针对目标问题 2）：正式保存契约按 `byte[]` 实现，单元测试覆盖非 UTF-8、`0x00`、空数组和 null。这还不是数据库实测。内存 Pipeline 的 Transform 仍拒绝非 UTF-8；DEV_ONLY 仍要求 UTF-8 标记且不读回正文。现有 Kafka 消费入口仍拒绝长度为 0 的数组。容量测试不以这些旧入口为准。

### 4.1 原始字节测试入口

容量测试验证的是原始字节的保存、按引用读回和逐字节一致。依据收口草案第 0 节，正式路径是：

1. `platform-core` 定义保存契约、引用类型和结果语义。
2. `platform-writer` 实现 MySQL 事务写入和按引用读取。
3. `app-worker` 串行调用保存、读回，并做逐字节比较。

这条路径上的主体始终是 `byte[]`。`Utf8StructureTransform` 与 `RequiredStructureCheck` 不是必经环节。非 UTF-8、含 `0x00`、随机字节和长度为 0 的数组都必须能进入保存，不得先被文本解析或 `字段=值` 结构检查挡掉。

现有 `DevOnlyChainRunner`、`FictionalMessageSource`、`DevOnlyPayload` 和内存 Pipeline 不能代替上述正式能力。Java 契约、JDBC 适配和 Worker 串行核验已经按显式调用实现。`MysqlRawPayloadStore` 只在 `autoCommit=true` 的连接上开始自己的事务，不接管调用方已有事务。提交结果未知或回滚失败后，结果的 `connectionReusable` 为 false，调用方必须丢弃该连接；实现不会为了恢复连接再提交或回滚。明确失败也会带上这个标志。这些行为由不连接数据库的单元测试覆盖。本机 DEV_ONLY 探针实测见第 13 节。那一次实测不是正式表，也不是 B 的最终数字。默认 `./mvnw -B clean verify` 不打开探针，不连接数据库。

变更前没有这条正式保存链路。变更后的调用关系如下。数据库表仍是规划中的，本图不表示已经建表或已经写入。

```mermaid
sequenceDiagram
    participant Caller as 显式调用方[新增]
    participant Trip as RawPayloadRoundTrip[新增]
    participant Store as RawPayloadStore[新增]
    participant Mysql as MysqlRawPayloadStore[新增]
    participant Db as MySQL[外部][规划中]

    Caller->>Trip: byte[]
    alt null
        Trip-->>Caller: 访问存储前明确失败
    else 非 null，包含长度 0
        Trip->>Store: save
        Store->>Mysql: 实现
        Mysql->>Db: INSERT setBytes [规划中]
        Db-->>Mysql: 提交成功、回滚完成或提交结果未知
        Mysql-->>Trip: 仅明确成功带 raw_payload_ref
        Trip->>Store: read
        Mysql->>Db: SELECT getBytes [规划中]
        Trip-->>Caller: 长度、Arrays.equals、SHA-256
    end
```

空数组与 null 的验收以收口草案为准，写在第 5 节 T10、T11 和第 9 节。

## 5. 容量测试矩阵（设计，未执行）

| 编号 | 维度 | 验证目标 | 建议载荷 | 通过条件（设计） |
| --- | --- | --- | --- | --- |
| T1 | 小报文 | 基础写入与读回 | 16–256 B 固定模式 | 插入成功；读回 `Arrays.equals`；SHA-256 一致；独立 `raw_payload_ref` |
| T2 | 中等 | 普通业务量级 | 4 KiB、64 KiB | 同 T1 |
| T3 | 历史最大附近 | 覆盖观察值 257398 | 257398、257398±1 | 同 T1；失败时记录层（应用/JDBC/服务器） |
| T4 | 阶梯增大 | 找技术边界 | 见第 6 节阶梯 | 记录最后成功与首次失败尺寸 |
| T5 | 二进制 | 非 UTF-8 不被破坏 | 含 `0xFF`、非法 UTF-8 序列 | 字节一致；不得因字符集改写 |
| T6 | 空字节 | `0x00` 保留 | 中间与末尾含 `0x00` | 字节一致 |
| T7 | 多字节 UTF-8 | 编码不被转换 | 含 3/4 字节字符的 UTF-8 | 字节一致（不是解码后再编码） |
| T8 | 随机字节 | 透明存储 | `SecureRandom` 填充 | 字节一致 |
| T9 | 重复内容 | 同内容两引用 | 相同 body 两次保存 | 两个不同 UUIDv4；两行都可读 |
| T10 | 空数组 | 长度 0 的合法原文必须保存并读回 | `new byte[0]` | 保存成功并返回 `raw_payload_ref`；按该引用读回；读回长度必须为 0；`Arrays.equals` 通过；SHA-256 为 32 字节空摘要 |
| T11 | null | 未提供字节必须在访问数据库前失败 | `null` | 访问数据库之前明确失败；不返回引用；库中无对应行 |
| T12 | 失败场景 | 无部分成功 | 超限 / 断连模拟（另授权） | 无引用返回；无半成品行 |
| T13 | 读回 | SHA-256 + 逐字节 | 抽样各级成功样本 | 两者都通过 |
| T14 | 并发（另授权） | 并发容量 | 多连接并行 T2/T3 | **不得**用单线程成功外推 |

必须分开记录的四个数（测完才填，本轮空白）：

1. 最大可成功**保存**字节数  
2. 最大可成功**读回**字节数  
3. 最大可完成**端到端**（含比对）字节数  
4. 并发条件下的容量（另测）

## 6. 阶梯式测试步骤

前置条件（均需负责人明确批准后才执行；本轮不执行）：

1. Java 实施授权：实现第 4.1 节的正式保存契约、Writer 与 Worker 读回核验。不得用现有 DEV_ONLY 夹具链路冒充该能力。
2. DDL 授权（正式两列表或仅用于本验证、且带批次标识的测试表）。
3. 服务器 / 库写入授权（仅 DEV）。  
4. 确认目标为 LOCAL 或 COMPANY；COMPANY 需先修复本轮 `1045`。

建议阶梯（单线程，由小到大）：

| 阶 | 字节数 | 停止条件 |
| --- | --- | --- |
| S0 | 0 | 必须按 T10 保存成功并读回长度为 0。失败则停止整轮，不进入 S1 |
| S1 | 1, 16, 256, 1024, 4096 | 任一级失败则停止增大，排查后决定是否继续 |
| S2 | 64 KiB, 128 KiB, 256 KiB, 257398, 512 KiB | 堆使用超过约定阈值（见第 7 节）则停止 |
| S3 | 1 MiB, 2 MiB, 4 MiB, 8 MiB, 16 MiB, 32 MiB | 接近 `max_allowed_packet` 时步长缩小；出现 `Packet too large` / OOM / 进程杀死则停止 |
| S4 | 不得默认冲击 64 MiB 全包 | 仅在负责人书面批准「允许逼近包上限」后才做 |

每级动作：

1. 生成载荷（记录算法与种子）。  
2. 生成新 UUIDv4 → 16 字节。  
3. 写入；记录耗时与异常。  
4. 按引用读回；`MessageDigest.getInstance("SHA-256")` 与 `Arrays.equals`。  
5. 写入批次 ID、级数、结果到测试台账（文档或专用日志表，另定）。  
6. 失败时只读核查该 `raw_payload_ref` 是否存在半成品。

资源保护：单级失败三次同类错误则停止整轮；禁止自动跳到更大阶梯。

## 7. 资源监控要求

| 监控项 | 方式（设计） | 停止阈值（建议默认，批准时可改） |
| --- | --- | --- |
| JVM 堆使用 | 测试进程 `MemoryMXBean` 或 `-Xlog:gc*` | 旧生代或占用超过显式 `-Xmx` 的 70% |
| 进程 RSS | OS 采样 | 超过批准的容器 / 机器限额 |
| MySQL 连接 | 测试前后 `Threads_connected`（只读） | 异常升高且不回落则停 |
| 错误类型 | 捕获 SQLState / 异常类 | `Packet too large`、OOM、连接被关 |
| 单级耗时 | 墙钟时间 | 超过批准超时 |

测试运行必须使用**显式** `-Xmx`（例如先 512m / 1g 两档），禁止只依赖本机 ergonomics 4GiB 得出「Worker 容量」。

## 8. 测试数据隔离与清理

| 规则 | 要求 |
| --- | --- |
| 库 | 仅 `mtx_rdp_dev_only` 或负责人另行指定的 DEV 库。禁止生产、禁止 trade-flow |
| 表 | 优先独立容量测试表，例如名称含 `dev_only_capacity_` 且带 `batch_id` 列；或正式表结构的测试副本。正式业务表名未定时不得假装已有正式表 |
| 引用 | 每行新 UUIDv4 |
| 批次 | 每次实验一个 `batch_id`（UUIDv4 文本）写入台账与行内 |
| 标记 | 行内 `dev_only=1` 或等价列；清理谓词必须包含批次 |
| 失败核查 | 只读 `SELECT` 按 `raw_payload_ref` / `batch_id`；确认无行或整行完整 |
| 清理授权 | 单独书面授权；执行人、时间、谓词写入台账 |
| 清理范围确认 | 清理前 `SELECT COUNT(*) ... WHERE batch_id=? AND ...`；计数与台账一致才允许 `DELETE` |
| 禁止 | 无批次谓词的 `TRUNCATE` / 全表删；自动清理归属不明数据；在 COMPANY 未恢复认证前写入 |

本轮早期调查：不建表、不写入、不清理。第 13 节的探针随后只在本机开发库创建 `dev_only_raw_payload_probe`，结束时删除该表全部行。没有清理其他表。

## 9. 失败处理与验收条件

### 失败处理（设计）

1. 应用层拒绝：不得产生引用，不得有行。  
2. JDBC / 服务器失败：事务回滚；只读确认无行。  
3. 读回不一致：标记该级失败；保留行供人工只读核查，清理走第 8 节。  
4. 不确定结果（超时、连接断开）：视为失败；禁止当成成功容量。

### 本轮文档验收（已满足）

- 实现结论有路径与方法  
- 环境结论有查询或配置证据  
- 未实现已标 NOT_IMPLEMENTED  
- 步骤可复现（待授权后执行）  
- 有资源停止条件  
- 未读生产正文、未写入、未改代码 / DDL / 依赖 / 服务器、未 git 提交

### 空数组与 null（收口草案第 0 节，测试必须满足）

| 输入 | 验收 |
| --- | --- |
| `byte[0]` | 合法原始报文。保存成功。按引用读回。读回长度必须为 0。`Arrays.equals` 必须通过 |
| `null` | 未提供字节。访问数据库之前明确失败。不得产生引用。不得产生数据库记录 |

超限仍是事务开始前的明确失败。C 尚无数值，本方案不编码超限阈值，也不新增正式业务错误码。

### 未来实测验收（未做）

- 矩阵 T1–T13 单线程结果表填齐，且走第 4.1 节正式路径，不经过 `Utf8StructureTransform` 或 `RequiredStructureCheck`
- T5、T6、T8、T10 均有通过记录（非 UTF-8、`0x00`、随机字节、空数组）
- T11 证明失败发生在访问数据库之前，且无引用、无行
- 四个「最大字节数」填齐并注明堆与包变量
- 清理台账完整  

## 10. 需要用户明确批准的事项

1. **Java 授权**：实现正式 `raw_payload_ref` 转换、Writer 写入 / 读回，或批准专用容量测试入口。  
2. **DDL 授权**：正式表或独立容量测试表结构。  
3. **服务器写入授权**：LOCAL 和 / 或 COMPANY；COMPANY 需先解决 `1045`。  
4. **堆参数**：测试用 `-Xmx` 档位与停止阈值。  
5. **是否允许逼近 `max_allowed_packet`**。  
6. **并发测试**是否单独立项。  
7. **清理授权**与执行人。  
8. **C 的数值**与正式列类型（本方案不决定；但阶梯上限解释依赖 C）。

三项授权彼此独立（收口 / 授权草案惯例）：批了 Java ≠ 批了 DDL ≠ 批了服务器写入。

## 11. 现阶段不能得出的结论

1. V2 的技术容量上限 B 的具体字节数。  
2. 正式列应选 `BLOB` / `MEDIUMBLOB` / `LONGBLOB`。  
3. 业务上限 C。  
4. 生产容量或并发容量承诺。  
5. 正式生产表上的透明保存和读回。第 13 节只覆盖本机 DEV_ONLY 探针，最大匹配是 16 MiB。
6. COMPANY 环境包大小与表结构——本轮未读到。
7. 把第 13 节的 16 MiB 成功写成 B 或 C。32 MiB 失败于 `max_allowed_packet`，不是列类型决定，也不是业务上限。

## 12. A / B / C 对照（本轮）

| 标记 | 含义 | 本轮状态 |
| --- | --- | --- |
| A | 旧系统历史观察 | 已有：京东最大 257398 等（见历史证据 / 矩阵）。不是 B，不是 C |
| B | V2 开发环境实测技术能力 | 第 13 节有本机探针阶梯。最大匹配是 16 MiB，32 MiB 被包大小拒绝。这还不是 B 的最终值，也不是 C |
| C | V2 业务需求上限 | 仍「暂不批准」 |

三者不得混用。A = 257398 只作为历史观测和本探针的一档载荷，不推导 C。

## 13. 本机 DEV_ONLY 探针实测（2026-11-30）

探针入口是 `DevOnlyRawPayloadProbe`。它不进入 `WorkerApplication`。只有 `MTX_RDP_DEV_PAYLOAD_PROBE=true` 且主机是回环地址、库名是 `mtx_rdp_dev_only` 时才会连接。公司地址 `192.168.1.50` 在设置对象里会被拒绝。

变更前，保存和读回停在 JDBC 替身。MySQL 仍是规划中的。变更后增加本机探针，正式表仍然没有。

```mermaid
sequenceDiagram
    participant Entry as DevOnlyRawPayloadProbe[新增]
    participant Trip as RawPayloadRoundTrip[修改]
    participant Store as MysqlRawPayloadStore[修改]
    participant Db as 本机 MySQL mtx_rdp_dev_only[外部]

    Entry->>Entry: 回环地址且探针开关打开
    Entry->>Db: 创建 dev_only_raw_payload_probe
    alt null
        Entry->>Trip: null
        Trip-->>Entry: 保存前拒绝
    else 阶梯报文
        Entry->>Trip: 基准副本
        Trip->>Store: 另一份副本
        Store->>Db: autoCommit=true 时插入并提交
        Trip->>Store: 只有明确成功且连接可复用才读取
        Trip-->>Entry: 长度、逐字节、SHA-256
    end
    Entry->>Db: 新连接删除探针表中的行
```

| 节点 | 模块 | 职责 |
| --- | --- | --- |
| DevOnlyRawPayloadProbe [新增] | app-worker | 本机阶梯、计时、堆采样和清理 |
| DevOnlyRawPayloadProbeSettings [新增] | app-worker | 只接受回环地址和 DEV_ONLY 库 |
| RawPayloadRoundTrip [修改] | app-worker | 明确失败也带回连接是否可复用 |
| MysqlRawPayloadStore [修改] | platform-writer | 失败说明带上 SQLState、错误码和异常文本。事务规则不变 |
| 本机 MySQL [外部] | 开发库 | 只写入探针表 |

对既有 Kafka 消费、默认启动和正式表没有影响。

探针表列是 `raw_payload_ref BINARY(16)` 与 `payload_bytes LONGBLOB`。`LONGBLOB` 只为了不让列类型先挡住阶梯。它不是正式列类型。16 MiB 载荷是 16777216 字节，大于 `MEDIUMBLOB` 的 16777215，这一档仍然匹配，所以这次失败不是 `MEDIUMBLOB` 上限。

第二次实测，2026-11-30。服务器 `8.0.46`。Connector/J `9.7.0`。`@@session.max_allowed_packet=67108864`。Surefire 进程没有 `-Xmx`，`heapMaxBytes=4294967296`。这是测试进程的 ergonomics，不是 `scripts/start-local.sh` 里配置出的 Worker 堆。启动脚本本身也没有 `-Xmx`。

| 阶梯 | 字节 | 结果 | SHA-256 | 耗时 | 堆 used 前 → 后 |
| --- | --- | --- | --- | --- | --- |
| null | — | 保存前拒绝 | — | — | — |
| empty | 0 | 匹配 | `e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855` | 20 ms | 22871088 → 22871088 |
| special-bytes | 10 | 匹配。含 `0xFF`、`0xFE`、`0x00` 和 UTF-8「订单」 | `f034a12cb0a9f870d521c611aa0197ae1026090674bb7e649590d811b6941451` | 9 ms | 22871088 → 22871088 |
| small | 16 | 匹配 | `f8f570b68e289c806ebd61ec595837203af6102732ebe37d26ebb396da325e69` | 8 ms | 22871088 → 22871088 |
| small-repeat | 16 | 匹配。摘要与 small 相同，引用不同 | 同上 | 5 ms | 22871088 → 22871088 |
| historical-observed | 257398 | 匹配 | `d41d5220c72d826d312b0e4bd3f72a5cb1fcf98ebf0cdd6b0e6d1e81873d3980` | 123 ms | 22871088 → 24968240 |
| 1mib | 1048576 | 匹配 | `042d84d3772b8cc9080a8f388c428c11d88f8566e5a38fda322fc8ea33492cfc` | 76 ms | 24968240 → 54328368 |
| 4mib | 4194304 | 匹配 | `575f42009c28a230e4326c31b94954d2ec21c1a860cc14f40f045301c06eca45` | 537 ms | 54328368 → 138214448 |
| 16mib | 16777216 | 匹配 | `f9be04180e771ba1d4a8a3acaa71d917e20fc0f87c1736c9e351b5a028d3fcbf` | 1338 ms | 138214448 → 266304144 |
| 32mib | 33554432 | 保存失败，回滚完成 | `75f70fb5828f5ef1f98f142224ad27620b88f9fb684c720c1bc47162084d3663` | 501 ms | 266304144 → 633305744 |

32 MiB 的异常文本是：`Packet for query is too large (67,108,988 > 67,108,864)`。`SQLState=S1000`，错误码 `0`。结果类型是明确失败，不是提交结果未知。清理前探针表有 8 行，说明这一档没有留下半成品。清理后 0 行。

67,108,988 比 32 MiB 的两倍多 124 字节。JDBC URL 没有打开 `useServerPrepStmts`。Connector/J 在默认客户端预处理语句里会把 `setBytes` 编成十六进制字面量，报文长度约为原始字节的两倍。32 MiB 的两倍已经等于 `max_allowed_packet`，再加上语句开销就越过了服务器包限制。这次没有改包大小，也没有改成服务端预处理语句。

因此这次能分开的界限是：

| 界限 | 这次看到的事实 | 是不是 B |
| --- | --- | --- |
| 列类型理论上限 | 探针列是 `LONGBLOB`。16 MiB 已超过 `MEDIUMBLOB` 仍成功 | 不是正式列类型 |
| `max_allowed_packet` | 67108864。32 MiB 原始字节编码后的包是 67108988，被拒绝 | 不是 B |
| Connector/J | 9.7.0，默认 URL。16 MiB 通过，32 MiB 在客户端组包时被拒 | 这条 URL 下的传输界限落在两者之间 |
| JVM 堆 | 测试进程最大堆 4 GiB，32 MiB 失败时 used 约 604 MiB，不是 OOM | 不是已配置的 Worker 堆 |
| 完整保存和读回 | 这一次最大匹配是 16777216 字节 | 只属于这次探针，不写成 B 或 C |

堆数字是 `MemoryMXBean` 的 used 采样，不是峰值。引用每次运行都不同。上表的 SHA-256 由固定字节模式决定，两次运行一致。

默认构建不设置 `MTX_RDP_DEV_PAYLOAD_PROBE`，所以 `DevOnlyRawPayloadProbeLiveTest` 会被跳过，不连接数据库。
