# Cursor Token 优化专项 P0 只读审计

- 状态：调查报告。未接受，不修改规则、索引、代码、POM 或 ADR。
- 审计对象：当前工作区相对 Git HEAD `52d13ff4da670695a27e0778635a60c8c5db81ab`。
- 审计时间：2026-12-02。
- 结论先说：每轮固定注入的上下文里，最大且可核对的重复是 `AGENTS.md` 与 6 条 `alwaysApply: true` 规则同时加载；其中 `.cursor/rules/00-project-baseline.mdc`、`02-java-development.mdc`、`04-testing.mdc`、`08-configuration.mdc` 含有与当前 POM 和工程状态相反的句子。历史调查文档和超长对话里的重复读取，是已观察到的更大检索量，但不能换成 Token 百分比。

本报告不承诺节省比例。没有测量模型计费、索引器是否吃掉 `.gitignore`，也没有统计每次 `Read` 实际返回的字符数。

## 1. 审计边界

本轮只读，并新增本文件。未修改 Java、POM、`AGENTS.md`、`.cursor/rules/`、`.cursorignore`、ADR。未连接数据库，未执行生产操作，未 commit，未 push。

工作区在审计时不是干净树。已修改但未提交的文件包括 `platform-pipeline` 下若干 DEV_ONLY 类和测试。未跟踪目录包括 `app-worker/src/main/java/com/mtx/rdp/worker/devonly/json/`、`app-worker/src/test/java/com/mtx/rdp/worker/devonly/json/`，以及 `DevOnlyFieldIdentityRegistry.java`、`InMemoryDevOnlyFieldIdentityRegistry.java`。源码和文档数量用 `git ls-files`，对应当前 HEAD 已跟踪文件。`target/`、日志和目录体积用工作区扫描，因为生成文件不在 Git 里。

## 2. 实际检查的文件

规则与入口：

- `AGENTS.md`
- `CLAUDE.md`
- `.cursor/rules/00-project-baseline.mdc`
- `.cursor/rules/01-architecture.mdc`
- `.cursor/rules/02-java-development.mdc`
- `.cursor/rules/03-database.mdc`
- `.cursor/rules/04-testing.mdc`
- `.cursor/rules/05-code-quality.mdc`
- `.cursor/rules/06-git-commit.mdc`
- `.cursor/rules/07-sequence-diagrams.mdc`
- `.cursor/rules/08-configuration.mdc`
- `.gitignore`
- `docs/development/AI协作任务规范.md`
- `docs/development/工程当前状态.md`
- `docs/development/架构决策索引.md`（只统计体积）
- `docs/README.md`
- `docs/decisions/README.md`

依赖证据：

- 根 `pom.xml`（Spring Cloud Alibaba BOM）
- `platform-messaging/pom.xml`（`kafka-clients`）
- `app-worker/pom.xml`（`mysql-connector-j`、`spring-cloud-starter-alibaba-nacos-config`）
- `app-admin/pom.xml`（`spring-cloud-starter-alibaba-nacos-config`）

规模：`git ls-files` 全量路径，以及排除 `.git` 的工作区文件大小扫描。

Agent 记录：本机 Cursor 项目 transcript 中 7 个父对话目录、26 个 `.jsonl`。只统计其中的 `tool_use` 名称、路径和命令文本。不把 transcript 里的模型叙述当成仓库事实。

确认不存在的项目级文件：`.cursorignore`、`.cursorindexingignore`、`.cursorrules`、`.vscode/settings.json`。`.idea/` 存在，已被 `.gitignore` 忽略。

## 3. P0-01 规则体系

### 3.1 文件体积

字符数是 Python `len` 的 Unicode 码点数，含 frontmatter。字节数是 UTF-8。

| 文件 | 字符 | UTF-8 字节 | 行 | 触发 |
| --- | ---: | ---: | ---: | --- |
| `AGENTS.md` | 13179 | 24387 | 318 | 本会话作为工作区规则全文注入 |
| `CLAUDE.md` | 288 | 536 | 10 | 本会话全文注入 |
| `.cursor/rules/00-project-baseline.mdc` | 1980 | 3540 | 33 | `alwaysApply: true` |
| `.cursor/rules/01-architecture.mdc` | 1189 | 1899 | 39 | `alwaysApply: true` |
| `.cursor/rules/05-code-quality.mdc` | 867 | 2137 | 37 | `alwaysApply: true` |
| `.cursor/rules/06-git-commit.mdc` | 716 | 1508 | 42 | `alwaysApply: true` |
| `.cursor/rules/07-sequence-diagrams.mdc` | 689 | 1747 | 36 | `alwaysApply: true` |
| `.cursor/rules/08-configuration.mdc` | 1477 | 3401 | 51 | `alwaysApply: true` |
| `.cursor/rules/02-java-development.mdc` | 1845 | 3021 | 28 | `alwaysApply: false`，`globs: **/*.{java,xml}` |
| `.cursor/rules/03-database.mdc` | 463 | 969 | 15 | `alwaysApply: false`，`globs: **/*.{sql,yml,yaml}` |
| `.cursor/rules/04-testing.mdc` | 1211 | 2025 | 21 | `alwaysApply: false`，`globs: **/src/test/**/*.java` |

合计：9 条 Cursor 规则 10437 字符。其中 `alwaysApply: true` 为 6 条、6918 字符。带 glob 的 3 条、3519 字符。没有「仅按描述按需启用、且不带 glob」的规则。

本会话观察到的固定注入是：上述 6 条 alwaysApply 规则 + `AGENTS.md` + `CLAUDE.md`，合计 20385 字符。这是本会话系统上下文里的原文，不是历史对话的计费记录。历史会话是否同样全文注入，仓库内无法证明，标为待核实。

`CLAUDE.md` 本身符合单入口：只指向 `AGENTS.md`、工程状态、相关 ADR 和协作规范，并写明不建立第二套规则。

### 3.2 触发范围

| 范围 | 规则 | 实际效果 |
| --- | --- | --- |
| 每个 Cursor 对话 | 00、01、05、06、07、08 | 与任务无关也会进入上下文。本会话只是问候和本审计，仍然注入了提交说明规范和时序图规范 |
| 编辑或引用 `*.java` / `*.xml` | 02 | 在 Java 任务中再叠加一套模块矩阵和依赖禁令 |
| 编辑或引用 `*.sql` / `*.yml` / `*.yaml` | 03 | 范围与配置文件匹配，体积小 |
| 编辑或引用测试 Java | 04 | 在测试任务中再注入一套测试现状句子 |
| 所有 Agent | `AGENTS.md` | 协作规范要求每轮读取；Cursor 本会话又自动注入全文 |

`docs/development/AI协作任务规范.md` 第 5 节写明：通用规则只写在 `AGENTS.md`；`.cursor/rules/` 只作入口，不复制完整规则。当前 9 条规则都是完整规范，不是入口。这是两套规范，不是两份相同字节。

### 3.3 重复

主题重叠如下。句子多数不是逐字拷贝，所以不能删掉 Cursor 规则就当成已经去重。

| 主题 | `AGENTS.md` | Cursor 规则 | 重叠性质 |
| --- | --- | --- | --- |
| 项目名、JDK、Spring Boot、Kafka、Quartz、Doris、MyBatis-Plus、MySQL、JUnit、Nacos | 第 1、3 节 | `00` 全文 | 第二份技术状态。`00` 更旧 |
| 十模块、Core/Pipeline 边界、调度隔离 | 第 4、5、6、18 节 | `01` 全文；`02` 的依赖矩阵 | 模块名单和禁止项重复出现 |
| Java 包、依赖、日志、凭据 | 第 9、10、11、14 节 | `02` | Java 任务会第三次看到模块边界 |
| 测试位置、JUnit、Failsafe、`./mvnw -B clean verify` | 第 13 节 | `04` | 边界重复；现状句子冲突，见下节 |
| 异常、日志、最小变更、冲突时停止 | 第 7、10、11、15、16、19 节 | `05` | 质量纪律重复。`05` 明确服从 ADR 和 `01`/`02`/`04` |
| 配置优先、Nacos | 第 3 节的 Nacos 行 | `08` | 配置纪律主要在 `08`；Nacos 是否已进类路径两套说法冲突 |
| 提交说明格式 | 只有「不自动 commit」 | `06` | Cursor 侧独有，应保留 |
| 时序图 | 无对应章节 | `07` | Cursor 侧独有，应保留 |
| 数据库脚本目录 | 第 14 节指向数据库规则 | `03` | 短规则，glob 触发，重复有限 |

用户级提交规则也会要求 Conventional Commits 和 HEREDOC。那是 Cursor 用户配置，不在本仓库。它与 `06` 同时存在时，提交任务会看到两套提交步骤。本仓库不能修改用户规则。

### 3.4 过期句子和冲突

工程状态快照第 3.4 节已经记录 `00` 与 `04` 过期，并写明当时未改这些规则。本审计核对 POM 后，确认该判断，并补上 `02`、`08`。

快照原文：

> 现有 `.cursor/rules/00-project-baseline.mdc` 与 `.cursor/rules/04-testing.mdc` 是 Cursor 工具专属规则，仍含初始化阶段的当前状态句子，涉及 Kafka/MySQL/Doris/Nacos 依赖、测试范围和真实集成测试。它们与当前 POM、代码和本快照不一致。

对照：

| 规则原句 | 仓库证据 | 冲突 |
| --- | --- | --- |
| `00` 第 18 行：Kafka「当前骨架没有把它们写入模块依赖」 | `platform-messaging/pom.xml` 声明 `kafka-clients`。`AGENTS.md` 第 3 节写明该模块已声明 Kafka Client 3.9.2 | 固定注入的基线把已有依赖说成没有 |
| `00` 第 24 行：「不要引入驱动或写成已经接入」 | `app-worker/pom.xml` 声明 `mysql-connector-j`。`docs/decisions/README.md` 对 ADR-0005 写明驱动已进入 `app-worker` 的 DEV_ONLY/ODS 链路 | 与 ADR 索引和 POM 相反。正式库表仍未批准，这句后半不能整句保留 |
| `00` 第 26 行：「当前能力模块仍是骨架，不代表转换或流程已经实现」 | 快照第 2 节：P0 单次内存编排为 Implemented、Tested、Verified。仓库有 `SinglePassPipeline` 等实现和测试 | 把已验收范围说成骨架。快照同时写明这不是生产链路 |
| `00` 第 27 行：「根 POM 尚未导入，两个应用也尚未接入」 | 根 `pom.xml` 导入 `spring-cloud-alibaba-dependencies` `2025.0.0.0`。`app-admin` 与 `app-worker` 声明 Nacos config starter。ADR-0006 索引写明接入和测试见 Nacos 接入报告，生产 Server 未完成 | 「尚未导入 / 尚未接入」已过期。生产未完成仍然成立 |
| `02` 第 23 行：「连接器、转换、质量检查、写入、Pipeline 和调度都尚未实现」 | 同上，P0/P1/ODS 已有代码和测试。调度实现仍然没有 | Java 文件触发时会禁止把已有实现当成存在 |
| `02` 第 25 行：「不要引入驱动、连接配置或迁移依赖」 | 同 MySQL 驱动证据。Redis、Flyway 仍未决策 | 驱动禁令过期；Redis/Flyway 禁令仍有效 |
| `04` 第 13 行：「当前这两处测试只验证各自的 Spring 上下文能够在 JDK 25 上启动」 | `git ls-files` 有 `app-admin` 与 `app-worker` 测试 Java 共 40 个。其中包含 `NacosLocalFallbackTest`、`OdsKafkaIngestionTest`、`WorkerTaskExecutionTest`、`CompanyOdsAcceptanceTest` | 测试现状句子过期 |
| `04` 第 15 行：「当前没有真实集成测试」 | 快照记录 P1 Company DEV_ONLY 验收和 ODS 第一阶段 Company 验收。Failsafe 未启用仍然属实 | 「没有真实集成测试」与验收记录冲突。单元测试默认不连外部系统仍然属实 |
| `08` 第 47 行：「Nacos 依赖尚未进入类路径」 | 两个应用 POM 已声明 Nacos config starter | 与 `00` 第 27 行相同方向的过期句子，而且 `08` 是 alwaysApply |

`01`、`03`、`05`、`06`、`07` 没有发现与当前 POM 相反的现状句。`01` 的模块名单与 ADR-0002 一致。`05` 和 `06` 是纪律，不描述依赖是否已经接入。

`AGENTS.md` 第 3 节比 `00` 新，但它自称为快照，并指向 `docs/development/工程当前状态.md`。该状态文件头写快照 HEAD `5fdccd58873332d019016a9b4f6028d25ca3204a`。`git merge-base --is-ancestor` 确认它是当前 HEAD 的祖先。协作规范第 7 节写：HEAD 变化后旧快照失效。因此当前对话里同时存在三层状态：过期的 `00`、仍被注入的 `AGENTS.md` 第 3 节、以及按自身规则已经失效的状态快照。

### 3.5 会反复加载的配置

1. `alwaysApply: true` 的 6 条规则与 `AGENTS.md` 在每个 Cursor 任务同时进入上下文。
2. 协作规范第 2 节仍要求任务开始时读取 `AGENTS.md` 和整份工程状态。自动注入之后再读一遍 `AGENTS.md`，是同一文件的第二次加载。transcript 里显式 `Read AGENTS.md` 次数不多，见第 5 节；自动注入次数无法从 transcript 复原。
3. Java 或测试任务额外加载 `02` 或 `04`，模块边界会在 `AGENTS.md`、`01`、`02` 出现三次。
4. 没有 `.cursorignore`。生成目录是否进入语义索引，见第 4 节待核实项。

## 4. P0-02 工程上下文规模

### 4.1 HEAD 已跟踪文件

`git ls-files`：602 个文件。

| 类别 | 数量 | 字节 |
| --- | ---: | ---: |
| Java 主源码 `src/main` | 219 | 未按类再加总；工作区主源码扫描为 224 个文件、729276 字节，含未跟踪文件 |
| Java 测试 `src/test` | 85 | 工作区测试扫描为 88 个文件、850013 字节，含未跟踪文件 |
| Markdown | 246 | 已跟踪文档主体见下表 |
| `docs/decisions/*.md` | 7 | 44876，含 README。编号 ADR 为 0001 至 0006，共 6 份 |
| `docs/investigation/**/*.md` | 124 | 3122041 |
| `docs/development/**/*.md` | 76 | 1325228 |
| `docs/knowledge/**/*.md` | 10 | 344462 |
| `docs/architecture/**/*.md` | 2 | 9389 |

ADR 单文件：0004 为 17862 字节，0006 为 9239 字节，0002 为 5103 字节，0005 为 4628 字节，0001 为 4553 字节，0003 为 1914 字节。六份合计远小于 `docs/investigation/round-01`。

### 4.2 工作区生成物

排除 `.git` 后扫描到 1461 个文件、12069255 字节。其中：

| 路径 | 文件数 | 字节 | Git |
| --- | ---: | ---: | --- |
| `target/` | 826 | 4861655 | `.gitignore` 已忽略 |
| `build/` | 0 | 0 | 已忽略，当前没有 |
| `out/` | 0 | 0 | 已忽略，当前没有 |
| `.idea/` | 9 | 17978 | 已忽略 |
| `logs/nacos/` | 4 | 288920 | `*.log` 已忽略，目录里是未跟踪日志 |
| `app-worker/logs/nacos/remote.log` | 含在日志模式中 | 217229 | `*.log` 已忽略 |

最大的未跟踪文本是 `logs/nacos/remote.log`，281896 字节。其后是 `app-worker/logs/nacos/remote.log`，以及多个 `surefire-reports/TEST-*.xml`，单文件约 140–157KB。这些不是源码。

### 4.3 最大的 30 个工作区文件

含未跟踪生成文件。字节为文件大小。

| 字节 | 路径 |
| ---: | --- |
| 281896 | `logs/nacos/remote.log` |
| 217229 | `app-worker/logs/nacos/remote.log` |
| 156588 | `app-worker/target/surefire-reports/TEST-com.mtx.rdp.worker.NacosLocalFallbackTest.xml` |
| 150054 | `docs/investigation/round-01/06-DB-01-06trade-flow 生产数据库实际结构核验与 DDL 差异报告.md` |
| 149735 | `app-admin/target/surefire-reports/TEST-com.mtx.rdp.admin.NacosLocalFallbackTest.xml` |
| 141930 | `app-worker/target/surefire-reports/TEST-com.mtx.rdp.worker.WorkerEnvironmentProfileTest.xml` |
| 141201 | `app-admin/target/surefire-reports/TEST-com.mtx.rdp.admin.AdminEnvironmentProfileTest.xml` |
| 139176 | `docs/investigation/round-01/06-03/06-03-03-06 MTX Data Platform V2 金额处理 Pipeline 集成与端到端处理设计.md` |
| 124238 | `platform-core/target/platform-core-0.1.0-SNAPSHOT.jar` |
| 114311 | `docs/investigation/round-01/06-03/06-03-02-03 MTX Data Platform V2 金额映射规则配置模型与版本管理设计.md` |
| 106257 | `docs/investigation/round-01/06-DB-01-02trade-flow MySQL 表结构清单.md` |
| 102786 | `docs/knowledge/07-工程完整术语词典.md` |
| 98006 | `platform-writer/target/platform-writer-0.1.0-SNAPSHOT.jar` |
| 90954 | `docs/investigation/round-01/06-04-11 MTX Data Platform V2 Worker Task Ownership 与并发执行控制专项设计.md` |
| 83001 | `docs/investigation/round-01/06-03/06-03-03-11 金额输入语义最终决策准备与方案比较.md` |
| 79770 | `docs/investigation/round-01/06-DB-01-03trade-flow Doris 表结构清单.md` |
| 75470 | `docs/development/IR-15-正式原文保存介质与保留策略专项决策准备.md` |
| 70162 | `app-worker/target/nacos-env-fallback-rejected/nacos/remote.log` |
| 70158 | `app-admin/target/nacos-env-fallback-rejected/nacos/remote.log` |
| 60902 | `docs/investigation/round-01/06-03/06-03-02-02 MTX Data Platform V2 四平台原始金额字段与标准金额类型映射设计.md` |
| 60403 | `app-worker/target/test-classes/com/mtx/rdp/worker/exec/WorkerTaskExecutionTest.class` |
| 56711 | `docs/investigation/round-01/06-03/06-03-01 MTX Data Platform V2 多平台订单金额领域模型设计.md` |
| 52050 | `docs/knowledge/01-工程整体概念模型.md` |
| 50440 | `docs/investigation/round-01/06-04/06-04-51 MTX Data Platform V2 IR-10 D7 并发幂等与物理唯一约束专项调查.md` |
| 48790 | `docs/investigation/round-01/06-03/06-03-03-02 MTX Data Platform V2 金额观测记录模型设计.md` |
| 48681 | `docs/investigation/round-01/06-04-19 MTX Data Platform V2 物理唯一约束与并发 Create-or-Get 专项设计.md` |
| 44817 | `app-worker/target/surefire-reports/TEST-com.mtx.rdp.worker.WorkerApplicationTest.xml` |
| 43832 | `app-admin/target/surefire-reports/TEST-com.mtx.rdp.admin.AdminApplicationTest.xml` |
| 42797 | `docs/investigation/round-01/06-04/06-04-28 MTX Data Platform V2 IR-09 Kafka 消费端接入设计与验收条件专项调查.md` |
| 42120 | `app-worker/src/test/java/com/mtx/rdp/worker/exec/WorkerTaskExecutionTest.java` |

已跟踪文件的前四名都在 `docs/investigation/round-01`，最大 150054 字节。ADR 没有进入前 30。

### 4.4 最大的目录

原始扫描会把每个父目录和 `com/mtx/rdp/...` 每一层都算进去，子路径字节重复计入父路径。下表保留测量到的前 20 个祖先目录，单位是该目录下文件字节总和。

| 字节 | 路径 |
| ---: | --- |
| 4905212 | `docs` |
| 3142529 | `docs/investigation` |
| 3023587 | `docs/investigation/round-01` |
| 3015031 | `app-worker`（含 `target`） |
| 2132011 | `app-worker/target` |
| 1325228 | `docs/development` |
| 1197115 | `platform-writer`（含 `target`） |
| 1057815 | `app-worker/target/surefire-reports` |
| 899717 | `docs/investigation/round-01/06-03` |
| 822360 | `docs/investigation/round-01/06-04` |
| 796238 | `platform-writer/target` |
| 770620 | `platform-core`（含 `target`） |
| 692224 | `app-admin`（含 `target`） |
| 656184 | `app-worker/src` |
| 590980 | `app-admin/target` |
| 580696 | `platform-core/target` |
| 514797 | `platform-pipeline` |
| 494670 | `app-worker/target/classes` |
| 477203 | `app-worker/target/test-classes` |
| 477203 | `app-worker/target/test-classes/com` |

去掉 `target`、`build`、`out`、`.idea` 后，文档仍是最大来源：`docs` 4905212，`docs/investigation` 3142529，`docs/development` 1325228，`docs/knowledge` 344462。`app-worker/src` 656184。`logs/nacos` 288920。

`docs/README.md` 的目录表列出 architecture、design、database、api、development、deployment、operations、decisions、knowledge。它没有把 `docs/investigation/` 列为已确认约束目录。这不能推出调查文档没有价值。它说明默认文档索引并不把这 3.1MB 当成现行规范。

### 4.5 三类文件

必须留在可检索范围内：

- `docs/decisions/` 全部 ADR 和 `README.md`。体积小，而且是架构权威。不要因为 0004 有 17KB 就排除。
- `docs/architecture/`。
- `AGENTS.md`、`CLAUDE.md`、`docs/development/工程当前状态.md`、`docs/development/AI协作任务规范.md`、`docs/development/架构决策索引.md`。
- 十个模块的 `src/main` 与 `src/test`。测试是行为证据，排除测试会直接降低代码任务的质量。
- 根 POM 和各模块 POM、`application*.yml` 中的已提交配置。

按任务路径读取，不作为每轮默认扫描对象：

- `docs/investigation/round-01/`，118 个 Markdown、约 3.0MB。历史调查和设计过程。任务点名时必须仍能打开。
- `docs/investigation/sc-1/`，5 个文件。
- `docs/development/` 里的阶段报告、审查记录和决策准备。当前状态文件只保留索引链接，正文仍是证据。不要整目录排除。
- `docs/knowledge/`，术语和概念模型，最大单文件 102786 字节。
- 单个大测试，例如 `WorkerTaskExecutionTest.java`，42120 字节。只在改执行链路时读。

可以安全排除出索引和 Agent 默认可见范围：

- `target/`、`build/`、`out/`、`*.class`、模块 jar、Surefire XML。
- `logs/`、`*.log`。
- `.idea/`、`*.iml`、`.DS_Store`。
- 已在 `.gitignore` 中的凭据和本地 env 文件。排除它们是安全要求，不只是 Token。

不要排除 ADR、架构文档、工程状态、协作规范和源码测试。

## 5. P0-03 Agent 工作流程

样本是本机 7 个父对话。空对话和本审计对话不代表开发任务。有实质工具调用的开发对话是 4 个，其中 3 个占了几乎全部读取。

统计口径：父对话 `.jsonl` 里 `type=tool_use` 的次数。`Read` 次数不是返回字节。大量读取带 `offset` 和 `limit`。子对话单独计数。当前审计对话的工具调用当时尚未完整写入 transcript。

| 父对话前 8 位 | 首条任务 | 用户消息数 | 父对话字节 | 父对话 Read | 不同路径 | `clean verify` 命令次数 | 子 Agent 数 | 子 Agent Read | 父子都读过的路径数 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `12f2da73` | 契约版本与原始金额提取，2026-11-24 起 | 240 | 6443340 | 806 | 123 | 10 | 9 | 172 | 43 |
| `e9232943` | 工程初始化，2026-11-22 起 | 156 | 3729603 | 879 | 336 | 40 | 5 | 293 | 119 |
| `2e8dd99c` | DEV_ONLY 原文完整性，2026-12-01 起 | 86 | 2596401 | 713 | 255 | 20 | 5 | 32 | 17 |
| `a0d496ec` | 数据平台概念模型 | 1 | 28130 | 21 | 20 | 0 | 0 | 0 | 0 |

四个父对话合计：`Read` 2422，`Grep` 1489，`Glob` 269，`Shell` 1383，`StrReplace` 2704。命令文本包含 `clean verify` 的 Shell 共 70 次，集中在前三个长对话（40、20、10）。

同一父对话内重复 `Read` 最高的路径：

- `12f2da73`：`06-03-03-06` 金额 Pipeline 设计 186 次；`06-04-11` 66 次；`06-03-02-03` 54 次；ADR-0002 14 次；ADR-0004 12 次。
- `2e8dd99c`：`DevOnlyJsonTaskStore.java` 20 次；`application-company.yml` 16 次；`工程当前状态.md` 8 次；`AGENTS.md` 3 次。同一对话里 `./mvnw -B -pl platform-writer,app-worker -am test` 连续出现多次，之后又有 `./mvnw -B clean verify`。
- `e9232943`：子 Agent 与父对话重叠 119 个路径。该对话还使用过未固定的 `mvn -B clean verify`，与现行 `./mvnw` 入口不一致。这是初始化阶段记录，不能当成当前标准。

`AGENTS.md` 的显式读取次数低于模块边界在规则中的出现次数。长对话仍然把同一份调查文档读了上百次。这是检索重复的直接证据。

子 Agent 与父对话读过同一路径，说明调查有重叠。本审计没有重放子 Agent 的任务说明，不能把重叠一律判成无效调查。

下面几项仓库不能证明，标为待核实：

- 每次 `alwaysApply` 在历史对话中的 Token 计费。
- Cursor 语义索引是否已经跳过 `.gitignore` 中的 `target/` 和 `*.log`。
- 长对话的后续轮次是否把全部历史重新送给模型。transcript 体积只证明对话很长。
- 测试失败之后的修改是否「没有目标」。重复的 Maven 命令证明构建被反复执行，没有给每次失败分类。
- 模型名称和单次任务的模型调用次数。transcript 的 `tool_use` 不是模型路由记录。

协作规范第 4 节已经要求不扫描整个 `docs/`、不重复读取未变化的大文档。长对话的读取次数说明这条规范没有落在实际检索上。

## 6. P0-04 优化方案

优先级只表示建议的实施顺序。P0 是先做，不是 Token 节省已经测量。

### A. 规则体系

- 当前问题：6 条规则与 `AGENTS.md` 每轮同时注入；`00`、`02`、`04`、`08` 的现状句与 POM、ADR 索引和工程状态冲突。协作规范禁止工具规则复制通用规则。
- 证据：第 3 节表格；工程状态第 3.4 节；本会话 20385 字符的固定注入。
- 建议：保持 `AGENTS.md` 为通用规则。把 `.cursor/rules/` 收成入口，不保留第二份技术状态。`00` 改为指向 ADR-0001、ADR-0002、根 POM 和工程状态，删掉「尚未接入 / 仍是骨架 / 不要引入驱动」这些现状句。`02` 删除「都尚未实现」和 MySQL 驱动禁令，保留包名、编码、Core 不依赖基础设施、Redis/Flyway 未决策。`04` 删除「只验证启动」和「没有真实集成测试」，保留测试位置、Failsafe 未启用、外部依赖测试必须显式开关。`08` 把「Nacos 依赖尚未进入类路径」改成「类路径以两个应用 POM 为准；生产 Server 和正式配置未完成」。`06`、`07` 改为按描述启用，不再 `alwaysApply: true`。`01`、`03`、`05` 若与 `AGENTS.md` 重复，缩成指针；`01` 的模块名单在收敛完成前可暂时保留，避免收口时把边界写丢。
- 副作用：规则变短之后，模型更依赖 `AGENTS.md` 和状态快照。若这两份也过期，错误会集中到一处，而不是被旧规则再放大。`07` 不再每轮注入后，纯问答任务不再带时序图要求；功能任务必须在任务文本里点名 `07`，否则可能漏图。
- 验证：改完后开一个不涉及提交和时序图的只读任务，确认上下文不再包含 `06`、`07` 全文。再开一个 Java 任务，确认看不到「能力模块仍是骨架」和「不要引入 MySQL 驱动」。用 `rg` 核对规则里不再出现与 `app-worker/pom.xml` 相反的依赖句子。跑与规则文本相关的架构测试；不把全量 `clean verify` 当成规则措辞的证明。
- 优先级：P0。先做。它同时减少重复注入和错误指令。

### B. 项目索引

- 当前问题：没有 `.cursorignore`。工作区里 `target/` 约 4.9MB，Nacos 日志约 0.3MB，调查文档约 3.1MB。生成文件已由 Git 忽略，调查文档是已跟踪历史。
- 证据：第 4 节。`.gitignore` 已包含 `target/`、`build/`、`out/`、`.idea/`、`*.log`。
- 建议：只把生成物、日志、IDE 目录和凭据模式写入忽略配置。ADR、`docs/architecture/`、工程状态、源码和测试不写入忽略。`docs/investigation/` 保持可按路径读取。默认任务禁止递归搜索该目录；任务书给出具体文件时才读。不要用「文件大」排除 `docs/decisions/` 或 `docs/knowledge/` 里仍被引用的术语文件。若 Cursor 只能用一种忽略文件，并且该文件会阻止显式读取，则调查文档不能放入其中。
- 副作用：生成物被挡住之后，不能再把 Surefire XML 当测试证据；证据应来自测试命令输出。调查文档若被误放进阻止读取的忽略文件，金额和 IR 任务会失去设计原文。
- 验证：忽略配置提交前，确认 Agent 仍能打开 `docs/decisions/0002-v2-module-architecture.md` 和一份点名的 `docs/investigation/round-01` 文件，并且不能把 `target/` 或 `logs/nacos/remote.log` 当源码检索命中。索引器对 `.gitignore` 的现行行为先做这一次核对，再决定生成物是否还要写进 Cursor 忽略文件。
- 优先级：P1。放在规则纠偏之后。索引行为有待核实，不能先删文档可见性。

### C. Agent 任务拆分

- 当前问题：一个父对话持续 86 到 240 条用户消息，并派生 5 到 9 个子 Agent。父子重复读取同一路径。
- 证据：第 5 节重叠计数。`12f2da73` 对同一设计文档 186 次 `Read`。
- 建议：一个父对话只做一个已授权结果。审查、实现、状态收口分成先后对话，后一个对话给出前一个的 HEAD 和文件清单。子 Agent 只在父任务写明「尚未读过的路径」时派出，并禁止重读父对话已经给出的 ADR 段落。任务输入沿用协作规范：目标、路径、允许修改范围、禁止项、验收。不要求 Agent 复述工程背景。
- 副作用：短对话会少一些跨天记忆，必须把决策写进仓库。这是现规范已经要求的。
- 验证：下一轮实现任务记录 `Read` 路径。同一 ADR 超过两次完整读取、或子 Agent 重读父清单中的文件，就视为这一条没有执行。
- 优先级：P1。

### D. 测试与构建

- 当前问题：三个长对话出现 70 次 `clean verify` 字样。`2e8dd99c` 在模块测试之后又跑全量 `clean verify`，中间还有重复的 `-pl platform-writer,app-worker -am test`。
- 证据：第 5 节命令计数。现行入口仍是 `./mvnw -B clean verify`，见 `AGENTS.md` 第 13 节。
- 建议：迭代时只跑受影响模块的测试，例如 `./mvnw -B -pl <module> -am test`，并写明测试类。交付前跑一次 `./mvnw -B clean verify`。失败后先保留失败测试名和断言，再改代码；不在没有新失败证据时重跑全反应器。不把 `target/` 里的 Surefire XML 当第二份日志再读进上下文。
- 副作用：模块测试通过不等于反应器通过。交接报告必须区分「模块测试已跑」和「全量 verify 已跑」。漏跑全量会降低质量，所以全量不能从交付标准里删掉。
- 验证：一次普通功能任务的命令记录里，全量 `clean verify` 不多于交付前一次；失败重跑应带同一个 `-Dtest=` 列表。对照 `AGENTS.md`，没有执行的命令不能写成通过。
- 优先级：P1。

### E. 对话上下文

- 当前问题：固定注入 20385 字符后，协作规范仍要求再读 `AGENTS.md` 和整份状态。状态快照 HEAD 已经落后于 `52d13ff4`。长对话 transcript 达到 2.6MB 至 6.4MB。
- 证据：第 3.5 节、状态文件头部、第 5 节字节数。
- 建议：Cursor 任务注明「`AGENTS.md` 已由工具注入则不再整文件读取」。工程状态只读与任务有关的章节；发现快照 HEAD 不是当前 HEAD 的祖先或与 POM 冲突时，报告冲突并停止受影响修改，不为对齐状态去扫 `docs/investigation`。功能对话在阶段交接时新开对话，并在首条消息写上 HEAD、已改文件和未决项。
- 副作用：不重读 `AGENTS.md` 的前提是注入内容完整。若某次工具没有注入，Agent 会漏规则。任务模板应写「未看到 `AGENTS.md` 时才读取」。状态快照过期时，少读不能替代更新快照。更新快照是独立文档任务，不在本审计里做。
- 验证：新对话的首轮工具日志不再出现对 `AGENTS.md` 的整文件 `Read`。状态文件被引用时带章节，而不是无 offset 地反复打开。
- 优先级：P0 与规则收口一起做。快照更新单独排期。

### F. 模型选择

- 当前问题：仓库和 transcript 的工具记录都不能证明哪一次调用用了哪一个模型，也不能证明子 Agent 使用了更贵的模型。
- 证据：无模型路由记录。待核实。
- 建议：在有测量之前，只定操作政策。纯检索、命名修改和已有测试的小修，使用当前可用的低成本模型。跨模块边界、ADR 冲突和并发语义，使用架构师指定的较强模型。不要为了「再调查一次」并行开启多个会重读同一 ADR 的子 Agent。
- 副作用：弱模型更可能漏掉边界。强模型任务必须仍受本仓库规则约束，模型档位不扩大授权。
- 验证：同一类任务记录模型名、是否派生子 Agent、以及父子重复路径数。没有这三项记录之前，不比较节省比例。
- 优先级：P2。

## 7. 实施顺序

1. 架构师确认第 3.4 节冲突。工程状态第 3.4 节已点名 `00` 和 `04`；本报告增加 `02` 和 `08`。
2. 只改 `.cursor/rules/`：去掉过期现状句，通用内容改成指向 `AGENTS.md`。`06`、`07` 取消 alwaysApply。不改 ADR，不改 `AGENTS.md`，除非发现指针目标错误。
3. 任务模板加上：已注入则不重读 `AGENTS.md`；调查目录不递归搜索；迭代用模块测试；交付前一次 `./mvnw -B clean verify`。
4. 核对索引器是否已忽略 `target/` 和 `*.log`。只有确认它们会被检索时，才新增忽略文件，并且只写生成物、日志、IDE 和凭据。
5. 下一轮长任务按对话拆分，并记录重复 `Read`。
6. 单独授权更新工程状态快照的 HEAD。那是状态一致性工作，不是本审计的 Token 配置。

## 8. 预计影响 Token 的环节

以下环节有重复加载或重复读取的证据。没有测量，不写百分比。

| 环节 | 已观察到的量 | 能否现在换算 Token |
| --- | --- | --- |
| 每轮 alwaysApply 加 `AGENTS.md` 加 `CLAUDE.md` | 本会话 20385 字符 | 不能。历史会话注入未核实 |
| 过期规则迫使任务再核对 POM 和状态 | `00`、`02`、`04`、`08` 的冲突句 | 不能。额外搜索次数随任务变化 |
| `docs/investigation/round-01` 反复打开 | 一个对话对单文件 186 次 `Read`；目录约 3.0MB | 不能。单次 `Read` 多带限制，未加总返回字节 |
| 父子 Agent 重复路径 | 三个长对话分别重叠 43、119、17 个路径 | 不能。未读子 Agent 返回正文 |
| 反复 `clean verify` | 70 次命令文本 | 这是构建时间。日志若再读进对话才会变成 Token，本次未统计日志回灌 |
| 长对话本身 | 三个 transcript 为 6.4MB、3.7MB、2.6MB | 不能。文件是本地记录，不是请求体 |

生成物约 4.9MB。只有索引器或 Agent 实际检索它们时才构成上下文。该项待核实。

## 9. 尚不能确认的问题

1. Cursor 现行索引是否自动排除 `.gitignore` 路径。
2. `.cursorignore` 与仅排除索引、仍允许按路径读取的配置，当前产品各是什么文件名、什么语义。在核实前不能把调查文档写入忽略列表。
3. 历史会话是否每轮注入全部 `alwaysApply` 规则。
4. 长对话每一轮携带多少历史。
5. 70 次 `clean verify` 里哪些是失败后的无目标重试。
6. 子 Agent 重叠读取里哪些是任务要求的交叉核对。
7. 模型档位和计费。
8. 工作区未提交的 DEV_ONLY 改动不属于本 HEAD 的已跟踪文件；本报告的 Java 数量以 `git ls-files` 为准。

## 10. 停止

本审计到此停止，等待架构师决定是否修改 `.cursor/rules/` 和索引忽略范围。未执行 `./mvnw -B clean verify`。本轮没有代码或构建行为需要该命令证明。
