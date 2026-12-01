# Stage C / P1 DEV_ONLY 真实端到端链路验收报告

- 时间：2026-12-01 16:35–16:38 +0800。
- HEAD：`23ca7e2aec7b32fcc6d9b0331a4443307580537f`。
- 结论：P1 PASS。
- 本轮没有修改链路代码，没有启动 `WorkerApplication`，没有进入 P2，也没有清理本轮数据。

本轮没有改变实现。变更前的触发路径就是 `scripts/run-devonly-chain.sh` 启动 `DevOnlyChainMain`。下面的图只记录这次实际跑过的一次调用。

```mermaid
sequenceDiagram
    participant Operator as 操作者 [外部]
    participant Script as run-devonly-chain.sh [复用]
    participant Main as DevOnlyChainMain [复用]
    participant Kafka as DEV_ONLY Topic [外部]
    participant MySQL as mtx_rdp_dev_only [外部]
    participant Doris as dev_only_result [外部]
    Operator->>Script: 无参数启动
    Script->>Main: java -cp 启动 DevOnlyChainMain
    Main->>Kafka: 发送虚构报文并按该位点读回
    Main->>MySQL: 写入原文、任务和执行记录
    Main->>Kafka: 提交该位点加一
    Main->>Doris: Stream Load 后按 dev_run_id 查询
    Main->>MySQL: 核对通过后标记 COMPLETED
```

| 节点 | 模块 | 职责 |
| --- | --- | --- |
| 操作者 [外部] | 仓库外 | 只通过指定脚本启动一次 |
| `run-devonly-chain.sh` [复用] | `scripts` | 读取固定 `.env`，安装依赖，启动指定主类 |
| `DevOnlyChainMain` [复用] | `app-worker` | 执行一条已有 DEV_ONLY 链路 |
| DEV_ONLY Topic [外部] | Kafka | 只使用 `mtx.dev-only.raw-message` |
| `mtx_rdp_dev_only` [外部] | MySQL | 只写入三张 DEV_ONLY 表 |
| `dev_only_result` [外部] | Doris | 只写入 DEV_ONLY 结果表 |

对既有链路没有代码影响。正式 Worker、正式 Topic 和正式库表没有被这次命令启动或写入。

## 1. 验收目标和范围

验证现有实现能否在 Company DEV_ONLY 环境完成：Kafka DEV_ONLY Topic、MySQL 原文与任务、领取和执行、夹具契约解析、Doris DEV_ONLY 结果、查询关联，以及任务成功终态。

只使用 `mtx_rdp_dev_only` 的 `dev_only_raw_message`、`dev_only_task`、`dev_only_task_run`、`dev_only_result`，Topic `mtx.dev-only.raw-message`，消费组 `mtx.dev-only.raw-message-worker`，以及 `scripts/run-devonly-chain.sh`。

## 2. 代码版本

| 项 | 结果 | 状态 |
| --- | --- | --- |
| 分支 | `main`，与 `origin/main` 一致 | PASS |
| HEAD | `23ca7e2aec7b32fcc6d9b0331a4443307580537f` | PASS |
| 启动前工作区 | 无未提交变更 | PASS |
| 启动入口 | `scripts/run-devonly-chain.sh`，主类 `com.mtx.rdp.worker.devonly.DevOnlyChainMain` | PASS |
| 命令替换 | 脚本中没有 `RDP_DEVONLY_LAUNCHER`、`RDP_DEVONLY_ENV_FILE`、`eval`、`source` 或 `spring-boot:run` | PASS |

检查方式是 `git status`、`git rev-parse` 和脚本检索。时间是启动前。

## 3. 环境及组件版本

JDK 是 Temurin 25.0.5.1+2。Maven Wrapper 是 Apache Maven 3.9.6。Kafka 客户端日志显示 3.9.2。Broker 软件版本本轮没有单独读取，记为 NOT_CHECKED。

MySQL `SELECT VERSION()` 为 `8.0.4-rc-log`，字符集 `utf8mb4`，排序规则 `utf8mb4_0900_ai_ci`。这与 ADR-0005 的目标版本 8.0.46 不同，本轮没有改服务器版本。

Doris FE `SHOW FRONTENDS` 为 `doris-4.0.7-rc02-35854e7e92a`，Host 上的 HTTP 端口 8030、查询端口 9030，Alive。查询端口的 `VERSION()` 返回 `5.7.99`，这是协议兼容值，不作为 Doris 版本。

## 4. 启动前检查

检查时间：2026-12-01 16:35 前。当前进程没有导出任何 `MTX_RDP_DEV_*`，因此不会覆盖 `.env`。`.env` 是普通文件，不是符号链接，权限 `0600`，`ls -le` 没有 ACL。口令存在且非空，本文不记录取值。`MTX_RDP_DEV_DORIS_BE` 存在，三项地址与操作者批准的允许名单一致；允许名单原文不写入本文。

| 项 | 检查方式 | 实际结果 | 状态 |
| --- | --- | --- | --- |
| MySQL TCP 3306 | 直接连接 | 可连接 | PASS |
| MySQL 登录 | DEV_ONLY 账号 | `mtx_rdp_dev@192.168.%` | PASS |
| MySQL 数据库 | `SHOW DATABASES` 后会话 `USE` | `mtx_rdp_dev_only`；连接初始 `DATABASE()` 为空，程序使用限定表名 | PASS |
| 三张表、列和索引 | `information_schema` | 列、主键、唯一键和 `idx_dev_only_task_run_task` 与 `mysql-schema.sql` 一致；InnoDB，`utf8mb4_0900_ai_ci` | PASS |
| MySQL 权限 | `SHOW GRANTS` | `mtx_rdp_dev_only.*` 上有 `SELECT`、`INSERT`、`UPDATE`、`CREATE`，足够执行既有链路 | PASS |
| Doris FE HTTP 8030 | `GET /api/bootstrap` | `HTTP/1.1 200 OK`，只证明端口可达 | PASS |
| Doris SQL 9030 登录 | DEV_ONLY 账号 | `'mtx_rdp_dev'@'192.168.%'` | PASS |
| Doris 数据库和表 | `SHOW DATABASES`、`DESC`、`SHOW CREATE TABLE` | `mtx_rdp_dev_only.dev_only_result` 存在；列与脚本一致；`DUPLICATE KEY(dev_run_id)`，`HASH` 1 个桶 | PASS |
| Doris 副本 | `SHOW CREATE TABLE` | 实际是 `replication_allocation = tag.location.default: 3`，脚本写的是 `replication_num = 2`；没有改表 | PASS |
| Doris BE | `SHOW BACKENDS` | 三台均为 Alive，HTTP 端口均为 8040，与批准允许名单一致 | PASS |
| Doris 权限 | `SHOW GRANTS` | `internal.mtx_rdp_dev_only` 上有 `Select_priv`、`Load_priv`、`Create_priv`；没有全局写权限 | PASS |
| Kafka Broker | Metadata v1 | `192.168.1.51:9092`，Topic 错误码 0 | PASS |
| Topic | Metadata v1、ListOffsets v1 | `mtx.dev-only.raw-message`，1 个分区，分区 0 leader 为 broker 1；日志范围 0 至 5 | PASS |
| 消费组 | DescribeGroups v0、OffsetFetch v1 | 组存在，状态 `Empty`，成员 0；分区 0 已提交位点 5 | PASS |

启动前 MySQL 已有原文 3 行、任务 3 行、执行 2 行，Doris 已有 4 行。这些历史标识已记录，本轮没有处理它们。

## 5. Kafka 消息证据

启动命令是 `scripts/run-devonly-chain.sh`，无参数。启动时间 2026-12-01 16:35:09 +0800。进程退出码 0。程序报告：

- `kafka_topic=mtx.dev-only.raw-message`
- `kafka_partition=0`
- `kafka_offset=5`
- `dev_run_id=49ca1e65bb4a452aa8a86e40b01e1034`

运行日志显示客户端 `mtx-dev-only-producer` 和 `mtx-dev-only-consumer`，消费组是 `mtx.dev-only.raw-message-worker`，自动提交关闭，并 seek 到分区 0 的位点 5。日志没有出现 `WorkerApplication`。

独立 Fetch v4 读取分区 0、位点 5，不加入消费组，也不提交位点。记录批次 magic 为 2，记录数 1，值长度 104，字节与 `FictionalMessageSource` 的固定文本一致。高水位是 6。这次读取之后，已提交位点仍是 6。

| 项 | 检查方式 | 实际结果 | 状态 |
| --- | --- | --- | --- |
| 消息进入指定 Topic | Fetch v4 | 分区 0、位点 5、104 字节，与夹具原文一致 | PASS |
| 消费组和位点 | OffsetFetch v1、DescribeGroups v0 | 已提交位点由 5 变为 6；结束后组状态 `Empty`，成员 0 | PASS |

位点只反映这次单条提交。它不能证明 exactly-once。代码在 MySQL 插入成功后提交“发送位点加一”；本轮只观察到进程结束后的位点差，没有单独的提交确认日志。

## 6. MySQL 原文、Task、Task Run 证据

查询时间在进程退出后。库是 `mtx_rdp_dev_only`。时间值按连接的 UTC 口径记录。

| 记录 | 关键标识 | 实际结果 | 状态 |
| --- | --- | --- | --- |
| 原文 | `raw49ca1e65bb4a452aa8a86e40b01e1034` | `dev_only=1`，Topic、分区 0、位点 5，载荷 104 字节且与 Kafka 值一致；`received_at=2026-12-01 08:35:16.445` | PASS |
| 任务 | `task49ca1e65bb4a452aa8a86e40b01e1034` | 关联上述原文，`dev_only=1`，状态 `COMPLETED`，`failure_reason` 为空；领取 `08:35:16.791`，完成 `08:35:18.211` | PASS |
| 执行 | `49ca1e65bb4a452aa8a86e40b01e1034` | 关联上述任务，`dev_only=1`，`outcome=COMPLETED`，失败原因空；开始 `08:35:16.802`，结束 `08:35:18.211` | PASS |

三张表的行数分别由 3、3、2 变为 4、4、3。除本轮和启动前已经记录的历史标识外，没有新增任务。

## 7. 契约解析证据

现有 `DevOnlyChainRunner` 使用固定夹具，不读取外部契约目录。夹具快照是 `dev-only-snapshot`，契约族是 `dev-only-family`，外部版本是 `dev-only-v1`，唯一条目的内部版本是 `dev-only-contract`，透传字段是 `DEV_ONLY fixture field`。

程序报告和 Doris 行都是 `contract_version_id=dev-only-contract`、`passthrough_field=DEV_ONLY fixture field`。没有出现版本未解析、字段缺失或类型不匹配。没有修改契约或解析规则。

状态：PASS。

## 8. Doris 写入和查询证据

| 项 | 检查方式 | 实际结果 | 状态 |
| --- | --- | --- | --- |
| 本轮结果 | `SELECT` `dev_run_id` | `49ca1e65bb4a452aa8a86e40b01e1034`，`dev_only=1` | PASS |
| 关联 | 同一行的任务和原文列 | `task49ca1e65bb4a452aa8a86e40b01e1034`、`raw49ca1e65bb4a452aa8a86e40b01e1034` | PASS |
| 字段 | 同一行 | 契约 `dev-only-contract`，结果 `DEV_ONLY fixture field`，`processed_at=2026-12-01 08:35:17` | PASS |
| 写入范围 | 结果行数 | 由 4 变为 5；没有其他新增 `dev_run_id` | PASS |
| 重定向目标 | `SHOW LOAD`、`information_schema.load_jobs` | 标签 `devonly49ca1e65bb4a452aa8a86e40b01e1034` 没有记录；程序也不打印 Location | NOT_CHECKED |

结果行证明 Stream Load 最终写入了 DEV_ONLY 表。实际跟随到哪一台 BE 没有可观察证据，不能从允许名单推断。

## 9. Task 最终状态

`dev_only_task.status=COMPLETED`，`dev_only_task_run.outcome=COMPLETED`，Doris 对应行存在，三侧标识一致。状态：PASS。

## 10. Offset 行为及其边界

启动前日志末端和已提交位点都是 5。结束后日志末端和已提交位点都是 6。增加的消息就是分区 0 的位点 5。独立 Fetch 没有再次改变已提交位点。没有重置消费组，也没有提交其他分区或其他位点。

## 11. 测试数据清理

没有清理。`DevOnlyChainRunner` 和这三张 MySQL 表、Doris 结果表没有已批准的定向清理操作。`DevOnlyRawPayloadProbe` 的删除语句指向另一张探测表，不能用来删除本轮数据。

保留的本轮标识：

- Kafka：`mtx.dev-only.raw-message`，分区 0，位点 5。
- 原文：`raw49ca1e65bb4a452aa8a86e40b01e1034`。
- 任务：`task49ca1e65bb4a452aa8a86e40b01e1034`。
- 执行和 Doris：`49ca1e65bb4a452aa8a86e40b01e1034`。

启动前的历史行仍在。没有执行全表删除、截断或删除表。

## 12. 失败项、限制和遗留问题

Company 实链路本身没有失败项。下面的限制继续有效，不因结论 PASS 而取消。

- 成功路径在写入前调用了 MySQL 与 Doris 的 `applySchema()`。二者只对 `mtx_rdp_dev_only` 执行 `CREATE TABLE IF NOT EXISTS`。表在启动前已经存在，没有修改正式表结构。
- Stream Load 实际重定向目标是 NOT_CHECKED。
- Doris 表副本数与脚本中的 `replication_num = 2` 不同，本轮没有改表。
- Company MySQL 实际版本是 `8.0.4-rc-log`。
- 位点变化只证明这次单条提交，不证明 exactly-once。
- 契约来自代码内固定夹具，不是正式契约目录。
- 本轮数据仍保留在 DEV_ONLY 表和 Topic 中，没有执行全表清理。
- 这次是手动单次运行 `DevOnlyChainMain`。正式 `WorkerApplication` 的后台轮询、持续消费、调度和长期运行没有验收。
- P2 正式 Doris 写入尚未获得授权。
- GitHub Actions 的 ACL 测试失败是非阻断遗留问题，见第 15 节。它不是安全测试通过。

## 13. 最终验收结论

P1 单次 DEV_ONLY 端到端链路 PASS。

验收范围只包括这一次手动链路：Kafka DEV_ONLY 消息、MySQL 原文、Task 与 Task Run、夹具契约解析、Doris DEV_ONLY 结果，以及两侧完成状态。Kafka 消息、原文、任务、执行记录、夹具契约结果、Doris 结果和 `COMPLETED` 终态使用同一组标识关联。

未覆盖范围：正式 Worker 长期运行、正式契约目录、正式标准化、正式质量规则、正式 Doris 表和正式写入。手动运行 `DevOnlyChainMain` 不是 `WorkerApplication` 长期运行验收。

P1 关闭条件是上述单次证据和这些限制同时成立。GitHub Actions 通过不是关闭条件。

## 14. 构建与测试

命令：`./mvnw -B clean verify`。

- 退出码：0。
- 结果：`BUILD SUCCESS`。
- 完成时间：2026-12-01 16:37:55 +0800，耗时 02:08。
- 合计 430 个测试，失败 0，错误 0，跳过 3。

跳过的是 `DevOnlyKafkaLiveTest`、`DorisWriterAcceptanceTest` 和 `DevOnlyRawPayloadProbeLiveTest`。本轮 Company 实链路不由这三个测试执行。

## 15. P1 收尾与非阻断 CI 遗留

收尾日期：2026-12-01。收尾没有重新发送消息，没有再跑实链路，也没有修改 `.env` 或测试代码。

| 项 | 结果 |
| --- | --- |
| 单次链路证据 | 第 5 节至第 10 节仍有效。P1 单次验收可以关闭 |
| 正式 Worker | 未验收 |
| P2 正式写入 | 未授权。准入清单见 [Stage C / P2 正式写入准入清单](Stage-C-P2-正式写入准入清单.md) |

GitHub Actions 运行 [46606801569](https://github.com/david606/mtx-data-platform/actions/runs/46606801569) 和 [46608940802](https://github.com/david606/mtx-data-platform/actions/runs/46608940802) 都是 `failure`。两次都停在 `DevOnlyChainLaunchScriptTest.rejectsAclOnOwnerOnlyFile`。Ubuntu 上 `chmod +a` 退出码是 1，测试期望 0，因此失败发生在准备 ACL 文件时，脚本的 Linux ACL 拒绝逻辑没有被这次作业执行到。

这不是 ACL 安全测试通过。macOS 本地验证不能代替 Ubuntu 上的这项测试。本轮不修改该测试，也不把 GitHub Actions 写成通过。该失败不推翻已经记录的 Company 单次链路证据，也不授权开始 P2。

## 16. 收尾时的本地构建

命令：`./mvnw -B clean verify`。

- 退出码：0。
- 结果：`BUILD SUCCESS`。
- 完成时间：2026-12-01 16:50:38 +0800，耗时 02:01。
- 合计 430 个测试，失败 0，错误 0，跳过 3。

这次本地结果包含 `DevOnlyChainLaunchScriptTest` 的 12 个测试。它只说明当前 macOS 上 ACL 夹具能够准备出来，不能把 Ubuntu 作业写成通过。
