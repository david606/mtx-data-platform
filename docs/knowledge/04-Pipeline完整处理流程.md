# 04 Pipeline 完整处理流程

- 文档性质：工程认知文档，不是 ADR。
- 基线：`3d18fcdea1c7b8b4549dbce0bce18857c958490a`（2026-12-02）。
- 本文回答：Pipeline 是什么、当前每个阶段实际做什么、目标金额处理链路设计成什么样、二者差在哪里。

## 1. Pipeline 的定位

| 问题 | 答案 |
| --- | --- |
| Pipeline 负责什么？ | 按固定顺序组织处理阶段，管理本次执行的上下文和结果 |
| Pipeline 不负责什么？ | 选择快照、提取规则、映射算法、单位换算、装配基础设施、调度、提交 Offset |
| Pipeline 依赖什么？ | 只依赖 `platform-common` 与 `platform-core` |
| 具体实现在哪里？ | Connector/Transform/Quality/Writer 各自模块；Worker 装配时注入 |
| 当前有几个 Pipeline 形态？ | `SinglePassPipeline`（四阶段内存编排）、`ContractMemoryPass`（契约快照单次编排）、`DevOnlySingleExecution`（DEV_ONLY 夹具执行） |

调度边界见 [03-控制流与任务生命周期](03-控制流与任务生命周期.md) 第 9 节和 [docs/architecture/scheduling.md](../architecture/scheduling.md)。

## 2. `SinglePassPipeline` 完整流程（已实现）

### 2.1 阶段顺序

```text
输入校验
  → ConnectorStage.receive
  → TransformStage.transform
  → QualityStage.check
  → WriterStage.write
  → PipelineExecutionResult
```

代码：`platform-pipeline/src/main/java/com/mtx/rdp/pipeline/SinglePassPipeline.java`。

### 2.2 逐步规则

| 步骤 | 输入 | 规则 | 失败结果 |
| --- | --- | --- | --- |
| 输入校验 | `PipelineInput` | 输入非 null、`sourceName` 非空白、`rawPayload` 非 null 且长度 > 0 | `INPUT_REJECTED`，没有 `executionId` |
| 创建上下文 | 无 | `PipelineExecutionContext.create()` 生成 UUID `executionId` | 不适用 |
| Connector | 上下文 + 输入 | 调用 `ConnectorStage.receive`；返回 null 视为失败；`Failed` 带说明 | `CONNECTOR_FAILED` |
| Transform | 上下文 + `IngestedPayload` | 调用 `TransformStage.transform`；返回 null 视为失败；`Failed` 带说明 | `TRANSFORM_FAILED` |
| Quality | 上下文 + `TransformedPayload` | `Rejected`、`Failed`、`Indeterminate` 分别映射为三种结果；null 视为失败 | `QUALITY_REJECTED` / `QUALITY_FAILED` / `QUALITY_INDETERMINATE` |
| Writer | 上下文 + 质量通过的数据 | `Accepted` 的回执成为成功 `detail`；`Failed` 或 null 视为失败 | `WRITER_FAILED` |
| 成功 | 无 | `PipelineOutcome.SUCCEEDED`，`detail=receipt`，带 `executionId` | 不适用 |

异常处理：

- 每个阶段只捕获 `RuntimeException`，并映射为对应阶段失败；`Error` 不捕获。
- 异常 message 为空时用异常类简单名作为说明。
- 任一阶段失败立即返回，不调用后续阶段。
- 不把异常写成成功；失败说明不能为空。

### 2.3 结果类型

`PipelineExecutionResult` 约束：

1. `outcome` 非空。
2. `detail` 非空。
3. `INPUT_REJECTED` 时 `executionId` 必须为 null。
4. 进入阶段后，成功和失败都必须带 `executionId`。

`PipelineOutcome` 九个取值：

| 取值 | 含义 |
| --- | --- |
| `INPUT_REJECTED` | 输入缺少原始报文或来源 |
| `CONTRACT_VERSION_UNRESOLVED` | 契约版本未唯一解析（`ContractMemoryPass` 使用） |
| `CONNECTOR_FAILED` | 接入失败 |
| `TRANSFORM_FAILED` | 转换失败 |
| `QUALITY_REJECTED` | 质量拒绝 |
| `QUALITY_FAILED` | 质量检查异常 |
| `QUALITY_INDETERMINATE` | 质量无法判断，不能当通过 |
| `WRITER_FAILED` | 写入失败 |
| `SUCCEEDED` | 成功；不代表数据库/Doris 已写入，取决于 Writer 装配 |

### 2.4 当前四阶段实现

| 阶段 | 实现 | 行为 |
| --- | --- | --- |
| Connector | `InMemoryMessageConnector` | 复制原始字节和来源；输入不完整返回 `Failed` |
| Transform | `Utf8StructureTransform` | 严格 UTF-8 解码；非法字节/空白文本返回 `Failed`；成功保留原文副本和文本 |
| Quality | `RequiredStructureCheck` | 至少一段“字段名=非空值”；否则 `Rejected` |
| Writer | `InMemoryRecordWriter` 或 `DorisStructuredRecordWriter` | 内存保存或 Doris Stream Load 五列指纹；默认内存 |

### 2.5 Pipeline 处理时序图（当前四阶段）

```mermaid
sequenceDiagram
    participant Caller as 调用方
    participant Pipe as SinglePassPipeline
    participant Ctx as PipelineExecutionContext
    participant Conn as ConnectorStage
    participant Tr as TransformStage
    participant Q as QualityStage
    participant W as WriterStage

    Caller->>Pipe: execute(PipelineInput)
    alt 输入不合法
        Pipe-->>Caller: INPUT_REJECTED<br/>无 executionId
    else 输入合法
        Pipe->>Ctx: create()
        Ctx-->>Pipe: executionId
        Pipe->>Conn: receive(context, input)
        alt Connector 失败/异常/null
            Pipe-->>Caller: CONNECTOR_FAILED + executionId
        else Connector 成功
            Conn->>Conn: IngestedPayload
            Pipe->>Tr: transform(context, ingested)
            alt Transform 失败/异常/null
                Pipe-->>Caller: TRANSFORM_FAILED + executionId
            else Transform 成功
                Tr-->>Pipe: TransformedPayload
                Pipe->>Q: check(context, transformed)
                alt 质量拒绝
                    Pipe-->>Caller: QUALITY_REJECTED + executionId
                else 质量失败/无法判断
                    Pipe-->>Caller: QUALITY_FAILED / QUALITY_INDETERMINATE
                else 质量通过
                    Q-->>Pipe: Passed(transformed)
                    Pipe->>W: write(context, transformed)
                    alt Writer 失败/异常/null
                        Pipe-->>Caller: WRITER_FAILED + executionId
                    else Writer 成功
                        W-->>Pipe: Accepted(receipt)
                        Pipe-->>Caller: SUCCEEDED + executionId + receipt
                    end
                end
            end
        end
    end
```

图说明：

- 失败路径不会继续到下一阶段；结果中保留 `executionId`，便于日志关联。
- `SUCCEEDED` 只表示本次 Pipeline 返回了成功回执，不表示数据库或 Doris 已提交。

## 3. `ContractMemoryPass` 完整流程（已实现）

### 3.1 流程

```text
输入检查（原始报文、来源、报文外部版本必须显式提供）
  → ContractSnapshotReader.read() 一次
  → 复制 snapshotId/家族/条目
  → ContractVersionUniqueness.resolve
      ├─ 未唯一解析 → CONTRACT_VERSION_UNRESOLVED
      └─ Resolved
           → ContractTransform.transform(ContractTransformInput)
           → QualityStage.check
           → WriterStage.write
  → ContractMemoryResult(outcome, detail, executionId, snapshotId, contractVersionId)
```

代码：`platform-pipeline/src/main/java/com/mtx/rdp/pipeline/ContractMemoryPass.java`。

### 3.2 规则

1. `snapshotReader` 不能为空；读取结果不能为空。
2. 报文外部版本必须是显式版本；`ExternalContractVersion.notProvided()` 会被当成输入不完整，直接 `INPUT_REJECTED`。这是当前实现限制，不是 ADR-0004 的完整规则。
3. 每次调用只读一次快照；条目复制后不再读存储。
4. 解析使用 `InternalContractVersionId.absent()`，即只按家族 + 外部版本计数。
5. 未解析时返回 `CONTRACT_VERSION_UNRESOLVED`，不带 `contractVersionId`；`snapshotId` 保留。
6. 解析成功后的转换/质量/写入失败仍保留 `snapshotId` 和 `contractVersionId`。
7. `ContractMemoryResult` 构造器强制：
   - `INPUT_REJECTED` 不能带执行标识/快照/版本；
   - 其他结果必须带 `executionId` 和 `snapshotId`；
   - `CONTRACT_VERSION_UNRESOLVED` 不能带内部版本；
   - 已解析阶段必须带内部版本。
8. 转换使用 `ContractTransform` 端口；当前实现 `Utf8ContractTransform` 只校验快照/版本非空，再委托 UTF-8 转换。
9. 不访问数据库、Kafka 或 Doris；不重试。

### 3.3 契约版本解析时序图

见 [02-工程整体数据流](02-工程整体数据流.md) 第 8.2 节。

## 4. `DevOnlySingleExecution` 完整流程（已实现）

```text
fixture 非空、passthrough 非空、writer 回调非空
  → fixture.devOnly() == false → RejectedNotDevOnly
  → snapshotId 为空或 entries 为空 → NotExecuted
  → ContractVersionUniqueness.resolve -> Unresolved → Unresolved(code)
  → passthrough.apply(fieldText)
  → writer.apply(DevOnlyWriteCall(contractVersionId, passed))
  → answer.success() == false → WriteFailed
  → Completed(contractVersionId, passed)
```

规则：

- 不选择快照、不访问数据库、不依赖 Transform/Writer 模块。
- 透传函数和写入函数由 Worker 传入；Pipeline 不直接依赖实现。
- 结果是 sealed 接口，五类：`RejectedNotDevOnly`、`NotExecuted`、`Unresolved`、`WriteFailed`、`Completed`。

## 5. DEV_ONLY Task-Worker 中的 Pipeline

`WorkerTaskExecutionConfiguration` 装配：

```text
SinglePassPipeline(
    InMemoryMessageConnector,
    Utf8StructureTransform,
    RequiredStructureCheck,
    WriterStage // 容器中唯一：内存 Writer 或 Doris Writer
)
```

`DevOnlyExecWorker.execute`：

1. `payloads.readIntegrity(rawPayloadRef)` 一次读取正文、长度、SHA-256。
2. 读取失败/不存在/不可读 → `PAYLOAD_READ`，任务 `FAILED`，不调用 Pipeline。
3. 长度或摘要缺失/越界/不一致/计算失败 → `PAYLOAD_DIGEST`，任务 `FAILED`，不调用 Pipeline。
4. 完整性通过 → `pipeline.execute(new PipelineInput(payload, sourceName))`。
5. Pipeline 成功 → 任务/尝试 `SUCCEEDED`，`pipeline_outcome=SUCCEEDED`。
6. Pipeline 失败 → 任务/尝试 `FAILED`，`failure_category=PipelineOutcome.name()`，`pipeline_outcome` 同值。
7. 完成事务提交未知 → `COMPLETE_COMMIT_UNKNOWN`，不重放 Pipeline。

注意：这条链路使用的 Writer 默认是 `InMemoryRecordWriter`；只有显式打开 `mtx.rdp.doris.writer.enabled` 才会切换到 Doris Writer，且目标表仍是草案/未正式批准。

## 6. Kafka 单次消费中的 Pipeline

`WorkerKafkaConsumption`：

1. `poll(timeout)` 拉取一批 `PolledValue`。
2. 每个字节值交给 `PipelineMessageHandler.handle`。
3. `handle` 校验来源名和字节非空；空值 → `ConsumptionHandling.inputInvalid`。
4. 调用 `PipelineRun.execute`；异常 → `ConsumptionHandling.adapterFailed`。
5. 结果映射：
   - `SUCCEEDED` → `PIPELINE_SUCCEEDED`
   - `INPUT_REJECTED` → `INPUT_INVALID`
   - `QUALITY_REJECTED` → `PIPELINE_REJECTED`
   - 其他 → `PIPELINE_FAILED`
6. 不提交 Offset，不在失败后重试。

当前 Kafka 消费默认关闭，且没有后台循环；`pollOnce` 需要显式调用。

## 7. 当前 Pipeline 的能力边界

| 能力 | 当前 | 不能推断 |
| --- | --- | --- |
| 字段提取 | 无 | 不能把 UTF-8 转换当提取 |
| 金额映射 | 无 | 不能把透传当映射 |
| 标准化 | 无 | 不能把 `Utf8StructureTransform` 当标准化 |
| 质量规则引擎 | 无 | 最小结构检查不是正式质量规则 |
| 正式 Doris 写入 | 有 Writer 代码，默认关闭 | `SUCCEEDED` 不代表正式写入 |
| 持久化执行上下文 | 无 | `executionId` 只是内存 UUID |
| 重试/恢复 | 无 | Pipeline 不重试 |
| 调度 | 无 | Pipeline 不是调度器 |

## 8. 目标金额处理 Pipeline（设计，未实现）

以下内容来自 06-03-03-06 和 P2-01，属于设计/逻辑模型，不是当前代码。

### 8.1 调用顺序

```text
稳定接入事件身份 → 逻辑任务
  → 固定权威 rawPayloadRef / receivedAt / 来源身份
  → 第一阶段：固定胜出 snapshotId + parserVersion
  → 第二阶段：只在胜出快照内解析 contractVersionId + contractBodySha256
  → 按每个具体 fieldPath 构造 observationIdentity
      ├─ 已有观测：返回原观测和原匹配结果，不重新解析/匹配/覆盖
      └─ 无观测：读取原文内容 → 提取 → 匹配 → 一次持久化观测 + 匹配结果
  → MAPPED：标准化门禁通过后固定规则版本，写出 NormalizedAmount
  → 汇总字段结果 → 任务状态
```

### 8.2 阶段职责

| 阶段 | 负责 | 不负责 |
| --- | --- | --- |
| Pipeline | 固定上下文、按顺序调用端口、区分字段结果/任务阻断、重试沿用原快照 | 提取规则、匹配算法、单位换算、选冲突候选、直接写具体表 |
| 提取 | 按契约路径得到 `presence`、`rawText`、`fieldCode` | 判断业务含义、选类型、转换单位、计算营业额 |
| 观测 | 按冻结身份保存不可变事实 | 用后一次匹配覆盖前一次 |
| 匹配 | 只用固定快照和 `receivedAt` 计算三种执行结果或任务失败 | 审核、发布、选候选、解析契约版本、标准化、改写已有观测 |
| 标准化 | 执行全部门禁 | 放宽门禁、把失败改成 0 |
| 计算 | 只使用已标准化且被生效规则允许的输入 | 直接使用 `RawAmountValue`、套用旧系统公式 |

### 8.3 执行上下文三态

```mermaid
stateDiagram-v2
    [*] --> 未固定
    未固定 --> 快照已固定: 第一阶段 createOrGetSnapshot<br/>持久化 snapshotId + parserVersion
    快照已固定 --> 契约已固定: 第二阶段 createOrGetContract<br/>持久化 contractVersionId + contractBodySha256
    契约已固定 --> [*]: 允许提取/匹配/观测
```

图说明：

- 未固定只能做第一阶段；快照已固定只能做第二阶段；契约已固定后才允许提取。
- 不能跳级；两个阶段都不能改写已固定值。
- 失败方读取胜出记录，不用自己的候选覆盖。
- 临时读取未完成 → 原任务用原 `snapshotId` 重试；确定性零个/多个修订 → 保持 `CONTRACT_VERSION_UNRESOLVED`，不因重试变成成功。

### 8.4 目标 Pipeline 处理时序

```mermaid
sequenceDiagram
    participant Task as 原任务
    participant Pin as 版本固定
    participant Fact as MySQL 字段事实
    participant Batch as 单表批次
    participant Doris as Doris Stream Load

    Task->>Pin: 第一阶段：固定 snapshotId + parserVersion
    Task->>Pin: 第二阶段：在胜出快照内解析 contractVersionId + bodySha256
    alt 版本不唯一 / 身份不一致 / 哈希不符
        Pin-->>Task: 已有失败码<br/>不提取、不写字段事实
    else 版本已确定
        Task->>Fact: 按 fieldPath 查 observationIdentity
        alt 已有观测
            Fact-->>Task: 返回原观测和原匹配结果
        else 无观测
            Task->>Task: 读取原文 → 提取 → 匹配
            Task->>Fact: 事务 A：保存字段事实<br/>(MAPPED/UNMAPPED/CONFLICT)
            alt 质量拒绝 / 失败 / QUALITY_INDETERMINATE
                Fact-->>Task: 保留事实<br/>不创建批次、不调用正式 Writer
            else UNMAPPED 或 CONFLICT 且质量通过
                Task->>Batch: 另一次事务登记观察批次
                Task->>Batch: INTENT 冻结成员
                Task->>Doris: 持有发送权时只加载观察表
            else MAPPED 且门禁未通过
                Fact-->>Task: 保留 MAPPED<br/>不进入事务 B
            else MAPPED，门禁和质量通过
                Task->>Pin: createOrGet 固定两个规则版本
                Task->>Batch: 事务 B 登记标准化身份 + 标准批次
                Task->>Batch: INTENT 冻结成员
                Task->>Doris: 持有发送权时只加载标准表
            end
        end
    end
```

图说明：

- 事务 A 只保存字段事实；事务 B 才登记标准化身份和标准批次；观察副本批次是另一次登记。三者不并成一个事务。
- 质量未通过时，事务 A 的事实不回滚、不删除；不调用两个正式 Writer。
- 进入 `INTENT` 是发送前冻结：目标表、标签、成员集合、数量、摘要、请求内容冻结；之后不得追加/删除/迁移成员。
- 只有持有发送权的 Worker 能发起 Stream Load；其他 Worker 看到 `INTENT` 不得发送。
- `Partial`/`Unknown` 整批 `UNKNOWN`，冻结标签，不换标签重放，不连坐另一张表。
- 发送权、租约、`INTENT` 核实为 `UNKNOWN` 仍 OPEN。

### 8.5 三条分支

| 分支 | 何时 | 结果 | 后续 |
| --- | --- | --- | --- |
| `MAPPED` | 唯一命中一条允许的映射，且窗口/资格/类型目录通过 | 字段事实 `MAPPED` | 标准化门禁 → 事务 B → 标准批次 → Doris 标准表 |
| `UNMAPPED` | 没有命中映射，或唯一命中 `ALLOWED_AS_UNIDENTIFIED` | 字段事实 `UNMAPPED` | 保留；不标准化、不计算；后续补映射只进入新快照 |
| `CONFLICT` | 恰好命中一条冲突决定 | 字段事实 `CONFLICT`，`proposedType` 为空 | 保留；不标准化、不计算；候选/证据通过 `conflictDecisionId` 读取 |

`UNMAPPED` 和 `CONFLICT` 不是技术故障，不因此自动重试；它们不是任务失败，除非同一字段同时命中多条规则导致快照完整性异常。

## 9. 字段提取、映射、标准化、质量在设计中的位置

| 环节 | 输入 | 输出 | 失败级别 | 是否形成观测 |
| --- | --- | --- | --- | --- |
| 契约版本解析 | 固定快照 + 外部版本/内部版本候选 | 唯一 `contractVersionId` + 哈希 | 任务阻断 | 否 |
| 字段提取 | 原文 + 契约路径清单 | 字段结果（`presence`、`rawText`、`fieldCode`） | 字段级（三种码） | `fieldCode=OK` 才可能形成 |
| 映射匹配 | 字段结果 + 固定快照 + `receivedAt` | `MAPPED`/`UNMAPPED`/`CONFLICT` | 字段级；多重命中为任务级 | 是 |
| 标准化 | `MAPPED` 观测 + 规则/单位/币种门禁 | `NormalizedAmount` | 字段级/任务级 | 观测不改 |
| 质量 | 转换后数据/标准化结果 | `Passed`/`Rejected`/`Failed`/`Indeterminate` | 字段级/任务级（正式规则 OPEN） | 观测不改 |
| 计算 | 标准化结果 + 生效计算规则 | `AmountCalculation` | 未定义 | 不生成正式结果 |

## 10. 代码地图

| 关注点 | 代码 |
| --- | --- |
| 四阶段编排 | `platform-pipeline/src/main/java/com/mtx/rdp/pipeline/SinglePassPipeline.java` |
| 契约快照编排 | `platform-pipeline/src/main/java/com/mtx/rdp/pipeline/ContractMemoryPass.java` |
| DEV_ONLY 夹具执行 | `platform-pipeline/src/main/java/com/mtx/rdp/pipeline/devonly/DevOnlySingleExecution.java` |
| 管道端口 | `platform-core/src/main/java/com/mtx/rdp/core/pipeline/` |
| 契约唯一性 | `platform-core/src/main/java/com/mtx/rdp/core/contract/ContractVersionUniqueness.java` |
| 当前阶段实现 | `platform-connector/.../InMemoryMessageConnector.java`、`platform-transform/.../Utf8StructureTransform.java`、`platform-quality/.../RequiredStructureCheck.java`、`platform-writer/.../InMemoryRecordWriter.java` |
| DEV_ONLY Worker Pipeline 装配 | `app-worker/src/main/java/com/mtx/rdp/worker/exec/WorkerTaskExecutionConfiguration.java` |
| Kafka 单次消费 | `app-worker/src/main/java/com/mtx/rdp/worker/kafka/PipelineMessageHandler.java` |
| 目标设计 | [06-03-03-06](../investigation/round-01/06-03/06-03-03-06%20MTX%20Data%20Platform%20V2%20金额处理%20Pipeline%20集成与端到端处理设计.md)、[P2-01 提案](../development/Stage-C-P2-01-正式标准化结果模型设计提案.md) |

## 11. 当前与目标差异

| 环节 | 当前 | 目标 | 差距 |
| --- | --- | --- | --- |
| 任务驱动 | DEV_ONLY 数据库任务 | 稳定事件身份 + 正式任务模型 | 身份规则/物理模型未定 |
| 上下文 | 内存 `executionId`；快照由调用方传入 | 两阶段持久化上下文 | 表/接口/事务未定 |
| 契约解析 | 只做唯一性计数 | 身份/哈希/提取前校验 | 完整规则未编码 |
| 提取 | 无 | 按契约路径提取 | 未实现 |
| 映射 | 无 | 窗口/冲突/观测 | 未实现 |
| 标准化 | 无 | 门禁 + `NormalizedAmount` | 未实现 |
| 质量 | 最小结构检查 | 正式规则引擎 | 未实现 |
| 写入 | 内存/默认关闭 Doris | 标准表 + 观察表 + 批次 | 未授权 |
| 失败恢复 | 停止/不重试 | 批次核对/人工重放 | 大部分 OPEN |

## 12. 不能写成已实现的事

1. “Pipeline 会提取金额字段”。
2. “Pipeline 会做字段映射”。
3. “Pipeline 会标准化单位/币种”。
4. “Pipeline 会把质量结果落库”。
5. “Pipeline 会自动重试或恢复”。
6. “Pipeline 会提交 Kafka Offset”。
7. “`SUCCEEDED` 表示 Doris 已经正式写入”。
8. “`ContractMemoryPass` 已经执行 ADR-0004 的全部身份/哈希校验”。
