# B06-B-02 MySQL 运行库设计盘点审查与逻辑模型准备

- 日期：2026-12-03
- 性质：只读审查。不是 ADR，不接受新的逻辑模型，不授权 DDL。
- 存放位置：`docs/investigation/`。与 [B06-B-01](B06-B-01-mysql-runtime-database-design-inventory.md) 相同。`docs/database/` 与 `docs/design/` 只收已确认模型。`docs/investigation/round-01/` 是已有的历史调查编号，本轮不新建 `round-xx`。
- 本轮没有连接数据库，没有执行 SQL，没有修改源码、配置、`.env` 或 `.env.local`，没有执行构建、测试或服务启动，没有提交或推送。

## 1. 执行基线

| 项 | 结果 |
| --- | --- |
| 仓库 | `/Users/waynegao/Workspace/projects/learn/mtx-data-platform` |
| 分支 | `main`，跟踪 `origin/main` |
| 预期基线 | `d73a20a15476e31ecf02417f09b8b47533610148` |
| 实际 HEAD | `d73a20a15476e31ecf02417f09b8b47533610148` |
| 工作区 | 审查开始时干净。本报告是本轮唯一新增文件 |
| B06-B-01 路径 | `docs/investigation/B06-B-01-mysql-runtime-database-design-inventory.md` |
| B06-B-01 提交 | `d73a20a`。`git show --stat` 显示该提交只新增这一份 273 行文档 |
| 报告内部记录的 HEAD | `20dfc26edebc62cf748ee482ea12138f2f29c652`。`git merge-base --is-ancestor` 确认它是当前 HEAD 的祖先。该哈希是盘点撰写时的工作树，不是错误回退 |

`d73a20a` 之后没有其他提交。没有回退代码。

检查范围：

- B06-B-01 全文
- [工程当前状态](../development/工程当前状态.md)
- [ADR-0002](../decisions/0002-v2-module-architecture.md)
- [P2-01 提案](../development/Stage-C-P2-01-正式标准化结果模型设计提案.md) 第 6、14、15、16、17、18、19、20 节
- [R4 评审报告](../development/Stage-C-P2-01-R4-最终架构确认评审报告.md) 第 5 节与接受范围段落
- [调度边界](../architecture/scheduling.md)
- [docs/database/README.md](../database/README.md)
- 十模块 `pom.xml` 的直接依赖
- `platform-core` 中的身份、执行、契约和编排类型
- `platform-writer` 中的 JDBC 实现类名
- `platform-messaging` 的 `NonCommittingKafkaPoller` 与 `DevOnlyRawMessageReceiver`
- `app-worker` 的 `DevOnlyMysqlStore`、`DevOnlyRetryGuard`

本轮没有重读 `docs/investigation/round-01/06-03/06-03-02-03` 的 `CREATE TABLE` 草案，也不把那些草案收成候选实体。B06-B-01 已记录持久化专项调查未冻结那些配置表。

## 2. B06-B-01 审查结论

盘点可以当作后续工作的证据底稿。它没有把 DEV_ONLY、调查草案或 `trade-flow` 写成正式契约，也没有给出可执行 DDL。

核对结果：

| 审查点 | 结论 | 证据 |
| --- | --- | --- |
| 十模块持久化需求 | 模块依赖和“谁访问 MySQL”核对正确。没有按十个模块逐项写“需要持久化什么、当前没有什么” | B06-B-01 第 G 节；本报告第 3 节补上 |
| 运行库、OLAP、消息 | 分工写对了。MySQL 字段事实是权威，Doris 是查询副本和按表加载，Kafka 不承担本轮运行库设计 | B06-B-01 第 B、G、I 节；提案第 19 节第 2、3 项 |
| 任务列出的对象名称 | 盘点写明仓库没有这些正式持久化类型，并记录了能对上的 DEV_ONLY 表和列。它没有把每个名称收成一条逻辑实体 | B06-B-01 第 C 节末段、完成摘要第 3 条 |
| 关系与生命周期 | 字段事实、标准化登记、批次和 DEV_ONLY 状态机有依据。任务、编排执行、写入执行、重试、失败、审计之间的基数没有单独成节 | B06-B-01 第 D、F 节；R4 第 5 节 |
| 并发、重试、恢复、审计 | OPEN 清单覆盖隔离级别、租约、同标签重试和 Writer 恢复。调度文档里的到期接管，以及提案第 17 节的执行记录和审计，没有被引用 | B06-B-01 第 H 节；本报告第 7 节 |
| 代码事实与设计建议 | 状态用词分开了。推荐方向明确写成“不是本轮作出的选择” | B06-B-01 第 C、H 节 |
| 遗漏 | 见第 10 节。遗漏是引用和范围，不是把不存在的表写成已有表 | 本报告 |
| 重复建模 | 三套 DEV_ONLY 任务状态被明确禁止合并。盘点没有再声明这三套表是并行试验，而不是三个正式实体 | B06-B-01 第 F 节末句 |
| 过早设计 | 候选表的物理名都是 TBD，两张“是否独立成表”保持 OPEN。第 E 节的列清单容易被误读成表结构，但文首和完成摘要否认了 DDL | B06-B-01 第 A、D、E 节 |

没有发现盘点把 OPEN 改成 Accepted，也没有发现它把 `mtx_v2_integration` 写成已经验收的正式库。

提案第 20 节仍写“P2-02 尚未启动”。[工程当前状态](../development/工程当前状态.md) 第 2 节把 P2-02 的类型和进程内登记记为 Implemented、Tested，并写明不授权 MySQL 持久化。盘点采用了工程当前状态和源码，没有沿用这句过时表述。本轮不改提案。

## 3. 十模块持久化需求审查

依赖来自各模块 `pom.xml`，与 ADR-0002 的允许依赖一致。`java.sql` 属于 JDK。`mysql-connector-j` 只出现在 `app-worker`。没有任何模块把 MyBatis starter 写入 `dependencies`。

| 模块 | 直接内部依赖 | 当前持久化事实 | 正式运行库需求 |
| --- | --- | --- | --- |
| `platform-common` | 无 | 无数据库访问 | 无。不承载业务流程 |
| `platform-core` | `platform-common` | 定义 `RawPayloadStore`、`OdsRawRepository`、`WriterStage`、`ContractSnapshotReader`、`PipelineRun`。身份和事实类型不连接数据库 | 已接受的逻辑身份留在这里。正式存储接口尚未单独定义。不得为了表结构引入 JDBC |
| `platform-messaging` | `platform-common`、`platform-core`；另有 `kafka-clients` | `NonCommittingKafkaPoller` 不提交 Offset。`DevOnlyRawMessageReceiver` 会 `commitSync`，类注释写明不是正式消费组位点方案 | 位点不在 MySQL。正式 Topic、消费组和重试仍 OPEN。不得把 DEV_ONLY 提交写成正式方案 |
| `platform-connector` | `platform-common`、`platform-core` | 无 JDBC 依赖 | 无已接受的连接器存储。不把接入状态单独建成运行表 |
| `platform-transform` | 同上 | 无 JDBC 依赖 | 转换结果目前是内存类型。正式映射目录 OPEN |
| `platform-quality` | 同上 | `RequiredStructureCheck` 一类内存检查 | 正式质量规则和失败落库 OPEN。工程当前状态第 2.1 节第 4 项 |
| `platform-writer` | 同上 | JDBC 实现：`MysqlRawPayloadStore`、`MysqlOdsRawRepository`、`DevOnlyExecTaskStore`、`DevOnlyJsonTaskStore`。Doris HTTP Writer 默认关闭 | MySQL 实现可以留在本模块。现有类是 DEV_ONLY 或 ODS，不是正式运行库 |
| `platform-pipeline` | 只依赖 `platform-common`、`platform-core` | `SinglePassPipeline`、`ContractMemoryPass` 在内存中编排。DEV_ONLY 快照在本模块，不读配置中心 | 调度文档把执行状态和结果列为目标职责，并写明尚未实现。不得依赖 Writer 来保存这些状态 |
| `app-admin` | `platform-common`、`platform-core`、`platform-messaging` | 无 Writer、无 MySQL 驱动、无 Controller | 无运行查询。常驻 Web 未授权。不参与到期扫描 |
| `app-worker` | 八个平台模块，以及 `mysql-connector-j` | 装配开关默认关闭。`DevOnlyMysqlStore` 在本模块直接拼 DEV_ONLY SQL | 正式路径仍应装配 Core 接口和 Writer 实现。现有直接 SQL 不是正式 Repository |

边界核对：

- Pipeline 的 POM 没有 Connector、Transform、Quality、Writer。
- Admin 与 Worker 的 POM 互不依赖。
- Core 的 POM 没有 Spring、Kafka、JDBC 驱动、MyBatis、Quartz、Redis。
- 没有为了数据库方便而新增模块或改变依赖方向。

`DevOnlyMysqlStore` 位于 `app-worker` 并自己发出 SQL。这是已有 DEV_ONLY 路径。正式字段事实和标准化登记如果以后要持久化，接口仍应在 Core，MySQL 实现在 Writer，Worker 只装配。这一句是 ADR-0002 的边界，不是建表许可。B06-B-01 第 I 节已经写过。

## 4. 候选逻辑实体清单

候选实体不是表，也不是本轮新接受的模型。名称采用仓库里已经出现的术语。任务用语放在“对应说法”列，避免另造一套名字。

| 对象 | 对应说法 | 业务职责 | 生命周期 | 归属 | 访问方 | 关系 | 状态 | 设计状态 | 证据 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 观察身份 | Observation 的身份，不是独立观察表 | 标识一条字段事实 | 写入后不覆盖。摘要相同复用，不同则停止 | `platform-core` | 登记方在正式路径上尚未实现。DEV_ONLY 由 Writer JDBC 插入 | 一条观察身份对应一条字段事实 | 四段：`rawPayloadRef`、`snapshotId`、已提供的 `contractVersionId`、`fieldPath`。不含 `taskId` | ACCEPTED 的是逻辑身份。物理列 OPEN | R4 第 5 节「两级身份」；`ObservationIdentity` |
| 字段事实 | 不是单独的 Observation 表 | MySQL 上 `MAPPED`、`UNMAPPED`、`CONFLICT` 的权威 | 事务 A 保存。质量失败不回滚 | Core 定义类型；正式 Repository 不存在 | 正式写入未实现。内存登记在 `InMemoryIdentityRegistry`。DEV_ONLY JDBC 写入 `dev_only_json_observation` | `MAPPED` 可对应多条标准化身份。后两种不产生标准化身份 | 三种执行状态 | ACCEPTED 的是逻辑职责。正式持久化 OPEN | 提案第 19 节第 2、7、9 项；`FieldFact` |
| 标准化身份与登记 | Standardization | 登记一档规则版本下的身份和内容摘要。类型不保存标准值、批次或 Writer 状态 | 事务 B，且与事务 A 分开。`UNMAPPED`、`CONFLICT` 不进入 | Core 类型；正式 Repository 不存在 | 同上，DEV_ONLY 表名 `dev_only_json_normalization` | 依赖已经存在的 `MAPPED` 字段事实 | 标准化规则：已分配、未分配。换算规则再加不适用 | ACCEPTED 的是逻辑职责和状态集合。物理编码 OPEN | 提案第 19 节第 1、7、10 项；`NormalizationRegistration` |
| 版本固定键 | 无独立任务对象 | 只固定本任务已经选定的规则版本 | 竞争后的持久化方式未接受 | Core 类型 | 代码没有对应表 | 不进入对外标准化身份 | 阶段只有 `NORMALIZATION` | OPEN。R4 写了逻辑作用。R10-B.1 建议不持久化，但该建议未接受 | R4「两级身份」；`VersionFixKey`；B06-B-01 第 C 节 |
| 加载批次处置 | 不是 WriterExecution | 按表冻结一次加载。无父批次 | `INTENT` 是发送前冻结。`UNKNOWN` 只冻结本批。回写是另一次本地事务 | 无已接受物理类型 | 正式 Writer 未授权 | 标准批次与观察批次标签不同。成员关系的基数见提案正文，接受范围只到“不混合两张表、无父批次” | 提案点名 `INTENT`、`UNKNOWN`。处置值不是第四种金额状态 | OPEN。是否独立成表未决 | 提案第 19 节第 3、4、6、8 项 |
| 原文与 ODS 关联 | 不是 Contract | 从 `rawPayloadRef` 找到 ODS 全文 | 未定义 | 无 | ODS 写入在 `MysqlOdsRawRepository`，调用方传入表名 | 身份继续使用 `rawPayloadRef` | 无已接受关联状态 | OPEN | 提案第 19 节第 5 项 |
| 契约版本 | Contract、ContractVersion | 在已经给定的快照条目中定位唯一内部版本 | 类型不读存储，也不选择快照 | Core | Pipeline 只在开始时通过 `ContractSnapshotReader` 读一次。该接口无正式存储实现 | 已提供的内部版本进入观察身份 | ADR-0004 只覆盖固定快照内、提取前的解析 | OPEN 作为配置库。已实现的是纯逻辑 | `ContractVersionUniqueness`；ADR-0004 适用范围见 B06-B-01 第 B 节 |
| 契约快照 | Snapshot | 一次处理使用的契约家族和条目 | 正式发布、选择和重放选快照未决。DEV_ONLY 只有 `REGISTERED`、`PUBLISHED` | Core 类型；DEV_ONLY 副本在 Writer 的任务子表，不是快照注册表 | 无正式读写 | 身份保存已经固定的 `snapshotId` | 快照选择，含校验失败能否跳过，仍待决 | OPEN。不因为身份里有 `snapshotId` 就建注册表 | `ContractSnapshot`；`DevOnlyFixedSnapshot`；提案第 18 节 |
| 执行任务 | Task | DEV_ONLY 代码里有创建、领取和完成。正式任务职责没有已接受定义 | 三套 DEV_ONLY 状态机不能合并。终态能否再次进入各不相同 | Core 的 `ExecTaskIdentity` 注释写明是创建比较。正式表未定义 | Worker 与 Writer 的 DEV_ONLY 类 | `taskId` 可追溯，不进入观察身份或标准化身份 | `ExecTaskStatus` 注释写明是 DEV_ONLY | OPEN | `ExecTaskIdentity`、`ExecTaskStatus`；R4 第 5 节 |
| 编排执行 | PipelineExecution、TaskExecution | 内存中的一次 `executionId`。调度目标包含执行状态，尚未实现 | 上下文只保留本次标识，不保留上一轮报文 | Core 的 `PipelineExecutionContext`、`PipelineRun` | Pipeline 调用阶段接口。不写数据库 | 与任务的基数没有已接受定义。`executionId` 不进入标准化身份 | `PipelineOutcome` 是内存结果 | OPEN | `PipelineExecutionContext`；调度文档「自研 Pipeline」 |
| 写入执行 | WriterExecution | 质量通过后的一次 `WriteResult`。正式 Doris 写入未授权 | 无持久生命周期 | Core 接口；Writer 有默认关闭的 HTTP 实现 | Worker 装配 | 与批次处置不是同一个对象 | 无正式写入状态机 | OPEN | `WriterStage`；工程当前状态第 2.1 节 |
| 重试 | Retry | DEV_ONLY 只判断测试任务能否再次进入 | 类注释写明不是正式恢复、接管或 fencing | `app-worker` 的 `DevOnlyRetryGuard` | 无独立存储 | 没有独立对象。正式同标签重试未授权 | 无正式状态 | OPEN | `DevOnlyRetryGuard`；提案第 18 节 |
| 失败记录 | FailureRecord | DEV_ONLY SQL 把失败类别和原因放在任务或尝试行上 | 无独立保留规则 | 无独立类型 | DEV_ONLY JDBC | 附属于 DEV_ONLY 任务或尝试，不证明正式一对多审计 | 无正式状态 | OPEN | B06-B-01 第 C 节；`DevOnlyExecSql` |
| 消费处置 | 无对应独立库表 | 内存中说明 Pipeline 结果。不表示 Offset 已提交 | 不落 MySQL | Core | Worker 的 Kafka 适配 | 不替代任务或批次 | `ConsumptionDisposition` 五个值 | 内存语义已实现。正式位点方案 OPEN | `ConsumptionDisposition`；`NonCommittingKafkaPoller` |
| 审计与执行记录 | 提案中的追溯，不是已接受表 | 提案第 17 节写任务终态在 MySQL 执行记录，并与批次处置分开；审计可以保存 `taskId`、尝试号、批次标签和处理时间 | 保留期限未决。物理表未决 | 未选定 | 未实现 | 这些字段不进入标准化身份 | 无 | OPEN。第 17 节不在第 19 节十项里 | 提案第 17、19 节 |

内容摘要是字段事实和标准化登记上的实验值。工程当前状态第 3.4 节禁止把它当成正式幂等键或正式列契约。它不是上表中的独立实体。

## 5. 实体关系分析

已接受、并且能写出基数的关系只有 R4 第 5 节里的这几条：

- 一条观察身份对应一条字段事实。
- `UNMAPPED` 或 `CONFLICT` 不产生标准化身份。
- 一条 `MAPPED` 字段事实可以对应多条标准化身份。多出来的是另一档规则版本，不是另一条字段事实。
- 同一观察身份或同一标准化身份，摘要相同则复用，不同则停止且不覆盖。
- `taskId`、`taskAttemptId`、`executionId`、`processingId` 不进入标准化身份。
- 标准批次和观察批次不共用一套父批次，也不混在同一张加载里。这是方案 A 的已接受边界。成员“至多一个批次”写在提案第 6 节；第 19 节的接受文字没有逐条重列这张唯一性表。本轮不把第 6 节整表升级成新的 Accepted 清单。

尚未接受、因此不能画成运行库关系的联系：

- 执行任务与编排执行是一对一还是一对多。
- 编排执行与写入执行如何对应。
- 重试、失败记录、审计记录是任务的子行、尝试的子行，还是不单独存在。
- 契约、契约版本、快照是配置实体还是只存在于调用方已经读入的内存。
- `rawPayloadRef` 到 ODS 全文是一条关联、历史指针，还是不建对象。

DEV_ONLY 里已经同时存在 `dev_only_task`、`dev_only_exec_task` 和 `dev_only_json_field_task`。这是三套试验存储，不是三个已确认实体。把它们都放进 `mtx_v2_integration` 会造成重复建模。

## 6. 状态与生命周期分析

本轮不改变任何运行链路。下面两张图只复述已经能核对的边界。图中的规划中节点没有实现授权。

变更前，正式运行库没有已确认的写入链路。已有的是内存编排，以及默认关闭的 DEV_ONLY 和 ODS 路径。变更后仍是这条边界。本轮没有新增、修改或复用到一条新的数据库调用。

当前内存编排：

```mermaid
sequenceDiagram
    participant Caller as 调用方 [复用]
    participant Pipeline as PipelineRun [复用]
    participant Stages as Connector Transform Quality Writer 阶段接口 [复用]
    Caller->>Pipeline: execute(PipelineInput)
    Pipeline->>Stages: 按内存阶段调用
    Stages-->>Pipeline: PipelineOutcome
    Pipeline-->>Caller: PipelineExecutionResult
```

已接受、尚未持久化的登记顺序：

```mermaid
sequenceDiagram
    participant Worker as 正式 Worker [规划中]
    participant Mysql as MySQL 运行库 [规划中]
    participant Doris as Doris [外部]
    Worker->>Mysql: 事务 A 只保存字段事实 [规划中]
    alt 质量未通过
        Worker-->>Worker: 不调用两个正式 Writer，不回滚已保存事实
    else 条件满足
        Worker->>Mysql: 事务 B 登记标准化身份和标准批次 [规划中]
        Worker->>Mysql: 观察副本批次另一次登记 [规划中]
        Worker->>Doris: 进入 INTENT 之后才可能按表加载 [规划中]
    end
```

节点清单：

| 节点 | 模块或位置 | 标记 | 职责 |
| --- | --- | --- | --- |
| 调用方 | 现有测试或 DEV_ONLY 入口 | 复用 | 触发一次内存编排。不是正式任务领取 |
| `PipelineRun` 与阶段接口 | `platform-core`，实现由 Worker 装配 | 复用 | 内存四阶段。不写正式运行库 |
| 正式 Worker | `app-worker`，正式长期运行未授权 | 规划中 | 将来装配事务 A、事务 B 和加载。本轮不实现 |
| MySQL 运行库 | 目标是运行时数据库。库表未确认 | 规划中 | 保存已接受的字段事实和标准化登记。物理表未授权 |
| Doris | OLAP，ADR-0005 | 外部 | 查询副本和按表加载。正式表未授权 |

对既有链路的影响：没有影响。DEV_ONLY 路径保持原样，不升成图中的正式 Worker。

已确认状态仍以 B06-B-01 第 F 节为准，本轮不新增状态名。需要单独记住的生命周期约束是：

- 字段事实一旦写下，质量失败不回滚，也不把 `MAPPED` 改成另一种金额状态。
- 标准化登记不保存标准值和 Writer 状态。标准值在 Doris 侧仍是未授权物理模型。
- `INTENT` 只表示发送前冻结。看见 `INTENT` 的一方不发送、不改成员。
- `PipelineOutcome`、`ExecTaskStatus`，以及 DEV_ONLY SQL 中的 `READY`、`CLAIMED`、`COMPLETED` 是三套不同词汇。正式任务状态机没有已接受定义。
- ODS 原文状态 `BODY_STORED`、`INDEXED`、`INDEX_FAILED`、`INDEX_UNKNOWN` 属于 ODS 链路，不是运行管理库的任务状态。

## 7. 并发、幂等、重试和恢复需求

下表只记录问题和所需决策。不选择隔离级别、锁、租约时长或恢复协议。

| 问题 | 已有证据 | 仍缺的决策 | 设计状态 |
| --- | --- | --- | --- |
| 多 Worker 并发领取任务 | 调度文档「到期接管」给出候选：Core 定义执行权端口，Worker 装配并扫描，正确性靠任务行条件更新。该段写明不是 ADR。DEV_ONLY JSON SQL 要求领取时状态为 `PENDING` 且完成时 worker 匹配 | 正式任务行是否存在；执行权端口是否接受 | OPEN |
| 任务租约与超时 | 提案第 19 节第 8 项：进入 `INTENT` 是冻结；发送权、租约和自动接管继续 OPEN。调度文档写明扫描间隔、租约时长和 misfire 都未选定 | 租约是否属于金额加载、任务领取，或两者都不是 | OPEN |
| 重复执行和幂等 | R4：同一身份摘要相同复用，不同则停止且不覆盖。`ExecTaskIdempotency` 只比较创建请求的内存键、类型和引用。`DevOnlyMysqlStore` 注释写明不是正式 Create-or-Get | 任务创建幂等是否采用与字段事实相同的规则 | OPEN |
| Task 与 PipelineExecution | R4 禁止 `taskId` 和 `executionId` 进入标准化身份。`PipelineExecutionContext` 只生成本次 UUID。二者如何关联没有类型 | 是否需要执行记录，以及一条任务有几次编排 | OPEN |
| 重试与失败记录 | `DevOnlyRetryGuard` 明确不是正式恢复。失败信息是 DEV_ONLY 列。提案第 18 节把同标签、同摘要重试标为待授权 | 失败是列、子记录，还是不持久化；哪些失败允许再试 | OPEN |
| 状态更新和审计 | 提案第 17 节允许审计保存任务、尝试、批次标签和处理时间，并写物理表尚未决定。IR-10 调查不是已接受 ADR | 审计对象是否存在，保留多久 | OPEN |
| 中断后的恢复 | 提案第 15 节的停止边界已进入第 19 节第 4 项。核对程序、发送权持久化和 `INTENT` 如何核实为 `UNKNOWN` 仍 OPEN。超时不能当成 Doris 未写入 | 谁核对，核对后允许什么 | OPEN。停止边界本身已接受 |
| 配置快照与执行结果 | 身份保存已固定的 `snapshotId`。选择第一份快照、校验失败能否跳过、重放由谁选快照，提案第 18 节仍待决策 | 快照目录是否持久化 | OPEN |
| 多版本契约与重放 | ADR-0004 只覆盖给定快照内的解析。提案第 16 节写显式重放使用新 `taskId`，是否换快照不代选。该节不在十项接受范围内 | 重放身份和快照选择 | OPEN |

调度文档还写明：Quartz 与 DolphinScheduler 不得重复调度同一任务；触发来源如何记入运行记录尚未设计。这不产生一张调度表。

## 8. 已确定设计及证据

本轮没有新的已确定设计。下面这些在审查前已经成立，审查后仍然成立。

| 设计 | 证据 | 不能推出 |
| --- | --- | --- |
| MySQL 8.0.46 是事务型目标，Doris 4.0.7 是 OLAP 目标 | ADR-0005；`docs/database/README.md` | 库表已建，或公司 DEV 自报版本已验收 |
| 十模块和依赖方向 | ADR-0002；当前 POM | 每个模块都有一张表 |
| 十项标准化逻辑模型 | 提案第 19 节；R4 第 5 节。接受日期 2026-12-01 | 物理模型、DDL、正式写入 |
| 字段事实权威在 MySQL，Doris 观察表是 `UNMAPPED` 与 `CONFLICT` 的查询副本 | 提案第 19 节第 2 项 | Doris 物理表已批准 |
| 事务 A、事务 B、观察副本登记不是同一个事务 | 提案第 19 节第 7 项 | 隔离级别和索引已经选定 |
| 质量未通过不调用两个正式 Writer，不回滚已保存事实 | 提案第 19 节第 9 项 | 正式质量规则已存在 |
| Core 不持有 JDBC 驱动，Pipeline 不依赖处理实现，Worker 装配 | ADR-0002；POM | `DevOnlyMysqlStore` 可以升成正式 Repository |
| 数据分层方向是 ODS、DWD、DIM、DWS、ADS | AGENTS.md 第 1 节 | 层间物理模型已设计 |
| 不采用 DDD，不增加第十一模块 | AGENTS.md 第 7、18 节 | 需要用聚合根表达上面的候选实体 |

## 9. OPEN 决策及其影响

B06-B-01 第 H 节的 14 项继续有效。本轮不关闭任何一项，也不改写它们的推荐方向。对逻辑模型范围有直接影响的是：

| 决策 | 挡住什么 | 不挡住什么 |
| --- | --- | --- |
| H1 隔离级别、唯一索引和锁 | 两张身份表的 DDL | 已经接受的逻辑键 |
| H2 规则版本的非 NULL 编码 | 标准化身份的可执行唯一约束 | 两个状态集合已经分开 |
| H3 身份字符串字节上限和索引预算 | 完整身份唯一键能否建立 | 逻辑四段和两个规则状态 |
| H4 ContentDigest 正式契约 | 摘要列。列一旦进入 DDL 就会变成契约 | DEV_ONLY 实验代码可以继续存在，不新增调用方 |
| H7 快照选择 | 快照注册表和重放选快照 | 身份中保存已经固定的 `snapshotId` |
| H8 原文关联结构 | 关联是不是独立对象 | 身份继续使用 `rawPayloadRef` |
| H9 批次、发送权、同标签重试 | 批次表和恢复 | `INTENT` 的冻结含义 |
| 正式任务、编排执行、审计是否需要持久化 | 任何任务库逻辑模型 | 金额身份模型。R4 已经把这些标识排除在标准化身份之外 |
| 调度执行权端口 | 多 Worker 领取和到期接管 | 金额登记的逻辑唯一性 |

提案第 18 节的其余待决项，包括 `RETIRED` 窗口、规则发布和金额编码目录，继续阻断对应实现。它们不改变第 19 节已经接受的身份公式。

## 10. 遗漏和风险清单

| # | 问题 | 影响 |
| --- | --- | --- |
| 1 | B06-B-01 没有引用提案第 17 节。该节写任务终态在 MySQL 执行记录并与批次处置分开，同时写明物理表未决 | 后续如果只读盘点，会漏掉“执行记录”这个 OPEN 候选，或者误把第 17 节当成已接受表 |
| 2 | B06-B-01 没有引用调度文档的到期接管。该段是候选分工，不是 ADR | 任务租约容易只从金额加载的 `INTENT` 理解，和 Worker 领取混成一件事 |
| 3 | 盘点按对象列出了三套 DEV_ONLY 任务表，但完成摘要没有单独警告它们不是三个正式实体 | 下一轮若按表名逐一映射，会重复建模 |
| 4 | 第 E 节列了很多 TBD 字段 | 读者可能把它当成即将执行的表结构。文首已经否认 DDL，后续引用时仍要带上这个边界 |
| 5 | 提案第 20 节与工程当前状态对 P2-02 是否已经启动的说法不一致 | 不影响“进程内登记不是 MySQL 持久化”。不要改一边来迁就另一边 |
| 6 | `DevOnlyRawMessageReceiver` 会提交单条 Offset，类注释否认正式位点方案。盘点只强调了不提交的消费处置 | 不能把这次 `commitSync` 写成 Kafka 正式方案，也不能因此新增 MySQL 位点表 |
| 7 | 公司 DEV 自报 MySQL 版本与 ADR-0005 不一致。该事实来自 B06-B-01 第 I 节，本轮没有重新连接 | 环境策略本轮不作定论，也不能用集成库探针代替版本验收 |
| 8 | `round-01` 中的 IR-10、执行权和金额配置调查数量很多 | 那些文档不是本轮候选实体的接受依据。提前吸收会把调查写成运行库模型 |

没有发现 B06-B-01 虚构了源码里不存在的 JDBC 类。抽查到的 `MysqlRawPayloadStore`、`MysqlOdsRawRepository`、`DevOnlyExecTaskStore` 都在 `platform-writer`。

## 11. 是否具备进入 MySQL 逻辑模型设计的条件

不具备进入一份统一的 MySQL 运行库逻辑模型设计。

已经具备的只有继续沿用 P2-01 已接受的两项逻辑职责：字段事实，以及标准化登记。它们的身份、状态集合、事务分开和质量失败不回滚，证据已经足够。这不是一份新的逻辑模型，也不包含物理列。

还不具备的原因：

- 任务、编排执行、写入执行、重试、失败记录和审计没有已接受的持久化职责。名称出现在代码或提案里，不能推出独立实体。
- 契约、契约版本和快照的正式存储被快照选择等 OPEN 项挡住。
- 批次处置和原文关联是否成为实体，提案第 19 节明确留着 OPEN。
- 即使只做已接受的两项，H1 至 H4 仍挡住可执行的唯一约束。逻辑模型设计如果提前写上列类型、索引或编码，就会把 OPEN 写成决定。

因此，下一轮不应以“补齐第 4 节全部候选实体”为默认范围。

## 12. 下一轮建议任务

建议只做范围决策，不建表，不改源码。

决策要回答一个问题：MySQL 运行库的下一份逻辑模型，是只覆盖已经接受的字段事实和标准化登记，还是必须同时定义执行任务。两条路都还没有被接受。

- 若只覆盖前两项，下一轮才决定规则版本的非 NULL 编码、身份列字节上限和索引预算。ContentDigest 继续保持实验契约。决策接受前不执行 `CREATE TABLE`。
- 若必须包括执行任务，先单独准备任务、编排执行和审计的决策记录。调度文档里的执行权端口不能直接当成该记录。金额身份模型不等待这张任务表。

在该范围决策作出之前，不起草统一 ER，不把 DEV_ONLY 表迁到 `mtx_v2_integration`，不启用 Doris Writer、Kafka 消费或 ODS ingestion。

## 完成边界

- 实际检查的代码限于第 1 节所列类型、POM 和两处 Kafka 消费类。没有全库逐行重审。
- 没有把本报告中的任何 OPEN 项改为 ACCEPTED。
- 没有数据库、源码、配置或环境操作。
- 没有提交 Git。
