# Stage C / P2-01 正式标准化结果模型设计提案

- 日期：2026-12-01。
- 状态：Accepted（仅逻辑模型）。接受日期：2026-12-01。接受依据：[R4 最终架构确认评审报告](Stage-C-P2-01-R4-最终架构确认评审报告.md) 的 PASS 结论；接受范围为 R4 第 5 节所列本提案第 19 节的十项逻辑模型内容。接受不代表物理模型、DDL、正式 Writer、MySQL/Doris 写入、Company 连接或完整 P2 阶段通过；[P2 准入清单](Stage-C-P2-正式写入准入清单.md) 除第 1 项外的其余项保持原有状态，P2-02 尚未启动。
- 本版依据 [R2 架构审查](Stage-C-P2-01-R2-正式标准化结果模型架构审查报告.md)、[R2.1 身份登记审查](Stage-C-P2-01-R2.1-身份登记与多规则版本一致性专项审查.md) 和 [R2.2 批次与观察事实审查](Stage-C-P2-01-R2.2-批次边界与观察事实存储闭合审查.md) 修订。修订差异见 [R3 修订记录](Stage-C-P2-01-R3-正式标准化结果模型提案修订记录.md)。事务边界、批次冻结、质量准入和规则版本逻辑状态见 [R3.1 一致性修订记录](Stage-C-P2-01-R3.1-正式标准化结果模型一致性修订记录.md)。R3.1 的修订已并入本提案，并随 R4 第 5 节的十项逻辑模型一并接受。
- 第 19 节十项之外，「本提案建议」不是已接受决策。物理表、隔离级别和恢复核对仍待确定。相关 E2E 没有执行。
- 本轮没有修改 Java、SQL、ADR、Pipeline、Writer 或 ODS 契约，没有连接 Company，也没有执行 DDL。

变更前没有正式标准化结果链路。P0 停在内存，ODS 只保存原文和索引，DEV_ONLY 只写测试表。

```mermaid
sequenceDiagram
    participant Caller as 调用方 [外部]
    participant Memory as 内存编排 [复用]
    participant Ods as ODS 原文与索引 [复用]
    participant Dev as DevOnlyChainMain [复用]
    participant Formal as 正式标准化结果 [规划中]
    Caller->>Memory: 不落库的一次编排
    Caller->>Ods: 原文进 MySQL，索引进 Doris
    Caller->>Dev: 手动 DEV_ONLY 测试链路
    Note over Formal: 尚不存在
```

变更后仍不实现写入。下图只描述本提案建议的职责，节点都还是规划。

```mermaid
sequenceDiagram
    participant Task as 任务 [规划中]
    participant Fact as MySQL 字段观察事实 [规划中]
    participant StdBatch as 标准批次 [规划中]
    participant ObsBatch as 观察批次 [规划中]
    participant DorisStd as Doris 标准表 [规划中]
    participant DorisObs as Doris 观察表 [规划中]
    Task->>Fact: 事务 A。门禁和质量之前保存事实
    alt 质量拒绝、失败或 QUALITY_INDETERMINATE
        Fact-->>Task: 保留事实，不建 Doris 批次
    else UNMAPPED 或 CONFLICT，且质量通过
        Task->>ObsBatch: 单独登记观察副本批次
        Task->>DorisObs: 进入 INTENT 并取得发送权后，一个请求只加载观察表
    else MAPPED 且标准化门禁未通过
        Fact-->>Task: 保留 MAPPED，不改成 UNMAPPED
    else MAPPED，门禁与质量通过，规则版本状态已经固定
        Task->>StdBatch: 事务 B 登记标准批次
        Task->>DorisStd: 进入 INTENT 并取得发送权后，另一个请求只加载标准表
    end
```

| 节点 | 状态 | 模块归属 | 职责 |
| --- | --- | --- | --- |
| 调用方 | [外部] | 仓库外 | 提供已经保存的原文引用和报文外部版本 |
| 内存编排 | [复用] | `platform-pipeline` | 已落地的不落库顺序，不变成正式写入 |
| ODS 原文与索引 | [复用] | `platform-core`、`platform-writer` | 全文在 MySQL，索引不含正文 |
| `DevOnlyChainMain` | [复用] | `app-worker` | 测试入口，不升格 |
| 任务 | [规划中] | 类型放 `platform-core`，装配留在 Worker | 固定快照、契约和本任务的规则版本 |
| MySQL 字段观察事实 | [规划中] [新增] | 类型放 `platform-core`。仓库落点未选定，不新增模块 | 三种执行状态的字段事实权威 |
| 标准批次、观察批次 | [规划中] [新增] | 同上 | 各对应一次单表 Stream Load |
| Doris 标准表 | [规划中] | `platform-writer` 将来实现 | 只放已经形成的标准值 |
| Doris 观察表 | [规划中] | `platform-writer` 将来实现 | 只放 `UNMAPPED` 与 `CONFLICT` 的查询副本 |

对既有链路没有代码影响。ODS、DEV_ONLY、内存编排和当前 Writer 保持原样。

## 1. 设计目标与非目标

目标：

1. 定义一条正式标准化结果是什么，以及它和字段观察如何区分。
2. 让观察身份排他、标准化身份幂等、新规则版本产生新结果这三件事同时成立。
3. 让 `MAPPED` 在标准化失败后仍能追溯字段字面量。
4. 让一次实际加载只写一张 Doris 表，并且结果未知时不能换标签再写。

非目标：

- 不接受本提案，不编写 Java、SQL 或 DDL。
- 不选定隔离级别、索引类型、库名、表名、列类型、分区、分桶或副本。
- 不修改 ODS 摄取身份、原文正文位置和 Doris 索引不含正文的契约。
- 不把 `parserVersion`、两个规则版本并进 `contractVersionId`，不编造版本号。
- 不新增金额执行状态或错误码。执行状态仍只有 `MAPPED`、`UNMAPPED`、`CONFLICT`。
- 不设计 `UNKNOWN` 的核对程序、Worker 租约，也不授权明确失败后的同标签重试。
- 不统一快照选择措辞，不统一 `RETIRED` 窗口语义。
- 不把未执行的 E2E-080、E2E-081 写成已经通过。

## 2. 设计依据和既有决策

| 来源 | 本提案遵守的内容 | 本提案不决定的内容 |
| --- | --- | --- |
| [ADR-0002](../decisions/0002-v2-module-architecture.md) | 十个模块。Core 不依赖基础设施。Pipeline 不依赖 Writer 实现。Worker 装配 | 正式仓库类放在 `platform-writer` 还是应用包，留到实现设计 |
| [ADR-0003](../decisions/0003-unmapped-conflict-observation.md) | `UNMAPPED` 与 `CONFLICT` 保留且不改写成另一种执行结果。运行时不挑选冲突类型。`CONFLICT` 不生成 `NormalizedAmount` | 表结构。不把新快照规则与 ADR-0004 收成一句 |
| [ADR-0004](../decisions/0004-external-contract-version-resolution.md) | 已固定快照内、提取前解析契约版本。零个或多个修订是 `CONTRACT_VERSION_UNRESOLVED`，不产生字段结果，不降级为 `UNMAPPED`。观察身份是四段。原任务重试不换已保存的快照和契约版本 | 第一份快照的措辞，以及校验失败能否跳过快照 |
| [ADR-0005](../decisions/0005-mysql-doris-storage-baseline.md) | Doris 不承担任务终态、配置发布、审计权威或原始报文全文 | 驱动、字符集和物理表 |
| 06-03-03-04、Pipeline 第 8 节 | `normalizationIdentity` 比观察身份多两个规则版本。新版本新建结果。相同身份且内容相同才是 `ALREADY_EXISTS`。内容不同不覆盖、不产生第二条，不新增错误码 | 版本如何注册、发布和停用 |
| 06-03-03-02 | 三种执行状态都形成观察。同一观察身份不插第二条、不覆盖已写下的字面量和 `mappingStatus` | 字节编码、哈希和物理唯一约束 |
| ODS 第一阶段 | 全文在 MySQL，Doris 索引不含正文 | 不表示标准结果已经存在 |
| 结构化 Writer | 一次 HTTP Stream Load 的路径只含一个库和一个表，一个请求一个标签。`Partial` 和 `Unknown` 禁止换标签 | 该语义不是已经批准的正式恢复协议 |

`NO_CONVERT` 是处理模式，不是版本号。它只表示 `conversionRuleVersion` 不适用，不是未分配，也不是版本标识。`normalizationRuleVersion` 只有已分配和未分配，没有不适用。`conversionRuleVersion` 有已分配、未分配和不适用。这些逻辑状态都参与标准化身份。物理编码待确定。

金额类型编码 `06-03-02-01` 仍是未经评审的草稿。当前没有已发布的生产映射，代码里没有金额标准化。`trade-flow` 不是 V2 能力。

## 3. 完整概念模型

四类记录不能合成一个实体。

| 记录 | 身份 | 权威存放 | 不是 |
| --- | --- | --- | --- |
| 完整原始报文 | 现有 `ingestionId` | ODS MySQL | 字段观察，也不是标准值 |
| 字段观察事实 | `observationIdentity` | MySQL | 全文。Doris 观察行不是它的唯一副本 |
| 标准化结果 | `normalizationIdentity` | 逻辑权威在 MySQL 标准化登记；已加载的值在 Doris 标准表 | `UNMAPPED` 或 `CONFLICT` |
| 查询用观察副本 | 同一条 `observationIdentity` | Doris 观察表，仅 `UNMAPPED` 与 `CONFLICT`，且对应批次为 `WRITTEN` | `MAPPED`，也不是全文 |

```mermaid
erDiagram
    EXECUTION ||--o{ FIELD_FACT : "一个任务形成零条或多条字段事实"
    EXECUTION ||--o{ VERSION_PIN : "按 versionFixKey 固定本任务版本"
    FIELD_FACT }o--o| RAW_LINK : "可选的当前 ods-raw 指针"
    RAW_LINK }o--|| ODS_BODY : "指向现有全文，不复制"
    FIELD_FACT ||--o{ NORMALIZATION_REG : "仅 MAPPED，可有多档规则版本"
    FIELD_FACT ||--o| OBS_MEMBER : "仅 UNMAPPED 或 CONFLICT"
    NORMALIZATION_REG ||--o| STD_MEMBER : "一条标准身份至多一个标准批次"
    OBS_BATCH ||--|{ OBS_MEMBER : "一个观察标签只含观察成员"
    STD_BATCH ||--|{ STD_MEMBER : "一个标准标签只含标准成员"
    FIELD_FACT ||--o| DORIS_OBS : "该观察批次 WRITTEN 后的查询副本"
    NORMALIZATION_REG ||--o| DORIS_STD : "该标准批次 WRITTEN 后的一个逻辑标准值"
```

| 实体 | 职责 | 业务身份 | 唯一性边界 | 存放 |
| --- | --- | --- | --- | --- |
| 执行固定记录 | 任务、快照、契约、解析器、质量、任务终态 | `taskId` | 一个逻辑任务一条执行权威 | MySQL |
| 版本固定记录 | 本任务选定的两个规则版本 | `versionFixKey` | 一个任务、一条观察、标准化阶段一条。版本写下后不改 | MySQL |
| 原文关联 | `rawPayloadRef` 到当前 `ods-raw:` 和正文摘要 | `rawPayloadRef` | 一个原文指针一条当前关联。结构待确认 | MySQL |
| ODS 正文 | 完整原文 | 现有 `ingestionId` | 沿用 ODS，本提案不改 | MySQL |
| 字段观察事实 | 字面量、`presence`、执行状态、映射或冲突引用、摘要。兼任观察身份登记 | `observationIdentity` | 一个观察身份一条。状态和字段内容写下后不改 | MySQL |
| 标准化登记 | 一档规则版本的内容摘要。处置跟随其标准批次 | `normalizationIdentity` | 一个标准化身份一条。同一 `MAPPED` 观察下可以有多条 | MySQL |
| 观察批次 | 一次观察表加载的标签、整批摘要、处置 | 该次标签 | 一个标签一条。成员都是 `UNMAPPED` 或 `CONFLICT` | MySQL |
| 标准批次 | 一次标准表加载的标签、整批摘要、处置 | 该次标签 | 一个标签一条。成员都是标准化身份 | MySQL |
| Doris 观察副本 | 查询用的未映射或冲突 | `observationIdentity` | 逻辑一条。不是事实权威 | Doris |
| Doris 标准值 | 一个已经形成的标准值 | `normalizationIdentity` | 逻辑一条。Duplicate Key 不保证物理一行 | Doris |

`OBS_BATCH` 与 `STD_BATCH` 是同一类批次的两个目标，不是父子批次。物理上可以是一张批次表加目标种类，也可以分成两张表。种类必须进入约束，使一个标签不能同时拥有两类成员。表的个数留到实现设计。

任务终态在执行记录上。批次处置只描述这一次加载，不是新的金额执行状态。

## 4. observationIdentity 与 normalizationIdentity

```text
observationIdentity =
    rawPayloadRef
  + snapshotId
  + contractVersionId
  + fieldPath

normalizationIdentity =
    observationIdentity
  + normalizationRuleVersion 的逻辑状态及已分配时的标识
  + conversionRuleVersion 的逻辑状态及已分配时的标识

versionFixKey =
    observationIdentity
  + taskId
  + 阶段标记「标准化」
```

| 身份或标识 | 进入标准化身份 | 职责 |
| --- | --- | --- |
| `observationIdentity` | 作为前缀进入 | 一条字段观察事实。不同 `fieldPath` 不碰撞。空路径清单不产生事实 |
| `normalizationRuleVersion` | 进入 | 状态是已分配或未分配。未分配是明确的逻辑状态，不是省略，也不是不适用 |
| `conversionRuleVersion` | 进入 | 状态是已分配、未分配或不适用。`NO_CONVERT` 表示不适用，不表示未分配 |
| `parserVersion` | 不进入 | 第一阶段固定，重试复用。变更不覆盖已形成的事实和标准结果 |
| `taskId` | 不进入 | 关联逻辑任务和重放。进入 `versionFixKey`，不进入对外结果身份 |
| `taskAttemptId` | 不进入 | 一次尝试。重试可以更换 |
| `executionId`、`processingId` | 不进入 | 审计号。`processingId` 的算法仍未设计 |
| `versionFixKey` | 不是结果身份 | 只查找本任务已经固定的规则版本 |

关系：

- 一条观察身份对应一条字段事实。
- 事实为 `MAPPED` 时，可以对应零条或多条标准化身份。零条表示门禁未过、质量未过或尚未写出。
- 另一个任务使用自己的 `versionFixKey` 固定另一套规则版本时，形成新的标准化身份。旧事实、旧版本记录和旧标准结果不改。
- `UNMAPPED` 与 `CONFLICT` 的事实不产生标准化身份。
- 同一标准化身份、内容摘要相同：返回已有结果，不第二次加载。
- 同一标准化身份、内容摘要不同：停止。不覆盖，不产生第二条有效结果，不新增错误码。沿用 Pipeline 已有的完整性异常。
- `normalizationRuleVersion` 只有已分配和未分配。不能把它写成不适用。
- `conversionRuleVersion` 有已分配、未分配和不适用。`NO_CONVERT` 只表示不适用。
- 已分配才带版本标识。未分配和不适用都没有版本标识，但不是同一状态。未分配仍然占身份中的一个状态。
- 身份计算必须带上每个字段自己的状态。不能只在有标识时才把该字段算进身份。
- 不使用普通字符串 `UNASSIGNED` 表示未分配，也不使用空字符串。不得让物理 NULL 或默认值把不同逻辑状态收成同一个身份。SQL NULL、枚举、辅助状态列和唯一索引留到实现设计。

`contractVersionId` 只确定已封存契约身份、正文哈希和金额路径清单。它不能确定解析器版本、两个规则版本、质量规则或计算规则。

原任务重试不更换 `snapshotId`、已保存的 `contractVersionId` 和已固定的规则版本，因此观察身份和已经写出的标准化身份保持不变。显式重放是新的 `taskId`。它若固定另一份快照，`snapshotId` 不同，形成新的观察身份。重放由谁选定快照，仍是第 18 节的 OPEN，本提案不挑选。

## 5. MySQL 字段观察事实

`persistObservation` 的正式落点是这条 MySQL 记录。本提案不修改 Pipeline 文档。Doris 观察表不是这个保存动作的同步副作用。

一条事实至少包含：

| 内容 | 要求 |
| --- | --- |
| `observationIdentity` | 四段。具体路径才是身份，声明路径本身不是 |
| 提取字面量 | 按 06-03-03-01 保留。不改成 0，不截断 |
| `presence` | 七种形态之一。字段码不替代它 |
| 执行状态 | 只能是 `MAPPED`、`UNMAPPED` 或 `CONFLICT` |
| 映射或冲突引用 | `MAPPED` 引用命中的映射版本。`CONFLICT` 引用唯一命中的冲突决定，`proposedType` 为空。`UNMAPPED` 两者为空 |
| 内容摘要 | 用来判断后到的提取是否与已保存事实相同。摘要不能还原字面量 |
| 追溯元数据 | 首次形成该事实的 `taskId`，以及不进入身份的审计时间。不保存全文 |

三种状态都在事务 A 保存事实。保存不要求标准化门禁通过，也不要求质量检查通过：

- `MAPPED` 在标准化门禁和质量准入之前已经在 MySQL。
- 门禁失败不进入事务 B，不产生 Doris 标准行，也不把 `MAPPED` 改成 `UNMAPPED`。
- 质量结果为拒绝、失败或 `QUALITY_INDETERMINATE` 时，不调用正式标准 Writer，也不调用正式观察 Writer，不创建 Doris 写入批次。已经保存的事实不回滚、不删除。执行状态保持原值。
- `MAPPED` 不进入 Doris 观察表。
- `UNMAPPED` 与 `CONFLICT` 只有在质量通过之后，才可以另建观察副本批次。Doris 行只是查询副本。字段事实的权威是 MySQL。

版本不能唯一确定、家族或哈希不一致、路径清单为空、`TYPE_MISMATCH`、`PATH_NOT_UNIQUE` 和 `RAW_TEXT_UNRETAINABLE` 都不形成这条事实。

Doris 中还没有副本，或者观察批次仍是 `INTENT` 或 `UNKNOWN` 时，不能据此认为观察不存在。

## 6. MySQL 登记和并发约束

观察身份登记就是字段事实。它是同一观察身份的并发协调点：执行状态排他和「是否已有事实」都看这一行。标准化登记只协调一档规则版本的内容摘要。批次登记只协调一次单表加载。

逻辑唯一性：

| 键 | 保证 |
| --- | --- |
| 观察身份 | 一条事实。后到者读取胜出者。状态或摘要不同则停止，不覆盖 |
| 标准化身份 | 一条登记。摘要相同不第二次加载。摘要不同停止 |
| 标签 | 全局一个批次。标准表和观察表不共用标签字符串 |
| 标准化身份的批次成员 | 至多一个标准批次 |
| `UNMAPPED` 或 `CONFLICT` 的批次成员 | 至多一个观察批次 |
| `versionFixKey` | 本任务只留一套规则版本。竞争失败者改用胜出记录，不用内存中的落选版本 |

不使用 JVM 锁代替上述插入。Doris Duplicate Key 不参与这些约束。

事务 A 和事务 B 是两次可区分的 MySQL 本地事务。观察副本批次也不并进这两次事务。没有跨 MySQL 与 Doris 的分布式事务。同一次事务里的物理表、索引和隔离级别仍留给实现设计。

事务 A 只登记字段观察事实。它适用于契约版本已经唯一解析、字段已经提取并形成观察的场景：

1. 按 `observationIdentity` 插入或读取字段事实。
2. 保存原始字面量和本节所需的观察元数据。
3. 保存 `MAPPED`、`UNMAPPED` 或 `CONFLICT`。同一观察身份的内容或状态不同则停止，不覆盖。
4. 不要求标准化门禁通过，也不要求质量检查通过。
5. 不创建标准化登记，也不创建标准结果批次。

事务 B 只在下列条件已经同时成立时进入：事实状态是 `MAPPED`，标准化门禁通过，质量检查通过，`normalizationRuleVersion` 已经固定为已分配或未分配，`conversionRuleVersion` 的适用性和固定结果也已经明确，其状态是已分配、未分配或不适用。事务 B 负责：

1. 登记 `normalizationIdentity`，并核对该身份是否已有登记以及内容摘要是否相同。
2. 摘要相同则不再建一条有效登记。摘要不同则停止。
3. 把该身份登记进一个尚未进入 `INTENT` 的标准批次，或新建这样的批次及其成员。
4. 不发送 Stream Load。进入 `INTENT` 才是发送前的冻结，见第 9 节。

`UNMAPPED` 与 `CONFLICT` 停在事务 A。它们不创建标准化身份，也不进入标准批次。质量通过之后，如果要写 Doris 观察副本，另用一次 MySQL 本地事务登记观察批次和成员。这次登记不是事务 A，也不是事务 B。质量未通过则连这次登记也不做。

Stream Load 返回之后，另一次 MySQL 本地事务只更新该批次的处置，并让成员处置与批次相同。这次回写不重新打开已经冻结的成员集合。

隔离级别、索引类型和锁的实现不在本提案确定。逻辑键明确，不等于这些物理机制已经选定，也不等于并发测试已经通过。

## 7. Doris 标准化结果模型

只在事务 B 成功登记之后才可能形成一行逻辑标准值。进入事务 B 的条件是：契约版本已经唯一确定，字段事实是 `MAPPED`，06-03-03-04 的标准化门禁通过，质量检查通过，并且 `versionFixKey` 上两个规则版本的逻辑状态都已固定。使用已固定的状态和标识组成 `normalizationIdentity`，不用调用方内存中落选的版本。标准化身份登记没有成功时，不建标准批次。

一行是一个标准值，不是一条执行，也不是整份报文。

| 内容 | 要求 |
| --- | --- |
| `normalizationIdentity` | 业务身份。不只用观察身份四段 |
| 标准字段编码和标准值 | 编码来自该快照已封存映射。编码目录仍是草稿，本提案不转正 |
| 单位和精度 | 只记录契约和门禁已经确认的值。识别失败不补成元、分或人民币，不预设小数位 |
| 字段路径和原始字面量 | 成功路径上的溯源。不保存全文。MySQL 事实仍是门禁失败时的权威 |
| `taskId` 与尝试号 | 审计。不进入身份 |
| 处理时间 | 审计。UTC |

`UNMAPPED` 和 `CONFLICT` 不进入这张表，也不写空标准值。Duplicate Key 若采用标准化身份，只用于组织数据，不阻止同一身份的第二份物理行。阻止覆盖的是第 6 节的 MySQL 登记。

分区列、分桶数、副本数、库名、表名和列类型保持 OPEN。

## 8. Doris UNMAPPED 与 CONFLICT 观察模型

这张表只接收字段事实已经是 `UNMAPPED` 或 `CONFLICT`、并且质量检查已经通过的查询副本。质量未通过时不建观察批次。MySQL 事实不因此删除。

| 内容 | 要求 |
| --- | --- |
| `observationIdentity` | 与 MySQL 事实相同 |
| 执行状态 | 只能是这两种。不能写入 `MAPPED` |
| `proposedType` | `CONFLICT` 时为空 |
| 字面量、`presence`、冲突决定引用 | 与 MySQL 事实一致。冲突决定正文放在哪里仍 OPEN |
| 来源批次标签 | 审计。副本只有在该观察批次为 `WRITTEN` 时才算已经加载 |

同一观察身份不能既有这张表的副本，又有任何标准化身份。DWD 只从已经 `WRITTEN` 的标准批次投影，不把这张表加进标准值汇总。

查询看不到 Doris 行时，先看 MySQL 事实和批次处置。缺失不等于没有观察。

## 9. 按目标表独立的批次模型

采用 R2.2 的批次方案 A。

| 规则 | 内容 |
| --- | --- |
| 标准结果 | 独立批次，目标只是标准表 |
| 字段观察副本 | 独立批次，目标只是观察表 |
| 一个批次 | 一个目标表、一个标签、一个整批摘要、一个处置 |
| 父批次 | 不引入。同一次任务的两次加载由执行记录关联 |
| 标准化身份 | 只能属于一个标准批次 |
| `UNMAPPED` 或 `CONFLICT` | 只能属于一个观察批次 |
| 混合成员 | 不允许。一个实际批次不能同时含标准化身份和观察身份 |
| 标签 | 两类目标使用不同的标签字符串。不依赖尚未核验的 Doris 标签隔离范围 |

同一 `MAPPED` 观察下的多个规则版本可以进入同一个标准批次，因为目标表相同。它们也可以分批，但每条标准化身份仍然至多一个批次。加入已有批次只允许发生在该批次进入 `INTENT` 之前。

处置只用加载处置 `INTENT`、`WRITTEN`、`FAILED`、`UNKNOWN`。它们不是金额执行状态，也不新增错误码。进入 `INTENT` 之前，批次记录已经有目标表和标签，但还没有冻结。本提案不为这个阶段再起一个处置名。成员不保存另一套可以独立推进的处置。

进入 `INTENT` 之前：

- 允许登记成员。成员登记必须幂等，同一身份不能进入两个批次。
- 目标表和对应标签已经明确。
- 整批摘要和成员数量必须能由当时已经登记的成员确定，不能另存一套对不上的数字。

进入 `INTENT` 是发送前的冻结边界。进入之后同时冻结目标表、Stream Load 标签、成员集合、成员数量、整批摘要，以及本次发送使用的请求内容。此后不允许追加、删除或迁移成员。

只有取得该批次发送权的 Worker 可以发起 Stream Load。其他 Worker 读到 `INTENT` 时不得再次发送，也不得改成员。跨进程的唯一发送权不能只靠 JVM 内存锁。Worker 超时或进程退出，不能据此认定 Doris 没有写入。

租约、发送权如何持久化、宕机后的接管，以及 `INTENT` 如何核实为 `UNKNOWN`，继续 OPEN。本提案不设计自动接管，也不授权未知结果自动重放。

批次记录物理上是一张表加目标种类，还是两张表，留到实现设计。无论哪种，目标种类都必须使两类成员不能挂到同一个标签。

不采用的批次方案 B 是再加一个业务父批次。父批次不是 Stream Load。任一子加载未知时，父处置没有本地事务可以同时代表另一张已经成功的表。现有执行记录已经足够关联同一次任务。

先前被拒绝的 Doris 单表和 Doris 执行主表仍然不采用。单表会把阻断和标准值混在一行。执行主表会把任务终态放进 Doris，与 ADR-0005 冲突。

## 10. 批次成员关系与唯一性约束

| 关系 | 约束 |
| --- | --- |
| 一个观察身份 | 一条 MySQL 事实 |
| 一个 `MAPPED` 事实 | 零条或多条标准化登记 |
| 一个 `UNMAPPED` 或 `CONFLICT` 事实 | 零条标准化登记，至多一个观察批次成员 |
| 一个标准化身份 | 至多一个标准批次成员 |
| 一个标准批次 | 一到多条标准化成员，零条观察成员 |
| 一个观察批次 | 一到多条观察成员，零条标准化成员 |
| 一个成员 | 只指向一级身份，只属于一个标签 |
| 成员处置 | 与所属批次相同。不允许同一批次里一部分 `WRITTEN`、一部分 `UNKNOWN` |

事务 B 或观察副本批次登记可以在进入 `INTENT` 之前写入成员。成员登记幂等。进入 `INTENT` 的提交冻结当时的成员集合、数量和整批摘要。此后不得补成员，也不得先发送再补登记。

## 11. ODS 原文关联

| 层级 | 标识 | 本提案 |
| --- | --- | --- |
| 完整原文 | `ingestionId`，引用形如 `ods-raw:` 加该标识 | 继续由现有 ODS MySQL 保存全文。不复制到字段事实、标准行或观察副本 |
| 字段观察 | `rawPayloadRef`，UUIDv4 | 进入观察身份，因而也进入标准化身份 |
| 两者的对应 | 单独的关联记录 | 保存当前 `ods-raw:` 和正文摘要。存储位置迁移时只改这条记录，不改已经写下的结果身份 |

关联记录的列、历史指针和失效规则仍待架构师确认。没有这条记录时，字段事实仍能按 `rawPayloadRef` 互相引用，但不能解析到现有 ODS 正文。正文读不到时沿用已有的 `PAYLOAD_REF_INVALID`，不生成新观察。

本提案不修改 ODS 的摄取身份算法、正文位置和索引不含正文的规则。删除、归档和保留期限仍未决。ODS 索引只证明引用和摘要，不代替正文。

## 12. Stream Load 请求边界

现有 Writer 的请求路径是一个库、一张表、一个标签。正式加载沿用这个边界，不沿用它的测试表和测试 JSON。

| 边界 | 要求 |
| --- | --- |
| 一个请求 | 只含一个目标表的行。请求内容与进入 `INTENT` 时冻结的成员、数量和摘要一致 |
| 发送权 | 只有该批次已经进入 `INTENT`，且调用方持有发送权时才发送。无发送权的 Worker 不发送 |
| 一个标签 | 只绑定一个整批摘要。后到的不同摘要停止，不改标签 |
| 标准值和观察副本 | 分成两次请求、两个标签 |
| 一批的业务范围 | 成员必须属于该目标。本提案不额外要求同一批只有一个快照；身份本身已经带有快照和契约版本 |
| 行数上限 | 现有实现一批最多 10000 行。正式上限仍是配置项，本提案不另写死一个数 |
| 返回 | 保持现有 `WriteResult` 的接受或失败。`Partial` 与 `Unknown` 继续落成失败回执，不新增端口状态 |
| 成功 | 过滤行数为 0，且加载行数等于提交行数，批次才改为 `WRITTEN` |
| 部分成功或未知 | 整批改为 `UNKNOWN` |
| 传输 | 可以复用 JDK HTTP，只跟随一次允许名单内的重定向。正式库、账号和 BE 名单不从 DEV_ONLY 继承 |

`platform-pipeline` 继续只依赖 `platform-common` 和 `platform-core`。正式写入由 Worker 装配。`platform-core` 不加入 Spring、JDBC、Kafka 或 Doris 客户端。

## 13. Pipeline 完整时序

下面是一条字段从版本解析到单表加载的建议顺序。它是规划，不是已接受流程，也不是一个长事务。

```mermaid
sequenceDiagram
    participant Task as 原任务 [规划中]
    participant Pin as 执行与版本固定 [规划中]
    participant Fact as MySQL 字段事实 [规划中]
    participant Batch as 按表批次 [规划中]
    participant Doris as 单表 Stream Load [外部]
    Task->>Pin: 沿用已固定快照，并在该快照内解析契约版本
    alt 版本不唯一或提取失败
        Pin-->>Task: 已有失败码，不写字段事实
    else 形成 MAPPED、UNMAPPED 或 CONFLICT
        Task->>Fact: 事务 A。不建标准化登记，不建标准批次
        alt 质量拒绝、失败或 QUALITY_INDETERMINATE
            Fact-->>Task: 保留事实，不调用两个正式 Writer
        else UNMAPPED 或 CONFLICT，且质量通过
            Task->>Batch: 另一次事务登记观察批次
            Task->>Batch: 进入 INTENT 后冻结成员
            Task->>Doris: 持有发送权时只加载观察表
        else MAPPED 且门禁未通过
            Fact-->>Task: 保留 MAPPED，不进入事务 B
        else MAPPED，门禁与质量通过
            Task->>Pin: 按 versionFixKey 固定两个规则版本的逻辑状态
            Task->>Batch: 事务 B 登记标准化身份和标准成员
            Task->>Batch: 进入 INTENT 后冻结成员
            Task->>Doris: 持有发送权时只加载标准表
        end
    end
```

质量阶段沿用 P0。拒绝、失败和 `QUALITY_INDETERMINATE` 都不是通过，都不调用正式标准 Writer 或正式观察 Writer。门禁失败不补规则版本号，也不把 `MAPPED` 改成 `UNMAPPED`。事务 A 不因质量或门禁失败而回滚。

## 14. Worker 并发执行时序

多个 Worker 不靠 JVM 锁。胜出由第 6 节的逻辑唯一插入决定。

```mermaid
sequenceDiagram
    participant W1 as 持有发送权的 Worker [规划中]
    participant W2 as 其他 Worker [规划中]
    participant Mysql as MySQL 登记 [规划中]
    participant Doris as 单表 Stream Load [外部]
    W1->>Mysql: 事务 A 登记字段事实
    W2->>Mysql: 登记同一观察身份
    alt 摘要或执行状态不同
        Mysql-->>W2: 停止，不覆盖
    else 标准化身份已 WRITTEN 且摘要相同
        Mysql-->>W2: 返回原结果，不发送
    else 批次已进入 INTENT
        Mysql-->>W2: 不发送，不改成员，不分配新标签
    else 另一档规则版本且标准批次尚未 INTENT
        W2->>Mysql: 事务 B 登记新的标准化身份和成员
    end
    W1->>Doris: 仅当该批次已 INTENT 且本 Worker 持有发送权时发送
```

同一任务的两个 Worker 竞争同一条 `versionFixKey`。另一个任务不覆盖这条记录，可以形成另一条标准化身份。

## 15. UNKNOWN 与恢复边界

| 场景 | 本提案已经写明的停止边界 | 仍 OPEN |
| --- | --- | --- |
| 标准批次 `UNKNOWN` | 冻结该标签和它的全部标准化成员。不迁到新标签 | 谁核对 Doris，核对后允许什么 |
| 观察批次 `UNKNOWN` | 冻结该观察标签和它的成员。不因此补写标准值 | 同上 |
| `Partial` | 整批 `UNKNOWN`。不把看见的行单独记为 `WRITTEN` | 同上 |
| Doris 已成功，MySQL 尚未提交处置 | 不发第二次请求，不分配新标签。MySQL 不能把这次当成已经证明的 `WRITTEN` | 同上 |
| 加载过程中宕机且没有可分类响应 | 按现有 Writer 语义属于未知，留在原标签。不自动接管 | 发送权如何持久化，以及 `INTENT` 如何核实为 `UNKNOWN`。本提案不设计租约或自动接管 |
| Worker 超时或进程退出 | 不能据此认定 Doris 没有写入。不换标签，不自动重放 | 同上 |
| 第二方看见 `INTENT` | 不加载，不改成员，不把 `INTENT` 改成 `UNKNOWN` | 不能区分仍在执行和已经宕机 |
| 响应明确失败，且属于现有 Writer 的未发出、连接未建立，或失败且加载行数为 0 | 不分配新标签 | 正式结果是否允许同标签、同摘要再试。未批准前不是自动恢复 |
| 另一张目标表 | 不受本批次处置连坐 | 无 |

成员跟随批次。禁止逐成员自动恢复，禁止用新标签绕过 `UNKNOWN`。

## 16. 幂等、冲突和重复处理

| 场景 | 结果 |
| --- | --- |
| 同一观察身份，摘要和执行状态相同 | 返回已有事实。不插第二条 |
| 同一观察身份，摘要或执行状态不同 | 保留先写下的事实。停止，不覆盖 |
| 同一标准化身份，摘要相同，批次已是 `WRITTEN` | 返回已有标准值。不加入新批次 |
| 同一标准化身份，摘要不同 | 停止。不产生第二条有效结果 |
| `MAPPED` 已有一档结果，新的规则版本形成另一档身份 | 允许。旧结果不改 |
| `UNMAPPED` 或 `CONFLICT` 之后再写标准化身份 | 拒绝 |
| 标准身份进入观察批次，或观察身份进入标准批次 | 拒绝 |
| 已 `WRITTEN` 的身份再次提交 | 不进入新标签 |
| 质量拒绝、失败或 `QUALITY_INDETERMINATE` | 保留 MySQL 事实。不建标准批次，也不建观察批次 |
| 批次尚未进入 `INTENT` | 按幂等约束登记成员。目标表和标签已经确定 |
| 批次已经进入 `INTENT` | 不追加、不删除、不迁移成员。没有发送权者不发送 |
| 重试原任务 | 沿用 `taskId`、快照、契约版本和 `versionFixKey` |
| 显式重放 | 新 `taskId`。是否使用另一份快照见第 18 节，本提案不代选 |

Doris 里同一键出现多份物理行，不能反过来把后一份当成有效结果。有效结果以 MySQL 登记里写下的摘要为准。

## 17. 数据保留、追溯和审计

| 要求 | 内容 | 尚未决定 |
| --- | --- | --- |
| 观察不可变 | 已写下的字面量、执行状态和冲突引用不改。新快照不修改旧事实 | 保留期限 |
| 标准结果不可覆盖 | 新规则版本新增一条标准化身份 | 版本发布和停用 |
| 全文 | 只在 ODS。结果模型保存 `rawPayloadRef` | 关联记录的最终结构，以及原文删除后的读取 |
| 任务终态 | 在 MySQL 执行记录。与批次处置分开 | 物理表 |
| 审计 | 可以保存 `taskId`、尝试号、批次标签和处理时间。这些不进入标准化身份 | `processingId` 是否等于 P0 的 `executionId` |
| 敏感数据 | 不在事实、异常和日志中保存口令、全文或真实连接串 | 无 |
| 查询副本 | 可以晚于 MySQL 事实。未知批次不删除 MySQL 事实来“抹平”副本 | 核对后能否补加载 |

追溯一条标准值的路径是：标准化身份，到 MySQL 登记和字段事实，再按 `rawPayloadRef` 寻找关联记录和 ODS 正文。关联记录未建立时，全文这一跳不可用，字段字面量仍然在 MySQL 事实里。

## 18. 未决问题及其阻断范围

区分四类：已接受的逻辑模型、仍待决策的项、物理实现待确定、测试尚未执行。

| 项 | 分类 | 阻断什么 | 不阻断什么 |
| --- | --- | --- | --- |
| 两级身份、MySQL 字段事实、按表分批、`UNKNOWN` 只冻结本批 | 已接受（2026-12-01，R4 第 5 节十项） | 这些逻辑规则已可支撑 P2-02 类型设计；P2-02 实施仍需单独授权 | 不关闭下面的物理和恢复项 |
| MySQL 隔离级别、唯一索引的类型和锁 | 物理实现待确定 | DDL 和正式写入 | 不改变本提案的逻辑键 |
| 两个规则版本逻辑状态的物理编码 | 物理实现待确定。标准化规则版本只有已分配、未分配。换算规则版本另有不适用。不得用 `UNASSIGNED`、空字符串，或会把不同逻辑状态并成同一值的 NULL 与默认值 | 能执行的唯一约束 | 两个字段的状态集合已经分开 |
| 原文关联记录的列和历史指针 | 身份使用 `rawPayloadRef` 已接受；关联结构未定 | 从结果解析到 ODS 全文 | 身份继续使用 `rawPayloadRef` |
| Doris 库表、列类型、分区、分桶、副本 | 物理实现待确定 | 正式 DDL 和正式加载 | 核心类型可以只表达逻辑字段 |
| `UNKNOWN` 由谁核对、核对后允许什么 | 待确定。本提案不设计自动核对 | 恢复实现 | 不改变停止边界 |
| 发送权如何持久化，宕机后如何接管，以及如何把 `INTENT` 核实为 `UNKNOWN` | 待确定。本提案不设计租约或自动接管 | 自动处置迁移和未知结果重放 | 没有发送权或看见 `INTENT` 时已经必须停止。超时不能当成 Doris 未写入 |
| 明确失败后是否允许同标签、同摘要重试 | 待授权 | 正式重试实现 | 不授权新标签 |
| 第一份快照的措辞，校验失败能否跳过，重放由谁选快照 | 待决策。ADR-0003 第 6 点与 ADR-0004、Pipeline、06-03-03-03 第 10.4 节、06-03-03-05 第 6.1 节尚未收成一句 | 会选择第一份快照或重放快照的实现 | 只表达身份的类型 |
| `RETIRED` 窗口：06-03-01 写只有 `ACTIVE` 能用于新观察；06-03-02-03 与 06-03-03-03 写落入窗口仍然命中 | 待决策。本提案不统一 | 依赖该命中的匹配代码 | 结果身份和表职责 |
| 两个规则版本和解析器版本如何注册、发布、停用 | 待决策 | 可执行的生产规则 | 身份公式本身 |
| 标准金额编码目录、金额物理类型、非金额字段是否使用这两种观察状态 | 待决策 | 对应字段的正式写入 | 身份公式 |
| 冲突决定正文放在哪里，重放请求号如何生成 | 待决策 | 决定正文存储和重放去重实现 | 观察身份 |
| 正式账号、Topic、BE 允许名单 | 待确定。不继承 DEV_ONLY | 正式运行 | 文档评审 |
| E2E-080、E2E-081 以及 Pipeline 中相关场景 | 测试尚未执行 | 不能写成幂等已经验证 | 不取消已经写明的身份规则 |

## 19. P2-01 接受记录

2026-12-01，架构师依据 [R4 最终架构确认评审报告](Stage-C-P2-01-R4-最终架构确认评审报告.md) 接受本提案的逻辑模型。接受严格限于下列十项，依据见 R4 第 5 节。接受不等于关闭第 18 节，也不等于授权物理模型、DDL、正式 Doris 写入或 P2-02 实施。

接受时确认的十项：

1. 标准结果身份采用第 4 节，不退回只有四段的观察身份。
2. MySQL 字段事实是三种执行状态的权威，Doris 观察表只是 `UNMAPPED` 与 `CONFLICT` 的查询副本。
3. 实际加载采用批次方案 A，不引入父批次，不混合两张表。
4. `UNKNOWN` 的停止边界按第 15 节执行。核对程序可以继续 OPEN。
5. 结果身份使用 `rawPayloadRef`。到 `ods-raw:` 的关联记录可以继续 OPEN。
6. 不把本提案中的加载处置当成新的金额执行状态或新的错误码。
7. 事务 A 只保存字段事实。事务 B 才登记标准化身份和标准批次。观察副本批次是另一次登记。三者不并成一个事务。
8. 进入 `INTENT` 是发送前的冻结。发送权、租约和自动接管仍 OPEN。
9. 质量未通过时不调用两个正式 Writer，也不回滚已经保存的 MySQL 事实。
10. `normalizationRuleVersion` 使用已分配、未分配。`conversionRuleVersion` 使用已分配、未分配、不适用。物理编码仍 OPEN。

本提案的逻辑模型已于 2026-12-01 被接受。接受记录见上；第 18 节的物理与恢复项、DDL、正式 Doris 写入和 P2-02 实施仍未获授权。

## 20. P2-02 启动前置条件与当前状态

P2-02 尚未启动。开始实施前，除已满足的接受条件外，仍要遵守下面各项：

1. 架构师接受本提案。已于 2026-12-01 满足，范围严格限于第 19 节十项。
2. 接受范围不得扩大解释。第 19 节十项之外没有获得授权。
3. 类型只表达已经接受的逻辑身份和字段事实。不读取快照，不提取金额，不连接数据库。
4. 类型必须按字段区分状态：标准化规则版本只有已分配和未分配，换算规则版本另有不适用。数据库编码可以晚于类型。不得把未分配写成 `UNASSIGNED` 或空字符串，也不得把标准化规则版本写成不适用。
5. 会选择第一份快照的实现，仍要等快照措辞单独决定。
6. 依赖 `RETIRED` 窗口命中的匹配代码，仍要等该语义单独决定。
7. 正式 Writer、DDL、Company 写入和 DWD 投影不在 P2-02。

P2-02 尚未启动；本次接受不等于授权 P2-02 实施，开始前仍需单独实施授权。

## 修订沿革

R1、R1.1 和 R1.2 只同步并核对 ADR-0004 的文档规则，没有接受结果模型。R2、R2.1 和 R2.2 是审查，不是接受。那些记录都保留在 `docs/development/`，本版不删除它们。

本版替换的是原先提案正文里的三处结论：标准身份不再只写观察身份四段；字段观察不再只有 Doris 上的 `UNMAPPED` 与 `CONFLICT`；一次加载不再把标准行和观察行放进同一个批次。第 18 节的 OPEN 项保持打开。

R3.1 只拆开事务 A 与事务 B，把进入 `INTENT` 定为发送前冻结，并让质量未通过时不调用两个正式 Writer。`normalizationRuleVersion` 只有已分配和未分配。`conversionRuleVersion` 另有不适用。R3.1 没有接受本提案；其修订内容随后随 R4 第 5 节的十项逻辑模型一并接受（2026-12-01）。
