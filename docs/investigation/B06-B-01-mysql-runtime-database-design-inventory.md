# B06-B-01 MySQL 运行库设计盘点

- 日期：2026-12-03
- 性质：只读盘点。不是 ADR，不接受物理模型，不授权 DDL。
- 存放位置：`docs/investigation/`。`docs/database/` 与 `docs/design/` 只收已确认模型；本盘点不写入那两个目录，也不新建 `round-xx`。
- 本轮没有连接数据库，没有执行 SQL，没有修改源码、配置、`.env` 或 `.env.local`。

## A. 执行基线

| 项 | 结果 |
| --- | --- |
| 仓库 | `/Users/waynegao/Workspace/projects/learn/mtx-data-platform` |
| 分支 | `main` |
| HEAD | `20dfc26edebc62cf748ee482ea12138f2f29c652` |
| 与上一轮 HEAD | 相同 |
| 工作区 | 干净，与 `origin/main` 一致 |
| 目标库 `mtx_v2_integration` | 已由前序任务准备。本轮没有对它执行 DDL 或 DML |

根 POM 聚合的模块：

1. `platform-common`
2. `platform-core`
3. `platform-messaging`
4. `platform-connector`
5. `platform-transform`
6. `platform-quality`
7. `platform-writer`
8. `platform-pipeline`
9. `app-admin`
10. `app-worker`

检查范围：

- [R4 评审报告](../development/Stage-C-P2-01-R4-最终架构确认评审报告.md) 第 5 节
- [P2-01 提案](../development/Stage-C-P2-01-正式标准化结果模型设计提案.md) 第 18、19 节
- ADR-0002、ADR-0003、ADR-0004、ADR-0005
- [工程当前状态](../development/工程当前状态.md)
- [P2-02-R10-B.1](../development/P2-02-R10-B.1-DEV_ONLY-JSON持久化决策.md)、[P2-02-R10-B.3](../development/P2-02-R10-B.3-Observation-Normalization持久化准备.md)
- [持久化物理模型专项设计调查](../development/持久化物理模型专项设计调查与方案比较.md)
- `sql/README.md`、`docs/database/README.md`、`docs/design/README.md`
- 当前十模块源码中的存储接口、JDBC SQL 和 `app-worker/src/main/resources/dev-only/` 脚本

`docs/investigation/round-01/06-03/06-03-02-03` 里有一组 `CREATE TABLE`。持久化专项调查写明那些配置表尚未冻结，本盘点不把它们收成候选运行表。

## B. 逻辑模型核验

P2-01 的接受记录在提案第 19 节，范围以 R4 第 5 节为准。接受日期是 2026-12-01。接受只覆盖逻辑模型，不授权物理模型、DDL、MySQL/Doris 写入或正式 Writer。

| # | 已接受内容 | 来源 | 状态 |
| --- | --- | --- | --- |
| 1 | 标准结果身份采用提案第 4 节，不退回只有四段的观察身份 | 提案第 19 节第 1 项；R4 第 5 节「两级身份」 | Accepted |
| 2 | MySQL 字段事实是 `MAPPED`、`UNMAPPED`、`CONFLICT` 的权威；Doris 观察表只是 `UNMAPPED` 与 `CONFLICT` 的查询副本 | 提案第 19 节第 2 项 | Accepted |
| 3 | 实际加载采用批次方案 A，不引入父批次，不混合两张表 | 提案第 19 节第 3 项 | Accepted |
| 4 | `UNKNOWN` 的停止边界按提案第 15 节执行；核对程序继续 OPEN | 提案第 19 节第 4 项 | Accepted；核对程序 OPEN |
| 5 | 结果身份使用 `rawPayloadRef`；到 `ods-raw:` 的关联记录继续 OPEN | 提案第 19 节第 5 项 | Accepted；关联记录 OPEN |
| 6 | 不把加载处置当成新的金额执行状态或新的错误码 | 提案第 19 节第 6 项 | Accepted |
| 7 | 事务 A 只保存字段事实；事务 B 才登记标准化身份和标准批次；观察副本批次是另一次登记；三者不并成一个事务 | 提案第 19 节第 7 项 | Accepted |
| 8 | 进入 `INTENT` 是发送前的冻结；发送权、租约和自动接管继续 OPEN | 提案第 19 节第 8 项 | Accepted；发送权 OPEN |
| 9 | 质量未通过时不调用两个正式 Writer，也不回滚已经保存的 MySQL 事实 | 提案第 19 节第 9 项 | Accepted |
| 10 | `normalizationRuleVersion` 只有已分配、未分配；`conversionRuleVersion` 另有不适用；物理编码继续 OPEN | 提案第 19 节第 10 项 | Accepted；物理编码 OPEN |

相关决策的适用范围：

| 文档 | 状态 | 对本盘点的边界 |
| --- | --- | --- |
| ADR-0002 | Accepted | 十模块和依赖方向。不含表结构 |
| ADR-0003 | Accepted | 未识别金额与冲突金额的观测。不含表结构 |
| ADR-0004 | Accepted | 固定快照内、金额提取前的契约版本解析。不含表结构、索引、事务或 Java 实现。快照选择措辞仍待决 |
| ADR-0005 | Accepted | MySQL 8.0.46 与 Doris 4.0.7 的服务器版本。不含 DDL 或正式接入 |
| R10-B.1 | 待架构审查 | DEV_ONLY JSON 物理表建议。不是已接受设计 |
| R10-B.3 | 实施停止 | 写明不能给出可执行 `CREATE TABLE` |
| 持久化物理模型专项调查 | 方案比较 | 不冻结物理模型，不授权 DDL |
| ContentDigest R3 提案 | 未接受 | 工程当前状态第 3.4 节：实验实现，不是正式契约 |

`sql/README.md` 写明当前没有已确认的元数据表或 Doris 表，目录中没有 `.sql` 文件。`docs/database/README.md` 写明库、表、分桶和字段尚未确认。

## C. 持久化对象清单

状态用词：Accepted、Proposed、Draft、OPEN、Implemented、DEV_ONLY。同一行可以同时是 Implemented 和 DEV_ONLY。

| 对象 | 所属模块 | Java 类型 | 当前实现 | 是否持久化 | 证据 | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| 观察身份 | `platform-core` | `ObservationIdentity` | 四段身份：`rawPayloadRef`、`snapshotId`、已提供的 `contractVersionId`、`fieldPath`。不含 `taskId` | 类型本身不访问数据库 | `ObservationIdentity.java` | Implemented。逻辑身份 Accepted |
| 字段事实 | `platform-core` | `FieldFact` | 内存对象。执行状态只有 `MAPPED`、`UNMAPPED`、`CONFLICT` | 正式库没有 Repository | `FieldFact.java`、`FieldExecutionStatus.java` | Implemented 类型。正式持久化 OPEN |
| 字段事实登记 | `platform-core` | `InMemoryIdentityRegistry` | 进程内 `ConcurrentHashMap`。注释写明进程退出后不能恢复 | 否 | `InMemoryIdentityRegistry.java` | Implemented，仅内存 |
| 字段事实 JDBC | `platform-writer` | `DevOnlyJsonTaskStore`、`DevOnlyJsonIdentitySql` | `INSERT` 到 `mtx_rdp_dev_only.dev_only_json_observation` | 有 DEV_ONLY SQL。仓库没有对应 `CREATE TABLE` 脚本 | `DevOnlyJsonIdentitySql.java` | DEV_ONLY。R10-B.1 未接受 |
| 标准化身份 | `platform-core` | `NormalizationIdentity` | 观察身份加两个规则版本状态 | 类型不访问数据库 | `NormalizationIdentity.java` | Implemented。逻辑身份 Accepted |
| 标准化登记 | `platform-core` | `NormalizationRegistration` | 只保存身份和 `ContentDigest`。注释写明不保存标准值、批次或 Writer 状态 | 正式库没有 Repository | `NormalizationRegistration.java` | Implemented 类型。正式持久化 OPEN |
| 标准化 JDBC | `platform-writer` | `DevOnlyJsonIdentitySql` | `INSERT` 到 `mtx_rdp_dev_only.dev_only_json_normalization` | DEV_ONLY SQL。无仓库内 DDL | 同上 | DEV_ONLY |
| 版本固定键 | `platform-core` | `VersionFixKey` | 观察身份、`taskId`、阶段 `NORMALIZATION` | R10-B.1 第 4 条写明本模型不持久化它。代码没有对应表 | `VersionFixKey.java`；R10-B.1 | Implemented 类型。不持久化是未接受决策中的建议，正式表仍 OPEN |
| 内容摘要 | `platform-core` | `ContentDigest`、`ContentDigestCalculator` | 实验计算。调用方在 DEV_ONLY 路径 | 不作为正式列契约 | 工程当前状态第 3.4 节 | DEV_ONLY。正式契约 OPEN |
| 原文引用 | `platform-core` | `RawPayloadRef` | UUIDv4。文本 36 字符，字节 16 | 类型不访问数据库 | `RawPayloadRef.java` | Implemented |
| 原文存储接口 | `platform-core` | `RawPayloadStore` | 抽象 | 接口本身不连接数据库 | `RawPayloadStore.java` | Implemented 边界 |
| 原文 JDBC | `platform-writer` | `MysqlRawPayloadStore` | 调用方传入表名。列是 `raw_payload_ref`、`payload_bytes`、`payload_length`、`payload_sha256`。类注释写明不提供正式库名或正式表名 | DEV_ONLY 探针脚本有表 | `MysqlRawPayloadStore.java`；`dev-only/raw-payload-probe.sql` | DEV_ONLY |
| ODS 原文接口 | `platform-core` | `OdsRawRepository` | 抽象 | 接口本身不连接数据库 | `OdsRawRepository.java` | Implemented 边界 |
| ODS 原文 JDBC | `platform-writer` | `MysqlOdsRawRepository` | 调用方传入 schema 和表名。拒绝 `trade_flow` 与 `mtx_rdp_dev_only` | 有写入实现。正式表未在 `sql/` 确认 | `MysqlOdsRawRepository.java`；ODS 第一阶段实施报告 | Implemented，不是正式运行库授权 |
| 固定快照 | `platform-core` | `ContractSnapshot` | 内存中的 `snapshotId`、契约家族和候选条目 | 不读存储 | `ContractSnapshot.java` | Implemented 类型 |
| 契约版本唯一性 | `platform-core` | `ContractVersionUniqueness` | 只在已给定条目中定位。注释写明不选择快照、不访问存储 | 否 | `ContractVersionUniqueness.java` | Implemented 纯逻辑。ADR-0004 正文不含 Java 实现 |
| DEV_ONLY 固定快照 | `platform-pipeline` | `DevOnlyFixedSnapshot` | 进程内测试快照。状态 `REGISTERED`、`PUBLISHED` | 不是配置中心 | `DevOnlyFixedSnapshot.java`、`DevOnlySnapshotStatus.java` | DEV_ONLY |
| JSON 任务快照副本 | `platform-writer` | `DevOnlyJsonTaskSql` | 副本列写在任务和契约子表，不是快照注册表 | DEV_ONLY SQL | `DevOnlyJsonTaskSql.java` | DEV_ONLY |
| 单次编排 | `platform-pipeline` | `SinglePassPipeline` | 内存四阶段。结果枚举 `PipelineOutcome` | 否 | `SinglePassPipeline.java`、`PipelineOutcome.java` | Implemented，仅内存 |
| 执行任务 | `platform-core` | `ExecTaskStatus` | 枚举注释写明是 DEV_ONLY 任务状态 | 状态类型不访问数据库 | `ExecTaskStatus.java` | DEV_ONLY |
| 执行任务 JDBC | `platform-writer` | `DevOnlyExecSql` | `mtx_rdp_dev_only.dev_only_exec_task`、`dev_only_exec_attempt` | 历史建表报告记录过 DDL。当前 `sql/` 和 `dev-only/` 脚本没有这两张表 | `DevOnlyExecSql.java` | DEV_ONLY |
| 早期 DEV_ONLY 链路 | `app-worker` | `DevOnlyMysqlStore` | 表名由库名前缀加上 `dev_only_raw_message`、`dev_only_task`、`dev_only_task_run` | 资源脚本有这三张表 | `DevOnlyMysqlStore.java`；`dev-only/mysql-schema.sql` | DEV_ONLY |
| 消费处置 | `platform-core` | `ConsumptionDisposition` | 内存结果。注释写明不表示 Offset 已提交 | 否 | `ConsumptionDisposition.java` | Implemented，仅内存 |
| 质量结果 | `platform-core` / `platform-quality` | `QualityResult`、`RequiredStructureCheck` | 内存检查 | 否 | `QualityResult.java`、`RequiredStructureCheck.java` | Implemented 最小检查。正式规则 OPEN |
| Doris 结构化写入 | `platform-writer` | `DorisStructuredRecordWriter` | HTTP Stream Load。默认不创建 | 不写 MySQL | `DorisStructuredRecordWriter.java` | Implemented 且默认关闭。正式表 OPEN |
| 重试 | `app-worker` | `DevOnlyRetryGuard` | 只判断 DEV_ONLY 测试任务能否再次进入。注释写明不是正式恢复或接管 | 不单独建对象 | `DevOnlyRetryGuard.java` | DEV_ONLY。正式重试 OPEN |
| 失败记录 | 无独立类型 | DEV_ONLY SQL 中的 `failure_category`、`failure_detail`、`failure_reason` | 列附在任务或尝试上 | 没有 `FailureRecord` 类型 | `DevOnlyExecSql.java`、`DevOnlyJsonTaskSql.java`、`DevOnlyMysqlStore.java` | DEV_ONLY 列。正式失败记录 OPEN |
| Admin 运行查询 | `app-admin` | 无 | `web-application-type: none`。没有 Controller、Repository 或 Mapper | 否 | `application.yml`；全库无 MyBatis Mapper | 未实现 |
| MyBatis | 根 POM | 仅 `dependencyManagement` | 没有模块把 starter 写入 `dependencies` | 否 | 根 `pom.xml` | 未实现 |

没有名为 Task、TaskExecution、ContractVersion、WriterExecution、Retry 或 FailureRecord 的正式持久化类型。上表只记录能够在源码或已接受文档中核对到的对象。

## D. 候选数据库表清单

候选表不是最终表。已接受文档没有给出正式物理表名。

| 候选表 | 业务职责 | 来源对象 | 主键候选 | 关联对象 | 生命周期 | 决策状态 |
| --- | --- | --- | --- | --- | --- | --- |
| 字段事实表，物理名 TBD | 事务 A 保存三种执行状态的权威事实 | `FieldFact`；提案第 19 节第 2、7 项 | 观察身份四段。文档未接受物理主键 | `rawPayloadRef`、`snapshotId`、`contractVersionId`、`fieldPath`。`taskId` 只追溯，不进身份 | 同一身份摘要相同则复用，不同则停止且不覆盖。R4「内容摘要与冲突」 | Accepted 的是逻辑职责。物理表 OPEN |
| 标准化登记表，物理名 TBD | 事务 B 登记标准化身份。不保存标准值 | `NormalizationRegistration`；提案第 19 节第 1、7、10 项 | 观察身份四段加两个规则版本状态。物理编码 OPEN | 必须先有字段事实。`UNMAPPED` 与 `CONFLICT` 不产生标准化身份 | 与字段事实不在同一个事务 | Accepted 的是逻辑职责。物理表 OPEN |
| 加载批次处置，是否独立成表 TBD | 先提交 MySQL，再按表 Stream Load，再回写本批处置。标准批次与观察批次标签不同，无父批次 | R4「按表分批」「无分布式事务」；提案第 19 节第 3、6、8 项 | 未接受 | 字段事实或标准化登记。Doris 表仍 OPEN | `INTENT` 是发送前冻结。`UNKNOWN` 只冻结本批 | OPEN。不能把处置值加成第四种金额状态 |
| `ods-raw:` 关联记录，是否独立成表 TBD | 从 `rawPayloadRef` 找到 ODS 全文 | 提案第 19 节第 5 项；提案第 18 节 | 未接受 | `RawPayloadRef`、ODS 原文 | 未定义 | OPEN。身份继续使用 `rawPayloadRef`，不因此建表 |

以下名称只存在于 DEV_ONLY 代码或资源脚本，目标库是调用方指定的 DEV_ONLY 库，通常写为 `mtx_rdp_dev_only`。它们不是 `mtx_v2_integration` 的正式候选，也不能升成正式契约。

| 已有 DEV_ONLY 名称 | 证据 | 仓库内 DDL |
| --- | --- | --- |
| `dev_only_raw_message` | `mysql-schema.sql`；`DevOnlyMysqlStore` | 有资源脚本 |
| `dev_only_task` | 同上。状态字面量含 `READY`、`CLAIMED`、`COMPLETED`、`FAILED` | 有资源脚本 |
| `dev_only_task_run` | 同上 | 有资源脚本 |
| `dev_only_raw_payload_probe` | `raw-payload-probe.sql`。脚本注释写明不是正式表 | 有资源脚本 |
| `dev_only_exec_task` | `DevOnlyExecSql` | 当前仓库脚本没有。历史建表报告记录过 `mtx_rdp_dev_only` 上的执行，本轮未复查数据库 |
| `dev_only_exec_attempt` | `DevOnlyExecSql` | 同上 |
| `dev_only_json_field_task` | `DevOnlyJsonTaskSql` | 无仓库内 `CREATE TABLE` |
| `dev_only_json_field_task_contract` | 同上 | 无 |
| `dev_only_json_field_task_mapping` | 同上 | 无 |
| `dev_only_json_observation` | `DevOnlyJsonIdentitySql` | 无 |
| `dev_only_json_normalization` | 同上 | 无 |

ODS 原文表由调用方传入。实施报告使用过 `mtx_rdp_ods.ods_raw_message`。`MysqlOdsRawRepository` 拒绝把 `mtx_rdp_dev_only` 和 `trade_flow` 当 ODS schema。这不是运行管理库的正式表，也不在 `sql/`。

## E. 字段设计盘点

没有已接受物理类型的项标为 TBD。不填写金额 `DECIMAL` 精度。

### 字段事实表

| 字段 | 类型候选 | NULL | 默认值依据 | 唯一约束候选 | 索引候选 | 证据 | 未决 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `rawPayloadRef` | Java 是 16 字节 UUIDv4。列类型 TBD | 身份要求非空 | 无正式默认值 | 身份四段共同唯一。R4：摘要相同复用，不同则停止且不覆盖 | TBD | `RawPayloadRef`、`ObservationIdentity` | 关联记录结构 OPEN。是否 `BINARY(16)` 只有 R10-B.1 建议，未接受 |
| `snapshotId` | Java `String`，不得空白。列类型与长度 TBD | 非空 | 无 | 同上 | TBD | `ObservationIdentity` | 字节上限未批准。R10-B.3 |
| `contractVersionId` | 必须是已提供的内部版本。列类型 TBD | 非空 | 无 | 同上 | TBD | `ObservationIdentity` | 未提供版本不进入字段事实 |
| `fieldPath` | Java `String`，不得空白。长度 TBD | 非空 | 无 | 同上 | TBD | `ObservationIdentity` | 字节上限未批准 |
| `executionStatus` | 只允许 `MAPPED`、`UNMAPPED`、`CONFLICT` | 非空 | 无 | 不单独唯一 | TBD | `FieldExecutionStatus` | 物理编码 TBD |
| `presence` | `ABSENT`、`PRESENT_NULL`、`EMPTY_STRING`、`NUMERIC_ZERO`、`NUMERIC_TEXT`、`OTHER_TEXT`。`NON_SCALAR` 不形成字段事实 | 非空 | 无 | 否 | TBD | `Presence` | 物理编码 TBD |
| `rawText` | Java `Optional<String>`。缺失与空字符串不是同一状态 | `ABSENT`、`PRESENT_NULL` 没有字面量 | 无 | 否 | 无已接受索引 | `FieldFact` | 字面量是否入库未审查。R10-B.3 |
| `mappingVersionId` | `MAPPED` 必须有。其他状态的引用规则在 `FieldFact.validateExecutionStatus` | 随状态变化 | 无 | 否 | TBD | `FieldFact` | 正式映射目录 OPEN |
| `conflictDecisionId` | `CONFLICT` 必须引用。正文存放位置 OPEN | 随状态变化 | 无 | 否 | TBD | `FieldFact`；提案第 18 节 | 决定正文表未决 |
| `proposedType` | `MAPPED` 必须有。`CONFLICT` 必须为空 | 随状态变化 | 无 | 否 | TBD | `FieldFact` | 金额编码目录 OPEN。不得写 `DECIMAL` 精度 |
| `contentDigest` | Java 拒绝 null 和空数组。32 字节不是类型不变量 | 当前类型非空 | 无 | 不替代身份唯一键 | TBD | `ContentDigest`；工程当前状态第 3.4 节 | 正式摘要契约 OPEN。不得做成正式幂等键 |
| `taskId` | 追溯字段，不进身份 | 类型要求非空白 | 无 | 否 | TBD | `FieldFact` | 正式任务表未定义 |
| `observedAt` | Java `Instant`。列类型 TBD | 类型要求非空 | 无 | 否 | TBD | `FieldFact` | 时区与精度 TBD |

### 标准化登记表

| 字段 | 类型候选 | NULL | 默认值依据 | 唯一约束候选 | 索引候选 | 证据 | 未决 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 观察身份四段 | 与字段事实相同 | 非空 | 无 | 与两个规则状态共同唯一 | TBD | `NormalizationIdentity` | 字节上限与索引预算 OPEN |
| 标准化规则状态 | 只有已分配、未分配。不得写成不适用 | 非空。未分配不是 NULL，也不是空字符串 | 无正式默认值 | 进入身份 | TBD | `NormalizationRuleVersion`；提案第 19 节第 10 项 | 物理编码 OPEN |
| 标准化规则版本标识 | 已分配时非空白 | 未分配没有版本标识，但是不能用 NULL 把未分配和其他状态并成同一个值 | 无 | 已分配时进入身份 | TBD | 同上；提案第 18 节 | 编码 OPEN |
| 换算规则状态 | 已分配、未分配、不适用。未分配和不适用不相等 | 非空 | 无 | 进入身份 | TBD | `ConversionRuleVersion` | 物理编码 OPEN |
| 换算规则版本标识 | 已分配时非空白。`NO_CONVERT` 只表示不适用，不是版本号 | 未分配和不适用都没有版本标识 | 无 | 已分配时进入身份 | TBD | 同上 | 编码 OPEN |
| `contentDigest` | 与字段事实相同的实验类型 | 类型要求非空 | 无 | 不替代身份 | TBD | `NormalizationRegistration` | 正式契约 OPEN |
| 标准值 | 当前类型明确不保存 | 不适用 | 无 | 无 | 无 | `NormalizationRegistration` 类注释 | 金额语义未冻结，本盘点不设列 |
| 批次或 Writer 状态 | 当前类型明确不保存 | 不适用 | 无 | 无 | 无 | 同上 | 批次处置 OPEN |

### 本盘点不给出字段的对象

加载批次、`INTENT`、`UNKNOWN`、发送权、原文关联、冲突决定正文、正式质量失败、正式 Writer 执行、正式重试。提案第 18 节或当前源码没有可执行列定义。

## F. 状态及生命周期

只记录源码或已接受文档中的状态名。

| 范围 | 状态 | 迁移或约束 | 来源 |
| --- | --- | --- | --- |
| 字段事实 | `MAPPED`、`UNMAPPED`、`CONFLICT` | `UNMAPPED` 与 `CONFLICT` 不产生标准化身份。质量未通过不回滚已保存事实，也不把 `MAPPED` 改成别的金额状态 | `FieldExecutionStatus`；提案第 19 节第 7、9 项 |
| 字段 presence | `ABSENT`、`PRESENT_NULL`、`EMPTY_STRING`、`NUMERIC_ZERO`、`NUMERIC_TEXT`、`OTHER_TEXT`、`NON_SCALAR` | 前六者里除 `NON_SCALAR` 外可以形成字段事实 | `Presence` |
| 标准化规则版本 | 已分配、未分配 | 没有不适用 | `NormalizationRuleVersion` |
| 换算规则版本 | 已分配、未分配、不适用 | 后两者不相等 | `ConversionRuleVersion` |
| 版本固定阶段 | `NORMALIZATION` | 只查找本任务已固定的版本，不进入对外身份 | `VersionFixKey.Stage` |
| DEV_ONLY 执行任务 | `PENDING`、`RUNNING`、`SUCCEEDED`、`FAILED` | `PENDING` 到 `RUNNING`；`RUNNING` 到 `SUCCEEDED` 或 `FAILED`；终态不能转出 | `ExecTaskStatus` |
| DEV_ONLY JSON 字段任务 | SQL 写明 `PENDING`、`RUNNING`、`FAILED`。完成语句的状态来自参数 | 领取要求当前是 `PENDING`；完成或失败要求当前是 `RUNNING` 且 worker 匹配 | `DevOnlyJsonTaskSql` |
| 早期 DEV_ONLY 测试任务 | SQL 写明 `READY`、`CLAIMED`、`COMPLETED`、`FAILED` | `READY` 可改为 `CLAIMED`；`CLAIMED` 可结束；`FAILED` 可再改为 `CLAIMED`；`COMPLETED` 被 `DevOnlyRetryGuard` 拒绝再次执行 | `DevOnlyMysqlStore`、`DevOnlyRetryGuard` |
| DEV_ONLY 快照 | `REGISTERED`、`PUBLISHED` | 发布不改变快照内容，只允许任务选择。不是生产发布状态 | `DevOnlySnapshotStatus` |
| 单次内存编排 | `INPUT_REJECTED`、`CONTRACT_VERSION_UNRESOLVED`、`CONNECTOR_FAILED`、`TRANSFORM_FAILED`、`QUALITY_REJECTED`、`QUALITY_FAILED`、`QUALITY_INDETERMINATE`、`WRITER_FAILED`、`SUCCEEDED` | 阶段失败后不进入后续阶段 | `PipelineOutcome` |
| 质量阶段 | `Passed`、`Rejected`、`Failed`、`Indeterminate` | 后三者都不是已经写入 | `QualityResult` |
| 消费处置 | `PIPELINE_SUCCEEDED`、`PIPELINE_REJECTED`、`PIPELINE_FAILED`、`ADAPTER_FAILED`、`INPUT_INVALID` | 不表示 Offset 已提交 | `ConsumptionDisposition` |
| ODS 原文 | `BODY_STORED`、`INDEXED`、`INDEX_FAILED`、`INDEX_UNKNOWN` | `BODY_STORED` 可到后三者；`INDEX_FAILED` 可到 `INDEXED` 或 `INDEX_UNKNOWN`；`INDEXED` 与 `INDEX_UNKNOWN` 不能再迁移 | `OdsIngestionStatus` |
| 加载处置 | 文档点名 `INTENT`、`UNKNOWN` | `INTENT` 是发送前冻结。`UNKNOWN` 只冻结本批。核对、租约和同标签重试仍 OPEN | 提案第 19 节第 4、8 项；第 18 节 |

三套 DEV_ONLY 任务状态不能并成一套正式状态机。正式质量失败状态机没有已接受的状态值。

## G. 模块访问边界

| 问题 | 当前事实 | 与 ADR-0002 |
| --- | --- | --- |
| 谁定义持久化接口 | `platform-core` 定义 `RawPayloadStore`、`OdsRawRepository`，以及 Pipeline 的 `WriterStage`。没有正式字段事实或标准化登记接口 | 符合 Core 定义抽象 |
| 谁实现 MySQL 访问 | `platform-writer` 有 `MysqlRawPayloadStore`、`MysqlOdsRawRepository`、`DevOnlyExecTaskStore`、`DevOnlyJsonTaskStore`。`app-worker` 的 `DevOnlyMysqlStore` 自己拼 DEV_ONLY SQL | Writer 实现存储符合边界。Worker 内直接持有一套 DEV_ONLY SQL，是现有 DEV_ONLY 路径，不是正式 Repository 设计 |
| Worker 如何装配 | `WorkerTaskExecutionConfiguration`、`OdsIngestionConfiguration` 在 `mtx.rdp.exec.enabled` 或 ODS 开关为 true 时打开连接。默认都是 false | Worker 负责装配，符合 ADR-0002 |
| Admin 如何查询 | 没有查询实现 | 没有越权依赖。也还没有运行数据读取能力 |
| Pipeline 依赖 | `platform-pipeline` 只依赖 `platform-common` 和 `platform-core` | 符合。Pipeline 不依赖 Writer 实现 |
| Core 依赖 | `platform-core` 只依赖 `platform-common`，并禁止 JDBC | 符合 |
| Admin 与 Worker | POM 互不依赖 | 符合 |
| MySQL 与 Doris | 已接受分工是 MySQL 保存字段事实权威，Doris 保存分析副本和按表加载。当前 Doris Writer 与 ODS 索引都不是正式表 | 分工来自 P2-01 第 2、3 项，物理表仍 OPEN |

没有发现 Pipeline 依赖 Connector、Transform、Quality 或 Writer 实现。没有 MyBatis Mapper。

## H. 未决决策清单

| # | 问题 | 影响表 | 影响字段 | 影响索引或约束 | 推荐方向 | 是否阻塞 DDL |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | MySQL 隔离级别、唯一索引类型和锁 | 字段事实、标准化登记 | 全部身份列 | 唯一键和锁 | 先按提案第 18 节单独立项，不在 DDL 里假定隔离级别 | 是 |
| 2 | 两个规则版本状态的物理编码 | 标准化登记 | 状态列和版本标识 | 身份唯一键。未分配、不适用不得并成同一个 NULL 或空字符串 | 编码方案单独接受后再写约束 | 是 |
| 3 | 身份字符串字节上限和 InnoDB 索引预算 | 两张身份表 | `snapshotId`、`contractVersionId`、`fieldPath`、规则版本标识 | 能否建立完整身份唯一键 | R10-B.3 已把此项列为停止原因。先定上限，再决定索引 | 是 |
| 4 | ContentDigest 是否入库、算法和长度 | 字段事实、标准化登记 | 摘要列 | 不得把摘要当成正式幂等键 | 保持 DEV_ONLY，不新增正式调用方 | 是。列一旦写入 DDL 就会变成契约 |
| 5 | 观察字面量是否入库 | 字段事实 | `rawText` | 无已接受唯一约束 | 未审查前不设正式列 | 是，如果 DDL 包含该列 |
| 6 | 金额标准类型和物理类型 | 字段事实的 `proposedType`；标准化登记明确不存标准值 | 不新增金额值列 | 不设 `DECIMAL` 精度 | 目录和精度接受前不建金额值列 | 是，对金额值列 |
| 7 | 快照选择，含校验失败能否跳过 | 快照目录。身份表只保存已经固定的 `snapshotId` | 选择规则不在身份列内 | 无 | ADR-0004 的 R15 保持 OPEN。不建快照注册表 | 阻塞快照注册表。不单独阻塞“只保存已固定 snapshotId”的逻辑 |
| 8 | `rawPayloadRef` 到 ODS 全文的关联结构 | 关联记录 | 列和历史指针 TBD | TBD | 提案允许此项继续 OPEN | 阻塞关联表 |
| 9 | 加载批次、`INTENT`、`UNKNOWN`、发送权和同标签重试 | 批次处置 | 状态和标签列 TBD | 标签是否可重试未授权 | 不把处置值加成金额状态 | 阻塞批次表 |
| 10 | 冲突决定正文和重放请求号 | 决定正文 | 存放位置 TBD | 重放去重 TBD | 字段事实只保留已经存在的决定引用 | 阻塞决定正文表 |
| 11 | 正式质量规则和失败后门禁 | 无已接受质量表 | 无 | 无正式状态机 | 继续使用现有四种质量结果，不另造状态 | 阻塞质量结果表 |
| 12 | Doris 正式表、幂等、恢复和回滚 | Doris 表，以及 MySQL 批次回写 | Writer 状态不在 `NormalizationRegistration` 中 | Unique Key 探针仍被集群强制单副本挡住 | 不把 `integration_probe` 或 `integration_probe_unique` 写成正式 Writer 验收 | 阻塞正式 Writer 表。不授权 MySQL 侧假装完成 |
| 13 | 正式账号、字符集、排序规则 | 所有正式表 | 字符串比较 | 唯一索引比较语义 | ADR-0005 只定服务器版本。`06-04-61` 仍是调查 | 阻塞把某个库上的实际字符集写成正式约束 |
| 14 | R10-B.1 是否接受 | DEV_ONLY JSON 各表 | 方案 A 的 `VARBINARY` 建议 | 完整身份字节，不用摘要代替身份列 | 未接受前不能把这些表迁到 `mtx_v2_integration` 当正式契约 | 是 |

推荐方向只表示下一次决策应该回答的问题，不是本轮作出的选择。

## I. 下一阶段实施顺序

### 可以直接实施

没有。`sql/` 没有已确认脚本。P2-01 的接受文本写明不授权 DDL。把 DEV_ONLY 表复制到 `mtx_v2_integration` 会把开发验证实现写成正式契约。

### 需要架构决策后实施

1. 关闭 H 的第 1、2、3、4 项后，才能起草字段事实表和标准化登记表。
2. 关闭 H 的第 6 项后，才能决定有没有金额值列。当前标准化登记类型不保存标准值。
3. 关闭 H 的第 8 项后，才能决定关联记录是独立表还是不建表。
4. 关闭 H 的第 9、10、11、12 项后，才能决定批次、决定正文、质量结果和 Writer 回写是否建表。

依赖顺序：字段事实逻辑身份已经存在，标准化登记依赖字段事实，批次回写依赖这两类登记和尚未存在的 Doris 正式表，关联记录依赖 `rawPayloadRef` 与 ODS 原文。这个顺序仍不是建表许可。

### 需要先完成 Java 接口设计

正式字段事实存储和正式标准化登记存储在 `platform-core` 还没有独立于 DEV_ONLY 的接口。按 ADR-0002，接口留在 Core，MySQL 实现留在 Writer，Worker 只装配。这一步本身也不授权 DDL。

### 需要外部基础设施配合

正式库表需要已决策的账号、字符集和排序规则。当前公司 DEV 实例自报 `8.0.4-rc-log`，与 ADR-0005 的 8.0.46 不一致。该差异要单独核实，不能把 `mtx_v2_integration` 上的一次探针写成版本验收。Kafka 仍没有生产、消费和 Topic 操作授权，运行库设计不依赖本轮 Kafka 操作。

## 完成摘要

1. 正式候选运行对象：4 个。其中 2 个有已接受的 MySQL 逻辑职责（字段事实、标准化登记），2 个是否独立成表仍 OPEN（加载批次处置、原文关联记录）。没有已接受的物理表名。
2. 已有 MySQL 写入实现：5 个类，全部是 DEV_ONLY 或 ODS，不是正式运行库。它们是 `MysqlRawPayloadStore`、`MysqlOdsRawRepository`、`DevOnlyExecTaskStore`、`DevOnlyJsonTaskStore`、`DevOnlyMysqlStore`。
3. 已接受逻辑中尚未有正式持久化实现的对象：字段事实权威库、标准化登记、加载批次处置、原文关联。Task、TaskExecution、Contract、Snapshot、PipelineExecution、WriterExecution、Retry、FailureRecord 都没有正式表。
4. 阻塞正式 DDL 的 OPEN 项：第 H 节 14 项。其中第 1 至第 4 项阻断两张身份表本身。
5. 可进入下一轮 DDL 的表：无。
6. 暂时不能建表的对象：第 D 节全部正式候选，以及全部 DEV_ONLY 表。DEV_ONLY 表已经服务 `mtx_rdp_dev_only` 路径，升到 `mtx_v2_integration` 仍缺少接受过的物理契约。
7. 下一轮最合理的任务：只做决策，不建表。决定字段事实和标准化登记的列编码、状态的非 NULL 表达，以及身份唯一索引的字节预算。决策接受之前，不在 `mtx_v2_integration` 执行 `CREATE TABLE`。
