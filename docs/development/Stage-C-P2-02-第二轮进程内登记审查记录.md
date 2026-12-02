# Stage C / P2-02 第二轮进程内登记审查记录

- 日期：2026-12-02。
- 状态收口提交：`5fdccd58873332d019016a9b4f6028d25ca3204a`（`docs(development): 收口 P2-02 实施状态与审查记录`）。该提交的说明曾写「本地未推送」；截至 2026-12-02 文档一致性修订，仓库 `main` 与 `origin/main` 均已指向该提交。本记录不伪造推送时间。
- P2-02 实现代码基线（**不是**仓库 HEAD）：第二轮 `61bde179de91f5aa305c5a0b58152a1ba7807bc4`；第一轮 `f4de03cbadd4a4acd7a028b62250741a2fdeaceb`。
- 状态：P2-02 第一轮不可变类型与第二轮进程内登记已实施并有提交报告中的模块测试记录。不是 P2-02 全部完成，不是 MySQL 持久化，不是正式写入。
- 本记录只归档审查与证据边界。状态收口与后续一致性修订不修改 Java、SQL、DDL 或配置，不连接 Company，也不重跑测试。

## 1. 实施范围

| 轮次 | 提交 | 内容 |
| --- | --- | --- |
| 第一轮 | `f4de03cbadd4a4acd7a028b62250741a2fdeaceb` | `platform-core` 不可变身份与字段事实类型：`ObservationIdentity`、`NormalizationIdentity`、`VersionFixKey`、`FieldFact`、规则版本状态、`Presence`、`FieldExecutionStatus`、`ContentDigest` 及对应测试 |
| 第二轮 | `61bde179de91f5aa305c5a0b58152a1ba7807bc4` | 进程内 `InMemoryIdentityRegistry`：观察/标准化身份先写胜出，`Accepted` / `Existing` / `Conflict` / `Rejected`，以及 `InMemoryIdentityRegistryTest` |

两轮都不读取契约快照，不提取或标准化金额，不连接数据库，不实现事务 A/B、正式 Writer、DDL 或 DWD。

## 2. 测试证据（提交报告，本记录未重跑）

下列结果来自对应提交说明，不是本记录执行 Maven 的结果。本状态收口未运行 `./mvnw`。

| 提交 | 提交说明中的命令 | 提交说明中的结果 |
| --- | --- | --- |
| `f4de03c` | `./mvnw -B -pl platform-core test` | 53 个测试，失败 0，错误 0，跳过 0 |
| `61bde17` | `./mvnw -B -pl platform-core test` 与 `./mvnw -B -pl platform-core clean verify` | 70 个测试，失败 0，错误 0，跳过 0；enforcer 依赖边界通过 |

`61bde17` 的 70 项是 `platform-core` 模块测试，不是全仓库 `./mvnw -B clean verify`。全仓库 verify 是否通过，本记录没有新证据。

## 3. 代码审查结论

独立复核对象是第二轮进程内登记（`InMemoryIdentityRegistry` 及测试），对照 P2-01 已接受的第 4、5、6、16 节身份与登记规则。

| 项 | 记录 |
| --- | --- |
| 结论 | **PASS_WITH_NOTES**。无阻断问题 |
| 指定复核模型 | Gemini 4 Neon High 因套餐额度不可用，未调用额外计费模型 |
| 实际复核 | Grok 4.7 High Fast 只读复核 |
| 并发 | 单个 `InMemoryIdentityRegistry` 实例内，`putIfAbsent` 对同一观察身份或同一标准化身份只留下先写胜出者；后到者不覆盖 |
| P2-01 一致性 | 一条观察身份一条事实；摘要或执行状态不同则停止；`UNMAPPED` 与 `CONFLICT` 不产生标准化身份；`MAPPED` 可对应多条标准化身份；未新增 Pipeline 错误码 |

非阻断项（不改变本轮范围）：

1. `registerNormalization` 先读观察表再 `putIfAbsent` 标准化表，不是同一原子动作。观察事实不可变，该窗口不会留下第二条事实，也不会让非 `MAPPED` 写入标准化登记。观察尚未可见时返回可重试的 `Rejected`。
2. 摘要冲突以登记结果 `Conflict` 停止，不映射为 Pipeline 完整性异常；该映射不在本轮范围。
3. 摘要算法、摘要输入范围、字节编码和长度仍 OPEN。`ContentDigest` 只持有非空字节副本。

`61bde17` 已将并发测试改为对全部线程结果 `assertSame` 胜出登记。本记录不把该收紧写成新的真实环境验收。

## 4. 进程内能力边界

`InMemoryIdentityRegistry` 只在当前对象生命周期内有效。

- 不具备跨进程、跨实例协调。
- 不具备重启恢复。
- 不具备持久化。
- 不能代替 MySQL 唯一约束、隔离级别或事务 A/B。

## 5. 仍 OPEN 且未授权

以下项本轮不关闭、不实施：

| 项 | 状态 |
| --- | --- |
| 摘要算法 | OPEN |
| 摘要输入范围（覆盖哪些字段） | OPEN |
| 摘要字节编码 | OPEN |
| 摘要长度 | OPEN |
| MySQL 字段事实持久化 | 未授权 |
| MySQL 唯一约束、索引、隔离级别 | OPEN / 未授权 |
| 事务 A/B | 未授权 |
| Doris 正式写入、正式 Writer、DDL、DWD | 未授权 |
| `versionFixKey` 登记、质量门禁、加载批次 | 不在已落地的两轮范围内 |

P2 正式写入准入清单第 2 至 10 节保持原状态。P2 正式 Doris 写入仍未授权。

## 6. 对既有链路的影响

没有影响。P0 内存编排、P1 DEV_ONLY、ODS 第一阶段都不调用本登记。本记录不改变那些阶段的验收基线。
