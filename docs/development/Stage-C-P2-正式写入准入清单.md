# Stage C / P2 正式写入准入清单

- 日期：2026-12-01。
- 状态：准入边界。不是实施批准，不关闭任何 IR，也不授权连接 Company 写入。
- 依据：已接受 ADR、Stage C 路线和当前代码。未决项保持 OPEN。

P1 只关闭了一次手动 DEV_ONLY 链路。`dev_only_result` 的列、分桶和副本不是正式表结构。正式 Doris 写入在本清单的 OPEN 项被单独决定，并且另有写入授权之前，不能开始。

当前没有一条已批准的正式写入时序。下面只标出边界，不把它写成实施方案。

```mermaid
sequenceDiagram
    participant Operator as 操作者 [外部]
    participant Dev as DevOnlyChainMain [复用]
    participant Memory as 内存编排 [复用]
    participant Formal as 正式 Doris 写入 [规划中]
    Operator->>Dev: P1 已执行的一次手动链路
    Operator->>Memory: P0 已验收的不落库编排
    Note over Formal: OPEN 项未关闭，且没有写入授权，不调用
```

| 节点 | 状态 | 职责 |
| --- | --- | --- |
| 操作者 | [外部] | 单独决定 OPEN 项，并另行授权写入 |
| `DevOnlyChainMain` | [复用] | 只代表已验收的 DEV_ONLY 单次链路 |
| 内存编排 | [复用] | 只代表不落库的 P0 结果 |
| 正式 Doris 写入 | [规划中] | 尚未获准实现或执行 |

对既有链路没有影响。本清单不修改代码、表或配置。

## 1. 标准化结果模型及字段定义

状态：OPEN。2026-12-01 的 [正式标准化结果模型设计提案](Stage-C-P2-01-正式标准化结果模型设计提案.md) 只是待确认提案，不是 Accepted。同日的 [ADR-0004 设计文档同步记录](Stage-C-P2-01-R1-ADR-0004设计文档同步记录.md)、[遗留文档冲突清理记录](Stage-C-P2-01-R1.1-遗留文档冲突清理记录.md)、[IR-18A 历史段落核验记录](Stage-C-P2-01-R1.2-IR-18A历史段落核验记录.md) 和 [架构审查报告](Stage-C-P2-01-R2-正式标准化结果模型架构审查报告.md) 都不接受该提案，也不授权正式 Doris 写入。[R2.1 身份登记专项审查](Stage-C-P2-01-R2.1-身份登记与多规则版本一致性专项审查.md) 只指出 R2 单登记不能同时表达两级身份，也不接受该提案，不关闭本项。[R2.2 批次与观察事实审查](Stage-C-P2-01-R2.2-批次边界与观察事实存储闭合审查.md) 只建议按目标表分批，并把 MAPPED 字段事实放在 MySQL。它不接受该提案，也不关闭本项。[R3 提案修订记录](Stage-C-P2-01-R3-正式标准化结果模型提案修订记录.md) 已把这些建议写入提案正文。[R3.1 一致性修订记录](Stage-C-P2-01-R3.1-正式标准化结果模型一致性修订记录.md) 只拆开事务 A 与事务 B，并补上批次冻结、质量准入和分字段的规则版本状态。提案仍待架构师评审，不是 Accepted，也不关闭本项。IR-18A 改为已核对只表示文档规则已经分类，不关闭本清单。P2-02 尚未启动。

[Stage C 第一轮架构骨架落地路线](Stage-C-第一轮架构骨架落地路线与端到端链路规划.md) 第 8.1 节仍把正式写入记录和列类型列为必须阻断项。[P0 实施记录](Stage-C-P0-单次内存编排实施记录.md) 也写明，进入真实 Doris 写入前要单独决定写入记录和列类型。

[Doris 结构化结果 Writer 实现报告](Doris结构化结果Writer实现报告.md) 里的五列指纹和 `mtx_rdp.pipeline_structured_record` 草案没有执行，报告自己把它写成待授权草案。那不是已接受的正式模型。正文列在该报告中仍要单独决策。

ODS 第一阶段的原文和索引是另一条已经验收的链路，不转成标准化结果模型。

## 2. 标准化规则版本和任务执行时的版本固定

状态：部分已决定，任务如何取得第一份快照仍是 OPEN。

[ADR-0004](../decisions/0004-external-contract-version-resolution.md) 已接受方案 C：在已经固定的快照内、金额路径提取之前解析外部契约版本。恰好一个修订才继续。零个或多个使用 `CONTRACT_VERSION_UNRESOLVED`，不生成字段结果，也不补造 `UNMAPPED`。任务一旦写下 `snapshotId`，重试只用这份快照。

[同步记录](Stage-C-P2-01-R1-ADR-0004设计文档同步记录.md) 复核后，06-03-02-03、06-03-03-01 和 06-03-03-03 的契约版本解析规则已经与 ADR-0004 正文一致。ADR 开篇仍保留接受当时「尚未修订」的句子。第一份快照的几种措辞是否同义，以及校验失败时能否跳过快照，仍然 OPEN。

`parserVersion`、`normalizationRuleVersion` 和 `conversionRuleVersion` 是 Pipeline 设计中的独立字段。分配和发布仍 OPEN。它们不是 `contractVersionId`。R3 提案建议后两个版本进入标准化身份。R3.1 规定 `normalizationRuleVersion` 只有已分配、未分配，`conversionRuleVersion` 另有不适用。物理编码仍 OPEN。这些建议尚未接受。

ADR-0004 不包含 Java 实现。其后的内存编排只实现了「未提供外部版本则不读快照」和固定快照内的唯一解析。它不是金额提取，也不是正式规则版本发布。

## 3. 未知字段、冲突字段和异常数据

状态：金额观测有已接受边界，其余 OPEN。

[ADR-0003](../decisions/0003-unmapped-conflict-observation.md) 只覆盖已经形成的 `UNMAPPED` 与 `CONFLICT` 观测：两者都保留，运行时不从冲突候选里选择类型，冲突决定不可变，`CONFLICT` 不生成 `NormalizedAmount`。它不包含标准化算法、表结构或新的执行状态，也不表示这套观测已经编码。

非金额未知字段、字段缺失以外的异常分类，以及它们是否写入正式 Doris，都是 OPEN。不能用 DEV_ONLY 夹具成功代替这些边界。06-03-03-05 已按 ADR-0004 写明版本未确定不是 `UNMAPPED`。这不表示观测功能已经编码。

## 4. 数据质量规则、质量结果和失败处理

状态：内存编排的失败语义已实现，正式质量规则 OPEN。

P0 内存链路里，质量失败、拒绝或 `QUALITY_INDETERMINATE` 都不调用 Writer。`QUALITY_INDETERMINATE` 不能当成通过。当前结构检查只判断文本里是否有一段「字段名=非空值」，没有质量规则引擎。

这组语义只约束已落地的内存编排。正式规则的内容、结果是否落库，以及失败后的任务状态，都是 OPEN。

## 5. Doris 正式写入目标表、字段类型、分区和分桶

状态：OPEN。

ADR-0005 只接受 MySQL 8.0.46 与 Doris 4.0.7 两台服务器的目标版本。它不决定库、表、列、分区或分桶。Company 上已经观察到的 MySQL `8.0.4-rc-log` 和 Doris `doris-4.0.7-rc02` 是环境事实，不是表设计决定。

结构化 Writer 草案使用 `DUPLICATE KEY(execution_id)`、`HASH` 8 个桶，副本数仍是占位符，而且没有执行。DEV_ONLY 表是 `HASH` 1 个桶、实际副本分配为 3。两套都不能升格为正式设计。

## 6. 写入幂等键及重复写入语义

状态：OPEN。

DEV_ONLY 用 Kafka 位点唯一键避免同一位点再插一行，Stream Load 标签使用当次 `runId`。ODS 另有原文重复、元数据冲突和索引身份规则。两条规则都属于各自链路，不是正式标准化结果的幂等键。

正式写入重复时是拒绝、返回已有行，还是另建一行，本清单不决定。P2-01 提案写明 Duplicate Key 不是唯一性约束。R3 建议由 MySQL 逻辑登记阻止覆盖，并让标准表和观察表使用不同标签。该提案未被接受，隔离级别也未决，所以这里继续 OPEN。

## 7. 写入失败、结果未知和恢复处理

状态：OPEN。

结构化 Writer 的实现把部分成功和结果未知映射成带固定前缀的失败回执。该报告要求遇到 `Partial` 或 `Unknown` 时停止，不要换标签重跑同一批。这是那份实现报告里的停止条件，不是已经批准的恢复协议。

DEV_ONLY 在 Doris 核对失败时把测试任务记为 `FAILED`，但位点可能已经在插入 MySQL 后提交。这个顺序不能当成正式恢复设计。自动重试、人工核对和结果未知的判定仍是 OPEN。R3 提案写入了停止边界：成员跟随本表批次，不换标签，不连坐另一张表。R3.1 把进入 `INTENT` 定为发送前冻结，不设计自动接管。该提案未被接受。发送权、核对方法、宕机后的 `INTENT` 和同标签再试仍 OPEN。

## 8. MySQL 原文与 Doris 正式结果之间的状态关联

状态：OPEN。

P1 的关联只存在于 `mtx_rdp_dev_only`：原文、任务、执行记录和 `dev_only_result` 使用同一次测试标识。ODS 用 `ingestion_id` 关联原文和索引。二者都不是正式标准化结果与 MySQL 原文的关联方案。

正式结果是否保存原文引用、任务标识和快照标识，以及哪一侧是状态来源，都还没有决定。R3 提案建议结果身份使用 `rawPayloadRef`，完整原文仍留在 ODS，字段事实放在 MySQL，再用尚未确认的关联记录指向 `ods-raw:`。提案未被接受，关联记录的结构也未定，所以本项继续 OPEN。

## 9. DEV_ONLY 与正式环境的资源和配置隔离

状态：DEV_ONLY 测试边界已经存在；正式写入隔离仍要在实施前确认。

已经存在的边界：

- DEV_ONLY 只使用数据库 `mtx_rdp_dev_only`、Topic `mtx.dev-only.raw-message` 和消费组 `mtx.dev-only.raw-message-worker`。
- `scripts/run-devonly-chain.sh` 只启动 `DevOnlyChainMain`，不启动 `WorkerApplication`。
- 结构化 Writer 的实现拒绝写入 `mtx_rdp_dev_only`。
- Pipeline 不依赖 Writer 实现，正式装配仍应留在 Worker。

尚未决定的是正式库、正式表、正式 Topic、正式账号和正式 BE 允许名单。本清单不挑选这些值。P1 使用的 BE 允许名单只属于那次 DEV_ONLY 运行，不自动成为正式配置。

## 10. 正式写入的验收与回滚边界

状态：OPEN。

没有已接受的正式写入验收样本、成功标准和回滚步骤。P1 的测试数据仍留在 DEV_ONLY 表中，清理范围不能扩大到正式数据。正式写入一旦被授权，也要单独写明失败时停止的位置，以及哪些记录允许删除。当前没有这项授权。

## 11. 关闭准入前不做的事

- 不把 DEV_ONLY 表、ODS 索引或结构化 Writer 草案当成正式表。
- 不执行正式 DDL、Stream Load 或正式 Worker。
- 不清理现有 DEV_ONLY 数据。
- 不用 GitHub Actions 的 ACL 失败或本地构建结果代替上述决定。
- 不把 P2-01 提案、R3 修订或 ADR-0004 文档同步写成 P2-02 已经启动，也不把 DEV_ONLY 验收写成正式写入授权。
