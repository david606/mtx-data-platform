# MTX Data Platform AI Agent 指南

本文件是任意 AI Agent 的仓库级入口。它不替代已接受的架构决策，也不覆盖人类贡献指南或工具专属适配入口。Claude Code、Cursor、Codex 或其他 Agent 都以本文件为通用工程规则。工具专属文件只作入口，不复制、不修改本文件，也不建立第二套规则。

本文件中的工程纪律是对 AI Agent 的工作要求，不是新的 ADR。本文件不记录会过期的依赖现状、测试计数或阶段验收。

事实分为四类：已确认架构约束、当前实际实现、规划中的能力、待决策事项。已接受的设计、调查稿和规划都不是当前实现。

## 1. 工程身份与建设目标

MTX Data Platform（简称 MTX RDP）是面向连锁餐饮企业的统一数据平台，在本仓库从零建设。Maven `groupId` 与 Java 包名是 `com.mtx.rdp`。根工程 `artifactId` 是 `mtx-data-platform`，`packaging` 是 `pom`，版本是 `0.1.0-SNAPSHOT`。默认分支是 `main`。

旧系统 `trade-flow` 是现存系统，不是 V2 的既有实现。它的代码、表结构、字段和公式不能写成 V2 已经具备的能力。

数据分层方向是 ODS、DWD、DIM、DWS、ADS。物理模型、表结构和层间加工规则尚未设计，不能写成已实现能力。

## 2. 权威来源与决策变更

| 顺序 | 来源 | 职责 |
| --- | --- | --- |
| 1 | 状态为已接受的 ADR | 架构与技术基线的权威依据。摘要、索引和调查不能覆盖 ADR 原文 |
| 2 | [docs/architecture/](docs/architecture/) | 架构边界。模块名单以 ADR-0002 为准，不以历史规划为准 |
| 3 | [CONTRIBUTING.md](CONTRIBUTING.md) | 人类贡献者的分支、构建和 PR 约定 |
| 4 | 本文件 | 所有 AI Agent 的通用工程规则 |
| 5 | 工具专属入口，如 [CLAUDE.md](CLAUDE.md) 与 [.cursor/rules/](.cursor/rules/) | 只作入口。不得复制或覆盖通用规则 |

来源分工：

- [工程当前状态](docs/development/工程当前状态.md) 是实现、测试和授权状态的权威快照。
- [架构决策索引](docs/development/架构决策索引.md) 只做导航，不代替 ADR 或阶段决策原文。ADR 目录索引见 [docs/decisions/README.md](docs/decisions/README.md)。
- `docs/investigation/` 的历史调查和设计稿是证据。正式设计未入库前，不得写成已经实现的生产功能。不得为了减少 Token 删除这些证据。
- 金额处理的已接受决策只以 [ADR-0003](docs/decisions/0003-unmapped-conflict-observation.md) 和 [ADR-0004](docs/decisions/0004-external-contract-version-resolution.md) 的适用范围为准。

规则或文档冲突时：

1. 不覆盖 ADR，不改技术基线，不改模块依赖。
2. 不修改 ADR、架构文档、贡献指南或工具专属适配入口来消除冲突。
3. 记录涉及的文件、章节、两边的原句和影响。
4. 暂停受影响的变更，等待人工确认。

架构约束变化先新增决策记录，再改实现。不要改写已接受 ADR 来掩盖冲突。Proposed 或历史规划不能写成现行决策。不删除历史决策。代码变更如果改变已确认边界，要同步相应文档。只改文档不能声称功能已经实现。

以下事项不得自行实施：模块数量、名称或依赖方向变化；Core 依赖基础设施；Pipeline 依赖具体处理实现或调度 API；Worker 或 Admin 的职责变化；技术基线替换或升级；核心任务模型、执行模型、持久化模型或数据处理生命周期变化；已确认公共接口和契约变化。先给出方案、影响分析和必要的 ADR，等待批准后再改代码。

下列事项不是新决策。受影响的实现暂停并报告，不选边：

- ADR-0004 开篇仍写接受时不修改列出的设计文档。后来的解析规则对齐记录见 [Stage-C-P2-01-R1-ADR-0004设计文档同步记录](docs/development/Stage-C-P2-01-R1-ADR-0004设计文档同步记录.md)。不要改 ADR 开篇。R15 快照选择措辞仍待决，不要选定「校验失败能否跳过快照」。调查与 ADR 正文不一致时，不选一边实现。
- ADR-0001 的初始化现状句不决定当前模块名单。模块名单以 [ADR-0002](docs/decisions/0002-v2-module-architecture.md) 和根 POM 为准。ADR-0001 继续只提供版本基线。

## 3. 技术基线

版本以 [ADR-0001](docs/decisions/0001-technology-baseline.md)、[ADR-0005](docs/decisions/0005-mysql-doris-storage-baseline.md) 和根 `pom.xml` 为准。存储服务器版本以 ADR-0005 为准。不要按互联网上的更新版本升级或替换技术栈。

`dependencyManagement` 中的坐标不等于已经进入类路径。某个依赖是否在类路径上，以当前模块 POM 和工程当前状态为准。不要把 DEV_ONLY 或 ODS 链路上的依赖写成正式库表接入。

Redis、Flyway 未决策，不要引入对应依赖。Nacos 的范围以 [ADR-0006](docs/decisions/0006-nacos-config-center.md) 为准，不要把服务注册与发现一并引入。

标准构建命令见 [CONTRIBUTING.md](CONTRIBUTING.md) 和 [local-build](docs/development/local-build.md)。使用仓库内的 Maven Wrapper：

```bash
./mvnw -B clean verify
```

ADR-0001 里的 `mvn clean verify` 不改成未固定的 `mvn`。只在其他 JDK 上通过，不算满足基线。

## 4. 模块边界与依赖

十个模块的名单、依赖矩阵和调度隔离以 ADR-0002 和 [scheduling.md](docs/architecture/scheduling.md) 为准。本文件不重复展开名单和矩阵。[module-plan.md](docs/architecture/module-plan.md) 是历史规划，其中的 `rdp-*` 名单不得作为当前实施依据。

不得增加第十一模块。不恢复 `rdp-common`、`rdp-server`，也不新增 `platform-persistence`、`platform-scheduler`、`platform-plugin`、`platform-gateway`、`platform-monitor`。普通代码组织用现有模块内的包解决。改变模块数量、名称或依赖方向，必须先有正式 ADR，获批后再改 POM。

依赖限制：

- `platform-common` 不依赖 Spring 或其他内部模块，不承载业务流程编排。
- `platform-core` 只依赖 `platform-common`，不依赖 Spring、Kafka、JDBC、MyBatis、Quartz、Redis 或 Doris 客户端。
- `platform-pipeline` 只依赖 `platform-common` 和 `platform-core`。它不依赖 Connector、Transform、Quality、Writer 的实现，也不依赖 Quartz 或 DolphinScheduler。
- `app-admin` 与 `app-worker` 互不依赖。
- Worker 负责执行能力装配。Core 只定义边界。Pipeline 负责编排，不负责装配，不把 Quartz 或 DolphinScheduler 当作执行引擎。
- Quartz API 不得进入 Pipeline、Connector、Transform、Writer。同一个任务不得由 Quartz 和 DolphinScheduler 重复调度。调度适配放在哪个现有模块，仍待详细设计。在已接受的适配设计之前，不要在应用里直接创建 Quartz `Scheduler`。

各模块已经实现的能力只以工程当前状态和对应源码为准。本文件不把已有实现写成尚未实现，也不把已有实现写成正式生产授权。已接受的逻辑设计不等于物理实现、DDL、数据库写入或正式链路授权。P2-01 的接受只覆盖 R4 第 5 节的十项逻辑模型。

## 5. 设计、证据与安全

使用 OOP，并遵守 SOLID、依赖倒置、接口隔离、单一职责、组合优于继承和显式依赖。

不采用 DDD。不要增加领域层、聚合根、仓储体系或额外分层。仓库里没有 DDD 模型，不要补造。不为单一稳定实现增加抽象，不预建没有调用方的扩展框架。

编辑 Java 或 Maven 时遵守 [.cursor/rules/02-java-development.mdc](.cursor/rules/02-java-development.mdc)。编码风格遵循《阿里巴巴 Java 开发手册》P3C，不切换到 Google Java Style，也不为执行 P3C 新增 Maven 插件。父 POM 未管理的第三方库，不要在子模块写版本。

详细的功能、可读性、异常和测试质量规则在 [.cursor/rules/05-code-quality.mdc](.cursor/rules/05-code-quality.mdc)。与该规则并存的安全纪律是：不吞异常，不用日志代替异常处理。日志、异常和文档不记录密码、Token、密钥、完整证件号、完整敏感报文或真实连接串。

没有执行的测试、构建或验收不得写成通过。不允许删除测试、削弱断言或无依据地跳过测试来获得通过。单元测试不能代替真实环境验收。测试计数和阶段结论只写在工程当前状态及相应报告中。

有代码或构建行为变化时，运行与变更相称的测试。准备把该变更写成通过之前，执行上一节的 `./mvnw -B clean verify`。任务明确只改文档、且没有代码或构建行为时，不把这次全量构建当作必做项。失败时记录命令、阶段和原因，并区分原有失败与本次变更引入的失败。不为了构建通过而修改无关代码、依赖或测试。

事务边界保持明确。消息消费、数据库事务和外部调用没有默认的统一原子性。未经批准，不要把物理唯一索引、锁策略、事务方案或持久化模型写进代码或 ADR。

不在代码、文档、配置、测试样例或提交中写入真实密码、Token、密钥、证书私钥或生产连接串。不提交生产敏感配置，不把真实用户数据或生产原始报文放进测试。示例配置使用占位符。未经单独授权，不连接 Company 环境，不执行正式数据库写入，不启动正式数据链路。仓库当前没有单独的安全 ADR。没有批准的设计时，不要自行发明认证、授权或加密方案。数据库脚本见 [.cursor/rules/03-database.mdc](.cursor/rules/03-database.mdc)。`sql/` 只放已经确认的结构变更。

不自动 commit 或 push。只有任务明确要求时才提交或推送。

## 6. 任务范围与读取

只解决当前任务，只改任务允许的文件。不顺手重构，不增加未经批准的依赖、模块或抽象。破坏性变更需要明确批准。不按历史聊天推断现状。

读取遵守：

1. Cursor 或其他工具已经自动注入本文件时，不再用 Read 读取全文。未自动加载时才读取。
2. 不要求每轮整篇读取工程当前状态。任务依赖实现、测试或授权状态时，只读相关章节。
3. ADR 只在任务涉及该决策时读取原文。
4. 历史调查报告默认不读取。任务给出路径，或必须核对原句时，才打开对应文件。
5. 任务已经指定文件时，不做无目的的全目录扫描。
6. 文件未变化且没有新的审查问题时，不重复读取相同内容。
7. 本轮修改过的文件允许再读，用于核验。
8. 不得因节省 Token 跳过任务点名的设计依据、关键代码和测试。没有读过的文档不得写成已核对。

发现状态矛盾、引用缺失、证据不足或设计冲突时，停止相关变更，并按第 2 节报告。

交付写明修改的文件、实际命令和结果、架构风险、未决事项，以及是否需要新的 ADR。没有执行的操作不得写成已执行。协作方式见 [AI 协作任务规范](docs/development/AI协作任务规范.md)。

既有文档里的旧节号仍指向本文件时：原第 7、18 节的 DDD 与第十一模块约束现在位于第 4、5 节；原第 13、14、21 节的构建、数据安全和不自动提交现在位于第 3、5 节；原第 20 节的 ADR-0004 待决项现在位于第 2 节，构建命令位于第 3 节。
