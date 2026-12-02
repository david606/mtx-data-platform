# Cursor Token 优化 P0-2 检索范围调查

- 状态：只读调查。未创建 `.cursorignore`，未改 `.gitignore`、Cursor Rules、`AGENTS.md`、Java、测试或 POM，未删除文件。
- 依据：[Cursor Token 优化只读审计](cursor-token-optimization-audit.md)、[P0-1 规则收口报告](cursor-token-optimization-p0-1-report.md)。
- HEAD：`6bcf7b061123194d224d5772725aadd00e634d28`（`docs(rules): 收口 Cursor 规则并取消提交与时序图的始终加载`）。
- 日期：2026-12-02。
- 测量：已跟踪文件用 `git ls-files` 与文件字节数。工作区生成物用排除 `.git` 的目录扫描。本报告是调查结束后新增的未跟踪文件，不计入 612。

## 1. 结论

当前没有项目级 `.cursorignore`，也没有 `.cursorindexingignore`。`.gitignore` 已经覆盖 `target/`、`build/`、`out/`、`.idea/`、`*.log`、编辑器临时文件和凭据。

本会话的 Glob 列不出 `*.log` 和 `target/**/*.class`，同一会话的 Glob 能列出 `platform-core` 的测试 Java。对明确路径 `logs/nacos/config.log` 做 Grep，仍能命中。生成物因此不在当前文件发现结果里，也没有被按路径读取彻底挡住。

已跟踪正文 612 个文件、6676942 字节。其中 Java 主源码和测试 1579289 字节，`docs/investigation` 与其余 `docs/development` 历史文档 4465730 字节。检索体量的大头是已跟踪历史文档，不是 `target/`。

建议本轮不创建 `.cursorignore`。官方说明把该文件写成 Agent、Tab 和 @ 的访问拦截。历史文档放进去会挡住任务点名后的读取。生成物再抄一遍，文件发现侧目前看不到新增收益，却可能把现在仍可按路径读取的日志改成硬拦截。

没有把历史文档标成可删除。没有因为单文件较大就建议排除 ADR、术语词典或源码。

## 2. 当前可确认的检索范围

三层范围分开记录。

| 层 | 本仓库可核对的配置 | 本会话观察到的效果 |
| --- | --- | --- |
| Git 跟踪与忽略 | `.gitignore` 存在。`git check-ignore -v` 命中 `app-worker/target/...class`、`logs/nacos/remote.log`、`app-worker/logs/nacos/remote.log`、`.idea`、`.env`、`.env.local`、`.env.company`、`secrets/bootstrap_dev_only.py`、`.DS_Store`。`.env.example` 不被忽略 | 这些路径不在 612 个已跟踪文件里。`.env.example` 在已跟踪文件里 |
| 文件发现 | 无 `.cursorignore`。`.cursor/` 里只有 `rules/`。用户 `settings.json` 另有编辑器 `files.exclude` 和 `search.exclude`，见第 3 节 | Glob `**/*.log` 与 `**/target/**/*.class` 为 0。Glob `platform-core/**/*Test.java` 返回 12 个测试 |
| 按路径读取 | 与发现不是同一层。Shell 能扫描整个 `target/` | Grep 在明确路径 `logs/nacos/config.log` 上命中 `nacos-server port`。该文件被 `*.log` 忽略，仍可按路径读到 |

官方页面与这次工具结果并不重合，见第 9 节。Git 忽略、Cursor 忽略文件、编辑器搜索排除、Agent 按路径读取，是四件不同的事。

## 3. 忽略与索引配置

`.gitignore` 覆盖：

- 构建目录：`target/`、`build/`、`out/`
- IDE：`.idea/`、`*.iml`、`.project`、`.classpath`、`.settings/`、`.vscode/`
- 临时文件：`*.log`、`*.tmp`、`*.swp`、`*.swo`、`*.swn`、`*~`、`.DS_Store`
- 凭据：`.env`、`.env.*`（保留 `!.env.example`）、证书与密钥库、`credentials.json`、`secrets/`

不存在的项目文件：`.cursorignore`、`.cursorindexingignore`、`.cursorrules`、`.vscode/settings.json`。`build/` 与 `out/` 当前也不存在。工作区没有 `*.tmp`、`*.swp`、`*.iml`。`.class` 只出现在 `target/` 下。

用户设置文件 `settings.json` 里能读到的编辑器排除是：

- `files.exclude`：`**/.git`、`**/node_modules`、`**/dist`、`**/target`、`**/.DS_Store`
- `search.exclude`：`**/node_modules`、`**/target`、`**/dist`、`**/*.log`

该文件里没有搜到 `cursorignore` 或全局 Cursor 忽略列表的键。这两项是编辑器资源管理器和搜索的排除，不能据此写成 Agent 索引已经使用同一份列表。本会话 Grep 仍读到了被 `search.exclude` 覆盖的日志。

本机 `.git/cursor/crepe/` 下有一份本地索引目录，修改时间是 2026-11-22 10:34。`metadata.json` 只有 `{"version":4,"git_revision":1}`。`index.bin` 169660 字节，`postings.bin` 81780 字节。没有可读的文件名单。目录时间早于当前 HEAD，不能用它证明当前检索了哪些路径。

2026-12-02 读取的官方说明：

- [Ignore file](https://cursor.com/docs/reference/ignore-file)：`.cursorignore` 使用 gitignore 语法，并阻止 Agent、Tab 和 @ 访问所列文件。同页写明终端和 MCP 不能按该文件拦截。页首注记写 `.cursorignore` 与 `.cursorindexingignore` 是 Agents Window 的功能，终端界面不读这两个文件。抓取到的正文没有单独定义 `.cursorindexingignore`。
- 同页写 Cursor 自动忽略 `.gitignore` 和一份默认列表。默认列表包含 `.git/`、`.env*`、锁文件、`*.tmp`、`*.bin`、压缩包、图片、`node_modules/`、`.DS_Store/` 等。抓取到的列表没有 `target/`、`*.class`、`*.jar`、`*.log`。这四项在本仓库靠 `.gitignore`。
- [Ignore files](https://cursor.com/help/customization/ignore-files)：被 Git 忽略的文件也不进入 AI 上下文。`.cursorignore` 用于 Git 忽略之外的额外排除。被忽略文件对 Agent 是拦截；终端和 MCP 仍可能读到。
- 2026-09-07 Cursor 论坛工作人员回复：当时的 Instant Grep 尊重 `.cursorignore` 和 `.gitignore`；旧语义索引已经去掉，`.cursorindexingignore` 不再提供「排除检索、仍允许读取」的效果。这是论坛说明，不是本仓库实验。

## 4. 文件数量和体量

### 4.1 已跟踪文件

612 个文件，6676942 字节。字节是文件大小，不是 Token。

| 归类 | 文件数 | 字节 | 说明 |
| --- | ---: | ---: | --- |
| `docs/investigation` | 126 | 3164598 | 含已提交的审计、P0-1 报告和 `trade-flow-warehouse-layers.md`。主体是 `round-01` |
| `docs/development` 除状态、协作规范和决策索引 | 73 | 1301132 | 阶段报告、草案、审查记录、`multi-agent-trial/` |
| Java 测试 `src/test` | 88 | 850013 | 必须保留 |
| Java 主源码 `src/main` | 224 | 729276 | 必须保留 |
| `docs/knowledge` | 10 | 344462 | 当前概念和术语 |
| 其余已跟踪文件 | 28 | 93154 | 含脚本、CI、根文档、`sql/README.md` |
| `docs/decisions` | 7 | 44876 | 6 份 ADR 加 README |
| 其他 `docs/` | 19 | 32580 | `docs/README.md`、`docs/10-engineering-audit/` 13 个文件 25843 字节，以及 api、database、design、deployment、operations 五个占位说明 |
| 根 POM 与模块 POM | 11 | 27012 | 依赖证据 |
| `AGENTS.md` | 1 | 24387 | 必须保留 |
| `.cursor/rules` | 9 | 18931 | P0-1 收口后的现行规则 |
| `docs/development/工程当前状态.md` | 1 | 12648 | 必须保留 |
| 已提交 YAML | 10 | 12500 | 含两个应用的 `application*.yml` |
| `docs/architecture` | 2 | 9389 | `scheduling.md`、`module-plan.md` |
| `docs/development/架构决策索引.md` | 1 | 5999 | 当前导航 |
| `docs/development/AI协作任务规范.md` | 1 | 5449 | 当前协作规范 |
| `CLAUDE.md` | 1 | 536 | 工具入口 |

`docs/investigation` 内部：

| 路径 | 文件数 | 字节 |
| --- | ---: | ---: |
| `docs/investigation/round-01` | 118 | 3011295 |
| `docs/investigation/sc-1` | 5 | 97471 |
| 调查目录根上的 3 个已跟踪文件 | 3 | 55832 |

已跟踪正文里最大的文件仍是调查文档。前五名：

| 字节 | 路径 |
| ---: | --- |
| 150054 | `docs/investigation/round-01/06-DB-01-06trade-flow 生产数据库实际结构核验与 DDL 差异报告.md` |
| 139176 | `docs/investigation/round-01/06-03/06-03-03-06 MTX Data Platform V2 金额处理 Pipeline 集成与端到端处理设计.md` |
| 114311 | `docs/investigation/round-01/06-03/06-03-02-03 MTX Data Platform V2 金额映射规则配置模型与版本管理设计.md` |
| 106257 | `docs/investigation/round-01/06-DB-01-02trade-flow MySQL 表结构清单.md` |
| 102786 | `docs/knowledge/07-工程完整术语词典.md` |

ADR 没有进入前十五。术语词典进入前五，它属于当前知识文档。

`src` 里除 Java 以外的已跟踪文件是两个应用的 `application*.yml`、Spring 元数据、Nacos logback 配置，以及 `app-worker` 的 DEV_ONLY SQL。`sql/` 只有 `sql/README.md`，217 字节。这些是源码和配置，不是 `target`。

内容完全相同的已跟踪文件只有两组，而且路径不同：

- `app-admin` 与 `app-worker` 的 `application-company.yml`，各 2328 字节。
- `app-admin` 与 `app-worker` 的 `application-local.yml`，各 988 字节。

这是两个应用各自的配置副本。Markdown 基名重复只有 13 个不同目录下的 `README.md`。没有发现应删除的重复文档。

### 4.2 未跟踪生成物

| 路径 | 文件数 | 字节 | 忽略规则 |
| --- | ---: | ---: | --- |
| 各模块 `target/` | 826 | 4861655 | `target/` |
| 其中 `.class` | 578 | 2399610 | 在 `target/` 下 |
| 其中 `.jar` | 8 | 311790 | 在 `target/` 下 |
| 其中 `surefire-reports` | 156 | 1860163 | 在 `target/` 下 |
| 其中 `*.log` | 16 | 143833 | 同时匹配 `target/` 与 `*.log` |
| `logs/` 与 `app-worker/logs/` | 8 | 511420 | `*.log`。含 0 字节日志 |
| `.idea/` | 9 | 17978 | `.idea/` |
| `.DS_Store` | 4 | 34832 | `.DS_Store` |
| `.env`、`.env.local`、`.env.company` | 3 | 3560 | `.env`、`.env.*`。本轮未读取内容 |
| `secrets/bootstrap_dev_only.py` | 1 | 4109 | `secrets/`。本轮未读取内容 |
| `build/`、`out/` | 0 | 0 | 规则已有，目录不存在 |

`target/` 按模块：`app-worker` 248 个文件、2132011 字节；`platform-writer` 154 个、796238 字节；`app-admin` 49 个、590980 字节；`platform-core` 163 个、580696 字节。其余六个模块合计更小。

最大的未跟踪文本是 `logs/nacos/remote.log`，281896 字节，以及 `app-worker/logs/nacos/remote.log`，217229 字节。模块 jar 最大的是 `platform-core/target/platform-core-0.1.0-SNAPSHOT.jar`，124238 字节。这些是本机产物。

全部 `*.log` 合计 655253 字节，其中 143833 字节已经落在 `target/` 内。

## 5. 文件分类

### A. 必须保留在可发现范围内

不写入 `.cursorignore`，也不要从 Git 里拿掉：

- 十个模块的 `src/main` Java，224 个文件，以及同目录下的已提交 YAML、Spring 元数据和 DEV_ONLY SQL。
- `src/test` Java，88 个文件。
- `AGENTS.md`、`CLAUDE.md`。
- `.cursor/rules/` 九条规则。
- `docs/decisions/` 全部 ADR 和 README。
- `docs/architecture/scheduling.md`、`docs/architecture/module-plan.md`。`module-plan.md` 是历史规划，ADR-0002 已说明它不再作为模块名单。它仍要能被读到。
- `docs/development/工程当前状态.md`。
- 当前协作、导航和构建入口：`docs/development/AI协作任务规范.md`、`docs/development/架构决策索引.md`、`docs/development/local-build.md`。
- 工程状态第 5 节直接链接的现行证据，包括 P0、P1、P2 准入清单、P2-01 评审、P2-02 审查记录和 ODS 第一阶段报告。这些文件同时是阶段记录。排除它们会让当前状态里的证据链接失效。
- 根 POM、各模块 POM，以及已提交的 `application*.yml`。
- `docs/knowledge/`。最大单文件 `07-工程完整术语词典.md` 为 102786 字节。体积不是排除理由。
- `docs/README.md` 和 api、database、design、deployment、operations 的占位说明。它们声明这些目录尚无已确认设计，体积合计远小于一篇调查报告。

### B. 按需阅读，继续保留在仓库里

这些文件留在 Git 和可按路径读取的范围内。默认任务不要递归搜索它们。这一条要写在任务输入里。`.cursorignore` 会按官方说明变成硬拦截，不能用来表达「默认不搜、点名仍可读」。

- `docs/investigation/round-01/`，118 个文件，3011295 字节。历史调查和设计过程。金额与 IR 任务点名时必须仍能打开。
- `docs/investigation/sc-1/`，5 个文件，97471 字节。
- `docs/investigation/trade-flow-warehouse-layers.md`。
- `docs/development/` 里的 Stage-C 记录、DEV_ONLY 草案、SC、IR 和 `multi-agent-trial/`（7 个文件，185777 字节）。工程状态只用链接指向其中一部分。
- `docs/10-engineering-audit/`，13 个文件，25843 字节。
- 本专项已提交的审计和 P0-1 报告留在 `docs/investigation/` 根上。它们是当前审查材料。

B 类对点名任务有效，对一次普通源码改动的默认搜索价值低。这里不把它们写成无效索引，也不删除。

### C. 无效上下文候选

这些路径没有业务源码价值：

- `target/` 下的 `.class`、`.jar`、Surefire XML 和测试日志。
- `logs/`、`app-worker/logs/`。
- `.idea/`，其中 `workspace.xml` 11878 字节。
- `.DS_Store`、`*.tmp`、`*.swp`、`*~`。当前后三类没有文件。
- `.env`、`.env.local`、`.env.company`、`secrets/`。排除原因是凭据，本轮未打开内容。

本会话 Glob 已经看不到 C 类里的日志和 class。它们已经由 Git 忽略。再写入 `.cursorignore` 的收益未测量。

## 6. 建议排除的文件和目录

索引排除候选就是第 5 节 C 类。它们已经在 `.gitignore` 中，编辑器 `search.exclude` 还额外写了 `**/target` 和 `**/*.log`。

不建议排除：

- `docs/investigation/`
- `docs/development/`
- `docs/knowledge/`
- `docs/decisions/`
- `docs/architecture/`
- `docs/10-engineering-audit/`
- `src/`
- `AGENTS.md`
- `.cursor/rules/`

历史文档的检索成本来自 Agent 主动搜索整个 `docs/`。P0-1 改的是规则加载，没有改变搜索范围。限制搜索应写在任务书里：默认不递归 `docs/investigation/round-01/`；任务给出具体路径时再读。

## 7. 排除后的潜在副作用

| 如果这样做 | 副作用 |
| --- | --- |
| 排除 A 类任一路径 | 源码、测试、ADR、架构、规则或工程状态会从发现范围消失 |
| 把 B 类整目录写入 `.cursorignore` | 按官方说明，Agent 和 @ 都不能再打开这些文件。金额设计、IR 调查和工程状态中的证据链接会读不到。终端仍可能读到，工具结果会不一致 |
| 把现有 `.gitignore` 再抄进 `.cursorignore` | 文件发现侧目前已经看不到 `target/` 和 `*.log`。按路径读取日志的能力可能从「现在可以」变成官方描述的 Agent 硬拦截。本仓库没有该文件，这项没有做实验 |
| 删除 B 类文件 | 本轮禁止。那些文档是审查和设计记录 |
| 只按大于 50KB 排除 Markdown | 会碰到术语词典、P2 提案和仍被引用的设计原文。体积不等于过期 |
| 把两个应用里内容相同的 `application-*.yml` 删成一份 | 会改变两个应用的配置边界。相同内容不是生成垃圾 |

## 8. `.cursorignore` 建议内容

本轮不创建该文件。建议内容是空的：先不要提交 `.cursorignore`。

审计第 6 节要求先核对生成物是否会被检索，再决定是否新增忽略文件。本会话 Glob 没有返回 `target/` 和 `*.log`。新增文件的条件还没有出现。

若以后 Glob 或仓库内检索开始返回这些生成物，再考虑只写生成物、IDE 缓存和日志，并且仍不要写文档和源码：

```gitignore
# 仅当文件发现开始返回 Git 已忽略的生成物时才启用。
# 不要加入 docs/、src/、AGENTS.md、ADR 或 .cursor/rules/。
target/
build/
out/
.idea/
*.log
*.class
*.jar
.DS_Store
*.tmp
*.swp
```

凭据继续只放在 `.gitignore`。`.cursorignore` 不是凭据的可靠边界：官方写明终端和 MCP 不受它拦截。

`.cursorindexingignore` 不能当作「历史文档不可搜索、点名仍可读」的开关。官方页面只在注记里提到这个文件名，正文没有定义它。论坛说明认为软排除已经不存在。本仓库没有这个文件，本机也没有做对照实验。在本仓库验证之前，不用它排除 B 类。

## 9. 实际无法确认的 Cursor 行为

1. `.git/cursor/crepe/*.bin` 里有哪些路径。元数据没有文件清单，文件时间停在 2026-11-22，本轮没有解析二进制。
2. 官方帮助写「Git 忽略的文件不进入 AI 上下文」。本会话却能按路径 Grep 被忽略的日志。帮助文本和这次工具结果不一致。不能把帮助页写成已经完全符合本机，也不能把这次读取写成所有 Cursor 版本的普遍行为。
3. Glob 看不到日志，可能来自 `.gitignore`、用户 `search.exclude`，或两者同时起作用。本轮没有创建忽略文件做对照，不能拆开这两层。
4. 官方参考写终端和 MCP 不受 `.cursorignore` 限制。本会话工具说明又写 Shell 访问 `.cursorignore` 文件需要额外权限。仓库里没有 `.cursorignore`，两种说法都没有在本仓库用实验对比。
5. `.cursorindexingignore` 今天是否还有「只跳过搜索、仍允许点名读取」的效果。官方正文未定义，论坛说明认为没有。未在本机验证。
6. 用户设置里没有 Cursor 全局忽略键。官方写全局列表默认是空的。若产品把该列表存在 `settings.json` 以外的状态里，本轮没有读到那份状态。
7. Instant Grep 与本会话 Glob、Grep 是否同一套索引。只能确认 Glob 不列出上述生成物，显式 Grep 能读日志，以及本地 crepe 目录存在且过期。
8. 排除 B 类之后能少用多少 Token。没有测量，不写比例。

## 10. 停止

等待架构师决定是否创建 `.cursorignore`。在第 9 节第 2、4、5 项有本机实验之前，建议保持不创建。历史文档继续保留。默认任务不要递归搜索 `docs/investigation/round-01/`。

未连接数据库，未执行生产操作，未 commit，未 push。未执行 `./mvnw -B clean verify`。本轮没有 Java 行为需要该命令证明。
