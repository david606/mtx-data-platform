# 文档索引

本目录记录 MTX Data Platform 已经确认的约束，以及后续设计的存放位置。没有经过确认的详细设计不写入这些目录。

| 目录 | 用途 | 当前状态 |
| --- | --- | --- |
| [architecture](architecture/) | 模块边界、依赖方向、调度职责 | 已写入初始化阶段确认的结构 |
| [design](design/) | 经评审的详细设计 | 尚无正式设计，目录仅作占位 |
| [database](database/) | 元数据与 Doris 的库表说明 | 尚无已确认模型 |
| [api](api/) | 对外或模块间接口说明 | 尚无已确认契约 |
| [development](development/) | 本地开发、构建和调试约定，以及工程准入评估 | 已写入 JDK 25 构建说明、[当前工程准入边界与下一阶段实施路线评估](development/当前工程准入边界与下一阶段实施路线评估.md)、[Stage C 第一轮架构骨架落地路线与端到端链路规划](development/Stage-C-第一轮架构骨架落地路线与端到端链路规划.md)、[Stage C / P0 单次内存编排实施记录](development/Stage-C-P0-单次内存编排实施记录.md)、[开发环境凭据整改记录](development/dev-environment-credential-remediation.md)、[Doris 结构化结果 Writer 实现报告](development/Doris结构化结果Writer实现报告.md)、[ODS 第一阶段模型与持久化链路实施报告](development/ODS第一阶段模型与持久化链路实施报告.md)、[Stage C / P1 DEV_ONLY 启动入口说明](development/Stage-C-P1-DEV_ONLY-启动入口说明.md) 和 [Stage C / P1 DEV_ONLY 启动入口整改与 Company 环境复核报告](development/Stage-C-P1-DEV_ONLY-启动入口整改与Company环境复核报告.md) 和 [Stage C / P1 DEV_ONLY 真实端到端链路验收报告](development/Stage-C-P1-DEV_ONLY-真实端到端链路验收报告.md) 和 [Stage C / P2 正式写入准入清单](development/Stage-C-P2-正式写入准入清单.md) 和 [Stage C / P2-01 正式标准化结果模型设计提案（Accepted，仅逻辑模型，2026-12-01）](development/Stage-C-P2-01-正式标准化结果模型设计提案.md) 和 [Stage C / P2-01-R1 ADR-0004 设计文档同步记录](development/Stage-C-P2-01-R1-ADR-0004设计文档同步记录.md) 和 [Stage C / P2-01-R1.1 遗留文档冲突清理记录](development/Stage-C-P2-01-R1.1-遗留文档冲突清理记录.md) 和 [Stage C / P2-01-R1.2 IR-18A 历史段落核验记录](development/Stage-C-P2-01-R1.2-IR-18A历史段落核验记录.md) 和 [Stage C / P2-01-R2 正式标准化结果模型架构审查报告](development/Stage-C-P2-01-R2-正式标准化结果模型架构审查报告.md) 和 [Stage C / P2-01-R2.1 身份登记与多规则版本一致性专项审查](development/Stage-C-P2-01-R2.1-身份登记与多规则版本一致性专项审查.md) 和 [Stage C / P2-01-R2.2 批次边界与观察事实存储闭合审查](development/Stage-C-P2-01-R2.2-批次边界与观察事实存储闭合审查.md) 和 [Stage C / P2-01-R3 正式标准化结果模型提案修订记录](development/Stage-C-P2-01-R3-正式标准化结果模型提案修订记录.md) 和 [Stage C / P2-01-R3.1 正式标准化结果模型一致性修订记录](development/Stage-C-P2-01-R3.1-正式标准化结果模型一致性修订记录.md) 和 [Stage C / P2-01-R4 最终架构确认评审报告（PASS）](development/Stage-C-P2-01-R4-最终架构确认评审报告.md) 和 [Stage C / P2-02 第二轮进程内登记审查记录](development/Stage-C-P2-02-第二轮进程内登记审查记录.md) 和 [Stage C / P2-02-R3 ContentDigest 契约设计提案（R3.1 修订，仍未接受）](development/Stage-C-P2-02-R3-ContentDigest契约设计提案.md) |
| [deployment](deployment/) | 部署拓扑与发布步骤 | 尚无已确认部署方案 |
| [operations](operations/) | 运行、告警和排障 | 尚无已确认运行手册 |
| [decisions](decisions/) | 架构与技术基线决策 | 已记录版本锁定、[Nacos 配置中心](decisions/0006-nacos-config-center.md) 和 [ADR-0007 MySQL 事务并发控制与身份唯一性（Accepted）](decisions/0007-mysql-transaction-concurrency.md) |
| [knowledge](knowledge/) | 工程整体认知、数据流、任务生命周期、存储与数仓、异常恢复、术语词典和餐饮业务实例 | 已写入 [00-工程只读调查清单](knowledge/00-工程只读调查清单.md) 至 [08-餐饮业务端到端实例](knowledge/08-餐饮业务端到端实例.md)，索引见 [README](knowledge/README.md) |

## AI 协作上下文

- 根规则：[AGENTS.md](../AGENTS.md)
- 当前状态快照：[工程当前状态](development/工程当前状态.md)
- 决策导航：[架构决策索引](development/架构决策索引.md)
- MySQL 运行库分轨范围：[B06-B-03-D](investigation/B06-B-03-D-mysql-runtime-database-design-scope-decision-record.md)。这是设计范围批准，不是物理模型或 DDL
- 轨道 A 逻辑模型说明：[B06-B-04](investigation/B06-B-04-track-a-field-fact-standardization-logical-model.md)。架构审查已通过，记录见 [B06-B-04-R](investigation/B06-B-04-R-track-a-field-fact-standardization-logical-model-review-record.md)。不是新的 Accepted 决策，不是物理模型或 DDL
- 轨道 A 的 H1 技术调查：[B06-B-05](investigation/B06-B-05-track-a-mysql-transaction-concurrency-investigation.md)。只调查事务隔离、唯一约束冲突和并发控制。H1 继续 OPEN，不是隔离级别、唯一索引、锁或 DDL 的决定
- 轨道 A 的 H1 决策准备：[B06-B-06](investigation/B06-B-06-track-a-h1-architecture-decision-preparation.md)。只比较候选并给出未批准的倾向。不关闭 H1，不是 ADR，不是物理模型或 DDL
- 轨道 A 的 H1 架构决策审查：[B06-B-07](investigation/B06-B-07-track-a-h1-architecture-decision-review.md)。架构负责人已确认并发控制方案 B 为首选候选进入正式审查；不是 ADR Accepted，不关闭 H1，不授权验证或实现
- 轨道 A 的 H1 验证准入审查：[B06-B-08](investigation/B06-B-08-track-a-h1-formal-decision-and-mysql-846-verification-admission.md)。定义 MySQL 8.0.46 隔离验证门槛、场景和验收证据；尚未授权数据库连接、SQL 或测试 DDL
- 轨道 A 的 H1 验证执行申请：[B06-B-09](investigation/B06-B-09-track-a-h1-mysql-846-verification-execution-authorization.md)。把验证拆分为 P0–P6 阶段，明确环境准入、V01–V12 范围和授权项；当前 PENDING_APPROVAL，不授权任何数据库操作
- H1 并发控制正式决策：[ADR-0007](decisions/0007-mysql-transaction-concurrency.md)。状态为 Accepted；逻辑并发控制规则已接受。MySQL 8.0.46 验证、物理模型、DDL、Batch 和正式实现仍需独立准入与授权
- 任务输入与报告规范：[AI 协作任务规范](development/AI协作任务规范.md)
- 工具适配入口：[CLAUDE.md](../CLAUDE.md)；工具专属规则只作入口，不复制或覆盖通用规则

代码中的包名、依赖和调度隔离需要与这里的约束一致。约束变化时先新增决策记录，再改实现。
