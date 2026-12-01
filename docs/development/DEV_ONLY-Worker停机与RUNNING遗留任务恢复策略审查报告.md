# DEV_ONLY Worker 停机与 RUNNING 遗留任务恢复策略审查报告

审查基线：`05f180aff241cdef804b6c1b603a1cc6e4e38b42`。

本报告只比较方案。它不修改 Java、SQL、DDL、配置或数据库，也不把任何候选写成已经实现。DEV_ONLY 常规 Worker 仍默认关闭。这里的建议只覆盖这条 DEV_ONLY 链路，不是生产 Worker 的最终方案。

证据等级：

| 等级 | 含义 |
| --- | --- |
| 已由代码确认 | 当前仓库源码可以直接核对 |
| 已由本机依赖源码确认 | 本机 Maven 仓库中的 Spring Framework 6.2.19 与 Spring Boot 3.5.16 源码 |
| 已由自动化测试源码确认 | 测试源码覆盖该分支。本轮没有重新执行测试 |
| 仅由历史文档确认 | 只出现在既有设计或建表报告中。本轮没有再查库 |
| 设计判断 | 由现有约束推出，还没有对应实现 |
| 尚未验证 | 没有用真实阻塞套接字、进程退出或数据库行核对 |

本轮没有执行 `./mvnw`，没有连接 MySQL，没有启动常规 Worker。

## 1. 当前真实代码行为

### 1.1 调用顺序

常规 Worker 启动后只做一件事：在非守护线程 `mtx-rdp-dev-only-exec` 上循环调用不带请求键的 `DevOnlyExecEntry.runOnce`。一次执行的顺序是：

1. 启动保护通过后，调用 `DevOnlyExecWorker.claimAndExecute`。
2. `DevOnlyExecTaskStore.claim` 在自动提交为真时自己开始事务：锁定一行 `PENDING`，更新为 `RUNNING`，插入 Attempt，然后 `commit`。
3. 领取提交成功且连接仍可复用之后，才按原文引用做一次完整性读取。
4. 完整性通过后调用 `SinglePassPipeline.execute`。当前装配是内存接入、转换、质量检查和 `InMemoryRecordWriter`。
5. `DevOnlyExecTaskStore.complete` 在另一事务里同时更新任务和 Attempt，然后 `commit`。
6. 循环根据结果决定继续领取、空闲等待，或停止领取。

`WorkerTaskExecution.start` 不扫描已有 `RUNNING`。领取语句只选择 `status = 'PENDING'`。证据等级：已由代码确认。

### 1.2 七个停机阶段

这七步不是同一个超时。

| 阶段 | 当前行为 | 证据 |
| --- | --- | --- |
| 停止领取新任务 | `WorkerTaskExecution.stop` 先置 `stopRequested`，再调用 `DevOnlyExecWorker.stop`。下一次 `runOnce` 之前若已停机，领取不会开始。一次执行返回后，若结果仍允许再领取，也会再看一次停机标志 | 已由代码确认。空闲停机不再领取、执行中只完成当前一次，已由自动化测试源码确认 |
| 等待当前任务执行 | `awaitFinished()` 在完成闩归零前循环调用无超时的 `CountDownLatch.await`。中断只被记住，不结束等待，也不关闭连接 | 已由代码确认。没有用阻塞 JDBC 覆盖这条等待，该交互尚未验证 |
| JDBC 查询超时 | 连接 URL 只有 `useSSL`、`allowPublicKeyRetrieval`、`characterEncoding`、`connectionTimeZone`。执行代码没有 `setQueryTimeout`、`setNetworkTimeout`、`socketTimeout` 或 `connectTimeout` | 已由代码确认。驱动在这些参数缺省时的实际超时尚未验证 |
| Pipeline 执行时间 | `pipeline.execute` 位于同一次 `runOnce` 内，没有单独时限。当前写入器只把结果放进进程内存 | 已由代码确认 |
| 完成事务提交 | 任务更新和 Attempt 更新都在 `commit()` 之前。`commit()` 抛出 `SQLException` 时返回 `CommitUnknown`，关闭连接，不重放 | 已由代码确认 |
| 连接释放 | 生命周期的 `releaseConnection()` 写在 `awaitFinished()` 返回并且 `awaitTermination` 结束之后。执行线程还停在 `runOnce` 时，生命周期不会调用它。提交未知路径由 Worker 自己 `discardConnection` | 已由代码确认 |
| Worker 线程退出 | 线程 `setDaemon(false)`。完成闩归零后才 `shutdown`，再等待 `THREAD_EXIT_WAIT`，也就是 5 秒 | 已由代码确认。没有测试把线程留在 `awaitTermination`，该分支尚未验证 |

5 秒只限制“循环已经离开 `runOnce` 之后，线程池是否退出”。它不限制任务、事务、套接字或 `awaitFinished()`。5 秒耗尽时抛出“执行线程没有退出”，`finally` 仍释放连接；此时语句已经返回，所以这不是在执行中的语句上关连接。证据等级：已由代码确认。

### 1.3 Spring 阶段超时为什么限制不到这次等待

`WorkerTaskExecution` 没有覆盖 `stop(Runnable)`。Spring Framework 6.2.19 的默认实现先调用 `stop()`，返回后再执行回调。`DefaultLifecycleProcessor.doStop` 在同一条关闭线程上调用它；阶段超时的 `CountDownLatch.await` 写在整轮 `doStop` 之后。

因此，`stop()` 不返回时，回调还没执行，阶段超时也还没开始。Spring Framework 6.2 自身的缺省是 10 秒。Spring Boot 3.5.16 的 `LifecycleProperties` 把它改成 30 秒。本仓库没有 `spring.lifecycle.timeout-per-shutdown-phase`。这 30 秒限制的是回调迟到，不是 JDBC 调用。证据等级：已由本机依赖源码确认，并已由本仓库配置确认。本仓库没有自动化测试覆盖这次 Spring 关闭交互。

`destroyMethod = "close"` 会再调用 `stop()`。它排在生命周期 `stop()` 返回之后，同样等不到一条还没返回的 JDBC。证据等级：已由代码确认，并已由 Spring `Lifecycle.stop` 的关闭顺序说明确认。

### 1.4 领取、完成和重启

领取事务：

- 回滚成功：任务保持 `PENDING`，没有 Attempt。返回确定失败。
- 提交成功：任务为 `RUNNING`，Attempt 已插入且 `finished_at`、`outcome` 为空。之后才读取原文和执行 Pipeline。
- `commit()` 抛错，或回滚失败：提交结果未知。关闭连接，不读取原文，不执行 Pipeline，不改成 `FAILED`。若库里实际已经提交，行保持 `RUNNING`。

完成事务：

- 回滚成功：任务仍是 `RUNNING`，Attempt 仍未完成。
- 提交成功：任务和 Attempt 一起进入 `SUCCEEDED` 或 `FAILED`。
- `commit()` 抛错，或回滚失败：提交结果未知。不重放 Pipeline，不再次更新，不把未知写成终态。

`ExecTaskStatus` 只允许 `PENDING → RUNNING`，以及 `RUNNING → SUCCEEDED|FAILED`。`RUNNING` 不能回到 `PENDING`。完成语句还要求 `status = 'RUNNING' AND worker_id = ?`。新进程的 `DevOnlyExecWorkerId.generate()` 每次启动生成新的 UUIDv4，不能用新标识完成旧行。证据等级：已由代码确认。

Attempt 读取在同一任务读到多行时直接失败。设计草案里的 Attempt 表对 `task_id` 有唯一键。本轮没有再查库，所以唯一键是否仍在库里只由历史 DDL 草案和建表记录确认。代码已经按“一任务一行 Attempt”处理。证据等级：代码假设已由代码确认；库中唯一键仅由历史文档确认。

`RUNNING` 的列形状约束（必须有 `worker_id` 和 `started_at`，不能有 `finished_at` 和失败信息）写在 DDL 草案的 `CHECK` 中。本轮没有执行 `SHOW CREATE TABLE`。证据等级：仅由历史文档确认。

### 1.5 当前 Pipeline 的副作用范围

`WorkerTaskExecutionConfiguration.memoryPipeline` 使用 `InMemoryMessageConnector`、`Utf8StructureTransform`、`RequiredStructureCheck` 和 `InMemoryRecordWriter`。内存写入的回执只标识这次进程内写入，不调用 Doris，也不连接集群。证据等级：已由代码确认。

这只说明当前这条 DEV_ONLY 装配没有持久外部写入。进程退出后，内存结果一起消失。它不是“Pipeline 永远没有外部副作用”的证明，也不能当成自动重放的幂等保证。证据等级：设计判断。

### 1.6 当前停机时序

```mermaid
sequenceDiagram
    participant Caller as 关闭线程 [复用]
    participant Life as WorkerTaskExecution.stop [复用]
    participant Worker as DevOnlyExecWorker [复用]
    participant Loop as 执行线程 [复用]
    participant Db as MySQL JDBC [外部]

    Caller->>Life: stop()
    Life->>Worker: stop()
    Note over Worker: 此后新的领取被拒绝
    Life->>Loop: 唤醒空闲等待
    Life->>Life: awaitFinished() 无超时
    Note over Loop,Db: 已经进入的 runOnce 继续，直到 JDBC 或 Pipeline 返回
    Loop-->>Life: 循环 finally 倒数完成闩
    Life->>Life: awaitTermination 最多 5 秒
    Life->>Db: discardConnection()
```

变更前没有另一条已完成的业务停机链路。上面就是当前实现。没有新增节点。

| 节点 | 状态 | 模块与职责 |
| --- | --- | --- |
| 关闭线程 | [复用] | Spring 关闭线程，调用生命周期 `stop()` |
| WorkerTaskExecution | [复用] | `app-worker`。停止领取、等待当前 `runOnce`、之后释放连接 |
| DevOnlyExecWorker | [复用] | `app-worker`。拒绝新领取；已经开始的一次继续做完 |
| 执行线程 | [复用] | `app-worker`。非守护线程，承载 JDBC、Pipeline 和完成事务 |
| MySQL JDBC | [外部] | 本机 DEV_ONLY 库。当前没有语句或套接字超时 |

对既有链路的影响：本报告不改变代码，没有影响。

## 2. 两类问题的故障场景

### 2.1 停机可能无限等待

场景：关闭已经发出，执行线程正停在 `FOR UPDATE`、完整性 `SELECT`、完成 `UPDATE` 或 `commit()`，对端不再返回。

结果：`awaitFinished()` 不返回，Spring 的 30 秒阶段超时还没开始，5 秒线程退出等待也还没开始。非守护线程和关闭线程一起停住。连接保持打开，事务是否仍在由数据库决定，应用不再推进。证据等级：等待链路由代码确认。真实套接字挂起尚未验证。

这个场景和下面几件事不同：

- 空闲等待可以被 `notifyAll` 打断，不会无限停在 `idle.wait`。证据等级：已由代码确认。
- Pipeline 当前没有远程调用。它只有在进程内不返回时才会拖住同一次 `runOnce`。证据等级：装配已由代码确认；进程内死循环尚未验证。
- 提交未知是 `commit()` 或回滚已经抛错之后的分类，不是关闭线程主动中断语句。

### 2.2 领取提交成功后留下 RUNNING

下面几种行看起来一样：任务是 `RUNNING`，Attempt 的 `finished_at` 和 `outcome` 为空。重启后的领取语句看不到它们。

| 场景 | 进程退出前应用知道什么 | Pipeline 是否已经执行 | 重启后 |
| --- | --- | --- | --- |
| 领取 `commit()` 成功，随后进程消失 | 没有机会再分类。库里领取已经提交 | 无法判断。可能还没进入 `execute`，也可能已经返回但完成事务没提交 | 不扫描，不回收，不重放 |
| 领取已提交，但恢复自动提交失败 | 进程仍在。返回领取失败，不调用 Pipeline，并丢弃连接 | 这条活进程路径没有调用 Pipeline | 进程结束后，行上没有“未调用 Pipeline”的标记，无法和上一行区分 |
| 领取已提交，`runOnce` 之外抛出未捕获异常 | 循环记录“未设计的异常”后停止领取，不补写完成 | 可能已经调用，也可能没有 | 同上，不回收 |
| 完成 `commit()` 抛错 | 进程仍在，并记为完成提交未知。不重放，不再次更新 | 已经调用。完成是否落库未知 | 不查询结果，也不把未知改写成终态 |
| 进程在 `commit()` 往返期间消失 | 没有 Java 分类 | 领取事务或完成事务都可能刚好处在提交边界 | 与提交未知相同的是结果不可由客户端断定；不同的是没有“提交未知”这条应用记录 |

前三行和第四行的差别：前三行应用没有一次成功返回的完成提交；第四行应用明确知道 Pipeline 已经跑过，并且拒绝再跑。进程消失时，这个差别不在表上。证据等级：分支已由代码确认。真实库中的残留行尚未验证。

当前内存 Pipeline 在进程消失后没有留下 Doris 或 Kafka 写入。证据等级：已由代码确认。即使如此，应用仍然不能从残留行证明“Pipeline 没有跑过”，所以不能据此自动再执行一次。证据等级：设计判断。

提交未知和进程异常退出必须分开：

- 提交未知：客户端已经看到 `commit()` 或回滚抛错，主动关闭连接，并且禁止再用查询去猜结果。进程还活着，循环停止。
- 进程异常退出：没有这段分类代码。未提交事务在连接断开后会不会回滚，本轮没有用断连核对。已经返回成功的提交则保持已提交。客户端没有一条“提交未知”日志可以依赖。

证据等级：Java 分类已由代码确认。断连后的数据库回滚尚未验证。

## 3. 方案比较

### 3.1 停机

```mermaid
sequenceDiagram
    participant Caller as 关闭线程 [复用]
    participant Life as WorkerTaskExecution.stop [修改]
    participant Loop as 执行线程 [修改]
    participant Db as MySQL JDBC [外部]

    Caller->>Life: stop()
    Note over Life: 只停止新领取，并等待执行线程自己返回
    Loop->>Db: 语句或套接字超时 [规划中]
    alt 超时发生在 commit 之前且回滚成功
        Loop->>Loop: 沿用确定失败 [规划中]
    else 超时发生在 commit 或回滚失败
        Loop->>Loop: 沿用提交未知，不重放 [规划中]
    end
    Loop-->>Life: runOnce 返回后完成闩归零
    Life->>Db: 现有释放连接
```

候选节点都标成 [规划中]。本报告不实现这条链路。

| 方案 | 行为 | 风险和代价 |
| --- | --- | --- |
| A. 无限等待当前任务 | 保持现在的 `awaitFinished()` | 关闭可以永远不返回。阶段超时和 5 秒都不介入。代价是一次挂起的 JDBC 拖住整个进程。不改变事务分类 |
| B. 有界等待，但不关闭正在使用的连接 | 关闭线程等到上限后返回，执行线程和连接继续 | 只让 `stop()` 返回，不能让进程退出：执行线程不是守护线程，仍停在 JDBC 上。若以后为了结束线程再关连接，就变成禁止的做法，并把一条可能已提交的语句做成新的提交未知。阶段超时仍然不是 JDBC 超时 |
| C. JDBC 查询和网络超时，加上有界停机，并区分确定失败与提交未知 | 超时发生在执行线程自己的 JDBC 调用上。线程按现有规则分类后再离开 `runOnce`。关闭线程只等待这个返回，不从外面关连接 | 可以给语句挂起一个上限。`commit()` 上的超时必须仍是提交未知，不能写成 `FAILED`。回滚成功才是确定失败。Pipeline 的进程内停顿不受 JDBC 超时约束。超时数值和驱动缺省行为都还没定 |
| D. 只调大 Spring 阶段超时，或在超时后中断执行线程 | 不采用 | 阶段超时在 `stop()` 返回前不会开始。中断不能取消已经发出的 JDBC，也不能代替查询超时。强制中断后再关连接，与“不要因为等待到期就关闭正在使用的连接”冲突 |

A 的证据等级：已由代码确认。B、C、D 的取舍是设计判断。

C 里的有界停机，是执行线程因自己的 JDBC 超时而返回之后，现有等待自然结束。它不是关闭线程在到期时关闭连接，也不是把 `spring.lifecycle.timeout-per-shutdown-phase` 当成语句超时。

### 3.2 RUNNING 遗留

| 方案 | 行为 | 风险和代价 |
| --- | --- | --- |
| A. 保持 RUNNING，人工介入 | 自动路径维持现状 | 不会重复执行。没有操作规程时，行会一直留着。新进程即使想手工收尾，也不能用自己的新 `worker_id` 调用现有 `complete` |
| B. 租约和超时回收 | 增加租约到期后的自动改状态或自动再执行 | 表上无法证明 Pipeline 没跑过。自动再执行没有幂等保证。Attempt 按一任务一行设计，不能再插入一次尝试而不改表。把 `RUNNING` 改回 `PENDING` 违反状态机；若库中 `CHECK` 仍在，还会违反行形状。租约、generation、fencing token 都要新的列和完成条件。DEV_ONLY 不应先把这套写成生产协议 |
| C. 启动时只读扫描，另给人工恢复入口 | 启动只查询并报告 `RUNNING`。另一条经过确认的人工入口才能收尾 | 只读扫描不改行，也不重放。人工收尾若要落成终态，必须沿用原 `worker_id`，在原 Attempt 上补完成，并且不调用 Pipeline。失败分类尚未命名。扫描会在启动时多一次查询 |
| D. 在调用 Pipeline 之前另提交一条“已经开始执行”的标记 | 用新列或新状态区分“还没进入 Pipeline”和“可能已经进入” | 标记提交之后、Pipeline 返回之前仍然无法知道外部副作用。当前内存装配没有可持久化的外部写入，标记也不能证明这一点。它改变任务生命周期，还可能碰到现有 `CHECK`。不足以支持自动重放 |

A 的现状已由代码确认。B、C、D 的取舍是设计判断。

自动回收会导致重复执行的条件是：回收把同一任务再次送进 `pipeline.execute`。当前完成条件、状态机和一任务一行 Attempt 都没有为第二次执行留位置。即使当前写入只在内存中，也不能把“这次没有持久副作用”写成以后可以自动重放。证据等级：设计判断。

Attempt 历史：现有完成语句更新的是 `finished_at IS NULL AND outcome IS NULL` 的那一行。人工收尾若走这条语句，历史留在原行里，不删除、不另插。另开一次 Attempt 才需要改唯一键。证据等级：语句已由代码确认；唯一键仅由历史文档确认。

execution generation、lease、fencing token：当前没有这些列。`worker_id` 只是一次进程启动的 UUID，完成语句用它防止别的标识写终态。它不是租约，也没有续期或代次。进程消失后，这个标识不会使行被重新领取。证据等级：已由代码确认。

## 4. 推荐策略

停机采用 C 的方向，并保持 A 直到该方向被确认并实现。

1. 关闭线程继续只做两件事：停止新领取，然后等待当前执行线程返回。
2. 查询超时和网络超时加在执行线程自己的 JDBC 调用上。超时抛错后，沿用现在的分类：`commit()` 或回滚失败是提交未知；回滚成功是确定失败。
3. 关闭线程不因为等待到期关闭正在使用的连接，也不中断这条连接。
4. 不配置 Spring 阶段超时来充当 JDBC 超时。5 秒线程退出等待保持现在的含义。
5. Pipeline 仍没有单独时限。当前内存 Pipeline 的停顿不由 JDBC 超时覆盖。不为它增加打断事务的线程中断。

RUNNING 采用 C，自动行为保持 A。

1. 不自动把 `RUNNING` 改回 `PENDING`。
2. 不自动重放 Pipeline。
3. 不增加租约、generation 或 fencing token。
4. 若下一轮得到单独授权，启动时可以只读列出 `RUNNING` 及未完成 Attempt，只记录标识、原 `worker_id`、开始时间，不更新。
5. 人工恢复入口不在本轮。以后若做，它必须使用行上原有的 `worker_id`，在同一条未完成 Attempt 上写入终态，并且不调用 Pipeline。失败分类要先命名。
6. 提交未知继续保持未知。不用启动扫描的结果去补一次完成或重放。

这组建议只针对 DEV_ONLY 常规 Worker。生产 Worker 的停机、租约和幂等还没有设计，不能把这里的选择直接当成生产方案。证据等级：设计判断。

### 4.1 推荐策略若被采纳后的节点

| 节点 | 状态 | 模块与职责 |
| --- | --- | --- |
| WorkerTaskExecution | [修改] | `app-worker`。停机语义不变；等待仍以执行线程返回为准 |
| JDBC 连接参数或语句超时 | [新增] | `app-worker` 的 DEV_ONLY 连接。只限制本线程的 JDBC 调用 |
| 启动只读扫描 | [新增] | 模块未选定到具体类。只报告残留 `RUNNING`，不改状态 |
| 人工恢复入口 | [规划中] | 未实现。不在自动启动路径里 |
| DevOnlyExecTaskStore 的提交未知 | [复用] | `platform-writer`。分类保持不变 |
| SinglePassPipeline | [复用] | `platform-pipeline`。不因停机或恢复被重放 |
| 任务表和 Attempt 表 | [复用] | 推荐策略不增加列 |

对既有链路的影响：在被确认并实现之前没有影响。实现 C 的 JDBC 超时后，一次挂起的语句会变成确定失败或提交未知，而不再无限停住关闭线程。只读扫描不改变领取和完成。

## 5. 对现有表结构的影响

推荐策略本身不要求新表、新列、新索引或新状态。

| 对象 | 推荐策略下的影响 |
| --- | --- |
| `dev_only_exec_task` | 不改。`RUNNING` 仍只由现有完成条件进入终态 |
| `dev_only_exec_attempt` | 不改。不插入第二行，不删除未完成行 |
| `dev_only_raw_payload_probe` | 不改。完整性列与本问题无关 |
| 租约、generation、fencing token | 不加入。若以后选择方案 B，才需要新的 DDL，并重新审查 `CHECK` 和唯一键 |

人工恢复若将来把残留行写成 `FAILED`，使用的仍是现有列：`finished_at`、`failure_category`、`failure_detail`，以及 Attempt 的 `outcome`。那是一次新的写入行为，不是本报告已经做的结构变更。`CHECK` 是否接受某个新的失败分类，本轮没有查库。证据等级：设计判断；`CHECK` 正文仅由历史文档确认。

## 6. 对 Java 接口和测试的预期影响

以下都没有实现。

| 位置 | 预期 |
| --- | --- |
| `platform-core` | 不改 `ExecTaskStatus`。不增加 `RUNNING → PENDING` |
| `platform-pipeline` | 不改 Pipeline 接口，也不让它依赖 Writer 或 JDBC |
| `DevOnlyExecTaskStore` | 提交未知和完成条件保持。只读扫描若要做，是新的只读查询，不放进 `claim` 或 `complete` |
| `WorkerTaskExecution` | 继续由执行线程返回来结束等待。连接超时放在打开连接或语句上，而不是放进 `stop()` 里关连接 |
| `WorkerTaskExecutionProperties` | 若采用 C，超时数值要成为配置。缺省不能写成已经验证过的生产值 |
| 测试 | 需要覆盖：超时发生在 `commit()` 之前且回滚成功时不重放；超时发生在 `commit()` 上时保持提交未知且不重放；关闭线程到期时不调用 `discardConnection`；启动扫描只读、不领取 `RUNNING`；人工入口未实现前，没有测试把它写成已经存在 |

现有测试已经覆盖空闲停机不再领取、执行中的一次仍完成，以及提交未知不重放。它们不覆盖阻塞 JDBC、阶段超时和残留 `RUNNING` 的真实行。证据等级：测试源码已核对；本轮没有重新执行。

## 7. 需要用户确认的决策

1. 是否接受停机方向 C：JDBC 查询超时和网络超时由执行线程自己分类，关闭线程只等待，不关闭正在使用的连接。
2. 超时数值，以及它们分别作用于连接建立、普通语句和 `commit()` 的哪一层。本报告不给默认秒数。
3. Pipeline 的进程内停顿是否继续接受无限等待。推荐是继续接受，直到有单独的协作式时限；该时限也不能靠关连接实现。
4. 残留 `RUNNING` 是否确认永不自动重领、永不自动重放。
5. 下一轮若继续，是否只做启动时的只读扫描。人工写成 `FAILED` 是否另一次授权，以及失败分类用什么文本。
6. 是否确认本轮不增加租约、generation、fencing token，也不把该决定写成生产 Worker 方案。

在这六项有答复之前，不开始实现。

## 8. 是否具备进入下一轮实现的条件

不具备。

停机方向、超时数值、Pipeline 停顿是否单独设限、只读扫描是否纳入下一轮、人工收尾是否允许写库，都还没有确认。只读扫描即使范围较小，也会改变常规 Worker 的启动行为，同样需要单独授权。

本轮没有修改代码，没有执行构建，没有连接数据库，没有提交，也没有推送。
