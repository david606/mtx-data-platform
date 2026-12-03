# B06-B-04-R 轨道 A 逻辑模型架构审查记录

- 日期：2026-12-03
- 性质：架构审查通过记录。不是 ADR，不构成新的 Accepted 逻辑决策，不修改 ADR-0004，不修改 P2-01 提案或 R4。
- 存放位置：`docs/investigation/`。导航见 [架构决策索引](../development/架构决策索引.md) 和 [docs/README.md](../README.md)。
- 审查基线：`6e6cab6a138dea62726a77c1a4e82a4c25a4b369`，分支 `main`
- 被审查文档：[B06-B-04](B06-B-04-track-a-field-fact-standardization-logical-model.md)
- 范围依据：[B06-B-03-D](B06-B-03-D-mysql-runtime-database-design-scope-decision-record.md) 第 4、8 节
- 本记录不授权物理模型、DDL、正式 MySQL 事务、Doris Writer、数据库连接或代码实施。不启动 B06-B-05。

## 1. 审查范围

审查对象是 B06-B-04 在基线 `6e6cab6a138dea62726a77c1a4e82a4c25a4b369` 上的逻辑模型说明，包括该提交对第 5、10、11 节的证据和边界修订。

审查核对的是说明是否复述已经接受的范围，以及是否把未关闭事项写成新决定。对照原文是：

- [P2-01 提案](../development/Stage-C-P2-01-正式标准化结果模型设计提案.md) 第 19 节
- [R4](../development/Stage-C-P2-01-R4-最终架构确认评审报告.md) 第 5 节
- [ADR-0004](../decisions/0004-external-contract-version-resolution.md) 中仍标为待决的快照选择措辞
- [工程当前状态](../development/工程当前状态.md) 与 [架构决策索引](../development/架构决策索引.md) 中和 P2-02、ContentDigest 有关的现有口径

本次不重审 P2-01 十项本身，不扩展 ADR-0004，不关闭 B06-B-01 的 H1–H4。

## 2. 审查通过的内容

1. B06-B-04 逻辑模型说明通过架构审查。
2. 观察身份、FieldFact、Standardization Registration 的逻辑职责和基数说明符合 P2-01 已接受范围。
3. 事务 A、事务 B、观察副本登记的逻辑边界说明通过。这三处仍是已接受的逻辑边界。说明中写明当前没有正式 MySQL 事务实现。
4. P2-02 状态口径差异已经解释。提案和 R4 的“尚未启动”与后来的类型、进程内登记 Implemented/Tested 可以同时成立。该解释不产生新决策。
5. 说明没有把 `taskId` 写入观察身份或标准化身份，也没有把轨道 A 写成依赖轨道 B 的任务表。

通过只表示这份说明可以当作 P2-01 已接受逻辑的复述来引用。它不新增身份公式、基数、状态语义或事务分离原则。

## 3. 仍然 OPEN 的事项

| 事项 | 审查后的状态 |
| --- | --- |
| ADR-0004 快照选择措辞 | 继续待决。本次不关闭，也不选择其中一句 |
| H1–H4 | 继续 OPEN |
| ContentDigest | 继续 DEV_ONLY。`SHA-256` 与 32 字节仍只是实验实现常量 |
| `versionFixKey` 是否持久化 | 继续未批准。它不是新的持久化对象 |
| 工程当前状态中的 P2-02 测试计数 | 继续待核实。审查没有重跑那些测试 |
| 批次表、ODS 关联、轨道 B、Admin 查询模型 | 继续不在本说明中，也未由本次批准 |

## 4. 明确不产生的授权

本次审查不批准：

- 物理模型、物理列、索引、约束、表结构或 DDL
- 正式 MySQL 事务
- Doris Writer 或正式 Doris 写入
- 新的 Repository 或正式 Writer
- 新的 ADR
- 新的 Accepted 逻辑决策
- B06-B-05 或任何物理模型设计的开工

P2-01 第 19 节十项的接受状态保持原样。B06-B-03-D 的分轨范围保持原样。

## 5. 审查日期与基线

| 项 | 值 |
| --- | --- |
| 审查日期 | 2026-12-03 |
| 审查结论 | 通过 |
| 基线分支 | `main` |
| 基线提交 | `6e6cab6a138dea62726a77c1a4e82a4c25a4b369` |
| 基线说明 | `docs(investigation): 补齐轨道 A 逻辑模型的审查证据` |
| 被审查文档 | B06-B-04 |
| 审查记录 | 本文件 |
