# L0 工程基线

- 作用：AI 协作的工程级约束索引。一个会话开始时按需加载。
- 不是架构决策。与已接受 ADR 不一致时，以 ADR 原文为准，并修正本文件。
- 核对基线：`d96e390dd0439e9221112b84e25742181c7c5a6f`。
- 日期：2026-12-02。

本文件不复制 ADR 正文、源码、SQL、DTO 或测试。`trade-flow` 是旧系统证据，不是 MTX V2 已经具备的能力。已接受的逻辑设计不是物理表、DDL 或正式链路。

## 1. 工程定位和项目边界

| 项 | 摘要 | 来源 |
| --- | --- | --- |
| 名称 | MTX Data Platform，简称 MTX RDP。仓库 `mtx-data-platform` | [.cursor/rules/00-project-baseline.mdc](../../../.cursor/rules/00-project-baseline.mdc) |
| 坐标 | `groupId` 与包名 `com.mtx.rdp`。根 `artifactId` 是 `mtx-data-platform`，`packaging` 是 `pom` | 根 [pom.xml](../../../pom.xml)；规则 00 |
| 范围 | 面向连锁餐饮的统一数据平台，在本仓库从零建设 | [AGENTS.md](../../../AGENTS.md) 第 1 节 |
| 分层方向 | ODS、DWD、DIM、DWS、ADS。物理模型和层间规则尚未设计 | AGENTS.md 第 1 节 |

## 2. 当前技术架构基线

版本号以 ADR 和根 POM 为准。某个依赖是否已在类路径上，以该模块 POM 为准。`dependencyManagement` 里的坐标不等于已经进入类路径。

| 项 | 已核对的值 | 来源 |
| --- | --- | --- |
| JDK | 25。根 POM `java.version` 与 `maven.compiler.release` 为 25。Enforcer 要求 `[25,26)` | [ADR-0001](../../decisions/0001-technology-baseline.md)「结论」；根 `pom.xml` |
| Spring Boot | 3.5.16。只导入 BOM，不继承 `spring-boot-starter-parent` | ADR-0001「结论」；[ADR-0002](../../decisions/0002-v2-module-architecture.md)「技术基线」；根 `pom.xml` |
| MySQL 服务器 | 8.0.46 | [ADR-0005](../../decisions/0005-mysql-doris-storage-baseline.md)「决策」 |
| Doris 服务器 | 4.0.7。该决策不含驱动、连接池、DDL 或正式接入 | ADR-0005「决策」与范围 |
| 构建入口 | `./mvnw -B clean verify`。ADR-0001 里的 `mvn clean verify` 不改成未固定的 `mvn` | AGENTS.md 第 13、20 节 |
| Surefire | 3.5.4。根 POM 与两个应用都没有 `failIfNoSpecifiedTests`。没有 Failsafe 插件 | 根 `pom.xml`；`app-admin/pom.xml`；`app-worker/pom.xml` |

Redis 与 Flyway 未决策，不得默认引入。来源：ADR-0002「尚未决策或明确不在本阶段接入」。

## 3. 模块职责与依赖边界

模块名单和依赖方向的权威来源是 ADR-0002「决策内容」「决策约束」和依赖矩阵。根 `pom.xml` 的 `<modules>` 与这十个名字一致。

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

ADR-0002 的范围是模块边界，不是各模块的业务清单。下表只记录该 ADR 和它指向的 [scheduling.md](../../architecture/scheduling.md) 里已经写明的句子。`scheduling.md` 写明目标职责尚未实现的，不写成已实现。该文「到期接管」段写明不是已接受 ADR，不写入职责。

| 模块 | 核心职责 | 不承担的职责或依赖边界 | 权威来源 |
| --- | --- | --- | --- |
| `platform-common` | 职责待补充 | 不允许依赖其他内部模块。不从已删除的 `rdp-common` 复制 `Platform` 标识常量 | ADR-0002 依赖矩阵；「旧模块清理」 |
| `platform-core` | 通过抽象定义能力边界 | 不依赖 Spring、Kafka、JDBC、MyBatis、Quartz 或 Redis 的具体实现。只允许依赖 `platform-common`。将来的调度适配只能通过这里的抽象协作 | ADR-0002「决策约束」与依赖矩阵；scheduling.md「Quartz」 |
| `platform-messaging` | 职责待补充 | 只允许依赖 `platform-common`、`platform-core` | ADR-0002 依赖矩阵 |
| `platform-connector` | 职责待补充 | 只允许依赖 `platform-common`、`platform-core`。调度 API 不得进入本模块 | ADR-0002 依赖矩阵；「后果」 |
| `platform-transform` | 职责待补充 | 只允许依赖 `platform-common`、`platform-core`。调度 API 不得进入本模块 | ADR-0002 依赖矩阵；「后果」 |
| `platform-quality` | 职责待补充 | 只允许依赖 `platform-common`、`platform-core` | ADR-0002 依赖矩阵 |
| `platform-writer` | 职责待补充 | 只允许依赖 `platform-common`、`platform-core`。调度 API 不得进入本模块 | ADR-0002 依赖矩阵；「后果」 |
| `platform-pipeline` | 目标职责，scheduling.md 写明尚未实现：流程定义、节点组织、执行上下文、转换与质量检查的编排、写入的编排、执行状态和结果 | 只允许依赖 `platform-common`、`platform-core`。不依赖 Connector、Transform、Quality、Writer 的实现，也不依赖 Quartz 或 DolphinScheduler。Quartz 不负责这条 Pipeline | ADR-0002「决策约束」；scheduling.md「自研 Pipeline」「Quartz」 |
| `app-admin` | 职责待补充。已写明的入口类是 `com.mtx.rdp.admin.AdminApplication` | 与 Worker 独立部署，互不依赖。不在业务类里直接创建 Quartz `Scheduler` | ADR-0002「决策约束」「旧模块清理」；scheduling.md「演进」 |
| `app-worker` | 负责执行能力装配。已写明的入口类是 `com.mtx.rdp.worker.WorkerApplication` | 与 Admin 独立部署，互不依赖。允许依赖矩阵中列出的内部模块。不在业务类里直接创建 Quartz `Scheduler` | ADR-0002「决策约束」、依赖矩阵、「旧模块清理」；scheduling.md「演进」 |

跨模块约束：

| 约束 | 来源 |
| --- | --- |
| 不增加第 11 个模块。不恢复 `rdp-common`、`rdp-server`，也不把它们改名后加入聚合 | ADR-0002「决策内容」「决策约束」「旧模块清理」 |
| 同一任务不得由 Quartz 和 DolphinScheduler 重复触发。当前没有调度实现 | ADR-0002「后果」；scheduling.md 开篇 |
| `docs/architecture/module-plan.md` 不再作为 V2 模块名单 | [.cursor/rules/01-architecture.mdc](../../../.cursor/rules/01-architecture.mdc) |

## 4. 已确认的架构约束

- 未确认的表结构、接口契约和 Pipeline 节点不要写成已定稿。已接受的逻辑设计不等于 DDL 或正式写入。来源：规则 00。
- 不提交密钥、口令、Token、证书私钥或真实连接串。来源：规则 00；AGENTS.md 第 14 节。
- 不自动 commit 或 push，除非任务明确要求。来源：AGENTS.md 第 21 节。
- 冲突时停下，写出文件、章节和两边原文，不自行选边。来源：AGENTS.md 第 2 节；规则 05「冲突」。
- 当前阶段是否已实现、已测试或已授权，只读 [工程当前状态](../工程当前状态.md)。本基线不复制那份快照。

## 5. 关键 ADR 索引

只列适用范围。决策正文仍在 `docs/decisions/`。

| ADR | 状态 | 适用范围 |
| --- | --- | --- |
| [0001](../../decisions/0001-technology-baseline.md) | 已接受 | 初始化技术版本。不决定当前模块名单，不含 Pipeline、表结构或调度详细设计 |
| [0002](../../decisions/0002-v2-module-architecture.md) | 已接受 | 十模块和依赖方向。不含 Pipeline 节点、表结构或调度实现 |
| [0003](../../decisions/0003-unmapped-conflict-observation.md) | 已接受 | 未识别金额与冲突金额的观测。不含标准化算法、表结构或新执行状态 |
| [0004](../../decisions/0004-external-contract-version-resolution.md) | 已接受 | 固定快照内、金额路径提取之前的外部契约版本解析。不含表结构、索引、事务或 Java 实现 |
| [0005](../../decisions/0005-mysql-doris-storage-baseline.md) | 已接受 | MySQL 与 Doris 的服务器版本。不含驱动、连接池、DDL 或工程接入 |
| [0006](../../decisions/0006-nacos-config-center.md) | 已接受 | 配置来源、环境分层、命名和动态刷新边界。决策开篇写明不含当时那一轮的依赖引入、应用接入、Server 部署或密钥值 |

## 6. 代码质量与测试约束

质量纪律以规则 05 为准：不吞异常，不降低校验，关键行为要有测试，未跑的验证不得写成通过。需要外部 Kafka、Doris 或数据库的验证没有执行时，不得写成已通过。

测试分级以 [专项方案](../../investigation/cursor-token-optimization-final-plan.md) 第 8 节和当前 POM 为准。入口是 `./mvnw`。Failsafe 未启用，跨模块命令仍是 Surefire。

| 级别 | 命令 | 适用 |
| --- | --- | --- |
| 定向 | `./mvnw -B -pl <module> -Dtest=<TestClass> test` | 只构建列出的模块。反应器依赖从本地仓库解析 |
| 定向且要编译依赖 | `./mvnw -B -pl <module> -am test -Dtest=<TestClass> -Dsurefire.failIfNoSpecifiedTests=false` | 上游模块没有匹配测试时，仓库 POM 没有关闭失败，参数要写在当次命令上 |
| 模块 | `./mvnw -B -pl <module> -am test` | 该模块及其反应器依赖 |
| 跨模块 | `./mvnw -B -pl <a>,<b> -am test` | 所点模块及其依赖的并集 |
| 交付 | `./mvnw -B clean verify` | 准备把该单元写成通过之前一次 |

没有代码变化时，不把完整构建当作每轮固定动作。模块测试通过不能写成反应器通过。

## 7. Cursor 协作禁止事项

这些约束来自已评审的专项方案，不改变 ADR。

- 不把本文件或 L1 快照当成 ADR 的替代原文。
- 不把 L2（完整 ADR、设计、源码、测试、历史调查）放进始终加载的规则。
- 不创建 `.cursorignore` 来排除 ADR、架构文档、工程状态、源码、测试或仍有用的历史调查。
- 默认只读任务点名的文件。无路径、无理由时不做全仓库遍历或全局符号搜索，不重复读取未变化文件。
- 读完 L2 后可以写结论和来源。这不能写成原文已经从当前会话卸载。
- 没有独立交付物、文件边界和停止条件时，不创建子 Agent。子 Agent 不重复父 Agent 的全量构建。
- 不为了 Token 目标删掉必要架构约束，也不降低交付前的 `./mvnw -B clean verify`。

必要的跨模块核验仍然允许：先写路径和原因，再读必要行窗，并记入 L1。

## 8. 权威来源与冲突处理

不设一条适用于所有问题的线性优先级。先判断问题属于哪一类事实，再打开该类的来源。

| 事实类型 | 权威来源 |
| --- | --- |
| 已接受的架构决策 | 对应 ADR 正文 |
| 当前模块依赖声明 | 对应模块 POM |
| 当前工程实现状态、测试状态 | [工程当前状态](../工程当前状态.md)，以及可核对的命令输出、提交说明或验收记录 |
| Agent 协作和执行纪律 | [AGENTS.md](../../../AGENTS.md) 与适用的 `.cursor/rules/` |
| 稳定约束摘要和导航 | 本文件。它不能覆盖上表中的来源 |

同时成立的边界：

- ADR 接受一项决策，不表示当前代码已经实现、已经测试或已经获准写入。
- 模块 POM 里的依赖声明不能自动推翻 ADR 的架构约束。
- 仓库里已经有某项代码，不表示该项能力已经获得架构批准。
- ADR 里的历史现状句与当前 POM 不一致时，标为待核实，不改 ADR，也不由本文件选边。
- 两类事实冲突时，先写明问题属于哪一类、涉及的文件和两边原文，然后停止受影响的改动。不自行裁决。

## 9. 待核实

以下各项本文件不裁决。

| 事项 | 两边 | 本文件的处理 |
| --- | --- | --- |
| Core 与 Doris 客户端 | ADR-0002「决策约束」的禁令列表没有 Doris。同文「技术基线」只写当时「客户端和驱动未锁定，骨架不引入」。`platform-core/pom.xml` 排除 `org.apache.doris`。AGENTS.md 把 Doris 客户端写进 Core 禁令 | 禁令只引用 ADR 原句。POM 排除只作为构建事实。不把 Doris 补进 ADR 级禁令 |
| MySQL 驱动是否已在根 POM | ADR-0005「版本确定与工程接入」写根 POM 目前没有 MySQL 驱动或 Doris 客户端。`app-worker/pom.xml` 声明 `mysql-connector-j` | 类路径问题打开该模块 POM。不把 ADR 现状句改写成「已经正式接入」 |
| Nacos 依赖现状 | ADR-0006「现状」写核对当时没有导入 Spring Cloud BOM，十个模块 POM 都没有 Nacos 依赖。当前根 POM 有 `spring-cloud-alibaba.version`，`app-admin` 与 `app-worker` 声明 `spring-cloud-starter-alibaba-nacos-config`。决策正文允许客户端以后进入这两个应用，并排除服务注册与发现 | 不把「现状」节写成当前类路径，也不把 starter 已声明写成生产 Server 或正式配置已完成 |
| ADR-0004 开篇与后续设计文档 | ADR 开篇写接受时不修改列出的设计文档。AGENTS.md 第 20 节写后来的解析规则已与决策正文对齐，并要求不改 ADR 开篇。R15 快照选择措辞仍待决 | 不改 ADR，不在实现里选定「校验失败能否跳过快照」 |
| ADR-0001 的初始化现状句 | 正文有「尚无连接器模块」等句子，已知限制写 `mvn clean verify`。AGENTS.md 第 20 节要求模块名单以 ADR-0002 为准，构建用 `./mvnw` | 本文件只用 ADR-0001 的版本结论 |
