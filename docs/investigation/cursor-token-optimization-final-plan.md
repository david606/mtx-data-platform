# MTX Data Platform V2 Cursor Token 消耗优化专项方案

- 状态：方案待架构师最终批准。本次只修订提交状态、L0 来源和测试命令说明。未改 Java、测试、POM、`AGENTS.md`、`.cursor/rules/`、`.gitignore`、`.cursorignore` 或 ADR。
- 方案编制基线 HEAD：`6bcf7b061123194d224d5772725aadd00e634d28`（`docs(rules): 收口 Cursor 规则并取消提交与时序图的始终加载`，2026-12-02 17:28 +0800）。编制当时，P0-2、P1 和本文件还在工作区，未进入该 HEAD。
- 方案与调查报告提交：`c9345cad996eb729b4c53e23caf233f7973041a9`（`docs(investigation): 记录 Cursor Token 优化检索、工作流审计和待评审方案`，2026-12-02 22:07 +0800）。该提交同时收入 P0-2 报告、P1 报告和本文件。下文的当前 HEAD 指这一提交。本次来源修订尚未提交。
- 日期：2026-12-02。

## 0. 材料核实

| 材料 | 在 `c9345ca` 中 |
| --- | --- |
| [只读审计](cursor-token-optimization-audit.md) | 已在更早提交中，并包含于当前 HEAD |
| [P0-1 规则收口报告](cursor-token-optimization-p0-1-report.md) | 已在 `6bcf7b0`，并包含于当前 HEAD |
| [P0-2 检索范围调查](cursor-token-optimization-p0-2-report.md) | 已由 `c9345ca` 提交 |
| [P1 工作流程审计](cursor-token-optimization-p1-report.md) | 已由 `c9345ca` 提交 |
| 本文件 | 已由 `c9345ca` 提交。编制时相对 `6bcf7b0` 未跟踪；该描述只属于编制基线，不是当前 HEAD |
| `.cursor/rules/` 九个文件 | 与 `6bcf7b0` 的规则收口一致，并包含于当前 HEAD |
| `AGENTS.md` | 已跟踪，24387 字节 |
| 《MTX Data Platform V2｜Cursor Token 消耗优化专项方案》 | 仓库中没有另一份同名原文。本文件是按评审意见写成的方案 |

同名专项方案不得用其他文档冒充。本轮任务第二节的九项修订要求，是本次定稿必须执行的评审意见。

工作区之外还有两份相关材料，它们不是仓库事实的替代品：

- 本地导出 `~/Downloads/personal-unified-usage-2026-12-02.csv`。本轮重新汇总了 Token 字段。该文件含账户标识，不得提交进 Git。
- 笔记 `CURSOR Token 消耗大问题.md` 对同一 CSV 作过解释。其中「缓存读取占 90.97%」与本轮重算一致。笔记里的 L0/L1/L2 只有三行定义。本方案按评审意见重写这三层，不把笔记当成已入库方案。

CSV 时间窗口是 2026-12-02 03:29–08:48 UTC，即 11:29–16:48 +0800。P0-1 规则提交在 17:28 +0800。这 422 条记录全部发生在规则收口之前，不能用来证明 P0-1 已经降低了调用规模。

## 1. 专项目标与治理原则

目标是减少无效上下文和重复工作。代码质量、模块边界、测试和交付前的 `./mvnw -B clean verify` 保持不变。

治理原则：

1. 已证实、推断、待验证分开写。工具调用次数不是 Token。CSV 里的 Token 数量不是 Cursor 额度。
2. 摘要是给人和后续任务看的交接文本。Agent 读过原文之后，不能假定这段原文已经从当前上下文消失。
3. 默认只读任务点名的文件。发现必须核对的依赖时，说明路径和原因，再定向读取。架构依赖核验本身允许进行。
4. 一个会话只做一个可独立验收的工作单元。不按单个文件或单次编辑拆会话。
5. 没有独立交付物的工作不创建子 Agent。
6. 没有新的检索证据时，不创建 `.cursorignore`，也不为了缩小索引去排除 ADR、架构、工程状态、源码、测试和仍有用的历史调查。
7. 试点目标不是已证明的节省承诺。Token 下降本身不能当作质量通过。

## 2. P0 至 P1 调查证据汇总

### 2.1 规则与固定文本

P0-1 已在 HEAD 中完成这些事实：

| 规则 | alwaysApply | 触发 | 字符 |
| --- | --- | --- | ---: |
| `00-project-baseline.mdc` | true | 每轮 | 794 |
| `01-architecture.mdc` | true | 每轮 | 1291 |
| `05-code-quality.mdc` | true | 每轮 | 840 |
| `02-java-development.mdc` | false | `**/*.{java,xml}` | 1992 |
| `03-database.mdc` | false | `**/*.{sql,yml,yaml}` | 463 |
| `04-testing.mdc` | false | `**/src/test/**/*.java` | 1247 |
| `08-configuration.mdc` | false | `**/*.{java,yml,yaml}` | 1669 |
| `06-git-commit.mdc` | false | 仅 description | 720 |
| `07-sequence-diagrams.mdc` | false | 仅 description | 733 |

始终加载的规则从 6 条、6918 字符改为 3 条、2925 字符。这是文件字符数，不是 Token，也还没有下一轮对话的注入观察。`06` 和 `07` 是否会因 description 被自动加载，P0-1 标为未验证。

`AGENTS.md` 仍是通用规则，24387 字节。协作规范第 2 节要求每轮读取它和工程状态。第 4 节要求不重复读取未变化的大文档。P1 看到的显式 `Read` 很少整文件打开 `AGENTS.md`，长对话却反复打开大文档。

### 2.2 检索范围

P0-2 的工作区结论：

- 没有 `.cursorignore`，也没有 `.cursorindexingignore`。
- `.gitignore` 已覆盖 `target/`、日志、IDE 目录和凭据。
- 本会话 Glob 列不出 `*.log` 和 `target/**/*.class`。按明确路径仍能 Grep 被 Git 忽略的日志。
- 已跟踪正文 612 个文件、6676942 字节。Java 主源码和测试约 1.6MB。`docs/investigation` 与其余开发历史文档约 4.5MB。
- 建议当时不创建 `.cursorignore`。官方说明把它写成 Agent 和 @ 的硬拦截。历史文档放进去会挡住点名阅读。

本轮没有新的索引实验，第 7 节的忽略策略维持这一结论。

### 2.3 工作流

P1 重算了本机 8 个父对话、27 个 `.jsonl`。三条长对话的父级 `Read` 为 806、879、713。短对话对照没有这种重复。

已证实的重复：

- 金额 Pipeline 设计在 `12f2da73` 中被 `Read` 186 次，全部带行窗。覆盖约 1267 行，窗口行数合计 8295，倍数 6.55。其中 59 次落在该轮没有修改此文件的用户轮次。
- 三条长对话的 Shell 文本含 `clean verify` 的次数是 10、20、40。精确命令 `./mvnw -B clean verify` 分别出现 3、18、27 次。
- `e9232943` 的子 Agent 与父对话重叠 119 个路径。其中一个子 Agent 自己有 15 次含 `clean verify` 的 Shell。`2e8dd99c` 有 3 个子记录没有任何工具调用。

Shell 标准输出不在 transcript 里。这 70 次全量构建里哪些是失败后的有目标重试，P1 标为待验证。

### 2.4 导出用量

本轮对 CSV 的 422 行重新求和。字段是 `cached-prompt-text-tokens`、`prompt-text-tokens`、`completion-text-tokens`、`cache-write-text-tokens`。

| 字段 | 数量 | 占三类 Token 合计 |
| --- | ---: | ---: |
| Cached Prompt | 50,237,312 | 90.97% |
| 普通 Prompt | 4,521,569 | 8.19% |
| Completion | 466,093 | 0.84% |
| Cache Write | 0 | 导出列存在，422 行都是 0 |
| 合计 | 55,224,974 | 100% |

Cached Prompt 的 422 次调用：平均 119046，中位数 119136，最大值 257152。按最近秩，索引 `round(0.9 × 421)` 的值为 220160。3 次调用的 Cached Prompt 为 0。`Usage Type` 全部是 `included`。`Pricing Contracted` 全部是 0。CSV 没有额度权重，也没有 Cursor 面板上的套餐百分比。

模型次数：`composer-2.5-fast` 148，`grok-4.7-medium-fast` 137，`grok-4.7-medium` 92，`cursor-grok-4.6-high-fast` 37，`grok-4.7-high-fast` 8。模型分布说明调用不全是最高档，不能据此算出额度。

## 3. 已确认事实、推断、待验证假设

### 3.1 已确认事实

- 规则收口提交已经在 HEAD。始终加载规则是 `00`、`01`、`05`。
- 长对话跨用户轮次重读同一文档和源码，并且行窗重叠。
- 全量 `./mvnw -B clean verify` 在同一父对话里重复出现，包括同一用户轮次内的重复。
- 子 Agent 会重读父对话路径，也会出现无工具调用的子记录。
- 导出中的 Cached Prompt 数量远大于普通 Prompt 和 Completion。
- 这份导出发生在 P0-1 提交之前，且不能换算成额度。
- 仓库没有 `.cursorignore`。生成物已被 `.gitignore` 挡住文件发现，按路径仍可能读到。

### 3.2 推断

- 上下文规模大，是 Token 数量高的直接原因。减少回答长度不会动到那 90.97% 的 Cached Prompt 计数。
- 长会话把多个验收单元叠在一起，是重复读取和重复构建的主要来源。
- 正在被修改的文件，后续 `Read` 里有一部分是核对编辑。金额设计 186 次里的 127 次发生在同一轮也改了该文件，不能全部当成无效。
- 高 Cached Prompt 占比表示这些 Token 被记在缓存读取字段。它不表示缓存前缀经常失效。若前缀经常失效，更可能看到未缓存 Prompt 升高或出现 Cache Write。这份导出的 Cache Write 全是 0，未缓存 Prompt 只有 8.19%，与「频繁失效」的解释相反。导出没有写入量，也不能证明缓存写入从未发生，只能说明这份文件没记到写入。

### 3.3 待验证假设

- 把单次验收放进新会话，并按第 5 节限制读取后，Cached Prompt 中位数会降到 40k–60k，P90 降到 100k。这是试点目标，不是已经测到的结果。当前中位数是 119136，P90 约 220160。
- P0-1 缩短始终加载规则后，新会话的初始上下文会变小。CSV 早于该提交，不能代替这次验证。
- `06`、`07` 会按 description 被需要它们的任务加载。
- 子 Agent 重叠路径里，有多少是任务要求的交叉核对。
- 历史会话每一轮是否全文注入 `AGENTS.md`。显式 `Read` 少，不能证明注入不存在。

## 4. L0/L1/L2 上下文架构

三层是资料分工。读完 L2 原文后输出一段摘要，只是多了一段文本，不是把原文从当前上下文卸载。

### 4.1 L0 工程基线摘要

L0 只保留必须每轮看见的红线，并用指针代替原文：

- 十模块、不得增加第十一模块、不恢复 `rdp-common` 与 `rdp-server`。
- Core 不依赖 Spring、Kafka、JDBC、MyBatis、Quartz 或 Redis 的具体实现。Pipeline 不依赖 Connector、Transform、Quality、Writer 的实现，也不依赖 Quartz 或 DolphinScheduler。
- Worker 负责执行能力装配。Admin 与 Worker 互不依赖。
- JDK 与 Spring Boot 版本以 ADR-0001 和根 POM 为准。MySQL 与 Doris 的服务器版本以 ADR-0005 为准。类路径以各模块 POM 为准。
- Redis、Flyway 未决策。未确认的表结构、DDL 和正式写入不得写成已定稿。
- 不提交凭据。不自动 commit 或 push。冲突时停下并报告两边原文。

L0 是红线索引，不是 ADR 之外的事实来源。摘要与下表冲突时，以下表指向的 ADR 或 POM 原文为准。当前 `00`、`01`、`05` 仍是 Cursor 每轮注入的规则正文。它们可以暂时承担 L0 的一部分，但还不是一份单独的摘要。把规则再收成 L0，是后续单独授权的文本改动，不在本轮实施。

来源核对于当前 HEAD `c9345ca`。只读 ADR、架构文档和 POM，未改这些文件。

| L0 事实 | 权威来源 | 核对结果 |
| --- | --- | --- |
| 唯一十模块；根 POM 只聚合这十个；`rdp-common` 与 `rdp-server` 不进入聚合；不增加第 11 个模块 | [ADR-0002](../decisions/0002-v2-module-architecture.md)「决策内容」「决策约束」。根 `pom.xml` 的 `<modules>` 与该名单一致 | 已核对 |
| Core 不依赖 Spring、Kafka、JDBC、MyBatis、Quartz 或 Redis 的具体实现 | ADR-0002「决策约束」该句。`platform-core/pom.xml` 的 `bannedDependencies` 排除对应坐标，并额外排除 `com.mysql`、`org.flywaydb`、`org.apache.doris` | ADR 原句已核对。POM 排除是当前构建约束 |
| Core 不依赖 Doris 客户端 | ADR-0002「决策约束」的禁令列表没有 Doris。同文「技术基线」写 Doris「客户端和驱动未锁定，骨架不引入」，这是当时的骨架状态句。`platform-core/pom.xml` 排除 `org.apache.doris` | 待核实。不能把 POM 排除或 `AGENTS.md` 中的 Doris 句子写成 ADR-0002 已经与 Spring、Kafka 并列写出的禁令 |
| Pipeline 不依赖 Connector、Transform、Quality、Writer 的实现，也不依赖 Quartz 或 DolphinScheduler | ADR-0002「决策约束」。后果节写调度 API 不得进入 Pipeline、Connector、Transform、Writer。`platform-pipeline/pom.xml` 只依赖 `platform-common` 与 `platform-core`。[scheduling.md](../architecture/scheduling.md) 复述该边界，并写明当前没有调度实现 | 已核对 |
| Worker 负责执行能力装配 | ADR-0002「决策约束」这一句 | 已核对。`scheduling.md` 关于 Worker 装配数据库实现的段落写明不是已接受 ADR，不写入 L0 |
| Admin 与 Worker 独立部署，互不依赖 | ADR-0002「决策约束」与依赖矩阵。`app-admin/pom.xml` 不依赖 `app-worker`。`app-worker/pom.xml` 不依赖 `app-admin` | 已核对 |
| JDK 25、Spring Boot 3.5.16 | ADR-0001「结论」。根 `pom.xml` 的 `java.version`、`maven.compiler.release`、`spring-boot.version` 同为这些值。Enforcer 要求 `[25,26)` | 已核对 |
| MySQL 8.0.46 与 Doris 4.0.7 是服务器版本 | ADR-0005「决策」。该文范围不含驱动、连接池、DDL 或工程接入 | 已核对 |
| 类路径以模块 POM 为准 | 根 POM 与各模块 `dependencies`。ADR-0005「版本确定与工程接入」仍写「根 POM 目前没有 MySQL 驱动或 Doris 客户端」。当前 `app-worker/pom.xml` 声明 `mysql-connector-j` | 待核实。L0 不选择哪一句作为当前类路径事实，也不改 ADR。发现任务碰到驱动时，打开该模块 POM |
| Redis、Flyway 未决策，不得默认引入 | ADR-0002「尚未决策或明确不在本阶段接入」 | 已核对 |

### 4.2 L1 任务快照

每个验收单元开始时写一份短快照，结束时更新。它放在会话交接文本里。本方案不新增仓库模板文件。

字段：

| 字段 | 内容 |
| --- | --- |
| 目标 | 这一单元完成什么，怎样算验收 |
| HEAD | 开始时的 `git rev-parse HEAD` |
| 修改范围 | 允许修改的路径，以及明确不改的路径 |
| 依赖文件 | 任务点名的文件。中途新增的依赖按第 5 节补记 |
| 验收标准 | 行为、测试命令、文档或审查结论 |
| 测试策略 | 定向、模块、跨模块、交付全量各用哪一条 |
| 已知风险 | 未决冲突、未跑的验证、不能扩大的授权 |

L1 不复制 L2 正文。

### 4.3 L2 按需资料

完整 ADR、源码、接口契约、测试、详细设计和历史调查都属于 L2。只在本单元需要时按路径读取。

`docs/decisions/`、`docs/architecture/`、`docs/development/工程当前状态.md`、源码和测试都是 L2 里的必要资料。它们不因为体积进入排除名单。`docs/investigation/round-01/` 也是 L2：任务给出具体文件才读，默认不递归搜索。

### 4.4 卸载边界

Cursor 会话没有「读完后删除原文」的仓库级开关。因此：

- 写 L0 或 L1 不能当作 ADR 原文已经离开上下文。
- 一个会话里读过的大文档，后续轮次仍可能随历史保留。
- 要避免原文继续被携带，办法是结束这个验收单元并开启新会话，而不是在同一会话里再写一份摘要。

## 5. Cursor 规则加载和读取边界

### 5.1 规则加载

本轮不改规则。现行加载保持 P0-1 的 frontmatter。

| 场景 | 预期加载 | 尚未证实 |
| --- | --- | --- |
| 任意新对话 | `00`、`01`、`05`，以及工具注入的 `AGENTS.md` | 注入是否稳定，历史会话是否同样注入 |
| 编辑 Java 或 XML | 再加 `02`。Java 同时匹配 `08` 的 glob | 下一次 Java 编辑是否真的注入 |
| 编辑测试 Java | 再加 `04` | 同上 |
| 编辑 SQL 或 YAML | `03`。YAML 同时匹配 `08` | 同上 |
| 用户要求提交或时序图 | 任务文本应点名 `06` 或 `07` | description 自动加载未验证 |

任务文本里已经能看见 `AGENTS.md` 时，不再对它做整文件 `Read`。看不见时再读。工程状态只读与本单元有关的章节。

### 5.2 读取边界

默认只读取 L1 里列出的文件。

发现任务范围之外、但完成本单元所必需的依赖时，按顺序做：

1. 写出依赖文件路径。
2. 写出读取原因，例如编译依赖、调用方或被引用的 ADR 段落。
3. 只读取必要行窗，不把整个目录扫进来。
4. 把该路径补进 L1 的依赖记录。

允许的架构核验包括：核对模块 POM、确认 Core 没有新的基础设施依赖、打开任务已经点名的 ADR 段落。

禁止：

- 没有路径和原因的全仓库遍历。
- 没有符号名和模块范围的全局符号搜索。
- 对 L1 中未变化、且本轮没有新问题的文件再次 `Read`。
- 把 `docs/investigation/round-01/` 当作默认搜索根。

禁止项不覆盖第 1 到第 4 步已经说明的定向核验。

## 6. Agent 协作规范

父 Agent 负责：

- 把工作收成一个可验收单元，或说明为什么这一单元必须拆开。
- 守住 L0 红线和 L1 修改范围。
- 整合子结果，核对是否越界。
- 做最终验收命令和交付报告。
- 决定停止。

子 Agent 只在同时满足这些条件时创建：

- 有独立交付物，例如一份只读调查或一块边界清楚的实现。
- 文件范围写明，并且不包含父 Agent 已经读完、只需要转述的路径。
- 停止条件写明，例如「报告写完即停」或「指定测试通过即停」。
- 不重复父 Agent 的全量构建。构建留在父 Agent 的交付步骤。

没有独立产出的检索、校对和「再看一遍」不创建子 Agent。P1 里 3 个无工具调用的子记录，以及一个自行执行 15 次 `clean verify` 的子 Agent，都落在这条边界外。

父子都需要的 ADR 段落，由父 Agent 在任务里给出章节。子 Agent 不把同一段落再完整读一遍，除非父 Agent 写明该文件在子任务开始后会变化。

## 7. 会话生命周期规范

一个会话对应一个可独立验收的工作单元。一个单元可以包含多个文件和多次编辑。不因为改了两个类就拆成两个会话，也不把设计、实现、无关重构和下一阶段调查放进同一个会话。

继续当前会话，当下面至少一条成立：

- 仍是同一个验收单元，架构师要求补充同一份交付。
- 同一次定向测试失败，需要在看到失败测试名之后修复并重跑。
- 验收报告里的未决项被当场要求在同一范围内补上。

开启新会话，当下面一条成立：

- 当前单元的报告已经给出，下一条是另一个验收目标。
- 任务从规则、文档、Connector、Pipeline 或其他模块切换到无关目标。
- 会话里已经堆叠了多个用户交付，继续工作会重新携带前面的大文档。P1 的 82 到 224 条用户消息属于这种情况。
- 需要干净地验证「新会话初始上下文」，测量本身要求新会话。

交接文本只写：

- 开始和结束时的 HEAD。
- 改过的文件。
- 实际执行的测试命令和结果。
- 未决项与下一单元是否获准开始。
- L1 里新增的依赖路径。

新会话的第一条消息携带这份交接。不要求新会话复述工程背景。当前会话在报告后停止。

## 8. 测试与构建分级

入口是 `./mvnw`。Failsafe 未启用。跨模块命令跑的仍是 Surefire 单元测试。

| 级别 | 命令 | 何时使用 |
| --- | --- | --- |
| 定向测试 | `./mvnw -B -pl <module> -Dtest=<TestClass> test` | 修改完成后的第一轮验证 |
| 模块测试 | `./mvnw -B -pl <module> -am test` | 定向测试通过，改动停在一个模块及其依赖内 |
| 跨模块测试 | `./mvnw -B -pl <module-a>,<module-b> -am test` | 改动同时碰到多个模块的调用关系 |
| 阶段性交付 | `./mvnw -B clean verify` | 准备把该单元写成通过之前，执行一次 |

`package` 和没有 `clean` 的 `verify` 不进入默认分级。P1 里它们几乎没有被使用。需要检查打包产物时单独说明。

命令是否适用，以当前 HEAD 的反应器和 Surefire 配置为准。本轮只读 POM，未改配置，也未执行这些命令。

| 条件 | 仓库事实 |
| --- | --- |
| 反应器 | 根 `pom.xml` 聚合十个模块。`platform-connector` 依赖 `platform-common` 与 `platform-core`，测试依赖是 `junit-jupiter` |
| Surefire | 插件版本 3.5.4，在根 `pluginManagement` 和根 `plugins` 中声明。`app-admin` 与 `app-worker` 只额外设置 `reuseForks` 和 Nacos 日志路径。三处都没有 `failIfNoSpecifiedTests` |
| Failsafe | 根 POM 没有 `maven-failsafe-plugin`。`./mvnw -B clean verify` 不会另开一套 Failsafe 集成测试 |
| 定向测试 | `./mvnw -B -pl <module> -Dtest=<TestClass> test` 只构建列出的模块。该模块对其他反应器模块的依赖从本地仓库解析。依赖的 SNAPSHOT 尚未安装时，这条命令不能单独构成一次完整构建 |
| 模块测试 | `./mvnw -B -pl <module> -am test` 会构建并测试该模块及其反应器依赖。`./mvnw -B -pl platform-connector -am test` 因此包含 `platform-common`、`platform-core` 和 `platform-connector`，与当前依赖一致。它不包含 `app-worker` |
| 跨模块测试 | `./mvnw -B -pl <module-a>,<module-b> -am test` 构建所点模块及其依赖的并集，并在这些模块上运行测试 |
| 多模块共用 `-Dtest` | `-pl` 或 `-am` 带入的每个模块都会收到同一个测试选择。某个模块没有匹配测试时，仓库 POM 没有关闭失败。历史命令在这种情况下显式加上 `-Dsurefire.failIfNoSpecifiedTests=false`。插件默认值不在本仓库源码里，本轮不把它写成已经核对的默认行为。需要跳过无匹配模块时，把该参数写在当次命令上 |

定向测试若必须同时编译反应器依赖，使用 `./mvnw -B -pl <module> -am test -Dtest=<TestClass> -Dsurefire.failIfNoSpecifiedTests=false`。`-am` 与 `-Dtest` 同时出现时，没有匹配测试的上游模块依赖这条显式参数。这不降低交付前一次 `./mvnw -B clean verify`。

失败后的顺序：

1. 记录命令、模块、失败测试名和断言。不把同一条全量命令立刻再跑一遍。
2. 只读失败测试和对应实现。没有新的依赖理由时，不扩大搜索。
3. 修复原因。
4. 用同一 `-Dtest` 列表重跑定向测试。
5. 定向测试通过后，再跑本单元预定的模块或跨模块测试。
6. 交付前的 `./mvnw -B clean verify` 若失败，先按第 1 到第 4 步处理失败测试，修复后再跑一次全量。没有新的失败证据时，不增加第三次全量。

模块测试通过不能写成反应器通过。没执行的命令不能写成通过。这不降低 `AGENTS.md` 第 13 节的交付标准。

## 9. Connector 试点计划

试点验证的是第 4 到第 8 节的工作方式，不是顺带做一次产品功能。本方案不指定、也不实施具体代码改动。`platform-connector` 当前是内存 Connector、虚构来源和内存原文存储，主测试 Java 各有对应测试，范围小，适合作为第一次载体。正式平台接入不在试点里。

### 9.1 范围

- 一个新会话，一个验收单元。
- 默认文件只包括架构师在试点任务里点名的 `platform-connector` 源码和测试，加上该任务点名的 ADR 或 POM。
- 若必须看 `platform-common` 或 `platform-core` 的类型，走第 5.2 节的四步，并写入 L1。
- 不读 `docs/investigation/round-01/`，除非试点任务给出具体路径。
- 不创建子 Agent，除非试点任务本身拆成两个独立交付物。
- 不改规则、`AGENTS.md`、忽略文件和模块依赖。

### 9.2 试点前基线

基线已经有两层，都不能单独代表额度：

- 规则收口前的 CSV：Cached Prompt 中位数 119136，P90 约 220160，普通 Prompt 合计 4,521,569，Completion 合计 466,093，调用 422 次，窗口约 5 小时 19 分。这是多任务混合窗口，不是单个 Connector 任务。
- 工作流基线：P1 的重复 `Read`、重复 `clean verify` 和子 Agent 重叠。

试点开始前另记 Cursor 用量面板的百分比和时间。面板读数由架构师或操作者记录。本方案不连接账户接口。

### 9.3 试点工作流

```mermaid
sequenceDiagram
    participant User as 试点任务
    participant Agent as 父 Agent
    participant Repo as Connector 与点名文件
    participant Mvn as Maven Wrapper

    User->>Agent: 目标、路径、验收、禁止项
    Agent->>Repo: 记录 HEAD，只读 L1 文件
    Agent->>Repo: 必要时按四步补记依赖
    Agent->>Repo: 在授权路径内修改
    Agent->>Mvn: 定向测试，失败则同一 -Dtest
    Agent->>Mvn: platform-connector 的 -pl -am test
    Agent->>Mvn: 交付前一次 ./mvnw -B clean verify
    Agent->>User: 变更、命令结果、L1 交接，然后停止
```

这是候选协作顺序，不改变 Connector 的运行时链路，也不授权本次就修改 Java。

### 9.4 试点后采集

同一份记录里分开填写：

| 指标 | 采集方式 |
| --- | --- |
| 工程自定义常驻规则 | `00`、`01`、`05` 的字符数，当前合计 2925。若注入文本可见，记录是否只有这三条 |
| 新会话初始上下文 | 第一条模型调用里的普通 Prompt、Cached Prompt、Completion。来自试点窗口的新 CSV |
| 首次任务调用 | 试点会话第一笔调用的上述三项和模型名 |
| 执行期间 Cached Prompt 分布 | 该会话全部调用的次数、中位数、P90、最大值 |
| 普通 Prompt 与 Completion | 与 Cached Prompt 分开求和 |
| Cursor 面板额度 | 试点前后的百分比和时间。不能用 Token 合计换算 |
| 调用数和耗时 | 该验收单元的模型调用次数，以及从任务开始到报告停止的墙钟时间 |
| 工具重复 | 同一路径同一行窗的 `Read` 次数、`clean verify` 次数、子 Agent 数 |

### 9.5 质量验收

同时满足才算试点通过：

- 授权范围内的改动完成，架构师审查 diff。
- 没有突破 Core、Pipeline、模块数量和依赖方向。
- 定向测试、`./mvnw -B -pl platform-connector -am test`、以及一次 `./mvnw -B clean verify` 已执行，结果如实记录。`-am` 会同时测试 `platform-common` 和 `platform-core`。若定向测试使用 `-Dtest` 且只匹配 Connector 的测试类，命令需按第 8 节加上 `-Dsurefire.failIfNoSpecifiedTests=false`。
- 第 9.4 节的字段齐全。
- 读取越界时，有路径、原因和 L1 更新。没有这些说明的全仓库搜索视为流程未遵守。

Token 下降不是通过条件。Token 下降而测试未跑或边界被突破，试点失败。测试和边界都通过、Token 没有下降，试点结论是「流程可执行，消耗收益未证实」，不推广。

### 9.6 回滚

- 流程回滚：停止使用本方案的会话限制，回到协作规范现行条文。不删除规则，不删除历史文档，不创建 `.cursorignore`。
- 代码回滚：只有试点已经产生代码并且架构师要求撤回时，按当时的提交处理。本方案不预先创建该提交。
- 指标回滚：不因 Token 未下降而放宽测试或扩大忽略范围。

### 9.7 推广条件

推广到其他模块之前，需要：

- 第 9.5 节的质量条件通过。
- 至少一份试点窗口的 CSV，能把 Cached Prompt、普通 Prompt、Completion 分开。
- 面板额度有前后读数。没有读数时，只推广流程纪律，不宣布额度已经节省。
- 架构师书面确认下一模块。Pipeline、Writer、正式 Connector 接入都不因本试点自动获准。

## 10. Token 监控指标

每周或每个试点窗口各记一行。缺列就留空，不用别的列换算。

| 指标 | 说明 |
| --- | --- |
| 常驻规则字符 | `alwaysApply: true` 规则的 Unicode 字符数。当前 2925 |
| 新会话初始上下文 | 该会话第一笔调用的普通 Prompt、Cached Prompt、Completion |
| 首次任务调用 | 与「初始上下文」相同的一笔，另记模型名 |
| Cached Prompt 分布 | 窗口内次数、中位数、P90、最大值 |
| 普通 Prompt 合计 | `prompt-text-tokens` |
| Completion 合计 | `completion-text-tokens` |
| Cache Write | 导出若仍全为 0，记 0，并注明导出未证明写入不存在 |
| 面板额度 | 百分比、记录时间、是否 included |
| 单任务调用数 | 只统计该验收单元 |
| 单任务耗时 | 墙钟时间，从任务消息到停止报告 |
| 重复工作 | 相同行窗额外 `Read`、`clean verify` 次数、无产出子 Agent 数 |

40k–60k 的 Cached Prompt 中位数，以及 P90 100k，只作为 Connector 试点的对照目标。对照基线是 119136 和约 220160。未达到目标而质量通过时，记录差值，不把目标改成已经达成。

禁止用这张表计算「节省了百分之多少额度」。CSV 没有权重，`Pricing Contracted` 在已核对的 422 行里全是 0。

## 11. 风险与回滚

| 风险 | 表现 | 处理 |
| --- | --- | --- |
| 把摘要当成原文已卸载 | 同一会话继续携带大文档，只是多了摘要 | 结束会话。不在原会话叠加 L0 |
| 读取限制挡住必要核验 | 跨模块错误在交付后才出现 | 使用第 5.2 节的四步。试点若因此做不出正确改动，流程回滚，不禁止核验 |
| 为了指标排除历史文档 | `.cursorignore` 挡住 ADR 或调查原文 | 不创建该文件。P0-2 的副作用仍然有效 |
| 用 Token 代替测试 | 定向测试没跑就结束 | 质量条件失败，不推广 |
| 子 Agent 再次重扫 | 重叠路径或额外 `clean verify` | 该次子任务视为不符合第 6 节，结果由父 Agent 重做验收 |
| CSV 入仓 | 账户标识进入 Git | 用量文件只留在本机，指标抄汇总数字 |

代码、规则和忽略文件在本方案被评审通过之前都不改，所以当前没有需要撤回的产品变更。

## 12. 分阶段实施计划

| 阶段 | 内容 | 本轮状态 |
| --- | --- | --- |
| 调查 | P0 审计、P0-1 规则收口、P0-2 检索、P1 工作流 | 审计与 P0-1 在 `6bcf7b0` 之前或之中。P0-2 与 P1 已由 `c9345ca` 提交 |
| 定稿 | 本文件 | 文本已由 `c9345ca` 提交。本次来源与命令修订待批准，批准前不进入实施 |
| 规则与 L0 | 若评审要求把 `00`、`01`、`05` 收成更短的 L0，并处理协作规范第 2 节与第 4 节的张力 | 未授权，不在本轮 |
| 任务模板 | 把 L1 字段和会话交接写进任务输入 | 未授权。在此之前，试点任务消息手工带上这些字段 |
| Connector 试点 | 第 9 节 | 等架构师指定一个具体、可验收的 Connector 单元后再开新会话 |
| 推广判断 | 对照第 9.7 节 | 试点完成前不推广 |

实施顺序是先评审本文件，再决定是否改规则文本，然后用一个 Connector 单元试跑。不把监控指标本身做成新的 Maven 模块或常驻服务。

## 13. 架构师待确认事项

1. 是否接受本文件作为专项方案定稿，并确认同名原始方案没有另一份必须并入的文本。
2. L0 是否在后续任务里替换 `00`、`01`、`05` 的部分正文。本轮不改。
3. 协作规范第 2 节「每轮读取 `AGENTS.md` 和工程状态」与第 4 节「不重复读取未变化大文档」是否要改成：已注入则不整文件重读，状态只读相关章节。
4. 40k–60k 中位数和 P90 100k 是否就作为 Connector 试点的对照目标，而不是承诺。
5. Connector 试点的具体代码或文档单元由谁指定。本方案只规定边界和验收，不选择业务改动。
6. 用量 CSV 继续只留在本机。面板百分比由谁在试点前后记录。
7. 在没有新的「Glob 开始返回 `target/` 或日志」证据之前，是否同意继续不创建 `.cursorignore`。
8. L0 中 Doris 客户端禁令，以及 ADR-0005「根 POM 目前没有 MySQL 驱动」与 `app-worker/pom.xml` 已声明 `mysql-connector-j` 的并存，是否维持「待核实、不改 ADR」。

## 14. 停止

等待架构师最终批准专项方案。调查报告和上一版方案已在 `c9345ca`。本次修订只改本文件，尚未提交。未连接数据库，未执行 `./mvnw -B clean verify`，未 push。
