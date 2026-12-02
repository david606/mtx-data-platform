# Stage C / P2-02-R3 ContentDigest 契约设计提案

- 日期：2026-12-02。R3.1 修订碰撞语义、摘要版本升级、`observedAt` 证据边界和当时的提交状态。R3.2 只修正 D10 的确定性表述，并把 R3.1 的提交状态改成已入库记录。
- 状态：**设计提案。未接受。** R3.1 与 R3.2 都不接受本提案。不是 ADR，不改变 P2-01 已接受逻辑，也不把 P2-02 写成全部完成。
- 文档提交：R3 正文首次入库是 `4555f0ee521f1ebfbee0826a8bdb24877aca00d3`。该提交说明第 7 条写过「本地未提交、未推送」，只代表撰写说明时的句子。R3.1 修订入库是 `f1ced2a34d1d6111c885b843988dd0c52dd796a5`。R3.1 文首曾写「R3.1 正文修订尚未提交」，该句只在 `f1ced2a` 提交之前成立。2026-12-02 本次核对：`HEAD` 与 `origin/main` 都是 `f1ced2a34d1d6111c885b843988dd0c52dd796a5`。不填写推送时间。R3.2 的文字修订不属于上述两个提交。
- 代码基线：第一轮 `f4de03cbadd4a4acd7a028b62250741a2fdeaceb`，第二轮 `61bde179de91f5aa305c5a0b58152a1ba7807bc4`。本提案不修改这些类型。
- 对照：P2-01 提案第 4、5、6、7、16 节；`platform-core` 的 `standardization` 包。
- 本轮没有改 Java、SQL、DDL 或配置，没有连接数据库或 Company，没有执行测试。

## 0. 当前代码事实

这些是仓库里已经可以核对的行为，不是新决策。

| 类型 | 当前行为 | 对摘要契约的含义 |
| --- | --- | --- |
| `ContentDigest` | 只保存非空 `byte[]`。构造和 `value()` 都复制。`equals` 用 `Arrays.equals` 比较整段字节。`hashCode` 使用 `Arrays.hashCode`，不是相等判断。`toString` 只打印长度。注释写明不选择 SHA-256，不固定长度 | 容器已经能比较「同一段字节 / 不同字节」。它没有算法标识、版本、域或长度常量 |
| `FieldFact` | 持有观察身份、`Optional<String> rawText`、`Presence`、执行状态、映射版本、冲突决定、建议类型、`ContentDigest`、`taskId`、`observedAt`。`NON_SCALAR` 不能形成事实。`ABSENT` / `PRESENT_NULL` 不能带字面量；`EMPTY_STRING` 必须是空字符串；`NUMERIC_ZERO` / `NUMERIC_TEXT` / `OTHER_TEXT` 必须是非空字面量 | 字面量形态已经在类型上分开。摘要字节由调用方传入，构造器不计算摘要 |
| `Presence` | `ABSENT`、`PRESENT_NULL`、`EMPTY_STRING`、`NUMERIC_ZERO`、`NUMERIC_TEXT`、`OTHER_TEXT`、`NON_SCALAR`。注释写明前四种都是 `fieldCode=OK`，不能互相顶替。枚举不解析数值 | 区分「不存在 / NULL / 空串 / 数字零」的是 `Presence`，不是把它们收成同一个 Java `null` |
| `ObservationIdentity` | `rawPayloadRef` + `snapshotId` + 已提供的 `contractVersionId` + `fieldPath` | 身份键。`parserVersion`、`taskId`、尝试号、执行号不在键里 |
| `NormalizationIdentity` | 观察身份 + `NormalizationRuleVersion` + `ConversionRuleVersion` | 标准化键。规则版本状态已经在键里，不应再靠摘要字节区分未分配和不适用 |
| `NormalizationRegistration` | 只有 `NormalizationIdentity` 和 `ContentDigest`。不保存标准值、单位、精度或批次 | 标准化摘要今天也是调用方给的不透明字节。仓库没有标准值类型可被哈希 |
| `InMemoryIdentityRegistry.registerObservation` | `putIfAbsent(observationIdentity)`。已存在时，执行状态相同且 `contentDigest.equals` 才是 `Existing`，否则 `Conflict`。不比较 `rawText`、`presence`、映射版本、冲突决定、建议类型、`taskId`、`observedAt` | 同一身份下，摘要字节和执行状态是仅有的复用条件。摘要没覆盖的字段差异会被当成复用 |
| `registerNormalization` | 仅当观察事实已是 `MAPPED`。`putIfAbsent(normalizationIdentity)`。摘要 `equals` 为 `Existing`，否则 `Conflict`。`UNMAPPED` / `CONFLICT` 为 `Rejected`，不写入 | 标准化侧只比摘要字节，不比观察事实的字面量 |
| 测试 | `FieldFactTest`、`IdentityTypesTest`、`RuleVersionStateTest`、`InMemoryIdentityRegistryTest` 使用 3 字节或按线程编号构造的短字节。并发测试断言胜出对象 `assertSame` | 测试锁定的是容器相等和登记语义，没有锁定算法、输入范围或 32 字节长度 |

P2-01 已经接受的比较语义保持不变：同一观察身份，摘要和执行状态都相同则复用，任一不同则停止且不覆盖；同一标准化身份，摘要相同则复用，不同则停止。不新增 Pipeline 错误码。

## 1. 设计目标和非目标

### 1.1 目标

1. 规定以后什么样的字节可以称为一条规范摘要，使不同进程对同一事实算出同一段字节。
2. 把规范摘要的输入范围映射到现有字段，避免登记器把未纳入摘要的内容差异当成 `Existing`。
3. 让 `ABSENT`、`PRESENT_NULL`、`EMPTY_STRING`、`NUMERIC_ZERO`、字符串 `"0"` 在预映像里互不相等。
4. 说明算法或规范化升级后，旧摘要字节保持不变，新规则产生新字节，并沿用现有 `Conflict`。
5. 说明现有 `ContentDigest(byte[])` 如何继续作为容器，而不把测试里的短字节当成已经规范化。

### 1.2 非目标

- 不实现哈希、不改 `ContentDigest`、不改登记器。
- 不选择 MySQL 列类型、索引或隔离级别。
- 不定义标准值类型、金额标准化、单位或精度。
- 不定义批次整批摘要。P2-01 第 9 节的整批摘要是另一类摘要。
- 不把 ODS 正文 SHA-256 当成字段事实摘要。
- 不把本提案标成 Accepted，也不授权持久化或 Doris Writer。

## 2. 方案比较和推荐

| 方案 | 做法 | 与现有类型的关系 | 取舍 |
| --- | --- | --- | --- |
| A. 维持不透明字节 | 调用方继续传入任意非空字节。登记器只做 `Arrays.equals` | 与 `f4de03c` / `61bde17` 完全一致 | 跨进程无法保证相同输入得到相同字节。`Existing` 不能证明字面量或映射引用相同 |
| B. 预映像带域和版本，输出固定长度摘要 | 规范工厂按固定字段顺序编码，再做一种哈希。`ContentDigest` 仍只存结果字节 | 登记器的 `equals` 不用改。非规范短字节仍然可以构造，持久化入口以后拒绝它们 | 需要单独接受算法、预映像和「结果是否自带算法标识」 |
| C. 把算法标识做成 `ContentDigest` 的第二个字段 | `equals` 同时比算法和字节 | 会改变现有只比字节的相等语义。已有测试只构造字节 | 当前类型没有这个字段。本轮不改 Java，不能当成已实现 |

**推荐：在接受之前只把 B 当作候选。A 是当前实现。C 不作为本提案的实现方向。**

推荐 B 的原因：登记器已经按整段字节相等判断复用。只要规范工厂把域、版本和字段差异放进预映像，不同内容会得到不同字节，`Conflict` 路径不用改。算法标识若放进预映像的域字符串，升级自然得到另一段摘要，而不必先改 `equals`。

下列各项是候选，**未接受**。第 9 节标成 OPEN 的项在接受前不能写进代码。

| 候选 | 内容 | 为何还不是定案 |
| --- | --- | --- |
| 算法 | SHA-256 | ODS 正文用 SHA-256，但是字段摘要的算法在 P2-02 审查记录里仍是 OPEN。本提案不把 ODS 算法自动升格 |
| 输出长度 | 32 字节 | 只在选定 SHA-256 之后成立。当前构造器拒绝的是空数组，不拒绝其他长度 |
| 存储 | 逻辑上保存这 32 字节；列类型以后再定 | 物理列不在本提案 |
| 域前缀 | 见第 4 节草案 | 草案依赖第 9 节仍 OPEN 的输入范围，尤其是标准化摘要 |

## 3. 摘要输入契约

### 3.1 观察事实摘要

用途：判断后到的字段事实是否与已登记事实的内容相同。身份键已经由 `ObservationIdentity` 承担。

| 字段 | 是否进入观察摘要 | 依据 |
| --- | --- | --- |
| `rawPayloadRef`、`snapshotId`、`contractVersionId`、`fieldPath` | 排除 | 它们是 `ObservationIdentity`。同一登记键下这些值必然相同。放进摘要不会区分冲突，换键则会是另一条事实 |
| `Presence` | 必须进入 | 现有枚举要求这些形态不能互相顶替。登记器今天不比较 `presence`，所以只有摘要覆盖它，形态不同才会 `Conflict` |
| `rawText` | 必须进入，且受 `Presence` 约束 | `FieldFact.validateLiteral` 已规定哪种形态有字面量。摘要必须保留这套区分，不能把缺失收成空串 |
| `mappingVersionId` | 必须进入 | 登记器不比较该字段。相同字节、不同映射版本今天会 `Existing` |
| `conflictDecisionId` | 必须进入 | 同上 |
| `proposedType` | 必须进入 | `UNMAPPED` 允许空或非空建议类型。登记器不比较它 |
| `FieldExecutionStatus` | 排除在摘要预映像之外 | `sameObservationContent` 已经单独比较状态。P2-01 写的是「摘要或执行状态不同」。状态留在摘要外，与这段代码一致。若将来把状态也哈希进去，同一状态变化会同时造成摘要不等和状态不等，语义仍是 `Conflict`，但那是另一版预映像 |
| `taskId`、`observedAt` | 建议排除，尚未接受 | 类型注释写明它们只用于追溯，不进入身份。现有测试 `sameObservationIdentityAndDigestReusesExisting` 只改了 `taskId`（`task-1` 与 `task-2`），两边 `observedAt` 相同。该测试证明不同 `taskId` 仍会 `Existing`，没有单独证明 `observedAt` 必须留在预映像外 |
| `parserVersion`、`taskAttemptId`、`executionId`、`processingId` | 排除 | 这些字段不在 `FieldFact` 上，P2-01 也禁止它们进入身份 |
| `NON_SCALAR` | 不进入 | `canFormFieldFact()` 为 false，构造 `FieldFact` 会失败，没有可摘要的事实 |

可选引用的编码必须区分「没有」和「有值」。不能用空字符串表示没有。这与规则版本里「未分配不是空字符串」同一原则。`Optional.empty()` 与 `Optional.of("")` 在 `FieldFact` 上已经被拒绝为空白，规范预映像仍要显式写出缺失标记，避免以后的编码器把空 `Optional` 省略掉。

### 3.2 标准化登记摘要

`NormalizationRegistration` 只有身份和一段 `ContentDigest`。仓库没有标准值、单位或精度类型。P2-01 第 7 节把标准字段编码、标准值、单位和精度列为标准行内容，同时写明编码目录仍是草稿。

因此标准化摘要的**输入字段清单保持 OPEN**。在该清单被接受之前，不能新增规范工厂去哈希「标准值」。

已经能确定的排除项：

| 字段 | 处理 |
| --- | --- |
| `NormalizationIdentity` 的全部组成 | 排除。它们是登记键。未分配和不适用已经是不同的键，不能靠摘要把它们收成同一个键 |
| `taskId`、尝试号、处理时间 | 排除。P2-01 把它们标为审计 |
| 观察事实的字面量 | 不自动当成标准化摘要。登记器比较的是另一段 `ContentDigest`。两边可以不同 |
| 批次标签、`INTENT`、`WRITTEN` | 排除。本类型不保存批次 |

候选、未接受、不能当定案的输入是：标准字段编码、标准值的十进制文本、单位、精度。它们要等标准值类型存在后再单独立项。

### 3.3 形态如何区分

规范预映像使用 `Presence` 的枚举名，再按 `FieldFact` 已有规则附带字面量。字面量按 Java `String` 的 UTF-8 字节原样进入，不解析成数字。

| 形态 | 字面量 | 与相邻形态的差别 |
| --- | --- | --- |
| `ABSENT` | 无 | 字段不存在。不是 `PRESENT_NULL`，也不是空串 |
| `PRESENT_NULL` | 无 | 字段存在且值为 JSON/报文 null。无字面量，但标记与 `ABSENT` 不同 |
| `EMPTY_STRING` | 长度 0 的字符串 | 有字面量。与「没有字面量」不同 |
| `NUMERIC_ZERO` | 非空文本，例如 `0` | 数字零的文本。摘要不把它收成整数 0，也不收成空串 |
| `NUMERIC_TEXT` 且文本为 `0` | 非空文本 `0` | 与 `NUMERIC_ZERO` 的差别是形态名，不是字符 `0` |
| `OTHER_TEXT` 且文本为 `0` | 非空文本 `0` | 与上面两者的差别仍是形态名 |
| `NUMERIC_TEXT` 且文本为 `00` 或 `0.0` | 原样文本 | 不在摘要层改成 `0`。是否在提取阶段就分成 `NUMERIC_ZERO`，仍由提取规则决定，本提案不新增该规则 |

`Presence` 注释写明本枚举不解析数值。摘要层同样不解析。

## 4. 编码规范草案

本节是方案 B 的预映像草案，**未接受**。实现前以第 9 节 OPEN 关闭情况为准。

### 4.1 总则

- 字符使用 UTF-8。不使用平台默认字符集。
- 整数长度使用 4 字节大端。不使用 LEB128，避免两种实现写出不同宽度。
- 字段顺序固定，不按名称排序，不依赖 `HashMap` 或 `record` 组件的反射顺序。
- 不修剪空白，不改大小写，不把全角数字转成半角。
- 预映像以域标签开头，使观察摘要和标准化摘要即使字段碰巧相同也不会得到同一哈希。

### 4.2 观察预映像顺序

1. 域标签 UTF-8：`rdp.field-fact-digest.v1`，前有该字节长度。
2. `Presence.name()` 的 UTF-8，前有长度。
3. 字面量标记：一个字节，`0` 表示无字面量，`1` 表示有字面量。
4. 仅当标记为 `1`：字面量 UTF-8，前有长度。`EMPTY_STRING` 的长度是 0。
5. 映射版本、冲突决定、建议类型各用同一套标记加可选 UTF-8。顺序固定为映射版本、冲突决定、建议类型。

不把 `FieldExecutionStatus`、身份四段、`taskId`、`observedAt` 写入这段预映像。

### 4.3 哈希与容器

候选输出是 SHA-256 的 32 字节。工厂把这 32 字节交给现有 `new ContentDigest(bytes)`。

`ContentDigest.equals` 继续比较全部字节。32 字节与测试里的 3 字节不相等。不同域标签或不同字段应当得到不同预映像，但这不是数学上的保证。

摘要字节相同只表示登记器看到的字节相同。它不证明两段预映像绝对相同。SHA-256 若被采用，碰撞仍可能使不同预映像得到同一输出。`InMemoryIdentityRegistry` 只能比较摘要字节；观察侧再比较执行状态。两条路径都不会识别碰撞，碰撞发生时会走 `Existing`，而不是 `Conflict`。当前实现没有碰撞检测。是否在摘要之外保留原始预映像，或另设碰撞核验，保持 OPEN。未决定前不实现核验，也不把 `Existing` 写成内容相等的证明。

规范化规则若升级，域标签改为 `rdp.field-fact-digest.v2`，不改写已经登记的 v1 字节。

### 4.4 明确不做的规范化

- 不把 `NUMERIC_ZERO` 收成整数。
- 不删除末尾零或科学计数法。
- 不对 `fieldPath` 再哈希一次。路径已经在身份里。
- 不使用 `FieldFact.toString()` 或 `ContentDigest.toString()` 作为预映像。前者会隐藏字面量，后者只有长度。

## 5. 版本兼容

| 变化 | 规则 |
| --- | --- |
| 同一域标签 | 相同输入必须得到相同字节。这是跨进程的条件 |
| 新域标签，例如 v1 改为 v2 | 域标签不同，预映像不同。正常情况下预期摘要字节不同，但这不是数学保证。摘要字节不同时，同一观察身份或同一标准化身份上后到的登记走现有 `Conflict`，不覆盖先登记的事实。若碰撞使摘要字节相同，登记器仍按现有 `Existing` 处理，不能据此发现碰撞 |
| 从 v1 换到 v2 | 不能靠再登记一次自动完成。以后必须另有显式迁移或重放策略。本提案不设计该策略，不新增错误码，也不改变 `Existing` / `Conflict` |
| 规则版本变化 | 走 `NormalizationIdentity` 的新键，不走摘要版本 |
| 已登记字节 | 不重算、不迁移。进程内对象没有持久化副本需要回填 |
| 调用方手写的非 32 字节 | 在规范工厂被接受之前仍然是合法 `ContentDigest`。登记器照旧按字节比较 |

摘要版本不是 `NormalizationRuleVersion`，也不是 `InternalContractVersionId`。

## 6. 冲突处理语义

与 `InMemoryIdentityRegistry` 保持一致。本提案不增加结果类型。

| 条件 | 现有结果 |
| --- | --- |
| 观察身份首次写入 | `ObservationRegisterResult.Accepted` |
| 同一观察身份，执行状态相同，摘要字节相同 | `Existing`，返回先写的 `FieldFact` |
| 同一观察身份，执行状态不同或摘要字节不同 | `Conflict`，不替换先写事实 |
| 另一观察身份 | 独立 `Accepted` |
| 无观察事实，或观察不是 `MAPPED` | `NormalizationRegisterResult.Rejected`，标准化表无条目 |
| 同一标准化身份，摘要字节相同 | `Existing` |
| 同一标准化身份，摘要字节不同 | `Conflict` |
| 同一观察下另一套规则版本 | 另一个 `NormalizationIdentity`，可以再 `Accepted` |

相同摘要的定义是 `ContentDigest.equals`：长度和每个字节都相同。少一个字节不是相同摘要。字节相同不是预映像绝对相同的证明，登记器也不能据此发现哈希碰撞。

在规范工厂被接受之前，`Existing` 只表示调用方传入的字节相同，以及观察侧的执行状态相同。工厂被接受以后，`Existing` 仍然只表示摘要字节相同和观察侧执行状态相同。它不证明预映像绝对相同，也不表示实现已经识别碰撞。

P2-01 写明摘要不同时不新增错误码。登记结果里的 `Conflict` 不是新的 Pipeline 错误码。

## 7. 跨进程与持久化

当前 `InMemoryIdentityRegistry` 只在一个对象里有效。跨进程要相同摘要，条件是：

1. 两边使用同一段已接受的预映像规则。域标签、字段顺序、UTF-8 和长度的大端编码只属于第 4 节草案；字节编码仍是第 9 节的 OPEN，接受前不能当成跨进程条件已经成立。
2. 两边对 `Optional` 缺失使用同一个标记字节，而不是省略字段。
3. 两边使用同一种哈希，并把同长度的结果放进 `ContentDigest`。
4. 不把本机时区、`taskId`、`observedAt` 或 Map 迭代顺序写进预映像。

持久化以后，MySQL 保存的应是这段结果字节。比较仍是字节相等。列类型、字符集和唯一索引不在本提案决定。在规范长度被接受之前，不能把「任意非空字节」写成正式列契约。

不同节点若一个仍传测试用的 3 字节、另一个传 32 字节规范摘要，登记器会判为不同摘要。这是预期行为，不是冲突检测失败。

## 8. 对现有容器的迁移

| 现状 | 策略 |
| --- | --- |
| `ContentDigest` 只有 `byte[]` | 保留。规范摘要是它的一种合法取值，不是另一个类 |
| 无持久化行 | 没有历史摘要要重算 |
| 单测里的 `{1,2,3}` 等短字节 | 继续只证明容器和登记器。不把它们标成规范摘要，也不在未接受前改测试去固定 SHA-256 |
| `toString` 不输出字节 | 保持。日志仍然不能靠摘要还原字面量；预映像规则也不要求 `toString` 可逆 |
| 以后若接受 32 字节规范 | 新增工厂，内部仍调用现有构造器。持久化边界拒绝长度不是规范长度的字节。进程内测试构造器可暂时保留，直到有单独任务收紧 |
| 不采用的迁移 | 不把旧的任意字节解释成 SHA-256。不在 `equals` 里按长度分支。不自动把 `Existing` 改成比较 `rawText` |

## 9. 未决问题

| 项 | 状态 | 未决时不能做什么 |
| --- | --- | --- |
| 是否采用 SHA-256 | OPEN | 不能实现规范工厂，不能把 32 字节写成类型不变量 |
| 碰撞时是否保留原始预映像，或另设核验 | OPEN | 不能声称登记器能识别碰撞，也不能实现核验或把 `Existing` 写成内容绝对相等 |
| Unicode 是否做 NFC 或其他规范化 | OPEN | 不能规定组合字符与预组字符是否得到同一摘要 |
| 标准化摘要的输入字段 | OPEN | 不能哈希标准值、单位或精度 |
| 结果字节是否另带算法版本前缀，还是只靠预映像里的域标签 | OPEN | 不能定持久化列的逻辑布局 |
| 观察摘要是否在后续版本把执行状态也纳入预映像 | OPEN | 当前建议是排除，与登记器的单独比较一致；改预映像必须升域标签 |
| 提取阶段何时把文本标成 `NUMERIC_ZERO` 而不是 `NUMERIC_TEXT` | OPEN | 摘要层不补这一规则 |
| 批次整批摘要的预映像 | OPEN | 与本字段摘要分开，本提案不定义 |

这些 OPEN 不改变第 6 节已经由代码实现的比较语义。

## 10. 测试矩阵

规范工厂被授权实现之后才需要这些测试。当前测试已经覆盖的，本提案不要求重写。

| 编号 | 场景 | 期望 |
| --- | --- | --- |
| D1 | `ABSENT` 与 `PRESENT_NULL` | 预映像不同 |
| D2 | `PRESENT_NULL` 与 `EMPTY_STRING` | 预映像不同 |
| D3 | `EMPTY_STRING` 与 `NUMERIC_ZERO` 的 `0` | 预映像不同 |
| D4 | `NUMERIC_ZERO` 的 `0` 与 `NUMERIC_TEXT` 的 `0` | 预映像不同 |
| D5 | `NUMERIC_TEXT` 的 `0` 与 `OTHER_TEXT` 的 `0` | 预映像不同 |
| D6 | 只改映射版本、冲突决定或建议类型 | 预映像不同 |
| D7 | 只改 `taskId` | 候选契约：预映像相同。登记器侧已有测试 `sameObservationIdentityAndDigestReusesExisting`：不同 `taskId`、相同摘要字节和相同执行状态为 `Existing`。该测试没有计算预映像 |
| D7b | 只改 `observedAt` | 待补测试，尚未执行。当前没有独立测试证明只改 `observedAt` 仍为 `Existing`。不得写成已验证。候选契约仍建议预映像不含 `observedAt`，该建议未接受 |
| D8 | 只改执行状态 | 预映像相同；登记器仍因状态不同返回 `Conflict` |
| D9 | 同一预映像计算两次，以及两个进程用同一输入 | 字节数组相等且长度为候选规范长度 |
| D10 | 域标签 v1 与 v2 | 预映像不同。正常情况下预期摘要字节不同，不把字节必然不同写成绝对保证。字节不同时，同一身份的后到登记为现有 `Conflict`，先写字节仍在。碰撞使字节相同时，仍是现有 `Existing`，与正常预期分开 |
| D11 | 现有 3 字节摘要与规范 32 字节 | `equals` 为 false |
| D12 | `UNMAPPED` / `CONFLICT` | 仍 `Rejected`，与摘要字节无关 |
| D13 | 同一 `MAPPED` 观察、两套规则版本 | 两个标准化键；摘要互不影响 |

D9 在算法 OPEN 关闭之前不能写成已经通过。D7b 在补测并执行通过之前不能写成已经验证。D1 至 D6、D8 至 D13 都是规范工厂被授权之后的期望，当前都没有对应实现测试。

## 11. 后续实施阶段和授权边界

| 阶段 | 内容 | 授权 |
| --- | --- | --- |
| 本提案 | 只记录契约候选和 OPEN | 不授权改 Java |
| 下一阶段，若单独接受第 4 节和第 9 节中关闭的项 | 在 `platform-core` 增加规范工厂和 D1 至 D11。登记器比较语义保持不变 | 仍不连接数据库，不改 `ContentDigest.equals` |
| 再后续 | 持久化列保存规范字节，并拒绝非规范长度 | 需要单独的 MySQL 授权。本提案不包含 DDL |
| 不在本契约内 | 标准值哈希、Doris Writer、事务 A/B、金额提取 | 保持未授权 |

P2-02 当前状态仍是：不可变类型和进程内登记已实现，模块测试证据来自提交说明。摘要算法、输入范围、字节编码和长度仍 OPEN。本提案不把它们关闭。

## 12. 时序

变更前，调用方自己准备字节。登记器只比较字节和观察状态。

```mermaid
sequenceDiagram
    participant Caller as 调用方 [外部]
    participant Digest as ContentDigest [复用]
    participant Registry as InMemoryIdentityRegistry [复用]
    Caller->>Digest: new ContentDigest(任意非空字节)
    Caller->>Registry: registerObservation / registerNormalization
    Registry-->>Caller: Accepted、Existing 或 Conflict
```

变更后在本提案被接受并单独授权之前，没有新的运行时步骤。下面是候选工厂，节点都还是规划。

```mermaid
sequenceDiagram
    participant Caller as 调用方 [外部]
    participant Factory as 规范摘要工厂 [规划中]
    participant Digest as ContentDigest [复用]
    participant Registry as InMemoryIdentityRegistry [复用]
    Caller->>Factory: 按已接受的预映像输入字段
    Factory->>Digest: 只传入规范结果字节 [规划中]
    Caller->>Registry: 登记 [复用]
    Registry-->>Caller: 比较规则不变
```

| 节点 | 状态 | 模块 | 职责 |
| --- | --- | --- | --- |
| `ContentDigest` | [复用] | `platform-core` | 字节容器 |
| `FieldFact`、两种身份、`InMemoryIdentityRegistry` | [复用] | `platform-core` | 登记与冲突 |
| 规范摘要工厂 | [规划中] | `platform-core` | 尚未授权 |
| 持久化 | 不在本图 | 未选定 | 未授权 |

对 P0、P1 和 ODS 没有影响。它们不调用这套登记。

## 13. 独立复核

指定复核模型 Gemini 4 Carbon Medium 与备用 Claude Sonnet 5.5 High 均因套餐额度不可用，未调用额外计费模型。实际只读复核由 Grok 4.7 Medium Fast 完成。复核会话标识 `4f4a422b-fa87-40df-a2d0-accffb26209b`。

结论：**PASS_WITH_NOTES**。无新的阻断项。第 9 节 OPEN 保持打开。本复核不接受本提案，也不把 P2-02 标成全部完成。

已按复核收紧两处措辞：`hashCode` 不是相等判断；`observedAt` 排除只有类型注释支持，现有测试没有单独覆盖它。R3.1 把后者写成待补测试 D7b，不把它写成已验证。
