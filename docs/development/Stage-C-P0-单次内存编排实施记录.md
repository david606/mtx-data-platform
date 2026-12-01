# Stage C / P0 单次内存编排实施记录

- 状态：Stage C / P0 内存编排已于 `c299156` 验收完成。验收依据是该提交的代码、测试和 GitHub Actions。不是生产数据链路，不读取 ODS，也不写入 DWD。
- 前提：本轮任务确认只做内存编排，不访问数据库，不提交 Offset，不领取任务。对应 [Stage C 第一轮路线](Stage-C-第一轮架构骨架落地路线与端到端链路规划.md) 第 10 节。该路线不改写正式落地规划第 11 节。
- 基线：实现开始时 HEAD 为 `e764e04`。验收提交是 `c299156`。

## 1. 目标和范围

本轮只验证一条内存函数可以按固定顺序协作：

1. 读取并固定本次契约快照。快照只提供 `snapshotId`、查找家族和候选条目。
2. 用调用方单独传入的报文外部版本，调用现有 `ContractVersionUniqueness.resolve`。不从快照推导报文版本。
3. 唯一匹配后调用 Transform。
4. 调用 Quality。
5. Quality 通过后调用内存 Writer。

没有连接 MySQL、Doris、Kafka，没有提交或重置 Offset，没有任务领取、ODS 原文读取或 DWD 持久化。`ContractVersionUniqueness` 的规则没有改。DEV_ONLY Worker 的启动和执行路径没有改。

## 2. 编排入口和模块职责

| 模块 | 职责 |
| --- | --- |
| `platform-core` | 复用契约唯一性解析。新增一次快照 `ContractSnapshot`、只读一次的 `ContractSnapshotReader`，以及带已解析内部版本的 `ContractTransform` |
| `platform-pipeline` | `ContractMemoryPass` 执行单次编排。POM 仍只依赖 `platform-common` 和 `platform-core` |
| `platform-transform` | `Utf8ContractTransform` 只调用现有 UTF-8 文本转换。它不解析平台字段，也不把内部契约版本写进文本 |
| `platform-quality` | 继续使用 `RequiredStructureCheck`。无法判断由 `QualityResult.Indeterminate` 表示，现有结构检查不会主动产生它 |
| `platform-writer` | 继续使用 `InMemoryRecordWriter`。回执只表示这次内存记录，不是 DWD 或其他真实存储 |
| `app-worker` | 测试装配上述内存实现。没有改 `WorkerApplication` 或 DEV_ONLY 入口 |

模块依赖没有变化。Pipeline 不依赖 Transform、Quality、Writer 的实现，由调用方传入三个阶段。

## 3. 执行顺序

变更前，正式单次编排是 `SinglePassPipeline`：接入、转换、质量、写入，不含契约版本解析。DEV_ONLY 另有 `DevOnlySingleExecution`，它解析契约版本，但不经过 Quality。

```mermaid
sequenceDiagram
    participant Caller as 调用方 [复用]
    participant Pipeline as SinglePassPipeline [复用]
    participant Transform as TransformStage [复用]
    participant Quality as QualityStage [复用]
    participant Writer as WriterStage [复用]
    Caller->>Pipeline: execute(PipelineInput)
    Pipeline->>Transform: transform
    Pipeline->>Quality: check
    Pipeline->>Writer: write
```

变更后，新增一条独立的内存入口。原 `SinglePassPipeline` 和 DEV_ONLY 路径仍可调用。

```mermaid
sequenceDiagram
    participant Caller as 调用方 [新增]
    participant Pass as ContractMemoryPass [新增]
    participant Snapshot as ContractSnapshotReader [新增]
    participant Resolve as ContractVersionUniqueness.resolve [复用]
    participant Transform as ContractTransform [新增]
    participant Quality as QualityStage [复用]
    participant Writer as WriterStage [复用]
    Caller->>Pass: 传入快照读取器和报文外部版本 [修改]
    alt 报文版本是 null 或未提供
        Pass-->>Caller: INPUT_REJECTED，不读取快照 [修改]
    else 报文版本已明确提供
    Pass->>Snapshot: read 一次 [新增]
    Pass->>Resolve: 候选条目来自本次快照，外部版本来自报文 [修改]
    alt 零个或多个匹配
        Resolve-->>Pass: CONTRACT_VERSION_UNRESOLVED
    else 唯一内部契约版本
        Pass->>Transform: 传入快照标识和内部版本
        alt 转换失败
            Transform-->>Pass: TRANSFORM_FAILED
        else 转换成功
            Pass->>Quality: check
            alt 拒绝、失败或无法判断
                Quality-->>Pass: 非成功，不调用 Writer
            else 通过
                Pass->>Writer: 内存写入
            end
        end
    end
    end
```

节点：

| 节点 | 状态 | 模块与职责 |
| --- | --- | --- |
| `ContractSnapshot`、`ContractSnapshotReader`、`ContractTransform` | 修改 | `platform-core`。快照不再携带报文外部版本 |
| `ContractVersionUniqueness.resolve` | 复用 | `platform-core`。零个或多个匹配都是 `CONTRACT_VERSION_UNRESOLVED` |
| `ContractMemoryPass` | 修改 | `platform-pipeline`。只接受明确提供的报文外部版本，再按该版本解析 |
| `Utf8ContractTransform` | 新增 | `platform-transform`。只复用 UTF-8 文本转换 |
| `RequiredStructureCheck`、`InMemoryRecordWriter` | 复用 | Quality 与内存 Writer |
| `SinglePassPipeline` | 修改 | 只在 `0e90f5c` 中处理 `QualityResult.Indeterminate`。`c299156` 没有修改这个文件 |
| `WorkerApplication`、DEV_ONLY 入口 | 复用 | 行为不变 |

对既有链路的影响：原接入编排仍按 Connector、Transform、Quality、Writer 执行。新增的无法判断结果会阻止 Writer。DEV_ONLY、Kafka 消费和 ODS 路径没有改。

## 4. 失败语义

成功使用现有 `PipelineOutcome.SUCCEEDED`。本轮把它作为这条内存链路的成功，不另造 `SUCCESS`。

| 结果 | 含义 | 后续阶段 |
| --- | --- | --- |
| `SUCCEEDED` | 唯一解析、转换、质量通过，内存 Writer 接受 | 已完成这一次调用 |
| `CONTRACT_VERSION_UNRESOLVED` | 快照内零个或多个匹配 | Transform、Quality、Writer 不执行 |
| `TRANSFORM_FAILED` | 转换返回失败或抛出异常 | Quality、Writer 不执行 |
| `QUALITY_FAILED` | 质量检查失败、结果为空或抛出异常 | Writer 不执行 |
| `QUALITY_REJECTED` | 现有结构检查拒绝 | Writer 不执行 |
| `QUALITY_INDETERMINATE` | 质量无法判断 | Writer 不执行，不能当成通过 |
| `WRITER_FAILED` | 内存写入失败或抛出异常 | 整体不是 `SUCCEEDED` |

内部契约版本由调用方显式标记为未提供。`ContractMemoryPass` 只有在报文外部版本已经明确提供时才读取快照。Java `null` 和 `ExternalContractVersion.notProvided()` 都是缺失输入，二者都在 `snapshotReader.read()` 之前返回 `INPUT_REJECTED`。明确提供的版本才与固定快照里的候选条目按家族比较。编排不把“未提供”换成默认版本，也不从候选条目推导报文版本。快照读取抛出的异常保持原异常，不改写成 `CONTRACT_VERSION_UNRESOLVED`。`ContractVersionUniqueness.resolve` 的既有规则没有改：直接构造查询时，“未提供”仍只与同为“未提供”的候选比较；已经提供内部 `contractVersionId` 时仍按该标识定位。编排不选择最新版本，也不在阶段之间更换快照。每次调用只处理一条报文，没有后台线程，也没有自动重试。

`Utf8ContractTransform` 只判断报文是不是可解析的 UTF-8 文本。它不执行四个平台的业务字段映射。`InMemoryRecordWriter` 的回执不是 DWD 持久化。这条内存编排也不是 ODS 到 DWD 的真实处理链路。

实际提交和本记录原先的文件范围并不相同：

| 提交 | 实际变更 |
| --- | --- |
| `0e90f5c` | `PipelineOutcome`、`QualityResult`、`SinglePassPipeline`、`SinglePassPipelineTest`、`docs/README.md` |
| `d4f685a` | `ContractSnapshot`、`ContractSnapshotReader`、`ContractTransform`、`ContractTransformInput`、`ContractMemoryPass`、`ContractMemoryResult`、对应测试、`Utf8ContractTransform` 和本记录 |
| `07cc7c7` | `ContractSnapshot`、`ContractMemoryPass`、`ContractMemoryPassTest`、`ContractMemoryAssemblyTest` 和本记录。报文外部版本改为独立输入 |
| `c299156` | `ContractMemoryPass`、`ContractMemoryPassTest` 和本记录。读取快照前拒绝 `null` 与 `notProvided()` |

`SinglePassPipeline` 的无法判断处理属于 `0e90f5c`，不属于 `c299156`。`c299156` 没有修改 `ContractSnapshot`、`ContractVersionUniqueness`、`SinglePassPipeline` 或 DEV_ONLY。

## 5. 测试覆盖

`ContractMemoryPassTest` 覆盖报文版本与候选版本一致、版本不匹配、零匹配、多匹配、Java `null`、`ExternalContractVersion.notProvided()`、快照读取异常、转换失败、质量失败、质量无法判断、写入失败和快照只读取一次。`notProvidedMessageVersionIsRejectedBeforeSnapshotRead` 确认“未提供”返回 `INPUT_REJECTED`，快照读取次数为 0，三个阶段都不执行，且没有执行标识。版本不匹配和多匹配都返回 `CONTRACT_VERSION_UNRESOLVED`，并且不调用后续阶段。断言包含调用顺序和次数，以及 Writer 收到的报文内容。

`ContractMemoryAssemblyTest` 用 `Utf8ContractTransform`、`RequiredStructureCheck` 和 `InMemoryRecordWriter` 装配一次成功和一次结构拒绝。测试不启动 Spring，也不连接外部系统。

## 6. 尚未实现

- 真实 ODS 原文读取。
- MySQL 或 Doris 上的 DWD 持久化。
- Kafka 消费、Offset 提交和任务领取。
- 四个平台的业务字段映射。
- 快照选择。ADR-0004 仍不决定如何取得快照，本轮只接受调用方已经交给编排的快照。

## 7. 后续阶段进入条件

进入路线中的 P1 之前，仍要单独授权夹具或开发链路的服务器访问。进入 P2 的真实 Doris 写入之前，仍要单独决定写入记录和列类型。当前内存回执不能作为这些授权已经存在的证据。

2026-12-01 已另行完成一次 DEV_ONLY 手动链路验收。那次验收不改变本节的 P0 结论，也不代替写入记录和列类型决定。P2 边界见 [Stage C / P2 正式写入准入清单](Stage-C-P2-正式写入准入清单.md)。

## 8. 最终验收

验收提交是 `c2991568a0b04c80ca6de40d4525e0289f044051`。GitHub Actions 运行 [46595295699](https://github.com/david606/mtx-data-platform/actions/runs/46595295699) 的 Maven verify 已完成，结论是 success。该作业执行 `./mvnw -B clean verify`，`BUILD SUCCESS`。模块合计 418 个测试，失败 0，错误 0，跳过 3。跳过项是既有的 Kafka 实连、DEV_ONLY 原文实连和未打开的 Company Doris Writer 验收。这次验收没有另起本地构建。

| 条件 | 结果 |
| --- | --- |
| 报文外部版本是独立输入 | 通过。`execute` 单独接收 `ExternalContractVersion`，不从快照字段推导 |
| `null` 和 `notProvided()` 在读取快照前阻断 | 通过。二者返回 `INPUT_REJECTED`，读取次数为 0 |
| 固定快照只读取一次 | 通过。唯一匹配后的解析和后续阶段使用同一次快照 |
| 零匹配、唯一匹配、多匹配 | 通过。零个和多个都是 `CONTRACT_VERSION_UNRESOLVED`，恰好一个才继续 |
| 快照读取异常不伪装成解析失败 | 通过。读取异常保持原异常 |
| Transform、Quality、Writer 顺序 | 通过。成功路径依次各执行一次 |
| Quality 未通过时 Writer 不执行 | 通过。失败、拒绝和无法判断都不写入 |
| 对应测试通过 | 通过。见上面的 CI 计数 |
| `./mvnw -B clean verify` 成功 | 通过。见上面的 Actions 运行 |
| 文档与实现一致 | 通过。本记录按 `c299156` 的实际 diff 和 CI 日志归档 |

Stage C / P0 的内存编排因此可以关闭。内存 Writer 仍不是 DWD 持久化。本阶段没有接入 MySQL、Doris、Kafka，也没有正式任务执行。
