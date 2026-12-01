# DEV_ONLY Worker 停机超时与 RUNNING 遗留任务只读扫描实施报告

实施基线：`8fdf8227d41721b04a1f4f887452bb1820f6f233`。

本报告只覆盖 DEV_ONLY 常规 Worker。它不是生产 Worker 的最终设计。本轮没有执行 DDL 或 DML，没有连接公司数据库，没有启动公司环境常规 Worker，没有提交，也没有推送。

证据等级：

| 等级 | 含义 |
| --- | --- |
| 源码确认 | 当前仓库源码或本机 Connector/J 9.7.0 源码可以直接核对 |
| 测试源码确认 | 测试源码覆盖该分支 |
| 自动化测试实际执行确认 | 本轮 `./mvnw -B clean verify` 已执行并通过 |
| 真实数据库验证 | 连上 MySQL 后核对超时或残留行 |
| 尚未验证 | 没有对应的真实套接字、真实库或进程级证据 |

## 1. 实际修改的文件

| 文件 | 变更 |
| --- | --- |
| `app-worker/src/main/java/com/mtx/rdp/worker/exec/DevOnlyJdbcTimeouts.java` | 新增。集中生成驱动属性，并只给这条 Worker 连接上的语句设置查询超时 |
| `app-worker/src/main/java/com/mtx/rdp/worker/exec/WorkerTaskExecutionProperties.java` | 增加三个 Duration 配置，启动时校验为正数 |
| `app-worker/src/main/java/com/mtx/rdp/worker/exec/WorkerTaskExecutionConfiguration.java` | 打开连接时写入网络超时，并包装语句超时 |
| `app-worker/src/main/resources/application.yml` | 写入已确认的三个超时 |
| `app-worker/src/main/resources/META-INF/spring-configuration-metadata.json` | 登记这三个配置 |
| `app-worker/src/main/java/com/mtx/rdp/worker/exec/WorkerTaskExecution.java` | 领取前只读扫描；扫描失败则不领取 |
| `app-worker/src/main/java/com/mtx/rdp/worker/exec/DevOnlyExecEntry.java` | 增加启动扫描入口。启动保护未通过时不查询 |
| `app-worker/src/main/java/com/mtx/rdp/worker/exec/DevOnlyExecWorker.java` | 扫描只调用只读方法，不领取、不完成、不调用 Pipeline |
| `platform-writer/src/main/java/com/mtx/rdp/writer/exec/DevOnlyExecSql.java` | 增加只读 `SELECT_RUNNING` |
| `platform-writer/src/main/java/com/mtx/rdp/writer/exec/DevOnlyRunningRead.java` | 新增只读结果 |
| `platform-writer/src/main/java/com/mtx/rdp/writer/exec/DevOnlyExecTaskStore.java` | 增加 `readRunning()`。不开启事务，不更新 |
| `app-worker/src/test/java/com/mtx/rdp/worker/exec/DevOnlyJdbcTimeoutTest.java` | 新增驱动参数、语句超时和非法配置测试 |
| `app-worker/src/test/java/com/mtx/rdp/worker/exec/WorkerTaskExecutionTest.java` | 覆盖扫描、fail-closed、停机等待和 Pipeline 无独立超时 |
| `platform-writer/src/test/java/com/mtx/rdp/writer/exec/DevOnlyExecTaskStoreTest.java` | 覆盖超时分类、只读扫描和 RUNNING 不被新进程领取 |

没有修改表结构、正式原文表、Kafka 或 Doris 配置。没有新增 Maven 模块。

## 2. JDBC 驱动版本与参数依据

`./mvnw -B -pl app-worker -am dependency:tree -Dincludes=com.mysql:mysql-connector-j` 解析为 `com.mysql:mysql-connector-j:jar:9.7.0:compile`。`app-worker` 的 POM 没有自己写版本。证据等级：自动化测试实际执行确认（依赖树命令已执行）。

本机 `mysql-connector-j-9.7.0-sources.jar` 中的语义：

| 参数 | 驱动定义 | 单位 | 实际使用位置 |
| --- | --- | --- | --- |
| `connectTimeout` | `PropertyKey.connectTimeout`，`IntegerPropertyDefinition`，缺省 0 表示不限制。说明文本是 socket connect 的毫秒超时 | 毫秒 | `StandardSocketFactory.connect` 把该值传给 `Socket.connect` |
| `socketTimeout` | `PropertyKey.socketTimeout`，缺省 0 表示不限制。说明文本是网络套接字操作的毫秒超时 | 毫秒 | `NativeSocketConnection.connect` 在握手前调用 `Socket.setSoTimeout`。握手后恢复的仍是这个值 |
| `Statement.setQueryTimeout` | `StatementImpl.setQueryTimeout` 执行 `setTimeoutInMillis(seconds * 1000)`，并由 `CancelQueryTask` 在到期后取消语句 | 秒 | 只作用于调用了它的 `Statement`。`ConnectionImpl.commit()` 不读取这个值 |

证据等级：源码确认。没有对真实 MySQL 套接字计时，连接建立和套接字读取的墙钟行为尚未验证。

语句超时和 Socket 超时不是同一个东西。语句超时由执行线程在普通 SQL 上设置，到期后驱动尝试取消该语句。Socket 超时限制套接字读取，包括 `commit()` 等待服务器回包。`commit()` 期间的 Socket 超时仍然进入现有的 `commit()` 异常分支，分类为提交结果未知。

两条超时都是 30 秒。语句取消和套接字断开可能几乎同时发生。若断开发生在 `commit()` 往返中，结果仍按提交未知处理，不改写成确定失败。这个竞态没有用真实连接验证。证据等级：设计判断；分类分支已由源码确认。

## 3. 三类超时的配置位置

配置前缀仍是 `mtx.rdp.exec`。名称使用 Duration，值本身带单位：

| 配置 | 已确认值 | 传给驱动的值 |
| --- | --- | --- |
| `connection-timeout` | `5s` | `connectTimeout=5000` |
| `statement-timeout` | `30s` | `Statement.setQueryTimeout(30)` |
| `socket-timeout` | `30s` | `socketTimeout=30000` |

`WorkerTaskExecutionProperties.requireReady()` 要求三个值都是正数，并且毫秒数不超过 `Integer.MAX_VALUE`。语句超时还必须是 1 到 2147483 之间的整数秒，避免 `setQueryTimeout` 把不足 1 秒变成 0，也避免秒数乘 1000 溢出。证据等级：源码确认，测试源码确认，自动化测试实际执行确认。

`DevOnlyJdbcTimeouts.driverProperties` 把连接超时和 Socket 超时放进 `DriverManager.getConnection(url, properties)` 的属性，不写进 URL。测试用 Connector/J 的 `ConnectionUrl` 和 `JdbcPropertySetImpl.initializeProperties` 解析同一组 URL 与属性，读回 5000 和 30000。这是驱动属性解析，不是一次真实 TCP 连接。证据等级：自动化测试实际执行确认。真实连接建立尚未验证。

语句超时由 `DevOnlyJdbcTimeouts.limitStatements` 包装这一条 Worker 连接。`prepareStatement`、`prepareCall` 和 `createStatement` 返回的 `Statement` 都会收到 `setQueryTimeout`。其他模块的连接不经过这个包装。证据等级：源码确认，自动化测试实际执行确认。

Spring `spring.lifecycle.timeout-per-shutdown-phase` 没有配置，也没有被当作 JDBC 超时。线程退出等待仍是 `WorkerTaskExecution` 里的 5 秒，并且仍只在 `runOnce` 返回之后生效。证据等级：源码确认。

## 4. SQL 超时覆盖范围

Worker 执行线程上的普通 SQL 都从这条被包装的连接创建：

| 路径 | 语句 |
| --- | --- |
| 启动扫描 | `SELECT_RUNNING` |
| 领取 | `LOCK_PENDING`、原文引用查询、`MARK_RUNNING`、`INSERT_ATTEMPT` |
| 原文完整性 | `MysqlRawPayloadStore.readIntegrity` 的单次 SELECT |
| 完成 | `COMPLETE_TASK`、`COMPLETE_ATTEMPT` |

测试让扫描、空领取、完成和完整性读取都走包装连接，并断言每个创建出的语句都收到 30 秒查询超时。`createStatement` 和 `prepareCall` 也覆盖到，虽然当前 Worker 主路径没有调用它们。证据等级：自动化测试实际执行确认。

`Connection.commit()` 和 `rollback()` 不是 `Statement`。它们不受 `setQueryTimeout` 约束，受 Socket 超时约束。证据等级：源码确认。

验收入口 `DevOnlyExecEntry.runOnce` 不负责打开这条常规 Worker 连接。本轮没有把超时包装扩到其他 DEV_ONLY 工具类。证据等级：源码确认。

## 5. 提交未知语义

原有分类没有改写：

| 情况 | 行为 |
| --- | --- |
| `commit()` 之前的 SQL 抛出 `SQLTimeoutException`，回滚成功 | 确定失败。不调用 Pipeline，不提交 |
| 同上，但回滚也失败 | 提交结果未知。关闭连接，不再查询，不再次 `commit` |
| `commit()` 抛出 `SQLTimeoutException` | 提交结果未知。只尝试这一次 `commit`。不把任务改成 `FAILED`，不重放 Pipeline |

领取提交未知后，Worker 停止后续领取，不读取原文，也不调用 Pipeline。证据等级：分类由源码确认；`SQLTimeoutException` 分支由测试源码确认，并已由自动化测试实际执行确认。没有用真实驱动超时触发这些异常，真实超时异常类型尚未验证。

## 6. 停机时序

变更前：关闭线程停止领取、唤醒空闲等待，然后无超时等待当前 `runOnce`。JDBC 没有查询超时和套接字超时。连接在 `runOnce` 返回之后才由生命周期释放。

```mermaid
sequenceDiagram
    participant Caller as 关闭线程 [复用]
    participant Life as WorkerTaskExecution.stop [复用]
    participant Loop as 执行线程 [复用]
    participant Db as MySQL JDBC [外部]

    Caller->>Life: stop()
    Life->>Loop: 停止领取并唤醒空闲等待
    Life->>Life: awaitFinished() 无超时
    Note over Loop,Db: 语句可以一直不返回
    Loop-->>Life: runOnce 返回
    Life->>Db: 释放连接
    Life->>Life: 最多再等线程退出 5 秒
```

变更后：关闭顺序不变。普通语句和套接字有了上限，所以一次停在 JDBC 上的 `runOnce` 可以由执行线程自己返回。关闭线程仍然不关闭正在使用的连接，也不中断执行线程。

```mermaid
sequenceDiagram
    participant Caller as 关闭线程 [复用]
    participant Life as WorkerTaskExecution.stop [复用]
    participant Loop as 执行线程 [修改]
    participant Db as MySQL JDBC [外部]

    Caller->>Life: stop()
    Life->>Loop: 停止领取并唤醒空闲等待 [复用]
    Life->>Life: 等待执行线程自行返回 [复用]
    Loop->>Db: 语句超时或 Socket 超时 [新增]
    alt commit 之前且回滚成功
        Loop->>Loop: 确定失败 [复用]
    else commit 抛错或回滚失败
        Loop->>Loop: 提交未知，丢弃连接，不重放 [复用]
    end
    Loop-->>Life: runOnce 返回
    Life->>Db: 释放连接 [复用]
    Life->>Life: 最多再等线程退出 5 秒 [复用]
```

| 节点 | 状态 | 模块与职责 |
| --- | --- | --- |
| 关闭线程 | [复用] | 只调用 `stop()`。不关闭正在执行的连接，不中断执行线程 |
| WorkerTaskExecution | [修改] | `app-worker`。停机顺序不变；领取前增加只读扫描 |
| 执行线程 | [修改] | 自己处理 JDBC 超时和事务分类 |
| DevOnlyJdbcTimeouts | [新增] | `app-worker`。只作用于这条 DEV_ONLY 连接 |
| MySQL JDBC | [外部] | 超时参数已配置。真实套接字尚未验证 |

对既有成功、失败和提交未知分类没有改写。Pipeline 仍没有独立超时。测试把 Pipeline 停住后，关闭线程在放开 Pipeline 之前不释放连接，执行线程也没有被中断。证据等级：自动化测试实际执行确认。

JDBC 超时不能保证 Pipeline 卡住时也有界停机。当前 Pipeline 是内存四阶段，没有远程调用；若它自己不返回，`awaitFinished()` 仍然一直等待。证据等级：源码确认，并已由自动化测试实际执行确认。

## 7. RUNNING 只读扫描的调用时机

扫描发生在执行线程里、启动保护通过之后、第一次 `claim` 之前。Bean 创建时仍会打开连接并做原有的目标检查，但不会在初始化期间查询 `RUNNING`。手动验收的 `runOnce` 不调用这次扫描。

```mermaid
sequenceDiagram
    participant Loop as 执行线程 [修改]
    participant Entry as DevOnlyExecEntry.readRunning [新增]
    participant Store as DevOnlyExecTaskStore.readRunning [新增]
    participant Db as MySQL JDBC [外部]
    participant Pipe as SinglePassPipeline [复用]

    Loop->>Entry: 启动保护通过后扫描
    Entry->>Store: 只读
    Store->>Db: SELECT status = RUNNING，左连接未完成 Attempt
    Db-->>Store: 行或空结果
    Store-->>Loop: 不提交、不回滚、不更新
    Note over Loop,Pipe: 不调用 claim、complete 或 Pipeline
    Loop->>Db: 之后仍只锁定 PENDING [复用]
```

查询读取任务 ID、原 `worker_id`、`started_at`，以及未完成 Attempt 的 ID、`worker_id` 和 `started_at`。没有遗留任务时记录数量 0。有遗留任务时逐条记录这些标识，不记录原文。证据等级：源码确认，自动化测试实际执行确认。

扫描不修改任务和 Attempt，不新建 Attempt，不改 `worker_id` 或 `started_at`，不增加租约、generation 或 fencing token，也不提供人工恢复入口。新进程的领取语句仍然只选择 `PENDING`，所以旧的 `RUNNING` 不会被领走。证据等级：源码确认，自动化测试实际执行确认。真实库中的残留行尚未验证。

## 8. 扫描失败时的 fail-closed

扫描 SQL 失败、读到的标识无效、同一任务出现多条未完成尝试，或启动保护没有通过，都记为“DEV_ONLY 启动检查失败，停止领取”。执行线程随后不调用 `claim`。SQL 失败时连接标记为不可复用并关闭，避免带着失败连接继续领取。

这不是扫描成功。空结果才是成功，并记录数量 0。证据等级：源码确认，自动化测试实际执行确认。

## 9. 测试结果

`./mvnw -B clean verify` 于 2026-12-01 执行，结果 `BUILD SUCCESS`。

第一次执行停在既有的 `NacosRemoteAdmissionTest`，原因是本机 Docker 守护进程没有监听。启动本机 Docker 后重新执行同一条完整命令并通过。这次启动没有连接公司数据库，也没有启动常规 Worker。

汇总：

| 项 | 数量 |
| --- | --- |
| 测试总数 | 332 |
| 失败 | 0 |
| 错误 | 0 |
| 跳过 | 2 |

跳过的仍是既有的 `DevOnlyKafkaLiveTest` 和 `DevOnlyRawPayloadProbeLiveTest`。各模块汇总为：platform-common 31，platform-core 25，platform-messaging 6（跳过 1），platform-connector 12，platform-transform 5，platform-quality 3，platform-writer 63，platform-pipeline 18，app-admin 29，app-worker 140（跳过 1）。证据等级：自动化测试实际执行确认。

## 10. Maven 完整构建结果

`./mvnw -B clean verify`：`BUILD SUCCESS`。证据等级：自动化测试实际执行确认。

## 11. 当前仍未解决的问题

1. 三类超时没有在真实 MySQL 连接上计时。驱动参数解析已测，墙钟行为尚未验证。
2. Pipeline 没有独立超时。它卡住时，停机仍然可以无限等待。
3. 语句超时和 Socket 超时同为 30 秒。取消语句和套接字断开的先后没有真实连接证据。
4. `RUNNING` 仍不自动回收、不自动重放。没有人工恢复入口。
5. 进程消失后仍不能从行上判断 Pipeline 是否已经执行。当前内存 Pipeline 没有持久外部写入，这不是幂等证明。
6. 提交未知仍然未知。本轮没有用查询去猜测提交结果。
7. 常规 Worker 默认仍然关闭。此前原文完整性升级脚本是否已经在目标库执行，本轮没有再查库。

## 12. 是否具备进入公司开发环境验证的条件

不具备。

超时还没有真实数据库证据，Pipeline 卡住仍可能使停机无限等待，残留 `RUNNING` 也还没有公司库中的只读核对。本轮没有授权连接公司库或启动公司环境常规 Worker。上述实现也不能写成生产 Worker 的最终方案。
