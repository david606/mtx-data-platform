# DEV_ONLY Task / Worker 正常应用生命周期实现报告

- 实现前基线：`af82a99dca11a5ff3a54a842518742855e872fff`
- 第一轮真实运行：[DEV_ONLY-Task-Worker第一轮真实运行验收报告.md](DEV_ONLY-Task-Worker第一轮真实运行验收报告.md)，结论 `VERIFIED`
- 本轮结论：常规 Worker 可以按配置装配已有执行组件。默认关闭。本轮没有连接真实 MySQL，也没有启动常驻进程

## 1. 变更前

`WorkerApplication` 启动 Spring 上下文，不调用 `DevOnlyExecEntry`。已验证的领取和执行只从 `DevOnlyExecAcceptanceMain` 手动进入。

```mermaid
sequenceDiagram
    actor Operator as 操作者 [外部]
    participant App as WorkerApplication [复用]
    participant Manual as DevOnlyExecAcceptanceMain [复用]
    participant Entry as DevOnlyExecEntry [复用]
    participant Db as MySQL mtx_rdp_dev_only [外部]
    Operator->>App: 常规进程启动
    Note over App,Entry: 不调用执行入口，不连接数据库
    Operator->>Manual: 单独的手动进程
    Manual->>Entry: 验收开关打开后才执行
    Entry->>Db: 只在这次手动验收中连接
```

## 2. 变更后

手动入口保持独立。常规启动只在 `mtx.rdp.exec.enabled=true` 时装配同一套存储、Worker 和内存 Pipeline。`MTX_RDP_DEV_EXEC_ACCEPTANCE` 不绑定这个开关。

```mermaid
sequenceDiagram
    actor Operator as 操作者 [外部]
    participant App as WorkerApplication [复用]
    participant Config as WorkerTaskExecutionConfiguration [新增]
    participant Life as WorkerTaskExecution [新增]
    participant Entry as DevOnlyExecEntry [复用]
    participant Worker as DevOnlyExecWorker [复用]
    participant Pipe as SinglePassPipeline [复用]
    participant Db as MySQL mtx_rdp_dev_only [外部]
    Operator->>App: 常规进程启动
    alt 开关不是 true
        Note over App,Db: 不创建执行组件，不连接数据库
    else 显式打开并且启动保护通过
        App->>Config: 装配已有组件
        Config->>Db: 打开一条连接
        Config->>Life: 注册生命周期
        Life->>Entry: runOnce，不带请求键
        Entry->>Worker: 只领取最早的一条 PENDING
        Worker->>Pipe: 摘要通过才执行内存四阶段
        App->>Life: 关闭
        Life->>Worker: stop
        Note over Worker,Db: 已进入本次执行的任务仍按本次结果完成，之后不再领取
    end
```

| 节点 | 模块 | 职责 |
| --- | --- | --- |
| [新增] `WorkerTaskExecutionProperties` | `app-worker` | 绑定 `mtx.rdp.exec`。默认关闭。文本不包含口令 |
| [新增] `WorkerTaskExecutionConfiguration` | `app-worker` | 开关打开后才打开一条 JDBC 连接，并装配已有存储、Worker 和内存 Pipeline。失败时关闭连接，不启动线程 |
| [新增] `WorkerTaskExecution` | `app-worker` | 单线程调用不带请求键的 `DevOnlyExecEntry.runOnce`。关闭时先停新的领取，再等待当前这一次结束 |
| [复用] `DevOnlyExecEntry`、`DevOnlyExecWorker`、`DevOnlyExecTaskStore`、`MysqlRawPayloadStore` | 现有模块 | 领取、完成、事务和未知提交边界保持原实现 |
| [复用] `SinglePassPipeline` 及四个内存阶段 | 现有模块 | 内存连接、UTF-8 转换、结构检查和内存写入。不是 Doris，也不是 Kafka |
| [复用] `DevOnlyExecAcceptanceMain` | `app-worker` | 仍是手动入口，不是 Spring Bean |

`DevOnlyExecRunResult` 增加 `anotherClaimPermitted`。它只表示连接上可以领取另一条任务。未知提交、领取失败和完成失败都是 false，生命周期据此停止，不从结果文本猜测。

对既有链路的影响：默认启动仍然不连接数据库、不领取任务。手动验收仍按请求键领取，不走这条循环。无请求键领取语句本身没有改写。没有新增 Maven 模块，没有改表，没有改数据库权限，也没有把 Quartz 放进 Pipeline。

## 3. 装配

`WorkerTaskExecutionConfiguration` 只有在 `mtx.rdp.exec.enabled=true` 时创建 `workerTaskExecution`。创建顺序是：

1. 校验 placement、scope、回环地址、3306、`mtx_rdp_dev_only`、非 root 账号、口令和大于 0 的空闲等待。
2. 要求容器里已经有 `PayloadDigestCheck`。没有时直接失败，不打开连接。
3. 打开一条连接。测试可以替换打开方式，生产路径才使用 `DriverManager`。
4. 用这条连接做 `DevOnlyJdbcTarget` 准入。不通过就关闭连接并失败。
5. 用已有的 `DevOnlyExecTaskStore`、`MysqlRawPayloadStore`、内存 `SinglePassPipeline` 和 `DevOnlyExecWorker` 构造生命周期。来源名是 `dev-only-exec-worker`，与验收来源 `dev-only-exec-acceptance` 分开。

原文表默认是 `dev_only_raw_payload_probe`。口令只从配置绑定读取，`application.yml` 不写口令。`toString` 也不包含口令。

## 4. 生命周期

执行线程只有一个，因为整条链路共用一条 JDBC 连接。空闲等待只发生在没有领到任务之后，用来避免空转。它不是租约扫描间隔，也不是 Quartz。

关闭时调用已有的 `DevOnlyExecWorker.stop()`。停机标志只挡住下一次领取。已经通过领取并进入本次执行的任务，仍按本次结果完成，然后线程退出并关闭连接。关闭不会中断这条连接上的执行。

以下结果之后不再调用入口，也不另开连接：

- 领取或完成的提交结果未知。
- 领取失败，包括连接仍可复用的明确失败。
- 完成没有提交成功。
- 入口或执行抛出未预期异常。

一条任务已经提交为失败时，循环可以继续领取另一条。这不是重试刚才那条，也不扫描 `RUNNING`，不重领，不重放 Pipeline。

## 5. 默认关闭的证据

`application.yml` 写明 `mtx.rdp.exec.enabled=false`。`WorkerApplicationTest` 启动公司环境上下文后，容器里没有 `WorkerTaskExecution`。

自动化测试另外确认：

- 开关关闭时，连接打开次数是 0。
- `MTX_RDP_DEV_EXEC_ACCEPTANCE=true` 不会创建执行 Bean。
- 非回环地址、缺少摘要来源时，失败发生在打开连接之前。
- 连接目标不是 `mtx_rdp_dev_only` 时，连接被关闭一次，执行线程没有留下。

这些测试使用连接替身。它们不是新的真实数据库运行。

## 6. 测试

`./mvnw -B clean verify` 于 2026-11-30 22:55:59 +0800 结束，结果 `BUILD SUCCESS`，耗时 1 分 22 秒。没有跳过测试，也没有关闭检查。

| 模块 | 测试 |
| --- | --- |
| `platform-common` | 31 通过，0 失败，0 跳过 |
| `platform-core` | 25 通过，0 失败，0 跳过 |
| `platform-messaging` | 5 通过，0 失败，1 跳过 |
| `platform-connector` | 12 通过，0 失败，0 跳过 |
| `platform-transform` | 5 通过，0 失败，0 跳过 |
| `platform-quality` | 3 通过，0 失败，0 跳过 |
| `platform-writer` | 46 通过，0 失败，0 跳过 |
| `platform-pipeline` | 18 通过，0 失败，0 跳过 |
| `app-admin` | 29 通过，0 失败，0 跳过 |
| `app-worker` | 120 通过，0 失败，1 跳过 |

合计 296 条，294 通过，0 失败，2 跳过。跳过的仍是未打开环境变量的 `DevOnlyKafkaLiveTest` 和 `DevOnlyRawPayloadProbeLiveTest`。

`WorkerTaskExecutionTest` 覆盖默认关闭、验收开关隔离、启动失败不留线程、显式装配后的无请求键领取、空闲关闭、执行中关闭、单任务失败、数据库异常、未知提交和可复用领取失败。`DevOnlyExecAcceptanceTest` 仍然通过，手动入口没有变成 Spring Bean。

## 7. 尚未实现

- 应用里没有可注入的预期摘要来源。只把开关打开时，启动会在连接之前失败，不会领取已有任务。
- 不恢复 `RUNNING`，不重领，不重放。
- 提交结果未知后不重连，也不重试。
- 这条循环仍是内存 Pipeline，不是 Doris 写入，也不是 Kafka 消费。
- 没有 Quartz，没有租约到期接管，也没有第二个 Worker 线程。
- 本轮没有对真实 `mtx_rdp_dev_only` 做新的 DML，也没有启动常驻 `WorkerApplication`。

## 8. 后续真实运行前需要满足的条件

1. 单独授权一轮真实运行，并明确只使用 `mtx_rdp_dev_only`、本机 3306 和非 root 账号。
2. 口令只放在环境变量或受保护的本地文件，不写入仓库。
3. 先提供已经设计过的 `PayloadDigestCheck`。当前没有这个 Bean，开关打开也不会领取任务。
4. 显式设置 `mtx.rdp.exec.enabled=true`、回环地址、`mtx_rdp_dev_only` 和大于 0 的空闲等待。不要用 `MTX_RDP_DEV_EXEC_ACCEPTANCE` 代替这个开关。
5. 接受现有关闭语义：停机后不再领取；正在执行的一次会完成；未知提交后停止并且不重试。
6. 真实运行仍要和手动验收分开记录。构建通过不能写成真实运行通过。

没有提交，也没有推送。
