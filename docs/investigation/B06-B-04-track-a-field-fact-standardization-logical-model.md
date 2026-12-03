# B06-B-04 轨道 A：字段事实与标准化登记逻辑模型说明

- 日期：2026-12-03
- 基线：`18a675c7625df09cab6df1a837959eb6d0912351`，分支 `main`
- 性质：逻辑职责说明。待架构审查。不是 ADR，不是新的 Accepted 决策，不是物理模型，不授权 DDL。
- 范围依据：[B06-B-03-D](B06-B-03-D-mysql-runtime-database-design-scope-decision-record.md) 第 4、8 节。身份依据是 [P2-01 提案](../development/Stage-C-P2-01-正式标准化结果模型设计提案.md) 第 4、19 节，以及 [R4](../development/Stage-C-P2-01-R4-最终架构确认评审报告.md) 第 1、5 节。
- 本说明不修改上述原文，不新增 Repository，不连接数据库。

本说明只复述已经接受的逻辑。第 11 节列出的资料差异没有被选边，那些句子不写成新的定稿事实。

## 1. 模型定位

轨道 A 说明三件逻辑对象如何标识、保存和分开登记：

- Observation Identity（观察身份）
- FieldFact（字段事实）
- Standardization Registration（标准化登记）

目标是把 P2-01 已经接受的身份、状态、基数和事务分开写在一处，供后续审查。它不发明身份规则。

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

下列登记按已接受的文字分开。本说明不把它们并成一个事务，也不并成一个生命周期。

| 边界 | 已接受的职责 | 不属于它的事 |
| --- | --- | --- |
| 事务 A | 只保存字段事实。不要求门禁或质量通过 | 不建标准化登记，不建标准批次 |
| 质量门禁 | 门禁失败保持 `MAPPED` 且不进入事务 B。质量未通过不调用两个正式 Writer，不回滚事实 | 不定义新的质量状态机，不设计质量结果表 |
| 事务 B | 只在 `MAPPED`、门禁通过、质量通过、两个规则版本状态已经固定之后，登记标准化身份和标准批次 | 不回写事务 A 的事实。批次表不在本说明中 |
| 观察副本登记 | 另一次登记。不是事务 A，也不是事务 B | 不因此产生标准化身份 |
| Doris 后续写入 | 先提交 MySQL，再按表加载，再回写本批处置。失败或未知不回滚字段事实 | 不是 MySQL 事务的一部分。正式 Doris 表未授权。加载批次设计不在本说明中 |

`INTENT` 是发送前冻结。发送权、租约和自动接管继续 OPEN。这些句子保持原样，但不展开成轨道 B 或批次表。

本说明不改变已经实现的内存编排。下面第一张图是当前代码边界。第二张图复述已经接受、尚未持久化的登记顺序。规划中节点没有实现授权。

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
    participant TxA as 事务 A 字段事实 [规划中]
    participant TxB as 事务 B 标准化登记 [规划中]
    participant Copy as 观察副本登记 [规划中]
    participant Doris as Doris [外部]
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
| 调用方 | 现有测试或将来的 Worker 装配 | 复用或规划中 | 当前只构造内存类型。正式事务调用尚未实现 |
| `platform-core` 类型 | `platform-core` | 复用 | 表达已接受的身份和状态。不连接数据库 |
| 事务 A、事务 B、观察副本登记 | MySQL 运行库职责。模块实现位置见第 7 节 | 规划中 | 三次可区分的本地事务。物理表未授权 |
| Doris | OLAP | 外部 | 查询副本和按表加载。正式表未授权 |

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

核对范围是 `platform-core` 的上述类型及类注释。没有改代码，也没有全库重审。

一致：

- `ObservationIdentity` 只有四段，并排除 `taskId` 和执行标识。
- `NormalizationIdentity` 由观察身份和两个规则版本状态组成，排除同样的标识。
- `NormalizationRuleVersion` 只有已分配和未分配。`ConversionRuleVersion` 另有不适用。已分配要求非空标识。
- `NormalizationRegistration` 只保存身份和内容摘要，不保存标准值、批次或 Writer 状态。
- `VersionFixKey` 含观察身份、`taskId` 和阶段 `NORMALIZATION`，类注释写明它不是对外结果身份。
- 这些类型的注释都写明不访问数据库。
- `ContentDigest` 拒绝空字节，类注释写明 32 字节不是类型不变量。

差异只记录，不在本任务修复：

| 差异 | 代码 | 已接受或已批准文本 | 本说明的处理 |
| --- | --- | --- | --- |
| 摘要正式契约 | `FieldFact` 和 `NormalizationRegistration` 要求一个 `ContentDigest`。另有 `withCanonicalContentDigest`，注释写按 v1 规则计算 | 工程当前状态第 3.4 节：v1 是 DEV_ONLY，正式契约未授权 | 不把 v1 补成正式编码 |
| 未分配的名字 | Java 常量名是 `UNASSIGNED` | 提案第 4 节禁止用普通字符串 `UNASSIGNED` 或空字符串表示未分配 | 不把常量名当成物理编码，也不改代码 |
| 持久化 | 正式登记仍是 `InMemoryIdentityRegistry` 一类进程内实现。DEV_ONLY JDBC 另有路径 | 逻辑职责要求事务 A、事务 B 分开。物理表未授权 | 不把内存实现或 DEV_ONLY 表写成正式模型 |

## 11. 资料差异

下列差异已经存在。本说明不选择一方覆盖另一方，也不用它们改写第 2 至第 5 节的身份和事务。

| 主题 | 一边 | 另一边 | 停住的内容 |
| --- | --- | --- | --- |
| P2-02 是否已经启动 | R4 第 6 节和提案第 20 节写“P2-02 尚未启动” | [工程当前状态](../development/工程当前状态.md) 第 2 节把类型和进程内登记记为 Implemented、Tested，并写明不授权 MySQL 持久化 | 不在本说明里宣布 P2-02 已启动或未启动。两种文本都不改变第 19 节的十项 |
| 快照如何选定 | ADR-0004 正文写新任务沿用某一份设计文档里的快照选择句子 | 提案第 18 节、R4 第 2 节和架构决策索引仍把快照选择措辞标为待决 | 本说明只使用已经固定的 `snapshotId`，不写选择规则 |

ADR-0004 的文件名是 `docs/decisions/0004-external-contract-version-resolution.md`。其适用范围是固定快照内、金额提取前的外部契约版本解析，不含表结构、索引、事务或 Java 实现。本说明不扩展该范围。

## 12. 审查边界

- 本说明等待架构审查。审查通过之前，它不是新的 Accepted 决策。
- 通过审查也不等于物理模型或 DDL 授权。H1–H4 仍要单独关闭。
- 不进入轨道 B，不进入 B06-B-05，不连接 MySQL 或 Doris。
