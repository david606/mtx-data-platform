# 决策记录

已接受的技术与结构决策放在本目录。替换基线组件前先新增记录，而不是只改依赖版本。

| 编号 | 标题 | 状态 |
| --- | --- | --- |
| [0001](0001-technology-baseline.md) | 初始化技术基线 | 历史决策。版本基线仍有效，模块结构不再作为 V2 目标 |
| [0002](0002-v2-module-architecture.md) | V2 十模块结构 | 已接受。V2 模块结构以本决策为准 |
| [0003](0003-unmapped-conflict-observation.md) | 未识别金额与冲突金额的观测处理 | 已接受。不替代 06-03-03-05 的字段和窗口细节 |
| [0004](0004-external-contract-version-resolution.md) | 外部契约版本解析与金额提取前置规则 | Accepted（已接受）。三份设计文档的解析规则已与决策正文一致。ADR 开篇仍保留接受当时「尚未修订」的句子。快照措辞差异仍待决 |
| [0005](0005-mysql-doris-storage-baseline.md) | MySQL 与 Doris 存储基线 | 已接受。MySQL 8.0.46 与 Doris 4.0.7 是目标服务器版本。MySQL 驱动已进入 `app-worker` 的既有 DEV_ONLY/ODS 链路；正式库表和正式接入尚未批准或完成 |
| [0006](0006-nacos-config-center.md) | Nacos 配置中心 | 已接受。配置来源和刷新边界已确定。应用接入和测试见 [Nacos 接入报告](../development/nacos-admin-worker-integration-report.md)；生产 Server 部署和正式配置仍未完成 |
| [0007](0007-mysql-transaction-concurrency.md) | MySQL 事务并发控制与身份唯一性 | Accepted（已接受，2026-12-03）。接受逻辑并发控制规则；H1 验证、物理模型与实现准入仍独立开放 |

跨 ADR 与阶段决策的导航见 [架构决策索引](../development/架构决策索引.md)。该索引不复制正文，也不改变任何 ADR 状态。
