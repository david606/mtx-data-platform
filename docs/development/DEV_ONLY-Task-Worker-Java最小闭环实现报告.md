# DEV_ONLY Task / Worker Java 最小闭环实现报告

- 记录时间：2026-11-30 20:16 +0800，加固记录于 2026-11-30 20:35 +0800
- 加固基线：`7d6bbca4b0d7bff9a9aa5047aff77a41f6c5481c`
- 连接校验基线：`1030667e3062e963f3ce9023899386c13dbc77f7`
- 工作区基线：`b9eeaff`（`docs(task): 记录 DEV_ONLY 任务表的建表与结构验收`）
- 设计基线：[DEV_ONLY-Task-Worker本机闭环设计与DDL草案.md](DEV_ONLY-Task-Worker本机闭环设计与DDL草案.md)
- 建表验收：[DEV_ONLY-Task-Worker建表执行与结构验收报告.md](DEV_ONLY-Task-Worker建表执行与结构验收报告.md)
- 结论：Java 最小闭环已可编译，相关单元测试已通过。本轮没有连接真实数据库，没有启动 Worker，没有执行真实 Pipeline

本次实现不是正式 Worker 执行权 ADR，也不是本机运行验收。

## 1. 实现映射

| 目标职责 | 现有能力 | 实现模块 | 复用或新增 |
| --- | --- | --- | --- |
| Task 契约 | 仓库里没有 Task 状态、请求键和完成结果类型 | `platform-core` | 新增 |
| Task 创建比较 | 没有创建幂等比较 | `platform-core` | 新增。比较留在内存，JDBC 留在 Writer |
| Task / Attempt 持久化 | 没有这两张表的 JDBC，也没有 MyBatis-Plus、DataSource 或事务管理器。`MysqlRawPayloadStore` 已有“仅在自动提交时自管事务、提交抛错即关闭连接”的写法 | `platform-writer` | 新增 `DevOnlyExecTaskStore`。沿用调用方传入的单连接，不新建连接池或事务管理器 |
| 原文读取 | `RawPayloadStore` 与 `MysqlRawPayloadStore` 按 `RawPayloadRef.toBytes()` 读取 | `platform-writer` | 复用。Worker 只调用接口，不改原文表 |
| Pipeline 调用 | `SinglePassPipeline` 四阶段已经存在 | `platform-pipeline` | 复用。本轮没有改 Pipeline |
| Worker 执行 | `WorkerApplication` 只启动 Spring 上下文，不领取任务 | `app-worker` | 新增协调器和启动保护。没有注册为 Spring Bean |

根 POM 仍是十个模块：`platform-common`、`platform-core`、`platform-messaging`、`platform-connector`、`platform-transform`、`platform-quality`、`platform-writer`、`platform-pipeline`、`app-admin`、`app-worker`。

## 2. 新增文件

`platform-core`：

- `ExecTaskStatus`
- `ExecTaskDraft`
- `ExecTaskIdempotency`
- `ExecTaskIdentity`
- `ExecCreateResult`
- `ExecClaimResult`
- `ExecCompletion`
- `ExecCompleteResult`
- 测试 `ExecTaskContractTest`

`platform-writer`：

- `DevOnlyExecSql`
- `DevOnlyExecTaskStore`
- 测试 `DevOnlyExecTaskStoreTest`

`app-worker`：

- `DevOnlyExecWorkerId`
- `DevOnlyExecLaunchGuard`
- `DevOnlyExecEntry`
- `DevOnlyJdbcUrl`
- `DevOnlyJdbcTarget`
- `DevOnlyExecWorker`
- `DevOnlyExecRunResult`
- `PayloadDigestCheck`
- `PayloadDigestExpectation`
- `PayloadSha256`
- 测试 `DevOnlyExecLaunchGuardTest`、`DevOnlyExecWorkerTest`

没有修改 `WorkerApplication`、模块 POM、设计文档、建表报告或已建表结构。全部新增文件当前未暂存、未提交。

## 3. 时序

### 3.1 变更前

变更前没有 Task 领取链路。`WorkerApplication` 启动 Spring 上下文。Kafka 消费和 SC-1 原文存储各自存在，没有接到 Task / Attempt。

```mermaid
sequenceDiagram
    participant Process as 进程 [外部]
    participant App as WorkerApplication [复用]
    participant Kafka as Kafka 消费链路 [复用]
    participant Payload as RawPayloadStore [复用]
    Process->>App: main 启动上下文
    Note over App,Kafka: 既有消费链路独立存在
    Note over Payload: 原文存储可按引用读取，没有 Task 调用方
```

### 3.2 变更后

调用方只能通过 `DevOnlyExecEntry.runOnce` 进入执行。入口先核对声明的启用条件，再读取 Worker 所持连接的元数据。两条都通过后，许可才绑定这条连接。本轮没有提供会打开数据库的 `main`。

```mermaid
sequenceDiagram
    participant Caller as 显式调用方 [外部]
    participant Entry as DevOnlyExecEntry [修改]
    participant Guard as DevOnlyExecLaunchGuard [复用]
    participant Jdbc as DevOnlyJdbcTarget [新增]
    participant Worker as DevOnlyExecWorker [修改]
    participant Store as DevOnlyExecTaskStore [修改]
    participant Db as MySQL mtx_rdp_dev_only [外部]
    participant Payload as RawPayloadStore [复用]
    participant Pipe as SinglePassPipeline [复用]
    Caller->>Entry: 启用条件、placement、scope、主机、端口、库名
    Entry->>Guard: 校验
    alt 保护拒绝
        Guard-->>Entry: 不允许
        Entry-->>Caller: LAUNCH_REJECTED，不领取
    else 声明条件通过
        Entry->>Store: 读取同一条执行连接
        Entry->>Jdbc: isClosed、catalog、JDBC URL
        alt 连接目标不符合
            Jdbc-->>Entry: 拒绝
            Entry-->>Caller: LAUNCH_REJECTED，不领取
        else 连接目标符合
        Entry->>Worker: runOnce(绑定该连接的许可)
        Worker->>Store: claim
        Store->>Db: SELECT FOR UPDATE SKIP LOCKED
        Store->>Db: SELECT raw_payload_ref
        Store->>Db: UPDATE RUNNING
        Store->>Db: INSERT Attempt
        Store->>Db: commit
        alt 提交结果未知
            Store-->>Worker: CommitUnknown，连接关闭
            Worker-->>Caller: 不读原文，不调用 Pipeline
        else 提交成功且领到任务
            Worker->>Payload: read(RawPayloadRef)
            alt 读取失败、摘要异常或摘要不一致
                Worker->>Store: complete FAILED，pipeline_outcome 为空
            else 摘要一致
                Worker->>Pipe: execute
                Pipe-->>Worker: 实际 PipelineOutcome
                Worker->>Store: complete，写入该结果
            end
            Store->>Db: 条件更新 Task 与 Attempt 后 commit
        end
        end
    end
```

### 3.3 节点清单

| 节点 | 状态 | 模块 | 职责 |
| --- | --- | --- | --- |
| 显式调用方 | [外部] | 未选定 | 本轮没有 Spring 启动入口。后续验收时由单独授权的调用方传入连接和预期摘要 |
| `DevOnlyExecEntry` | [修改] | `app-worker` | 唯一执行入口。声明条件和真实连接都通过后才调用 Worker |
| `DevOnlyExecLaunchGuard` | [复用] | `app-worker` | 判断显式启用、`LOCAL`、`DEV_ONLY` 和声明的地址 |
| `DevOnlyJdbcTarget` | [新增] | `app-worker` | 读取执行连接的关闭状态、catalog 和 JDBC URL |
| `DevOnlyExecWorker` | [修改] | `app-worker` | 许可必须绑定自己的执行连接，才领取、读原文、校验摘要、调用 Pipeline 和完成 |
| `DevOnlyExecTaskStore` | [修改] | `platform-writer` | 暴露构造时传入的同一条连接。不另开连接。重复键只认错误码 1062 |
| Task 契约类型 | [新增] | `platform-core` | 状态、请求键、创建比较、领取和完成结果 |
| MySQL 两张执行表 | [外部] | 已建表 | `dev_only_exec_task`、`dev_only_exec_attempt` |
| `RawPayloadStore` | [复用] | `platform-writer` 实现，`platform-core` 接口 | 按引用读取原文 |
| `SinglePassPipeline` | [复用] | `platform-pipeline` | 既有四阶段 |
| `WorkerApplication` | [复用] | `app-worker` | 启动行为不变 |

对既有链路没有影响。`WorkerApplication`、Kafka 消费、`app-admin`、原文表和 Pipeline 四阶段都没有改调用关系。

## 4. 契约与持久化

状态只有 `PENDING`、`RUNNING`、`SUCCEEDED`、`FAILED`。允许的流转是 `PENDING → RUNNING`、`RUNNING → SUCCEEDED`、`RUNNING → FAILED`。`ExecCompletion` 只接受后两种终态。

`request_key` 用 `String.equals`。`ExecTaskDraft` 不 trim、不转小写、不做 Unicode 规范化。`Key-A`、`key-a` 和带尾随空格的 `Key-A ` 互不相同。创建比较只看 `task_type` 与 `raw_payload_ref`。相同键且参数一致返回已有任务；参数不同返回冲突。唯一键冲突只按 MySQL 错误码 `1062` 识别，然后重读已提交行并比较 `task_type` 与 `raw_payload_ref`。没有读到行时返回明确失败。SQLState `23000` 但错误码不是 `1062` 时按普通持久化失败回滚，不再读取。SQL 不使用 `ON DUPLICATE KEY UPDATE`。

标识字节使用 `RawPayloadRef.toBytes()`。`worker_id` 在每个 `DevOnlyExecWorker` 实例构造时用 `UUID.randomUUID().toString()` 生成一次，同实例内的线程共用这一文本。

领取事务顺序：

1. `SELECT task_id ... ORDER BY created_at, task_id LIMIT 1 FOR UPDATE SKIP LOCKED`
2. 按锁定的 `task_id` 读取 `raw_payload_ref`。锁定语句只返回 `task_id`，这一条是同事务内的补充读取
3. 条件更新为 `RUNNING`，影响行数必须是 1，否则回滚且不插入 Attempt
4. 插入一条未完成 Attempt，影响行数必须是 1，否则回滚
5. `commit()` 正常返回后，调用方才可以执行 Pipeline

没有 `PENDING` 时提交空事务并返回未领到。

完成事务在同一连接中先按 `task_id + RUNNING + worker_id` 更新 Task，再按 `task_id + worker_id + finished_at IS NULL + outcome IS NULL` 更新 Attempt。任一条影响行数不是 1，整笔回滚。成功时 `pipeline_outcome` 只能是实际的 `SUCCEEDED`。读取失败和摘要失败写 `FAILED`，`pipeline_outcome` 为 SQL `NULL`。Pipeline 失败时，失败分类和 `pipeline_outcome` 都是实际 `PipelineOutcome.name()`。

全部语句使用 `mtx_rdp_dev_only.dev_only_exec_task` 或 `mtx_rdp_dev_only.dev_only_exec_attempt`。语句中没有 `USE`。

## 5. 持久化框架与显式 SQL

2026-11-30 核对当前仓库后，没有可复用的统一持久化设施：

| 设施 | 核对结果 |
| --- | --- |
| MyBatis-Plus | 根 POM `dependencyManagement` 登记 `mybatis-plus-spring-boot3-starter` 3.5.18.1。没有任何模块把它写入 `dependencies`。没有 Mapper、SqlSession 或 BaseMapper |
| DataSource / 连接池 | `app-admin` 与 `app-worker` 的 `application.yml` 没有数据源配置。业务代码没有 Spring `DataSource` |
| JdbcTemplate | 全仓库没有使用 |
| 事务管理器 | 没有 `PlatformTransactionManager`、`TransactionTemplate` 或 `@Transactional` |
| 现有 JDBC | `MysqlRawPayloadStore` 使用调用方传入的 `Connection`。DEV_ONLY 探针和 `DevOnlyMysqlStore` 直接使用 `DriverManager`，各自打开连接，没有公共事务管理器 |
| Core 约束 | `platform-core` 的 Enforcer 禁止 `org.mybatis` 与 `com.baomidou` |

因此本轮没有把 MyBatis-Plus 或 Spring JDBC 加入类路径，也没有新建连接池或第二套事务管理器。引入它们才是第一套持久化框架，超出本轮范围。

| 操作 | 实现方式 | 原因 |
| --- | --- | --- |
| 按请求键查询、创建任务、读取原文引用、插入 Attempt | 显式 SQL | 这些语句必须和领取或完成处在同一条连接的同一事务里。当前没有 MyBatis-Plus 会话可以承载它们 |
| `SELECT ... FOR UPDATE SKIP LOCKED` | 显式 SQL | 需要锁定顺序、跳过已锁行，并一次只领一条 |
| 领取条件更新、完成条件更新 | 显式 SQL | 需要检查影响行数恰好为 1，不满足则整笔回滚 |
| MyBatis-Plus 操作 | 无 | 类路径上没有该框架 |

`DevOnlyExecTaskStore` 不调用 `DriverManager`，不创建连接。创建、领取和完成各自的语句都发生在调用方传入的同一条 `Connection` 上。连接已经处于非自动提交时，三个方法都返回明确失败，不执行 SQL，不提交，不回滚，也不另开连接。这样不会把调用方未提交的事务拆到另一条连接上。当前也没有事务管理器可供 MyBatis-Plus 和显式 SQL 共同加入。

原子领取和提交边界由 `DevOnlyExecTaskStoreTest` 的进程内 JDBC 替身验证：语句顺序、影响行数不为 1 时回滚、Attempt 插入失败回滚、`commit()` 抛错后关闭连接且不再执行语句、已有事务不被接管。这些测试没有连接真实数据库。

## 6. 未知提交结果

事务只在 `getAutoCommit()` 为 true 时由本类开启。连接上已有未提交事务时直接拒绝，不回滚调用方事务。

`commit()` 抛出 `SQLException` 时：

- 领取：返回 `ExecClaimResult.CommitUnknown`，关闭连接。Worker 不读原文、不调用 Pipeline、不把任务写成 `FAILED`、不立即再领取
- 完成：返回 `ExecCompleteResult.CommitUnknown`，关闭连接。Worker 不重放 Pipeline、不再次更新，也不把未知结果改写成 `SUCCEEDED` 或 `FAILED`
- 回滚本身失败：同样返回未知提交并关闭连接

关闭之后，`discardConnection()` 发现连接已标记关闭就直接返回。提交成功后如果恢复自动提交失败，结果仍然成立，但 `connectionReusable` 为 false。领取已经提交而连接不可复用时，Worker 不调用 Pipeline，也不自动把 `RUNNING` 改回去。

## 7. 原文摘要与启动保护

预期长度和 SHA-256 由 `PayloadDigestCheck` 按引用提供。两张执行表和 SC-1 原文表都没有这两列，所以本轮不新增列，也不把正文写入 Task 或 Attempt。读取返回空、缺失、失败或抛出运行时异常时，写 `PAYLOAD_READ`，不调用 Pipeline。预期缺失、长度或摘要不一致、摘要计算或摘要提供器抛出运行时异常时，写 `PAYLOAD_DIGEST`，不调用 Pipeline。说明不带异常原文。完成事务返回提交结果未知时，只关闭连接并返回，不再次调用 `complete`，也不重放 Pipeline。

`PAYLOAD_READ` 和 `PAYLOAD_DIGEST` 是本轮 DEV_ONLY 分类文本，不是已接受错误码。

`DevOnlyExecEntry.runOnce` 是唯一公开执行方法。它先调用 `DevOnlyExecLaunchGuard` 核对显式启用、`LOCAL`、`DEV_ONLY` 以及声明的回环地址、3306 和 `mtx_rdp_dev_only`。声明条件通过后，只读取 `worker.executionConnection()`，也就是 `DevOnlyExecTaskStore` 构造时保存的那条连接。`DevOnlyJdbcTarget` 调用这条连接的 `isClosed()`、`getCatalog()` 和 `DatabaseMetaData.getURL()`，不创建第二条连接。URL 只按 `jdbc:mysql://主机:端口/数据库` 或 `jdbc:mysql://[IPv6]:端口/数据库` 解析，查询参数不参与主机判断。主机只接受 `127.0.0.1`、`localhost` 和方括号中的 `::1`，端口文本必须是 `3306`，URL 中的数据库必须与 catalog 同为 `mtx_rdp_dev_only`。多主机、用户信息、`address=`、未加方括号的 IPv6、缺端口或其他协议前缀都拒绝，不猜测默认值。连接已关闭、元数据或 URL 读不出、catalog 与 URL 不一致时也拒绝。

许可只由入口创建，并保存刚校验过的连接引用。Worker 发现许可里的连接不是自己的 `executionConnection()` 时直接返回，不领取。公开入口没有单独的连接参数，所以不能校验连接 A 再执行连接 B。入口、保护和 Worker 都没有 Spring 注解。`WorkerApplication` 的默认启动仍只加载既有上下文，不打开数据库连接。

停机后 `runOnce` 不再领取。已经完成本次 `claim` 并进入执行的任务，仍按本次结果完成。重启不扫描 `RUNNING`，不重领，不重放。

空原文和非 UTF-8 原文在摘要通过后仍交给现有 Pipeline。长度为 0 的合法摘要会进入 Pipeline，并按现有规则得到 `INPUT_REJECTED`。

## 8. 测试与依赖

命令：

```bash
./mvnw -B -pl platform-core,platform-writer,app-worker -am test
```

结束时间：2026-11-30 20:16:01 +0800。结果：`BUILD SUCCESS`，总耗时 42.686 秒。

| 模块 | Surefire 结果 |
| --- | --- |
| `platform-common` | 31 通过 |
| `platform-core` | 25 通过，其中 `ExecTaskContractTest` 6 |
| `platform-messaging` | 6 条中 5 通过、1 跳过 |
| `platform-connector` | 12 通过 |
| `platform-transform` | 5 通过 |
| `platform-quality` | 3 通过 |
| `platform-writer` | 40 通过，当时 `DevOnlyExecTaskStoreTest` 为 12 |
| `platform-pipeline` | 18 通过 |
| `app-worker` | 85 条中 84 通过、1 跳过，其中 `DevOnlyExecWorkerTest` 8、`DevOnlyExecLaunchGuardTest` 2 |

跳过的两条是既有活体测试，本轮没有打开它们：

- `DevOnlyKafkaLiveTest` 需要 `MTX_RDP_DEV_KAFKA_LIVE=true`
- `DevOnlyRawPayloadProbeLiveTest` 需要 `MTX_RDP_DEV_PAYLOAD_PROBE=true`

随后补了一条“已有事务不被接管”的测试，并单独重跑：

```bash
./mvnw -B -pl platform-writer -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DevOnlyExecTaskStoreTest
```

结束时间：2026-11-30 20:25:47 +0800。结果：`BUILD SUCCESS`。`DevOnlyExecTaskStoreTest` 13 通过，0 失败。这次没有重跑 `app-worker` 全量测试。

加固后再次执行：

```bash
./mvnw -B -pl platform-core,platform-writer,app-worker -am test
```

结束时间：2026-11-30 20:35:01 +0800。结果：`BUILD SUCCESS`，总耗时 43.984 秒。

| 模块 | Surefire 结果 |
| --- | --- |
| `platform-common` | 31 通过 |
| `platform-core` | 25 通过 |
| `platform-messaging` | 6 条中 5 通过、1 跳过 |
| `platform-connector` | 12 通过 |
| `platform-transform` | 5 通过 |
| `platform-quality` | 3 通过 |
| `platform-writer` | 42 通过，其中 `DevOnlyExecTaskStoreTest` 14 |
| `platform-pipeline` | 18 通过 |
| `app-worker` | 91 条中 90 通过、1 跳过，其中 `DevOnlyExecWorkerTest` 14、`DevOnlyExecLaunchGuardTest` 2 |

连接校验后再执行：

```bash
./mvnw -B -pl platform-core,platform-writer,app-worker -am test
```

结束时间：2026-11-30 20:44:44 +0800。结果：`BUILD SUCCESS`，总耗时 46.415 秒。`app-worker` 为 95 条中 94 通过、1 跳过。新增 `DevOnlyJdbcAdmissionTest` 4 通过。`DevOnlyExecWorkerTest` 14 和 `DevOnlyExecLaunchGuardTest` 2 仍然通过。`git diff --check` 退出码为 0。

`DevOnlyJdbcAdmissionTest` 用 JDBC 替身覆盖的拒绝路径都没有调用 `claim`：

| 情况 | 结果 |
| --- | --- |
| `127.0.0.1`、`localhost`、`[::1]` 且端口 3306、库名与 catalog 都是 `mtx_rdp_dev_only` | 进入执行，本次替身没有待领任务，结果为 `IDLE` |
| URL 主机 `192.168.1.50` | `LAUNCH_REJECTED` |
| URL 端口 `3307` | `LAUNCH_REJECTED` |
| URL 与 catalog 都是其他数据库 | `LAUNCH_REJECTED` |
| URL 数据库是 `mtx_rdp_dev_only` 但 catalog 不同 | `LAUNCH_REJECTED` |
| 连接已关闭 | `LAUNCH_REJECTED` |
| `isClosed()` 或 `getMetaData()` 抛出 `SQLException`，以及 `getURL()` 抛出 `SQLException` | `LAUNCH_REJECTED` |
| 声明地址不是回环地址，即使执行连接是本机 | `LAUNCH_REJECTED` |
| 传入另一条连接对象 | `LAUNCH_REJECTED`，说明为“校验连接与执行连接不一致” |

跳过项仍是 `DevOnlyKafkaLiveTest` 与 `DevOnlyRawPayloadProbeLiveTest`，环境变量没有打开。没有新增 Maven 依赖，也没有执行全仓库 `./mvnw -B clean verify`。

JDBC 测试使用进程内 `Proxy` 替身。Worker 测试用 Mockito 替身替换存储和原文读取，Pipeline 使用真实 `SinglePassPipeline` 与桩阶段。测试没有连接 `127.0.0.1:3306`。

`git diff --check` 退出码为 0。新增文件是未跟踪文件，已单独检查行尾空白，没有命中。`git diff --stat` 为空，因为没有已跟踪文件被修改。

依赖检查命令：

```bash
./mvnw -B -pl platform-core,platform-writer,app-worker -am dependency:tree -Dincludes=com.mysql:mysql-connector-j,org.springframework:spring-jdbc,org.springframework.boot:spring-boot-starter-web,org.mybatis:mybatis
```

过滤结果里只有 `app-worker` 的既有 `com.mysql:mysql-connector-j:9.7.0`。`platform-core` 和 `platform-writer` 没有 MySQL 驱动、Spring JDBC、Web Starter 或 MyBatis。三个模块的 POM 都没有改动。

没有执行全仓库 `./mvnw -B clean verify`，所以 `app-admin` 没有进入这次反应器测试。

## 9. 未执行的真实数据库验收

以下项目留到下一阶段单独授权后再做：

- 创建真实 DEV_ONLY 任务行
- 启动 Worker 并领取
- 读取真实原文、校验摘要并执行 Pipeline
- 核对 Task / Attempt 的 `RUNNING`、`SUCCEEDED`、`FAILED` 与 `pipeline_outcome`
- 验证 `connectionTimeZone=UTC` 下的 `DATETIME(3)` 与会话时区 `SYSTEM/CST` 的写入结果
- 并发 `SKIP LOCKED` 只领一条
- 提交中断后的真实连接状态

本轮没有执行 `INSERT`、`UPDATE`、`DELETE` 或 DDL。

## 10. 尚存问题

- 预期摘要不在表中。真实验收必须由调用方按 `raw_payload_ref` 提供 `PayloadDigestExpectation`。缺失预期会完成成 `FAILED`，不能当成跳过校验。
- 领取 `commit()` 已成功但恢复自动提交失败时，任务可能停在 `RUNNING`。本实现不自动恢复、不重领、不重放。
- 正式 Worker 执行权、租约和代次仍待单独 ADR。本实现不把 DEV_ONLY 单次执行升级为该模型。
- 公开入口不能把另一条连接交给 Worker。包内 `admit` 可以传入另一条连接，但会拒绝且不领取。反射仍能碰到私有许可构造器，那不是支持的调用路径。
- 准入信任执行连接自己报告的 URL 和 catalog，不会另开连接去探测对端。伪造的连接替身可以谎报元数据；真实驱动报告的是该连接自己的 URL。
- `address=`、多主机、用户信息和未加方括号的 IPv6 当前无法可靠解析，因此直接拒绝。
- 后续验收仍要由显式调用方打开连接，并调用 `DevOnlyExecEntry.runOnce`。默认 Spring 启动不会做这件事。真实数据库运行验收尚未进行。
- 普通单表读写仍是显式 SQL。工程没有 MyBatis-Plus 会话和统一事务管理器，本轮不新建这套设施。后续若要让普通读写进入 MyBatis-Plus，需要先有独立决策，并让显式 SQL 加入同一个事务管理器。
