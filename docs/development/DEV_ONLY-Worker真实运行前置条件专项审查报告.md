# DEV_ONLY Worker 真实运行前置条件专项审查报告

审查基线是 `ad76094023f14287b9bd7f14d508fe49cc211f38`。本轮只读代码、测试和已有报告，不改 Java、POM、配置、DDL 或权限，不连接 MySQL，不执行 DML，不启动常驻 Worker。

结论：常规 Worker 还不能进入下一轮真实运行。阻断有两项。原文表和任务表都没有可在读取前独立取出的预期长度与 SHA-256。停机可以一直等在尚未返回的 JDBC 调用上，5 秒只限制循环已经结束后的线程退出。

本报告里的设计方案都没有实施。

## 1. 审查基线和文件范围

| 项 | 内容 |
| --- | --- |
| 基线 | `ad76094023f14287b9bd7f14d508fe49cc211f38`，与审查开始时的 `origin/main` 一致。证据等级：已由代码确认（`git rev-parse HEAD`） |
| 本轮动作 | 读源码、测试、仓库内 DDL 脚本、已入库报告，以及本机 Maven 仓库中的 Spring Framework 6.2.19、Spring Boot 3.5.16 源码 |
| 没有做 | 连接 MySQL、核对线上 `SHOW CREATE`、启动 `WorkerApplication`、执行 `./mvnw`、提交或推送 |

本轮没有重新执行构建或测试。下文引用的测试结论来自这些测试的当前源码，以及 [DEV_ONLY-Task-Worker正常应用生命周期实现报告.md](DEV_ONLY-Task-Worker正常应用生命周期实现报告.md) 记录的那次 `./mvnw -B clean verify`。那次构建成功只说明当时的单元测试和上下文测试通过，不表示常规 Worker 已经真实运行通过。

### 代码

- `app-worker/src/main/java/com/mtx/rdp/worker/exec/PayloadDigestCheck.java`
- `app-worker/src/main/java/com/mtx/rdp/worker/exec/PayloadDigestExpectation.java`
- `app-worker/src/main/java/com/mtx/rdp/worker/exec/DevOnlyExecAcceptance.java`
- `app-worker/src/main/java/com/mtx/rdp/worker/exec/DevOnlyExecWorker.java`
- `app-worker/src/main/java/com/mtx/rdp/worker/exec/WorkerTaskExecution.java`
- `app-worker/src/main/java/com/mtx/rdp/worker/exec/WorkerTaskExecutionConfiguration.java`
- `platform-writer/src/main/java/com/mtx/rdp/writer/payload/MysqlRawPayloadStore.java`
- `platform-writer/src/main/java/com/mtx/rdp/writer/payload/RawPayloadStore.java`
- `platform-writer/src/main/java/com/mtx/rdp/writer/payload/RawPayloadReadResult.java`
- `platform-writer/src/main/java/com/mtx/rdp/writer/exec/DevOnlyExecSql.java`
- `platform-writer/src/main/java/com/mtx/rdp/writer/exec/DevOnlyExecTaskStore.java`
- `platform-pipeline/src/main/java/com/mtx/rdp/pipeline/SinglePassPipeline.java`
- `app-worker/src/main/resources/dev-only/raw-payload-probe.sql`
- `app-worker/src/main/resources/application.yml`

### 测试

- `app-worker/src/test/java/com/mtx/rdp/worker/exec/WorkerTaskExecutionTest.java`
- `app-worker/src/test/java/com/mtx/rdp/worker/exec/DevOnlyExecWorkerTest.java`
- `app-worker/src/test/java/com/mtx/rdp/worker/exec/DevOnlyExecAcceptanceTest.java`

测试里的 `reference -> null` 只存在于测试双精度。生产代码没有 `PayloadDigestCheck` 实现类。证据等级：已由代码确认。

### 对照文档

- [DEV_ONLY-Task-Worker第一轮真实运行验收报告.md](DEV_ONLY-Task-Worker第一轮真实运行验收报告.md)
- [DEV_ONLY-Task-Worker真实运行验收程序实现报告.md](DEV_ONLY-Task-Worker真实运行验收程序实现报告.md)
- [DEV_ONLY-Task-Worker全仓库构建与真实运行前检查报告.md](DEV_ONLY-Task-Worker全仓库构建与真实运行前检查报告.md)
- [DEV_ONLY-Task-Worker建表执行与结构验收报告.md](DEV_ONLY-Task-Worker建表执行与结构验收报告.md)
- [DEV_ONLY-Task-Worker正常应用生命周期实现报告.md](DEV_ONLY-Task-Worker正常应用生命周期实现报告.md)

## 2. 预期摘要来源的证据链

### 2.1 原文表只有引用和正文

仓库脚本 `raw-payload-probe.sql` 定义 `dev_only_raw_payload_probe` 为两列：`raw_payload_ref BINARY(16)` 主键，`payload_bytes LONGBLOB NOT NULL`。没有长度列，也没有 SHA-256 列。证据等级：已由代码确认。

`MysqlRawPayloadStore.insert` 只插入这两列。读取只按引用取出 `payload_bytes`，结果类型 `RawPayloadReadResult` 也只有正文或失败，不带预期摘要。该存储类没有更新正文的语句。证据等级：已由代码确认。

2026-11-30 的真实运行前检查报告记录当时库中该表只有这两列，行数为 0。本轮没有再连接数据库，所以当前库表是否仍是这个结构，证据等级是仅由文档或历史报告确认。

### 2.2 任务表只保存引用

`dev_only_exec_task` 有 `raw_payload_ref`，没有长度和 SHA-256。领取 SQL 把引用交给 Worker，不附带摘要。证据等级：已由代码确认（`DevOnlyExecSql`）。建表报告中的 `SHOW CREATE` 与此一致，证据等级：仅由文档或历史报告确认。

任务和原文之间的联系只是任务行上的 `raw_payload_ref`。数据库脚本没有从任务表到原文表的外键。Worker 用这个引用调用 `RawPayloadStore.read`。证据等级：已由代码确认。

### 2.3 尝试表上的摘要是完成后的观察值

`INSERT_ATTEMPT` 只写 `attempt_id`、`task_id`、`worker_id`、`started_at`。`payload_length` 和 `payload_sha256` 在 `COMPLETE_ATTEMPT` 才写入。写入值来自 Worker 刚刚读到的正文：先 `PayloadSha256.digest(payload)`，通过 `expectedFor` 之后，再放进完成记录。证据等级：已由代码确认。

因此这两列不能当作读取前的预期。领取时它们还是空的；完成后它们记录的是本次读回字节的摘要。用它们充当预期，等于用结果核对结果。

### 2.4 第一轮真实运行的数字是事后核对

第一轮报告记录正文 `source=dev-only-accept`，长度 22，SHA-256 `8f97b7a784218f88c50737ad88ac3981ff0fc1d481ab44df3b250e69bcbdbc38`。只读核验把表中的 `payload_sha256`、读回字节的重算值、程序报告和独立 `shasum` 做了比对。同一份报告写明：预期 SHA-256 不是表字段，核验使用本次原文重算。证据等级：仅由文档或历史报告确认。本轮没有重算，也没有再查那一行。

这证明那一次已知原文、读回字节和完成后写入的观察摘要彼此一致。它没有留下一份供以后 Worker 单独读取的预期摘要。

### 2.5 验收程序的预期只活在该进程内存里

`DevOnlyExecAcceptance` 在原文往返字节一致之后，用调用方仍持有的 `command.payload()` 计算 `PayloadDigestExpectation`。交给 Worker 的函数只在引用相等时返回这份内存值，其他引用返回空。证据等级：已由代码确认。

这个函数不是 Spring Bean，也不会在 `WorkerTaskExecution` 启动时出现。常规生命周期要求容器里已经有 `PayloadDigestCheck`，否则在 `DriverManager.getConnection` 之前失败。生产代码没有该接口的实现类。证据等级：已由代码确认。缺少该 Bean 时不打开连接，证据等级：已由自动化测试确认（`WorkerTaskExecutionTest` 的缺 Bean 用例）。

## 3. 当前摘要校验能力和缺口

### 3.1 五个问题

1. 当前系统是否存在持久化的预期长度和 SHA-256？

不存在。原文表没有这两列。任务表没有这两列。尝试表的两列是完成后的观察值。验收程序的预期在进程内存中。证据等级：已由代码确认。线上表结构与脚本一致这一层，证据等级：仅由文档或历史报告确认。

2. 摘要由谁产生、何时产生、写入何处？

| 摘要 | 产生者 | 时间 | 去向 |
| --- | --- | --- | --- |
| 预期摘要 | 验收程序，对调用方仍持有的原始字节 | 保存并读回一致之后、领取之前 | 只留在该进程的 `PayloadDigestCheck` 闭包里，不写表 |
| 实际摘要 | `DevOnlyExecWorker`，对刚刚读回的 `payload_bytes` | 调用 Pipeline 之前 | 与预期比较；通过或失败后写入尝试表 |
| 观察摘要 | `COMPLETE_ATTEMPT` | 任务完成时 | `dev_only_exec_attempt.payload_length`、`payload_sha256` |

证据等级：已由代码确认。

3. Worker 读取原文时，能否取得与原文独立的预期摘要？

不能。`read` 只返回正文。`expectedFor` 的返回值必须由调用方另行提供。常规 Worker 没有这个提供方。证据等级：已由代码确认。

4. 是否可能出现摘要与原文一起被错误修改，导致校验失去意义？

当前没有持久化预期，所以不存在“两列一起被改”的现成路径；校验对常规 Worker 还没有可用来源。若以后把预期和正文放在同一账号都能改的同一行，并在同一次更新里一起改掉，比较仍然会通过。Worker 自己的语句今天不更新原文表。证据等级：已由代码确认。

历史检查报告记录 `mtx_rdp_dev` 对 `mtx_rdp_dev_only.*` 拥有 `DELETE`、`DROP`、`ALTER`。本轮没有复查权限，证据等级：仅由文档或历史报告确认。该账号是否仍能 `UPDATE` 原文行，本轮尚未验证。

5. 最小设计缺口是什么？

保存正文的那一方，必须在任务可被领取之前，用当时的正文冻结长度和 SHA-256，写到 Worker 只读、且 Worker 在比较前不会更新的位置。Worker 读取正文后再单独读出这份冻结值，对读回字节重算并比较。不能使用刚读回的字节自己充当预期，不能使用尝试表的完成后观察列，也不能用固定值、空实现或永远匹配的实现代替。

这份冻结存储现在不存在。要增加列或表，属于后续单独决定，本轮不改 DDL。

### 3.2 现有校验实际拦住什么

`DevOnlyExecWorker.execute` 的顺序是：读正文、对读回字节算 SHA-256、调用 `expectedFor`、不一致或为空则记 `PAYLOAD_DIGEST` 且不调用 Pipeline。证据等级：已由代码确认。Worker 测试覆盖了空预期、长度不符和摘要不符，证据等级：已由自动化测试确认。

这条校验只在调用方已经持有独立预期时有意义。验收程序满足这一点，因为它比较的是保存前的原始字节，不是 Worker 后来读到的字节。常规 `WorkerTaskExecution` 不持有原始字节，也没有可查询的冻结值，所以这条校验在常规生命周期里还无法成立。

### 3.3 明确排除的做法

下列做法都不能用来放行常规 Worker：

- 把本次 `read` 的结果再哈希一次，当作 `expectedFor` 的返回值。
- 读取 `dev_only_exec_attempt.payload_sha256` 当作预期。
- 在配置或代码里放一组固定长度和摘要。
- 增加永远返回匹配、或对所有引用返回空却仍进入 Pipeline 的实现。
- 在没有 `PayloadDigestCheck` Bean 时仍打开连接并领取任务。当前代码已经拒绝最后一种，应保持。

## 4. 停机时序及连接生命周期

本轮没有修改停机行为。下面是当前实现。

```mermaid
sequenceDiagram
    participant Caller as 关闭线程 [复用]
    participant Life as WorkerTaskExecution.stop [复用]
    participant Worker as DevOnlyExecWorker [复用]
    participant Loop as 执行线程 mtx-rdp-dev-only-exec [复用]
    participant Db as MySQL JDBC [外部]

    Caller->>Life: stop()
    Life->>Worker: stop()
    Note over Worker: stopped=true，此后新的领取被拒绝
    Life->>Loop: 唤醒空闲等待
    Life->>Life: awaitFinished() 无超时
    Note over Loop,Db: 已经进入的 runOnce 继续，直到 JDBC 返回
    Loop-->>Life: 循环 finally 倒数完成闩
    Life->>Life: 线程池 shutdown
    Life->>Life: awaitTermination 最多 5 秒
    Life->>Db: discardConnection()
```

四个阶段必须分开看。

| 阶段 | 当前行为 | 证据 |
| --- | --- | --- |
| 停止新领取 | `stop()` 先把 Worker 的 `stopped` 设为真，并置 `stopRequested`。循环只在调用 `runOnce` 之前检查这两个标志。已经通过检查、正在执行的那一次会继续完成 | 已由代码确认。空闲停机不再领取、执行中只完成当前一次，已由自动化测试确认 |
| 等待已领取任务 | `awaitFinished()` 在完成闩归零之前循环等待。中断只被记住，不结束等待，也不关闭连接 | 已由代码确认。没有用真实阻塞 JDBC 覆盖这条等待，该交互尚未验证 |
| JDBC 连接释放 | `releaseConnection()` 写在 `awaitTermination` 的 `finally` 中，位置在 `awaitFinished()` 返回之后。执行线程还停在 `runOnce` 里时，生命周期不会调用它 | 已由代码确认 |
| 进程退出 | 执行线程不是守护线程。`stop()` 不返回时，Spring 关闭线程停在这次调用里，进程也停在这里 | 已由代码确认。没有用挂起的套接字做进程级验证，该现象尚未验证 |

### 4.1 五个停机问题

1. 当前停机是否可能无限等待？

会。`runOnce` 里的 `FOR UPDATE`、原文读取或完成更新只要不返回，`awaitFinished()` 就不返回。JDBC URL 只有 `useSSL`、`allowPublicKeyRetrieval`、`characterEncoding` 和 `connectionTimeZone`。执行代码没有 `setQueryTimeout`，也没有 `setNetworkTimeout`。证据等级：已由代码确认。

驱动在未设置这些参数时的默认超时，本轮没有从 Connector/J 源码或一次真实阻塞中确认。证据等级：尚未验证。

2. `THREAD_EXIT_WAIT` 的 5 秒实际限制什么？

它只传给 `ExecutorService.awaitTermination`。调用点在完成闩已经归零之后，也就是循环已经离开 `runOnce` 之后。它不限制任务、事务、套接字或 `awaitFinished()`。

把它理解成“任务最多再跑 5 秒”是错的。5 秒耗尽时抛出“执行线程没有退出”，`finally` 仍会 `releaseConnection()`。此时 `runOnce` 已经返回，所以这不是在执行中的语句上关连接。证据等级：已由代码确认。没有测试把线程故意留在 `awaitTermination` 阶段，该分支尚未验证。

3. 等待期间能否保证不再领取下一条任务？

能保证不再开始下一次 `runOnce`。`worker.stop()` 发生在等待之前。循环在下一次领取前检查 `stopRequested`；一次执行返回后，若结果允许再领取，也会再检查一次。提交未知、领取失败、完成失败、`STOPPED` 和 `LAUNCH_REJECTED` 的 `anotherClaimPermitted` 为假。证据等级：已由代码确认。空闲、执行中和失败后不再领取下一条，已由自动化测试确认。

正在执行的那一次不会因为 `stop()` 被取消。这是现有语义，不是漏洞。

4. 当前任务未完成时，是否可能提前关闭 JDBC 连接？

生命周期不会。连接释放排在 `runOnce` 返回之后。

Worker 自己会在提交结果未知时调用 `discardConnection`，随后不再读、不再完成、不再开第二条连接。那是既有的提交未知协议，不是生命周期为了结束等待而关连接。证据等级：已由代码确认，并由提交未知测试确认只领取一次且不重放。

5. 提交结果未知时，是否可能自动重试或重建连接？

不会。`WorkerTaskExecutionConfiguration` 只在启动时打开一条连接。循环看到不可再领取的结果就停止。关闭路径不再调用 `DriverManager`。证据等级：已由代码确认，已由自动化测试确认。

### 4.2 应用关闭超时为什么限制不到这次等待

`WorkerTaskExecution` 没有覆盖 `stop(Runnable)`。Spring Framework 6.2.19 的默认实现先调用 `stop()`，返回后再执行回调。`DefaultLifecycleProcessor.doStop` 在同一条关闭线程上调用这个方法；阶段超时 `CountDownLatch.await` 写在整轮 `doStop` 之后。

因此，`stop()` 不返回时，回调还没执行，阶段超时的等待也还没开始。Spring Boot 3.5.16 的 `LifecycleProperties` 把每阶段超时默认设为 30 秒，本仓库没有配置 `spring.lifecycle.timeout-per-shutdown-phase`。这 30 秒限制的是回调迟到，不限制已经堵在 `stop()` 内部的 JDBC。证据等级：已由代码确认（本仓库源码加上本机 Spring 6.2.19、Spring Boot 3.5.16 源码）。本仓库没有自动化测试覆盖这次 Spring 关闭交互。

`destroyMethod = "close"` 会再调用 `stop()`。它排在生命周期 `stop()` 返回之后，所以同样等不到一条还没返回的 JDBC。证据等级：已由代码确认。

### 4.3 事务和异常退出

领取在 `autocommit=true` 时自己开启事务，完成时提交。提交抛出 `SQLException` 记为提交未知：关闭连接，不再执行 SQL，不重放 Pipeline。证据等级：已由代码确认。

`SinglePassPipeline` 把接入、转换、质量检查和写入四个阶段的 `RuntimeException` 收成失败结果。Worker 收到失败结果后走完成更新，不因此再领取。证据等级：已由代码确认。阶段失败后仍只领取一次，已由自动化测试确认。

`DevOnlyExecWorker.execute` 没有再包一层。若 `pipeline.execute` 之外的代码在领取提交之后抛出未捕获异常，循环的 `catch` 会停止线程并不再领取，但不会补写完成。任务可能停在 `RUNNING`。这条路径没有自动化测试。证据等级：已由代码确认；真实库上的残留行尚未验证。重启不扫描 `RUNNING`，不回收，不重放。证据等级：已由代码确认。

### 4.4 关闭与事务应如何协调

保持现在的顺序，不要为了让 `stop()` 尽快返回而改变它：

1. 先停止新领取。
2. 等待已经进入的这一次 `runOnce` 自行返回。等待期间不中断语句，不关闭还在使用的连接，不因为超时把任务再领一次。
3. 这一次返回之后，再 `discardConnection()`。提交未知若已在内部关闭，重复关闭保持幂等。
4. 进程退出跟着这次返回走。若以后需要有界退出，应先决定语句超时的 `SQLException` 落入明确失败还是提交未知，并由现有事务分类处理。不能从关闭线程直接掐断连接。

## 5. 可能的故障场景和影响

| 场景 | 当前结果 | 证据 |
| --- | --- | --- |
| 打开常规 Worker，但容器没有 `PayloadDigestCheck` | 启动失败，连接不打开，线程不创建 | 已由代码确认，已由自动化测试确认 |
| 用读回字节自己的哈希充当预期 | 校验恒通过，正文被改也发现不了 | 生产代码没有这条路径。已由代码确认它会被接口接受，因为接口不检查预期从哪来 |
| 用尝试表的 `payload_sha256` 充当预期 | 领取时该列为空，完成后又是本次读回值，校验没有独立来源 | 已由代码确认 |
| 原文在保存后被改，再由常规 Worker 领取 | 没有冻结预期可比对 | 已由代码确认。线上是否发生过这种修改，尚未验证 |
| 停机时当前语句一直不返回 | 关闭线程和进程一直停在 `awaitFinished()`。5 秒和 30 秒都还没开始计 | 已由代码确认。真实阻塞尚未验证 |
| 停机时任务正在执行且 JDBC 正常返回 | 这一次完成，不再领取下一条，然后关连接 | 已由自动化测试确认（测试用内存替身，不是真实 MySQL） |
| 完成提交的结果未知 | 关闭该连接，不读后续结果，不重试，不再开连接 | 已由代码确认，已由自动化测试确认 |
| 领取已提交，完成前出现未捕获异常 | 循环停止，不补写完成，不重试。任务可能保持 `RUNNING`，下次启动不回收 | 已由代码确认。没有对应测试，真实残留行尚未验证 |
| 把 5 秒当成任务超时去关连接 | 当前代码没有这样做。若以后这样做，会把仍在执行的事务切成提交未知或连接中断 | 当前行为已由代码确认 |

第一轮手动验收的 `VERIFIED` 只覆盖验收程序自己持有预期的那一次成功路径。它没有执行 `WorkerTaskExecution`，也不能当作常规 Worker 的真实运行通过。证据等级：仅由文档或历史报告确认。

## 6. 可选设计方案

以下方案都未实施，也不在本轮改代码或 DDL。

### 6.1 预期摘要

| 方案 | 做法 | 优点 | 缺点 |
| --- | --- | --- | --- |
| A. 保存时冻结 | 保存正文的同一事务写入长度和 SHA-256。Worker 只读该值，再与读回字节的新哈希比较。比较前没有更新语句 | 常规 Worker 可以在不持有原始字节时发现事后被改的正文 | 需要新的列或表，以及谁可以更新该值的决定。同一账号若同时改正文和冻结值，校验仍会通过 |
| B. 维持调用方内存 | 继续只由还持有原始字节的验收程序提供预期 | 第一轮手动验收已经按这个方式做完一次 | `WorkerTaskExecution` 领取的是早先写下的任务，进程里没有原始字节，方案不可用 |
| C. 读回后自证 | 用刚读到的正文计算预期 | 不改表就能启动 | 校验失去意义。本轮明确排除 |

推荐先不做实现。在方案 A 的存储位置、写入方和更新权限被明确之前，不给常规 Worker 增加 `PayloadDigestCheck`。方案 B 只继续服务于显式调用的手动验收，不接入应用生命周期。

### 6.2 停机

| 方案 | 做法 | 优点 | 缺点 |
| --- | --- | --- | --- |
| A. 保持无界等待 | 继续先停领取、再等当前 `runOnce`、最后关连接。不把 5 秒解释成任务超时 | 不中断 JDBC，不在结果未知时重试 | 一条不返回的语句会让应用关闭和进程退出一直停住 |
| B. 关闭线程上强行结束 | 超时后中断语句或关闭正在使用的连接 | `stop()` 可以返回 | 会把未完成事务变成提交未知或连接中断。本轮明确排除 |
| C. 语句超时进入现有分类 | 为这条连接单独设置查询或套接字超时，超时异常仍按明确失败或提交未知处理，关闭线程继续只等待 | 挂起有机会变成一次已分类的失败，而不是无限期停机 | 超时值、失败类别和是否允许留下 `RUNNING` 都还没有决定。不能顺便变成重试 |

推荐保持方案 A，直到有明确决定。若要避免无限期关闭，只考虑方案 C，并且仍由 Worker 线程走完这一次分类，不由关闭线程掐断连接。方案 B 不采用。

候选时序只表示方案 A 的边界，没有对应代码改动：

```mermaid
sequenceDiagram
    participant Caller as 关闭线程 [复用]
    participant Life as WorkerTaskExecution [复用]
    participant Loop as 执行线程 [复用]
    participant Db as MySQL [外部]

    Caller->>Life: 停止新领取 [复用]
    Life->>Loop: 等待当前 runOnce [复用]
    Note over Loop,Db: 不中断、不关连接、不重试
    Loop-->>Life: 本次分类结果返回
    Life->>Db: 此后才释放连接 [复用]
    Life-->>Caller: 然后才允许进程继续退出
```

## 7. 是否允许进入下一轮真实运行

不允许把常规 Worker 进入下一轮真实运行。

两项阻断都还在：

- 没有与正文独立、可在读取前取得的持久化预期摘要。缺 Bean 时当前代码会拒绝启动，这个拒绝应保持。
- 停机等待没有上限，5 秒和 Spring 的 30 秒阶段超时都不覆盖正在执行的 JDBC。

第一轮手动验收已经 `VERIFIED`。那是 `DevOnlyExecAcceptanceMain` 的一次成功，不是 `WorkerApplication` 生命周期里的常规 Worker。生命周期实现报告里的构建和 296 项测试同样不是真实运行通过。

手动验收程序在调用方仍持有原始字节时，可以继续作为单独授权的验收入口。那不等于放行常规 Worker。

## 8. 尚需用户明确的决策

1. 冻结的预期长度和 SHA-256 放在哪里，由谁在保存正文时写入，Worker 是否永远只有读取语句。
2. 开发账号仍可改原文表时，摘要与正文被同一次修改一起改掉，是否接受为 DEV_ONLY 的残余风险。本轮没有复查该账号权限。
3. 应用关闭是否允许一直阻塞到当前 JDBC 调用返回。若不接受，语句超时的异常必须落入明确失败还是提交未知。
4. 5 秒是否维持为“循环已结束后的线程退出等待”。它不能改成任务超时或关连接的时限。
5. 领取已提交但完成前异常退出、任务留在 `RUNNING` 且重启不回收，在下一次真实运行前是否接受。

未决定前不实现 `PayloadDigestCheck`，不改 `WorkerTaskExecution.stop`，不增加 JDBC 超时，也不启动常驻 Worker。
