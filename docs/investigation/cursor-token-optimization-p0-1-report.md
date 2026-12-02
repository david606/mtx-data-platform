# Cursor Token 优化 P0-1 规则收口报告

- 状态：待人工审查。本轮只改 `.cursor/rules/`，并新增本报告。
- 依据：`docs/investigation/cursor-token-optimization-audit.md`
- 对照基线：`151b3a6`（`docs(investigation): 记录 Cursor Token 优化只读审计`）
- 日期：2026-12-02

## 1. 结论

九条规则仍在。过期的依赖现状句已从 `00`、`02`、`04`、`08` 去掉。`alwaysApply: true` 从 6 条减到 3 条：`00`、`01`、`05`。

`06` 与 `07` 改为 `alwaysApply: false`，没有 glob。`08` 改为 `alwaysApply: false`，并用 `**/*.{java,yml,yaml}` 作为文件触发。Java、测试和数据库规则都保留。

本会话开始时注入的是修改前的规则。本轮没有新开 Cursor 对话，因此不能证明 `alwaysApply: false` 会按 `description` 被加载。`06` 和 `07` 的实际加载标为未验证。

## 2. Frontmatter

| 文件 | alwaysApply | 触发 |
| --- | --- | --- |
| `00-project-baseline.mdc` | true | 每轮 |
| `01-architecture.mdc` | true | 每轮 |
| `02-java-development.mdc` | false | `**/*.{java,xml}` |
| `03-database.mdc` | false | `**/*.{sql,yml,yaml}` |
| `04-testing.mdc` | false | `**/src/test/**/*.java` |
| `05-code-quality.mdc` | true | 每轮 |
| `06-git-commit.mdc` | false | 仅 description，无 glob |
| `07-sequence-diagrams.mdc` | false | 仅 description，无 glob |
| `08-configuration.mdc` | false | `**/*.{java,yml,yaml}` |

`alwaysApply: true` 为 3 条。带 glob 的为 4 条。只靠 description 的为 2 条。

## 3. 字符数

字符数是 Python `len` 的 Unicode 码点数，含 frontmatter。优化前取 `git show HEAD:<path>`，优化后取工作区文件。

| 文件 | 优化前 | 优化后 | 差值 |
| --- | ---: | ---: | ---: |
| `00-project-baseline.mdc` | 1980 | 794 | -1186 |
| `01-architecture.mdc` | 1189 | 1291 | +102 |
| `02-java-development.mdc` | 1845 | 1992 | +147 |
| `03-database.mdc` | 463 | 463 | 0 |
| `04-testing.mdc` | 1211 | 1247 | +36 |
| `05-code-quality.mdc` | 867 | 840 | -27 |
| `06-git-commit.mdc` | 716 | 720 | +4 |
| `07-sequence-diagrams.mdc` | 689 | 733 | +44 |
| `08-configuration.mdc` | 1477 | 1669 | +192 |
| 合计 | 10437 | 9749 | -688 |

始终加载的规则字符：优化前 `00`、`01`、`05`、`06`、`07`、`08` 合计 6918。优化后 `00`、`01`、`05` 合计 2925，少 3993 字符。这是文件字符数，不是已测量的 Token，也不是下一轮对话一定会少注入的证明。

`02`、`04`、`08` 变长，是因为删掉短的过期句之后，补上了指向 ADR、POM 和工程状态的句子，并加长了 description。它们不再靠缩短正文来省每轮上下文。`08` 的收益取决于它是否还被无条件注入。

## 4. 逐文件对照

| 文件 | 保留 | 删除或改写 | 加载 |
| --- | --- | --- | --- |
| `00` | 项目名、仓库名、`groupId`、包名、`main`、Private。版本指向 ADR-0001 与根 POM。模块结构指向 ADR-0002。类路径以模块 POM 和工程状态为准。禁止擅自升级。未确认设计不得写成已定稿。禁止提交凭据 | 整份技术栈清单，以及 Kafka 未入模块、不要引入 MySQL 驱动、能力模块仍是骨架、Nacos 尚未导入的句子 | 仍为 alwaysApply |
| `01` | 十模块名单、不得恢复 `rdp-common` / `rdp-server`、Core / Pipeline / Worker 边界、Quartz 与 DolphinScheduler 隔离 | 没有删除约束。开头写明本规则不复制实现状态，并给 ADR-0002、`scheduling.md` 加上仓库内链接 | 仍为 alwaysApply。正文比原来多 102 字符 |
| `02` | JDK 25、UTF-8、包名、两个启动类、ADR-0002 依赖矩阵、Core 与 Pipeline 边界、调度适配尚未落模块、MyBatis-Plus 坐标约束、Redis / Flyway 未决策、SLF4J 与凭据 | 「连接器、转换、质量检查、写入、Pipeline 和调度都尚未实现」。MySQL 从「不要引入驱动」改为以 ADR-0005 和模块 POM 判断类路径，并禁止把 DEV_ONLY / ODS 写成正式库表接入 | glob 未改 |
| `03` | 原文未改 | 无 | glob 未改 |
| `04` | 测试所在模块、JUnit Jupiter 5.12.2、Failsafe 未启用、单元测试不连外部 Kafka / Doris / 数据库、Pipeline 测试依赖边界、两个应用测试互不依赖、提交前 `./mvnw -B clean verify` | 「只验证 Spring 上下文启动」「当前没有真实集成测试」「空能力模块处于骨架阶段」 | glob 未改 |
| `05` | 功能、可读、异常、测试、冲突时停止并写出两边 | 实现节里重复的 JDK / Spring Boot 版本句，以及「不因最佳实践新增依赖或模块」 | 仍为 alwaysApply |
| `06` | Conventional Commits、作者与 trailer、编号细节、不自动 commit / push | 无正文删减 | alwaysApply 改为 false |
| `07` | 功能新增、扩展和流程调整要有整体时序图；新增、修改、复用、外部；Mermaid `sequenceDiagram`；变更前后对照 | 无正文删减 | alwaysApply 改为 false |
| `08` | 配置优先、环境隔离、敏感信息、禁止硬编码、校验、Nacos 的环境边界和动态刷新白名单 | 「Nacos 依赖尚未进入类路径」。改为类路径和正式配置完成度以 ADR-0006、POM 与工程状态为准。保留不要改用面向 Spring Boot 4 的 2025.1.x | alwaysApply 改为 false，并增加 Java / YAML glob |

## 5. 引用与冲突检查

规则中的仓库链接均能解析到现有文件：

- `docs/decisions/0001-technology-baseline.md`
- `docs/decisions/0002-v2-module-architecture.md`
- `docs/decisions/0005-mysql-doris-storage-baseline.md`
- `docs/decisions/0006-nacos-config-center.md`
- `docs/architecture/scheduling.md`
- `docs/architecture/module-plan.md`
- `docs/development/工程当前状态.md`
- `docs/database/`

已搜索修改后的规则。审计点名的过期句不再出现，包括「都尚未实现」「不要引入驱动」「只验证各自的 Spring」「没有真实集成测试」「尚未进入类路径」「仍是骨架」「尚未接入」。`06` 里「已实现与尚未实现的边界」是提交说明要写的栏目，不是依赖现状。

`03` 仍写「初始化阶段没有正式表设计」。对照 ADR-0005：它接受的是 MySQL 8.0.46 与 Doris 4.0.7 服务器版本，不是正式表设计。这句与 ADR 不冲突，所以按「不扩大修改」保留。它仍是历史措辞，后续如果批准正式 DDL，要单独改这句。

`02` 仍写 MyBatis-Plus 当前不要加入模块 `dependencies`。根 `pom.xml` 只在 `dependencyManagement` 声明 `mybatis-plus-spring-boot3-starter`，没有模块把它写入 `dependencies`。这句与当前 POM 一致，因此保留。

仍保留的架构约束：十模块、Core 不依赖 Spring / Kafka / JDBC / MyBatis / Quartz / Redis / Doris 客户端、Pipeline 不依赖四个实现模块、Quartz API 不进入 Pipeline / Connector / Transform / Writer、Worker 装配、不得增加第十一模块、Redis 与 Flyway 未决策、冲突时停止。

## 6. 加载行为

已在 frontmatter 里改掉的事实：

- 提交规范和时序图规范不再标记为始终加载。
- 配置规范不再标记为始终加载。编辑 Java 或 YAML 时，由 glob 触发。
- `02`、`03`、`04` 的原有 glob 保留。

未验证的事实：

- 不能从本会话证明 Cursor 会阅读 `description` 并自动加载 `06` 或 `07`。本会话的系统上下文是修改前注入的，不会因为保存文件而刷新。
- 不能从本会话证明 glob 在下一次 Java 或测试编辑中一定会注入 `02`、`04` 或 `08`。glob 是文件内写出的触发条件，不是一次运行观察。

建议的人工核对，不在本轮执行：

1. 新开一个与提交、时序图无关的对话，确认看不到 `06`、`07` 的正文。
2. 新开一个明确要求写提交说明的对话，确认 `06` 是否出现。若没有出现，就不能把 `alwaysApply: false` 当作已生效的按需加载。
3. 新开一个只改 Java 的对话，确认 `08` 随 glob 出现，且 `00`、`01`、`05` 仍在。

在第 2 步得到结果之前，功能任务若需要时序图或提交说明，应在任务文本中点名 `.cursor/rules/07-sequence-diagrams.mdc` 或 `06-git-commit.mdc`。

## 7. Git 范围

相对 `151b3a6`，规则 diff 只有：

- `.cursor/rules/00-project-baseline.mdc`
- `.cursor/rules/01-architecture.mdc`
- `.cursor/rules/02-java-development.mdc`
- `.cursor/rules/04-testing.mdc`
- `.cursor/rules/05-code-quality.mdc`
- `.cursor/rules/06-git-commit.mdc`
- `.cursor/rules/07-sequence-diagrams.mdc`
- `.cursor/rules/08-configuration.mdc`

`03-database.mdc` 无 diff。未修改 `AGENTS.md`、`CLAUDE.md`、协作规范、工程状态、ADR、架构文档、Java、测试、POM、`.gitignore`、`.cursorignore`。未连接数据库，未执行生产操作，未 commit，未 push。未执行 `./mvnw -B clean verify`。本轮没有 Java 行为需要该命令证明。

本报告是唯一新增文件。

## 8. 停止

等待人工审查。`06` 和 `07` 是否还会进入后续对话，以新对话的实际注入为准，不以本报告的 frontmatter 代替。
