# B06-B-04 轨道 A：字段事实与标准化登记逻辑模型说明

- 日期：2026-12-03
- 基线：`18a675c7625df09cab6df1a837959eb6d0912351`，分支 `main`
- 性质：逻辑职责说明。架构审查已通过，记录见 [B06-B-04-R](B06-B-04-R-track-a-field-fact-standardization-logical-model-review-record.md)。不是 ADR，不是新的 Accepted 决策，不是物理模型，不授权 DDL。
- 范围依据：[B06-B-03-D](B06-B-03-D-mysql-runtime-database-design-scope-decision-record.md) 第 4、8 节。身份依据是 [P2-01 提案](../development/Stage-C-P2-01-正式标准化结果模型设计提案.md) 第 4、19 节，以及 [R4](../development/Stage-C-P2-01-R4-最终架构确认评审报告.md) 第 1、5 节。
- 本说明不修改上述原文，不新增 Repository，不连接数据库。

本说明只复述已经接受的逻辑。第 11 节区分状态口径差异、历史文档未同步和 ADR 内部待决。这些差异没有被选成新决策，也不改写第 2 至第 5 节。

## 1. 模型定位

轨道 A 说明三件逻辑对象如何标识、保存和分开登记：

- Observation Identity（观察身份）
- FieldFact（字段事实）
- Standardization Registration（标准化登记）

目标是把 P2-01 已经接受的身份、状态、基数和事务分开写在一处。它不发明身份规则。

这是逻辑职责和关系。逻辑关系不是物理外键。逻辑身份不是数据库唯一索引。逻辑对象不是一张独立数据库表。本说明不写字段类型、长度、索引、隔离级别或 SQL。

非目标，也是 B06-B-03-D 第 8 节排除的内容：

- 轨道 B：Task、PipelineExecution、WriterExecution、Retry、FailureRecord、Audit、Worker 租约。
- Contract、ContractVersion、Snapshot 的注册和持久化。
- Batch、BatchDisposition 的表。
- `rawPayloadRef` 到 ODS 全文的关联对象。
- Admin 的任务查询、执行查询、审计查询及其模型归属。
- `versionFixKey` 的持久化。
- ContentDigest 的正式算法、编码和物理列。
- H1–H4 的技术方案。它们继续 OPEN。

## 2. Observation Identity

已接受的观察身份来自提案第 4 节。提案第 19 节第 1 项规定标准结果身份采用该节，不退回只有四段的观察身份。四段本身仍然是观察身份：

```text
observationIdentity =
    rawPayloadRef
  + snapshotId
  + contractVersionId
  + fieldPath
```

| 组成部分 | 已接受的含义 | 不包含的内容 |
| --- | --- | --- |
| `rawPayloadRef` | 结果身份使用的原文引用。提案第 19 节第 5 项 | 不在本说明里定义到 ODS 全文的关联对象 |
| `snapshotId` | 形成这条观察时已经固定的快照标识 | 不选择第一份快照，不决定校验失败能否跳过。ADR-0004 不扩展到表结构 |
| `contractVersionId` | 已经提供的内部契约版本。没有它就不能形成带具体 `fieldPath` 的字段结果 | 不由此决定解析器版本、两个规则版本、质量规则或计算规则。提案第 4 节 |
| `fieldPath` | 具体字段路径。不同路径不碰撞。空路径清单不产生事实 | 声明路径清单本身不是身份 |

`parserVersion`、`taskId`、`taskAttemptId`、`executionId`、`processingId` 不进入观察身份，也不进入标准化身份。R4 第 1 节「两级身份」和 `ObservationIdentity` 的类注释一致。

一条观察身份对应一条字段事实。这个基数写在提案第 4 节和 R4 第 1 节。

## 3. FieldFact

字段事实是 MySQL 上三种执行状态的权威记录。Doris 观察表只是 `UNMAPPED` 与 `CONFLICT` 的查询副本。权威关系是提案第 19 节第 2 项。

执行状态只有：

- `MAPPED`
- `UNMAPPED`
- `CONFLICT`

三种状态都由事务 A 保存。保存不要求标准化门禁通过，也不要求质量检查通过。R4 第 1 节「事务 A / 事务 B」和「门禁与质量」。

生命周期：

- 同一观察身份，内容摘要相同则复用；摘要不同则停止，不覆盖，不新增错误码。R4 第 1 节「内容摘要与冲突」。摘要字节编码仍 OPEN，见第 9 节。
- `taskId` 和 `observedAt` 只是追溯。`FieldFact` 类注释第 5 条写明它们不进入观察身份或标准化身份。
- `taskId` 不构成对任务表的逻辑依赖，也不产生外键。正式列是否保存这个追溯值仍未批准。B06-B-03-D 第 4 节。
- `UNMAPPED` 与 `CONFLICT` 不产生标准化身份。
- `MAPPED` 可以对应零条或多条标准化身份。零条表示门禁未过、质量未过或尚未写出。提案第 4 节。R4 第 1 节写的是“可以对应多条”，与“零条或多条”同向，不互相否定。
- 门禁失败保持 `MAPPED`，不进入事务 B，也不把 `MAPPED` 改成 `UNMAPPED`。
- 质量结果为拒绝、失败或 `QUALITY_INDETERMINATE` 时，不调用两个正式 Writer，不建 Doris 批次，不回滚、不删除已经保存的事实。提案第 19 节第 9 项。

提案第 5 节还描述字面量、`presence`、映射或冲突引用。那些内容属于字段事实的提案描述。本说明不把它们收成物理列，也不新接受一种编码。

版本不能唯一确定时不形成这条事实。该句来自提案第 5 节，用来避免把契约解析失败写成 `UNMAPPED`。ADR-0004 的适用范围仍是固定快照内、提取前的版本解析，不含表、索引或事务。

## 4. Standardization Registration

标准化身份不是四段观察身份。提案第 19 节第 1 项禁止退回只有四段的结果身份。

```text
normalizationIdentity =
    observationIdentity
  + normalizationRuleVersion 的逻辑状态，以及已分配时的标识
  + conversionRuleVersion 的逻辑状态，以及已分配时的标识
```

状态集合是提案第 19 节第 10 项：

| 规则 | 逻辑状态 | 标识 |
| --- | --- | --- |
| `normalizationRuleVersion` | 已分配、未分配。没有不适用 | 已分配才有版本标识。未分配是明确状态，不是省略 |
| `conversionRuleVersion` | 已分配、未分配、不适用 | 已分配才有版本标识。未分配和不适用都没有标识，但二者不相等。`NO_CONVERT` 只表示不适用 |

两个状态都进入身份。不能只在有标识时才把该字段算进身份。不使用普通字符串 `UNASSIGNED` 或空字符串表示未分配。物理 NULL、枚举和唯一索引留到实现设计。提案第 4 节。物理编码继续 OPEN。

登记对象的逻辑职责：

- 一个 `MAPPED` 字段事实可以对应多个标准化身份。另一档规则版本形成另一条标准化身份，不改旧事实。
- 同一标准化身份，摘要相同则复用，不第二次加载；摘要不同则停止，不覆盖，不产生第二条有效结果。
- 标准化登记不保存标准值、批次或 Writer 状态。这是 `NormalizationRegistration` 的类型边界，也符合“标准值不是这条登记的内容”。
- 事务 B 在另一次事务中登记标准化身份，并登记标准批次。批次是否成表仍 OPEN，本说明不设计批次。见第 5 节。

`versionFixKey` 的逻辑作用是查找本任务已经固定的规则版本。提案第 4 节把它写成观察身份、`taskId` 和阶段标记「标准化」。它不是对外结果身份，两个规则版本不是这个查找键的组成部分。R4 只确认它固定本任务版本。B06-B-03-D 第 6 节不批准它的持久化。本说明不把它定义成持久化对象，也不采用 R10-B.1 尚未接受的“不持久化”建议作为新决定。

ContentDigest 在逻辑上用来判断同一身份的后到内容是否相同。正式算法、输入范围、字节编码和长度都未接受。工程当前状态第 3.4 节把它保持为 DEV_ONLY。本说明不补全这些内容，不把它写成正式幂等键，也不新增调用方。

## 5. 事务边界

下列登记按已接受的文字分开。本说明不把它们并成一个事务，也不并成一个生命周期。表中的事务 A、事务 B 和观察副本登记是已接受的逻辑边界。当前代码没有对应的正式 MySQL 事务。`InMemoryIdentityRegistry` 的类注释写明它不实现事务 A/B 或 Writer。Doris 一行是尚未授权的正式写入，不是当前调用。

| 边界 | 已接受的逻辑职责 | 当前代码 | 尚未实现或尚未授权 |
| --- | --- | --- | --- |
| 事务 A | 只保存字段事实。不要求门禁或质量通过 | 无正式 MySQL 事务。进程内登记见第 10 节 | 正式字段事实库表 |
| 质量门禁 | 门禁失败保持 `MAPPED` 且不进入事务 B。质量未通过不调用两个正式 Writer，不回滚事实 | 内存编排可以返回质量结果。不是正式门禁落库 | 正式质量规则和失败落库 |
| 事务 B | 只在 `MAPPED`、门禁通过、质量通过、两个规则版本状态已经固定之后，登记标准化身份和标准批次 | 无正式 MySQL 事务。进程内登记不写批次 | 正式标准化登记库表。批次表不在本说明中 |
| 观察副本登记 | 另一次登记。不是事务 A，也不是事务 B | 无正式实现 | 不因此产生标准化身份。不在本说明设计批次 |
| Doris 后续写入 | 先提交 MySQL，再按表加载，再回写本批处置。失败或未知不回滚字段事实 | 不是当前这条内存登记的调用 | 正式 Doris 写入未授权。加载批次设计不在本说明中 |

`INTENT` 是发送前冻结。发送权、租约和自动接管继续 OPEN。这些句子保持原样，但不展开成轨道 B 或批次表。

本说明不改变已经实现的内存路径。第一张图只画当前类型构造，类型不访问数据库。第二张图只复述已接受、尚未实现的正式登记顺序。图中的 MySQL 事务没有正式实现，Doris 箭头也没有正式写入授权。

```mermaid
sequenceDiagram
    participant Caller as 调用方 [复用]
    participant Core as platform-core 类型 [复用]
    Caller->>Core: 构造观察身份、字段事实、标准化身份
    Core-->>Caller: 类型不访问数据库
```

```mermaid
sequenceDiagram
    participant Caller as 调用方 [规划中]
    participant TxA as 尚未实现的事务 A [规划中]
    participant TxB as 尚未实现的事务 B [规划中]
    participant Copy as 尚未实现的观察副本登记 [规划中]
    participant Doris as 尚未授权的 Doris 正式写入 [外部]
    Caller->>TxA: 保存 MAPPED、UNMAPPED 或 CONFLICT
    alt 质量未通过或事实不是 MAPPED
        Caller-->>Caller: 不进入事务 B，不调用正式 Writer，不回滚事实
    else 门禁、质量和版本状态都已满足
        Caller->>TxB: 另一次事务登记标准化身份
        Note over TxB: 标准批次同属事务 B，本说明不展开批次表
        Caller->>Doris: MySQL 提交之后才按表加载，不是事务 B 的一部分
    end
    opt UNMAPPED 或 CONFLICT 且质量通过
        Caller->>Copy: 再另一次登记，不产生标准化身份
    end
```

节点清单：

| 节点 | 归属 | 标记 | 职责 |
| --- | --- | --- | --- |
| 调用方 | 现有测试或将来的 Worker 装配 | 复用或规划中 | 当前图一只构造内存类型。图二的正式事务调用尚未实现 |
| `platform-core` 类型 | `platform-core` | 复用 | 表达已接受的身份和状态。不连接数据库 |
| 事务 A、事务 B、观察副本登记 | 已接受的逻辑边界。将来的 MySQL 实现位置见第 7 节 | 规划中 | 当前没有正式数据库事务。三次登记在逻辑上分开 |
| Doris | OLAP | 外部 | 图二中的加载尚未授权。不是当前内存登记的调用 |

对既有链路的影响：没有影响。DEV_ONLY 路径不升成上图中的正式事务。

## 6. 对象关系

下图只表示已接受的逻辑基数。它不是 ER，不是外键，也不是唯一索引。

```mermaid
flowchart TD
    obs["观察身份：四段"]
    fact["字段事实：同一观察身份一条"]
    mapped["执行状态 MAPPED"]
    other["执行状态 UNMAPPED 或 CONFLICT"]
    norm["标准化身份：规则版本状态不同则不同"]
    reg["标准化登记：身份加摘要比较"]
    obs --> fact
    fact --> mapped
    fact --> other
    mapped -->|"零条或多条"| norm
    other --> none["不产生标准化身份"]
    norm --> reg
```

读图约束：

- 观察身份到字段事实是一条对一条。
- `MAPPED` 到标准化身份是一条对零条或多条。
- `UNMAPPED` 和 `CONFLICT` 不到标准化身份。
- 标准化登记依附标准化身份，不反向改写字段事实。
- `taskId` 可以标在字段事实上作追溯，图中故意不画任务对象。
- `versionFixKey` 不进入这张关系图。

## 7. 模块职责

依据 ADR-0002。本次不新增接口，也不改变依赖。

| 模块 | 与轨道 A 的关系 | 本次不做的事 |
| --- | --- | --- |
| `platform-core` | 已有 `ObservationIdentity`、`FieldFact`、`NormalizationIdentity`、`NormalizationRegistration`。类型不访问数据库 | 不新增正式 Repository |
| `platform-writer` | 将来的 MySQL 实现留在这里。当前 JDBC 是 DEV_ONLY 或 ODS | 不把那些类升成正式运行库 |
| `platform-pipeline` | 只依赖 `platform-common` 和 `platform-core`，通过 Core 抽象编排 | 不依赖 Writer 实现 |
| `app-worker` | 将来负责装配 | 不在本次打开执行开关，不直接把 DEV_ONLY SQL 写成正式 Repository |
| `app-admin` | 当前没有运行查询 | 不决定查询模型。B06-B-03-D 第 7 节未批准 Admin 模型归属 |

## 8. 与第 19 节十项的对照

| # | 已接受内容 | 本说明如何使用 | 没有做的事 |
| --- | --- | --- | --- |
| 1 | 标准结果身份采用提案第 4 节 | 第 2、4 节复述两个公式 | 不改公式 |
| 2 | MySQL 字段事实是三种状态的权威 | 第 3 节 | 不设计 Doris 物理表 |
| 3 | 批次方案 A，无父批次 | 只作为事务 B 和观察副本必须分开的背景 | 不设计批次表 |
| 4 | `UNKNOWN` 只按停止边界冻结本批 | 不展开 | 核对程序保持 OPEN |
| 5 | 身份使用 `rawPayloadRef` | 第 2 节 | 不建 ODS 关联对象 |
| 6 | 加载处置不是新的金额状态 | 不把 `INTENT` 写成第四种执行状态 | 不设计处置表 |
| 7 | 事务 A、事务 B、观察副本登记分开 | 第 5 节 | 不合并事务 |
| 8 | `INTENT` 是发送前冻结 | 只保留这句话 | 发送权和租约保持 OPEN |
| 9 | 质量未通过不调用两个正式 Writer，不回滚事实 | 第 3、5 节 | 不设计质量表 |
| 10 | 两个规则版本的状态集合按字段区分 | 第 4 节 | 物理编码保持 OPEN |

## 9. 仍 OPEN 的事项

这些项阻止物理模型和 DDL，不在本说明中关闭。

| 项 | 与轨道 A 的关系 |
| --- | --- |
| H1 隔离级别、唯一索引和锁 | 不改变已经接受的逻辑键。本说明不选择锁 |
| H2 规则版本的物理编码 | 逻辑状态已经分开。本说明不选择列编码 |
| H3 身份字符串字节上限和索引预算 | 不改变四段和两个规则状态 |
| H4 ContentDigest 正式契约 | 继续 DEV_ONLY。相同与不同的处理已经接受，算法和长度未接受 |
| 字面量、映射引用、冲突决定正文是否入库 | 提案有描述。物理列未接受 |
| 金额标准类型和标准值列 | 标准化登记不保存标准值。精度未接受 |
| 快照选择 | 身份只携带已经固定的 `snapshotId` |
| `versionFixKey` 是否持久化 | 逻辑作用已说明。不建成对象 |
| 标准批次是否成表 | 事务 B 的登记职责已接受。表设计排除在本说明之外 |
| 轨道 B 全部对象 | 不在本说明中 |
| Admin 查询模型 | 未决定 |

## 10. 与当前代码的对照

核对日期是 2026-12-03，基线是本文件文首的提交。只读了下表路径，没有改代码，也没有全库重审。类型约束指构造器或记录组件拒绝的值。注释约束指类注释写明的边界。实际行为指方法当前怎么做。

| 类型或方法 | 源码 | 类型约束 | 注释约束 | 实际行为 |
| --- | --- | --- | --- | --- |
| `ObservationIdentity` | `platform-core/src/main/java/com/mtx/rdp/core/standardization/ObservationIdentity.java` | 四段都必填。`snapshotId`、`fieldPath` 不得空白。`contractVersionId` 必须是已提供的内部版本 | 身份只有这四段。`parserVersion`、`taskId`、`taskAttemptId`、`executionId`、`processingId` 不进入。不读取快照，不访问数据库 | 构造记录。没有数据库调用 |
| `FieldFact` | 同目录 `FieldFact.java` | 观察身份、`presence`、执行状态、三个 `Optional`、`ContentDigest`、非空白 `taskId`、`observedAt` 都必填。`NON_SCALAR` 不形成事实 | 第 5 条：`taskId` 和 `observedAt` 只用于追溯，不进入两条身份。第 6 条：不访问数据库 | 构造不可变记录。不写数据库 |
| `FieldFact.withCanonicalContentDigest` | 同上，该方法 | 身份和状态参数不能为空。摘要不由调用方传入 | 注释写按 v1 规则计算，身份、执行状态、`taskId`、`observedAt` 不参与摘要 | 调用 `ContentDigestCalculator.observation`，再构造 `FieldFact` |
| `NormalizationIdentity` | 同目录 `NormalizationIdentity.java` | 观察身份和两个规则版本对象都必填 | 由观察身份加两个规则版本的逻辑状态组成。任务和执行标识不进入。未分配和不适用不能收成同一个身份。不访问数据库 | 构造记录。没有数据库调用 |
| `NormalizationRuleVersion` | 同目录 `NormalizationRuleVersion.java` | 只有 `Assigned`、`Unassigned`。`Assigned.versionId` 不得空白 | 没有不适用。未分配不是空字符串或 NULL | `UNASSIGNED` 是 `Unassigned` 实例的常量名，不是写入身份的字符串 |
| `ConversionRuleVersion` | 同目录 `ConversionRuleVersion.java` | 另有 `NotApplicable`。`Assigned.versionId` 不得空白 | 未分配和不适用都没有版本标识，但不是同一状态。`NO_CONVERT` 只表示不适用 | `UNASSIGNED` 与 `NOT_APPLICABLE` 是两个不同实例的常量名 |
| `NormalizationRegistration` | 同目录 `NormalizationRegistration.java` | 身份和 `ContentDigest` 都必填 | 只保存身份和内容摘要。不保存标准值、批次或 Writer 状态。不访问数据库 | 构造记录。没有数据库调用 |
| `NormalizationRegistration.withCanonicalContentDigest` | 同上，该方法 | 身份和 `NormalizationDigestInput` 不能为空 | 注释写按 v1 规则计算 | 调用 `ContentDigestCalculator.normalization` |
| `VersionFixKey` | 同目录 `VersionFixKey.java` | 观察身份、非空白 `taskId`、阶段必填 | 不是对外结果身份。两个规则版本不是查找键的一部分。阶段当前只有 `NORMALIZATION` | 构造记录。没有持久化方法 |
| `ContentDigest` | 同目录 `ContentDigest.java` | 拒绝 null 和空数组 | 32 字节不是类型不变量。不能从摘要还原字面量 | 复制调用方传入的字节。不计算算法 |
| `ContentDigestCalculator` | 同目录 `ContentDigestCalculator.java` | `observation`、`normalization` 由对应工厂调用 | 常量 `ALGORITHM_ID` 是 `SHA-256`，`DIGEST_LENGTH` 是 32。这是实验实现的常量，不是已接受契约 | 被上面两个 `withCanonicalContentDigest` 调用。本说明不把该算法升成正式契约 |
| `InMemoryIdentityRegistry` | 同目录 `InMemoryIdentityRegistry.java` | `registerObservation` 拒绝空事实。`registerNormalization` 拒绝空身份或空摘要 | 只在当前对象生命周期内有效。不访问数据库，也不实现事务 A/B 或 Writer。`UNMAPPED` 与 `CONFLICT` 不产生标准化身份 | 两个 `ConcurrentHashMap`。`putIfAbsent` 让先写下的记录胜出。观察内容比较的是执行状态和 `contentDigest`。标准化登记前要求已有 `MAPPED` 事实。摘要相同返回已有登记，不同返回冲突。进程内行为，不是正式 MySQL 事务 |
| `DevOnlyJdbcFieldIdentityRegistry` | `app-worker/src/main/java/com/mtx/rdp/worker/devonly/json/DevOnlyJdbcFieldIdentityRegistry.java` | 实现的是 DEV_ONLY 端口 `DevOnlyFieldIdentityRegistry` | 类注释写它把 `DevOnlyJsonTaskStore` 适配为 Pipeline 登记端口 | DEV_ONLY JDBC 路径。不是正式 Repository，也不证明事务 A/B 已有正式库表 |

差异只记录，不在本任务修复：

| 差异 | 代码证据 | 已接受或已批准文本 | 本说明的处理 |
| --- | --- | --- | --- |
| 摘要正式契约 | `FieldFact`、`NormalizationRegistration` 的组件要求 `ContentDigest`。两个 `withCanonicalContentDigest` 调用 `ContentDigestCalculator` | 工程当前状态第 3.4 节：v1 是 DEV_ONLY，正式契约未授权 | 不把 `SHA-256` 或 32 字节补成正式编码 |
| 未分配的名字 | `NormalizationRuleVersion.UNASSIGNED`、`ConversionRuleVersion.UNASSIGNED` 是 Java 常量名 | 提案第 4 节禁止用普通字符串 `UNASSIGNED` 或空字符串表示未分配 | 不把常量名当成物理编码，也不改代码 |
| 持久化 | `InMemoryIdentityRegistry` 注释写明不实现事务 A/B。DEV_ONLY 类在 `devonly` 包 | 逻辑职责要求事务 A、事务 B 分开。物理表未授权 | 不把内存 Map 或 DEV_ONLY JDBC 写成正式模型 |

## 11. 资料差异

本节只记录 2026-12-03 读到的原文。不选一边作为新决策，也不改写第 2 至第 5 节。本轮没有重跑工程当前状态所引用的测试，因此不把该快照里的测试计数重写成新的验证结论。

### P2-02 是否已经启动

这不是第 19 节十项的决策冲突。它是状态口径差异，同时是历史文档没有改写。

| 来源 | 章节 | 关键原文 |
| --- | --- | --- |
| `docs/development/Stage-C-P2-01-正式标准化结果模型设计提案.md` | 第 20 节 | “P2-02 尚未启动。”同节末句又写本次接受不等于授权 P2-02 实施 |
| `docs/development/Stage-C-P2-01-R4-最终架构确认评审报告.md` | 第 6 节 | “P2-02 尚未启动；是否启动 P2-02 仍由单独实施授权决定。”若以后授权，只应增加不可变类型和测试，不连接数据库 |
| `docs/development/工程当前状态.md` | 第 2 节 P2-02 行 | “Implemented、Tested（提交报告证据；本快照未重跑）。不是 Verified，也不是 P2-02 全部完成。”授权范围是不可变身份、字段事实类型、进程内登记和模块测试。同一行写明不授权 MySQL 持久化、事务 A/B、正式 Writer 或 DDL |
| `docs/development/架构决策索引.md` | 第 2 节末段 | “P2-02 类型与进程内登记的实施状态以工程当前状态为准，不由本索引重复。” |

提案第 20 节和 R4 第 6 节写于逻辑模型接受时，说的是当时尚未单独授权实施。工程当前状态后来记录：已授权的那一段类型和进程内登记已经进仓库，其余 P2-02 事项没有完成，事务 A/B 仍未授权。两套句子可以同时成立，条件是不把“类型已经存在”写成“P2-02 全部启动”，也不把历史句子写成“当前仓库没有这些类型”。本说明两边都不改。身份公式不依赖这句口径。

待核实：工程当前状态写明那些测试计数来自提交说明，并且该快照未重跑。本轮也没有重跑。

### 快照选择措辞

这不是提案、R4 或架构决策索引去否定 ADR-0004。后三份都把同一事项继续标为待决。ADR-0004 自己也没有把文末待决收口。需要停住的是 ADR 内部两句尚未收成一句，而不是另选一条新规则。

| 来源 | 章节 | 关键原文 |
| --- | --- | --- |
| `docs/decisions/0004-external-contract-version-resolution.md` | 文首 | 状态是 Accepted。范围是固定快照内、金额提取前的外部契约版本解析。不含表结构、索引、事务或 Java 实现 |
| 同上 | 「决策」中的 snapshotId 固定规则 | 沿用 06-03-02-03 第 14 节。新任务读取没有子批次的最新已发布快照，校验通过后再写入 `snapshotId`。校验失败停止该任务，不改读另一份快照 |
| 同上 | 紧接的下一段，以及文末「待决事项」 | 第 8 节、第 14 节和“没有子批次的最新已发布快照”是否同义，本文不决定。校验失败时是停止任务，还是可以改选另一份已经通过校验的快照，仍待单独决定 |
| `docs/development/Stage-C-P2-01-正式标准化结果模型设计提案.md` | 第 18 节 | “第一份快照的措辞，校验失败能否跳过，重放由谁选快照”标为待决策。并写 ADR-0004 与另外几份文档尚未收成一句 |
| `docs/development/Stage-C-P2-01-R4-最终架构确认评审报告.md` | 第 2 节 | “快照选择措辞、`RETIRED` 窗口”仍待决策。不改变本结果模型的身份 |
| `docs/development/架构决策索引.md` | 第 3 节 | “ADR-0004 快照选择措辞”标记为待决。不得自行选定校验失败能否跳过快照 |

因此，跨文档的状态是一致的待决，不是一个文档已经接受、另一个文档把它推翻。ADR 正文里“校验失败停止且不改读”和“能否改选另一份仍待决定”还没有收成一句。本轮不选择其中一句。轨道 A 继续只使用已经固定的 `snapshotId`，不写选择规则，也不扩展 ADR-0004。

## 12. 审查边界

- 架构审查已通过。记录见 [B06-B-04-R](B06-B-04-R-track-a-field-fact-standardization-logical-model-review-record.md)。通过之后，本说明仍不是新的 Accepted 决策。
- 通过审查不等于物理模型、DDL、正式 MySQL 事务或 Doris Writer 授权。H1–H4 仍要单独关闭。ContentDigest 继续 DEV_ONLY。ADR-0004 快照选择措辞继续待决。
- 不进入轨道 B，不进入 B06-B-05，不连接 MySQL 或 Doris。
