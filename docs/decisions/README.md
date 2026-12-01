# 决策记录

已接受的技术与结构决策放在本目录。替换基线组件前先新增记录，而不是只改依赖版本。

| 编号 | 标题 | 状态 |
| --- | --- | --- |
| [0001](0001-technology-baseline.md) | 初始化技术基线 | 历史决策。版本基线仍有效，模块结构不再作为 V2 目标 |
| [0002](0002-v2-module-architecture.md) | V2 十模块结构 | 已接受。V2 模块结构以本决策为准 |
| [0003](0003-unmapped-conflict-observation.md) | 未识别金额与冲突金额的观测处理 | 已接受。不替代 06-03-03-05 的字段和窗口细节 |
| [0004](0004-external-contract-version-resolution.md) | 外部契约版本解析与金额提取前置规则 | Accepted（已接受）。三份设计文档的解析规则已与决策正文一致。ADR 开篇仍保留接受当时「尚未修订」的句子。快照措辞差异仍待决 |
| [0005](0005-mysql-doris-storage-baseline.md) | MySQL 与 Doris 存储基线 | 已接受。MySQL 8.0.46 与 Doris 4.0.7 是目标服务器版本。驱动、库表和工程接入尚未完成 |
| [0006](0006-nacos-config-center.md) | Nacos 配置中心 | 已接受。配置来源和刷新边界已确定。客户端依赖、JDK 25 启动验证和 Server 部署尚未完成 |
