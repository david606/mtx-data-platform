# DEV_ONLY Task / Worker 第一轮真实运行验收报告

- Git commit：`1256ce048c68dfc89c509ac873ec0ab6b842487e`
- 执行时间：2026-11-30 22:31:54 +0800
- 结论：`VERIFIED`
- 退出码：0
- 上游：执行前 `HEAD` 与 `origin/main` 相同，工作区没有未提交修改
- 关联实现：[DEV_ONLY-Task-Worker真实运行验收程序实现报告.md](DEV_ONLY-Task-Worker真实运行验收程序实现报告.md)

本报告只记录这一次已经发生的手动运行。编译成功、单元测试和禁用入口测试都不作为本轮成功依据。

## 1. 执行前

手动入口已经存在，但在本轮之前没有对真实 `mtx_rdp_dev_only` 执行。普通 Worker 启动不进入这条链路。

```mermaid
sequenceDiagram
    actor Operator as 操作者 [外部]
    participant Main as DevOnlyExecAcceptanceMain [复用]
    participant Db as MySQL mtx_rdp_dev_only [外部]
    Operator->>Main: 开关未设为 true
    Note over Main,Db: 进程在打开连接前退出，不写入
```

执行前只读确认：

| 检查项 | 结果 |
| --- | --- |
| Git | `1256ce048c68dfc89c509ac873ec0ab6b842487e`，与 `origin/main` 相同，`git status --porcelain` 为空 |
| 入口 | `com.mtx.rdp.worker.exec.DevOnlyExecAcceptanceMain`。没有使用 `spring-boot:run`、`scripts/start-local.sh` 或 `java -jar` |
| 监听 | Docker 容器 `dp-study-mysql`，镜像 `mysql:8.0.46`，发布 `0.0.0.0:3306` 和 `[::]:3306`。不是 SSH 隧道 |
| JDBC | `127.0.0.1:3306`，catalog 与 URL 数据库都是 `mtx_rdp_dev_only` |
| 服务器 | MySQL 8.0.46 Community Server |
| 账号 | `mtx_rdp_dev@%`，不是 root。口令只从模式 `600` 的 `.env` 导入，没有回显 |
| 请求键 | `dev-only-accept-1256ce0-20261130-01` 的任务行数是 0 |
| 运行中任务 | `status = 'RUNNING'` 的行数是 0。没有修改这些行 |

## 2. 实际执行

代码没有变化。本轮只通过已有手动入口执行一次。

```mermaid
sequenceDiagram
    actor Operator as 操作者 [外部]
    participant Main as DevOnlyExecAcceptanceMain [复用]
    participant Accept as DevOnlyExecAcceptance [复用]
    participant Payload as MysqlRawPayloadStore [复用]
    participant Tasks as DevOnlyExecTaskStore [复用]
    participant Entry as DevOnlyExecEntry [复用]
    participant Worker as DevOnlyExecWorker [复用]
    participant Pipe as SinglePassPipeline [复用]
    participant Db as MySQL mtx_rdp_dev_only [外部]
    Operator->>Main: 显式打开验收开关后启动一次
    Main->>Db: 打开一条本机 DEV_ONLY 连接
    Main->>Accept: 传入原文、请求键和已有组件
    Accept->>Tasks: 只读确认请求键不存在
    Accept->>Payload: 保存并读回 UTF-8 原文
    Accept->>Tasks: 创建任务，并核对同参数与冲突参数
    Accept->>Entry: runOnce 带本次 request_key
    Entry->>Worker: runAccepted
    Worker->>Tasks: 只锁定该键的 PENDING
    Worker->>Payload: 按引用读取
    Worker->>Pipe: 摘要一致后执行一次内存 Pipeline
    Worker->>Tasks: 完成同一条任务和尝试
    Accept->>Tasks: 只读观察最终状态
    Note over Accept,Db: 不执行 DELETE，不重试，不领取其他任务
```

| 节点 | 模块 | 职责 |
| --- | --- | --- |
| [复用] `DevOnlyExecAcceptanceMain` | `app-worker` | 读取环境变量并打开一条连接。不是 Spring Bean |
| [复用] `DevOnlyExecAcceptance` | `app-worker` | 组织保存、幂等、冲突、带键执行和只读核对 |
| [复用] `DevOnlyExecEntry` / `DevOnlyExecWorker` | `app-worker` | 只领取本次 `request_key` |
| [复用] `MysqlRawPayloadStore` / `DevOnlyExecTaskStore` | `platform-writer` | 写入并读取 DEV_ONLY 原文、任务和尝试 |
| [复用] `SinglePassPipeline` | `platform-pipeline` 及四个内存阶段 | 内存连接、UTF-8 转换、结构检查和内存写入 |
| [外部] MySQL 8.0.46 | 本机 `mtx_rdp_dev_only` | 保存本轮原文、任务和尝试 |

对既有链路的影响：没有修改生产配置、数据库结构、数据库权限或业务代码。没有执行 `DELETE`、`DROP`、`TRUNCATE` 或 `ALTER`。没有清理或覆盖历史验收数据。`WorkerApplication` 没有启动。

## 3. 启动命令

口令没有出现在命令参数、Maven 调试输出或验收报告中。下面用占位说明口令来源：

```bash
set +o xtrace
./mvnw -B -pl app-worker -am compile
./mvnw -B -pl app-worker -q dependency:build-classpath \
  -DincludeScope=runtime \
  -Dmdep.outputFile=target/acceptance-classpath.txt
# 从模式 600 的 .env 只导出 MTX_RDP_DEV_MYSQL_USER 和 MTX_RDP_DEV_MYSQL_PASSWORD
export MTX_RDP_DEV_EXEC_ACCEPTANCE=true
export MTX_RDP_DEV_EXEC_PLACEMENT=LOCAL
export MTX_RDP_DEV_EXEC_SCOPE=DEV_ONLY
export MTX_RDP_DEV_MYSQL_HOST=127.0.0.1
export MTX_RDP_DEV_MYSQL_PORT=3306
export MTX_RDP_DEV_MYSQL_DATABASE=mtx_rdp_dev_only
export MTX_RDP_DEV_EXEC_REQUEST_KEY=dev-only-accept-1256ce0-20261130-01
export MTX_RDP_DEV_EXEC_TASK_TYPE=sync
export MTX_RDP_DEV_EXEC_PAYLOAD=source=dev-only-accept
java -cp "app-worker/target/classes:platform-writer/target/classes:platform-pipeline/target/classes:platform-quality/target/classes:platform-transform/target/classes:platform-connector/target/classes:platform-messaging/target/classes:platform-core/target/classes:platform-common/target/classes:$(cat app-worker/target/acceptance-classpath.txt)" \
  com.mtx.rdp.worker.exec.DevOnlyExecAcceptanceMain
```

`source=dev-only-accept` 含有一个非空字段和值。实现报告里的示例原文 `acceptance` 没有 `=`，按现有 `RequiredStructureCheck` 会被质量检查拒绝，所以没有把它用于这条成功路径。任务类型 `sync` 不超过 32 个码点。进程只启动一次，没有循环，也没有失败后重试。

标准输出没有包含口令。标准错误为空。

```text
stage=VERIFIED
detail=完成结果与只读观察一致
requestKey=dev-only-accept-1256ce0-20261130-01
pipelineInvoked=true
pipelineOutcome=SUCCEEDED
observedStatus=SUCCEEDED
observedFailureCategory=null
observedPipelineOutcome=SUCCEEDED
observedLength=22
observedSha256=8f97b7a784218f88c50737ad88ac3981ff0fc1d481ab44df3b250e69bcbdbc38
dataDeleted=false
connectionReusable=true
```

## 4. 本轮数据

| 项 | 值 |
| --- | --- |
| request key | `dev-only-accept-1256ce0-20261130-01` |
| task type | `sync` |
| 原文 | `source=dev-only-accept` |
| payload ref | `3c35b8e7-dc40-4eb8-9ffa-ef808d6afd14` |
| payload length | 22 |
| SHA-256 | `8f97b7a784218f88c50737ad88ac3981ff0fc1d481ab44df3b250e69bcbdbc38` |
| Task ID | `9039686d-d63c-4819-9a36-62e22d0ec581` |
| Attempt ID | `7d4e3986-1a7e-44e8-ad41-86ec0811c138` |
| worker id | `f89f1049-0abe-4208-9be8-9e05c4ef5d9b` |
| Pipeline | 已调用，结果 `SUCCEEDED` |
| Task | `SUCCEEDED`，失败类别和失败详情都是空 |
| Attempt | `outcome=SUCCEEDED`，`pipeline_outcome=SUCCEEDED`，失败类别为空 |

## 5. 只读核验

运行结束后用另一条 `setReadOnly(true)` 的连接，只查询本轮 request key。没有再次提交，也没有再次领取。

| 核验项 | 结果 |
| --- | --- |
| 数据库目标 | catalog `mtx_rdp_dev_only`，URL 为 `127.0.0.1:3306/mtx_rdp_dev_only`，账号仍是 `mtx_rdp_dev@%` |
| 原文 | 1 行，读回字节与 `source=dev-only-accept` 的 UTF-8 字节相同 |
| 长度和 SHA-256 | 表中长度 22，摘要与读回字节、原文重算值、程序报告三者相同 |
| Task | 该 request key 只有 1 行，状态 `SUCCEEDED` |
| Attempt | 该 Task 只有 1 行，`outcome` 与 `pipeline_outcome` 都是 `SUCCEEDED` |
| 运行中任务 | 核验时 `RUNNING` 仍是 0 |
| 未知提交或连接中断 | 没有。`connectionReusable=true`，标准错误为空 |
| 数据删除 | `dataDeleted=false` |

独立的 `shasum -a 256` 对同一原文得到相同的 SHA-256。

## 6. 结论

退出码 0，报告阶段是 `VERIFIED`。这表示内存 Pipeline 成功，并且程序读到的最终状态与只读核验一致。

本轮没有未通过项。

本轮没有证明的范围：

- Pipeline 仍是四个内存阶段，不是 Doris 写入，也不是 Kafka 端到端。
- `WorkerApplication` 没有启动，常规 Worker 流程没有执行。
- 只覆盖这一条 request key 的一次成功路径。
- `mtx_rdp_dev` 对 `mtx_rdp_dev_only.*` 仍拥有 `DELETE`、`DROP` 和 `ALTER`。本轮没有使用这些权限。
- 预期 SHA-256 不是表字段。核验使用本次原文重算后比对 `payload_sha256` 和读回字节。

`docs/README.md` 只索引已确认约束，现有 DEV_ONLY 报告也没有集中索引。本轮不改那个索引。没有提交，也没有推送。
