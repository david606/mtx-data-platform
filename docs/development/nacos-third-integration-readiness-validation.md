# Nacos 第三轮验证：正式接入前准入

- 日期：2026-11-29
- 依据：[ADR-0006](../decisions/0006-nacos-config-center.md)、[第一轮兼容性验证](nacos-first-integration-compatibility-validation.md)、[第二轮远程配置读取](nacos-second-integration-remote-config-validation.md)
- 范围：隔离 Nacos Server 3.0.3 上的远程配置准入、客户端日志口令片段、配置监听回调。
- 不包含：Admin、Worker、Core、Pipeline 或正式 YAML 的修改，生产或公司 Nacos，MySQL、Kafka、Doris，Bean 动态刷新，线程池或数据库连接池重建。

结论只使用三类：实际通过、实际失败、未验证。

本轮没有修改根 POM、十个模块 POM、正式 `application` YAML、ADR-0006 或两个应用的代码。探针只存在于已删除的临时目录。

## 1. 验证环境及版本

| 项 | 实际值 | 分类 |
| --- | --- | --- |
| 仓库 | `main`，开始时 HEAD `41a0ea5`，工作区干净 | 实际通过 |
| JDK | Temurin 25.0.5.1+2 | 实际通过 |
| Maven | 3.9.6，与仓库 Wrapper 同一发行包 | 实际通过 |
| 操作系统 | Darwin 25.6.0，aarch64 | 实际通过 |
| Spring Boot | 3.5.16。探针启动横幅为 `Spring Boot :: (v3.5.16)` | 实际通过 |
| Spring Cloud | 2025.0.0 | 实际通过 |
| Spring Cloud Alibaba | 2025.0.0.0 | 实际通过 |
| Nacos Client | 3.0.3 | 实际通过 |
| Nacos Server | 3.0.3。`/v3/console/server/state` 的 `version` 为 `3.0.3`，`auth_enabled` 为 `true` | 实际通过 |

临时 Server 是新建容器 `mtx-rdp-nacos-probe-r3`，镜像 `nacos/nacos-server:v3.0.3`，单机模式。端口只绑定 `127.0.0.1`：18080、18848、19848、19849。gRPC 端口按客户端规则使用主端口加 1000，因此宿主机 19848 对应容器 9848。没有连接生产或公司 Nacos，没有连接 MySQL、Kafka 或 Doris。

两个 Namespace 是 `mtx-rdp-probe-a` 和 `mtx-rdp-probe-b`，Group 是 `MTX_RDP`。它们不是 ADR-0006 的 development、test 或 production。口令只放在本机模式 600 的临时文件，报告不记录口令、口令片段或 Token。

每个 Spring 测试单独启动一次 Maven，避免前一个 Nacos 客户端的 gRPC 连接留在同一 JVM。

## 2. 第二轮问题回顾

第二轮已经证明：指定 Namespace 和 Data ID 可以读到远程值，跨 Namespace 的 HTTP 读取是 403，非法批次可以阻止那个没有默认值的探针启动。

第二轮同时留下三个阻断：

1. `NacosConfigDataLoader` 在 `getConfig` 返回 null 时只记录 `is empty`，不抛出 `ConfigDataResourceNotFoundException`。Data ID 不存在和连接失败都走这条路径。当时上下文停住，是因为探针字段没有默认值，随后出现 `probe.runtime.name 不能为空`。这不是导入层失败。带本地默认值的应用不会被这一层拦住。
2. `NacosConfigService` 在 INFO 打印初始化参数。长度至少为 8 的口令会保留首尾各 2 个字符。打码不等于没有泄露口令片段。
3. `add-listener ok` 只表示本地注册。15 秒内没有执行 `receiveConfigInfo`。再次 `getConfig` 能读到新值，不能当作监听回调。

`nacos-basic`：第二轮开始时 `docker ps -a` 能看到已退出容器 `c45c9b6c489c`，镜像 `nacos/nacos-server:v2.5.1`。第二轮结束时它不在列表里。本轮用 `docker events --since 24h` 过滤 `nacos-basic` 与 `mtx-rdp-nacos`，没有找到删除或重建 `nacos-basic` 的事件。没有命令记录说明它为何消失。原因记为证据缺失。本轮没有删除、重建或修改它。镜像 `nacos/nacos-server:v2.5.1` 仍在。

## 3. 远程配置准入方案比较

变更前，非 optional 导入的实际路径是：

```mermaid
sequenceDiagram
    participant App as 探针启动
    participant Loader as NacosConfigDataLoader
    participant Server as Nacos Server 3.0.3
    participant Env as Spring Environment
    App->>Loader: nacos:dataId?group=MTX_RDP
    Loader->>Server: getConfig
    alt 内容存在
        Server-->>Loader: YAML
        Loader->>Env: 增加 group@dataId 属性源
    else 内容为空或连接失败
        Server-->>Loader: null 或连接失败
        Loader-->>App: 记录 is empty，不抛导入异常
        Note over Env: 本地 YAML 或环境变量仍可提供同名键
    end
```

比较过三种做法。

| 方案 | 启动时序 | 可靠性 | 维护成本 |
| --- | --- | --- | --- |
| 只校验业务 `@ConfigurationProperties` | 上下文刷新创建 Bean 时 | 本地 YAML、系统属性和环境变量都能填上同一个键。第二轮已经证明缺失配置会落到“字段没有默认值” | 低，但不能证明远程源存在 |
| `EnvironmentPostProcessor`，只读取名称为 `group@dataId` 的属性源 | `ConfigDataEnvironmentPostProcessor` 完成导入之后、Bean 创建之前。顺序是 `LOWEST_PRECEDENCE` | 属性源名称来自加载器里的 `group + "@" + dataId`。缺失、空文档和连接失败都不会留下这份源。本地同名键在别的属性源里，不能代替它 | 低。注册位置必须是 `META-INF/spring.factories` |
| 启动后再用 `ConfigService.getConfig` 复查 | `ApplicationRunner` 或等价回调，Bean 已经创建 | 能再读一次远程内容，但挡不住已经启动的 Bean，并且再建一个客户端 | 高于属性源检查 |

Spring Boot 3.5.16 的 `EnvironmentPostProcessor` 仍由 `SpringFactoriesLoader` 从 `META-INF/spring.factories` 加载。`META-INF/spring/org.springframework.boot.env.EnvironmentPostProcessor.imports` 不会注册它。只放 `.imports` 时，缺失 Data ID 的上下文直接启动成功。补上 `spring.factories` 之后，同一检查才开始生效。

`NacosConfigDataLoader.pullConfig` 在内容有长度时把解析结果放进 Environment，名称是 `group@dataId`。内容没有长度时返回空列表，Environment 里没有这份源。因此检查必须看这份源是否存在，以及源自己的键是否有值。不能调用 `Environment.getProperty`，否则本地 YAML 会替远程源作答。

空的远程正文还有一个 Server 限制。`POST /nacos/v3/admin/cs/config` 在 `content` 为空白或只有空格时返回 HTTP 400，`Required parameter 'content' is not present`。只含注释的 YAML 可以发布，服务端记录的 md5 是 `d5b0eaf0ea4aa52b0dab64b782f42a29`。加载器对它记录 `Load config success`，但解析结果没有属性源。

## 4. 最终选择及原因

采用第二种。处理器在导入完成之后查找 `MTX_RDP@` 加预期 Data ID。找不到源，或者源里缺少 `mtx.rdp.remote-admission`、`probe.runtime.name`、`probe.runtime.timeout`、`probe.runtime.batch-size`、`probe.runtime.source`，就抛出 `IllegalStateException`，Spring 启动失败。

`mtx.rdp.remote-admission` 是这份远程文档已经加载的证明，不是业务默认值。本地 `application.yml` 故意写了 `local-yaml-admission` 和普通业务默认值。环境变量测试另外设置了 `mtx.rdp.remote-admission=from-env` 和 `probe.runtime.name=from-env`。检查只读远程属性源，这两处都不会被当成远程证明。

字段取值是否合法仍由构造绑定负责。批次为 0 时，远程源已经包含该键，准入通过，随后 `probe.runtime.batch-size 必须大于 0` 阻止启动。这是字段校验，不是导入层失败。

变更后的探针路径：

```mermaid
sequenceDiagram
    participant App as 探针启动
    participant Loader as NacosConfigDataLoader
    participant Server as Nacos Server 3.0.3
    participant Guard as RemoteAdmissionGuard
    App->>Loader: nacos:预期 Data ID
    Loader->>Server: getConfig
    Loader-->>Guard: 仅当解析出属性时才有 group@dataId
    alt 指定源存在且必需键都有值
        Guard-->>App: 继续创建 Bean
    else 源不存在或必需键为空
        Guard-->>App: IllegalStateException，上下文不启动
    end
```

这仍是临时探针里的机制。正式 Admin 与 Worker 还没有这一个类。

## 5. 缺失、断连、空配置、错误配置测试结果

最终一轮 9 个测试各自独立 JVM，Maven 退出码都是 0。本地 YAML 始终带有普通默认值。

| 检查 | 结果 | 分类 |
| --- | --- | --- |
| Namespace A 的远程值覆盖本地默认值 | `name=remote-a-111b185`，`source=nacos-namespace-a`，批次 17。日志有 `Load config[dataId=mtx-rdp-probe.yaml, group=MTX_RDP] success` | 实际通过 |
| Namespace B | `name=remote-b-111b185`，`source=nacos-namespace-b`，批次 19 | 实际通过 |
| Data ID `mtx-rdp-absent.yaml` 不存在，本地 YAML 有默认值 | `未加载 MTX_RDP@mtx-rdp-absent.yaml`。已有源里没有该 Nacos 源。上下文没有启动 | 实际通过 |
| 同上，并且系统属性提供 `from-env` | 仍是 `未加载 MTX_RDP@mtx-rdp-absent.yaml` | 实际通过 |
| Server 改为 `127.0.0.1:1` | 同上，预期源是 `MTX_RDP@mtx-rdp-probe.yaml`。客户端日志仍有连接失败诊断 | 实际通过 |
| 注释型空文档 `mtx-rdp-probe-empty.yaml` | 加载器记录 success，Environment 没有对应源，失败文本是 `未加载`。不是导入异常 | 实际通过。空白 `content` 不能发布：见下 |
| 远程文档没有 `probe.runtime.name`，但有准入键和其他字段 | `远程源缺少 probe.runtime.name`。本地 YAML 里的名称没有补上 | 实际通过 |
| 远程批次为 0 | 加载 success，随后 `probe.runtime.batch-size 必须大于 0` | 实际通过 |

空白 `content` 的发布请求返回 HTTP 400。没有把“参数缺失”写成“应用因空配置启动失败”。空配置测试使用的是 Server 实际接受并保存的注释文档。

导入层本身仍然不会在 `getConfig` 返回 null 时失败。阻止启动的是属性源准入检查。不能把这个失败说成 Nacos 导入层失败。

## 6. 日志来源及口令片段消除证据

初始化参数行的调用点是 `com.alibaba.nacos.client.config.NacosConfigService` 构造器：`LOGGER.info(ClientBasicParamUtil.getInputParameters(properties))`，级别 INFO。

`ClientBasicParamUtil.desensitiseParameter` 的规则来自 Nacos Client Basic 3.0.3 字节码：

- 长度不大于 2：原样返回。
- 长度大于 2 且小于 8：保留首尾各 1 个字符，中间换成 `*`。
- 长度至少为 8：保留首尾各 2 个字符。

本轮测试口令长度是 28，因此打码结果会留下 4 个原字符。对 `password`、`accessKey`、`secretKey` 做这个处理。没有客户端开关只关闭这一行。`logAllProperties` 会打印全部参数，更不适合。

这些日志不进应用自己的 Logback 根配置。Nacos 使用 `logback-adapter` 1.1.4 的 `classpath:nacos-logback14.xml`，把 `com.alibaba.nacos.client` 写到 `${JM.LOG.PATH}/nacos/config.log`，默认目录是用户主目录下的 `logs/nacos`。`NacosLogTurboFilter` 对 `com.alibaba.nacos` 返回 `ACCEPT`，后面的 TurboFilter 不会再看到这条日志。把过滤器只挂在应用 `logback.xml` 的 logger 上会被 Logback 1.5 忽略，状态里有 `Ignoring unknown property [filter] in [Logger]`。

另外，`HttpLoginProcessor` 在登录 HTTP 失败时用 ERROR 打印 `bodyMap`，其中包含未打码的 `password=`。把 `com.alibaba.nacos.client.config.impl` 开到 DEBUG 时，`ConfigHttpClientManager` 也会打印登录正文。这是完整口令，不只是首尾片段。

探针的处理是：在类路径放置同名 `nacos-logback14.xml`，只在 `CONFIG_LOG_FILE` 上增加过滤器。消息包含 `Nacos client key init properties`、`Nacos client all init properties`、`password=` 或 `accessToken=` 时丢弃。其他 INFO 保留。测试把 `JM.LOG.PATH` 指到临时目录，避免继续往用户主目录追加。

最终三个路径的断言都通过：正常启动、`127.0.0.1:1` 断连、监听发布。断连日志里仍然能看到 `get from server error` 或 `Fail to connect`，以及 `Load config success` 在成功路径上仍然存在。扫描临时 `config.log`、`remote.log` 和 `probe.log` 时，没有 `key init properties`，也没有 `password=` 字段。

这只说明上述过滤器和 INFO 级别下，这三条路径没有写出完整口令、打码口令和 Token。不能把打码本身称为安全，也不能推断所有 DEBUG 路径都安全。用户主目录里 `logs/nacos/config.log` 在改用 `JM.LOG.PATH` 之前已经追加过本轮较早的打码行和一次登录正文。该文件还有更早的 Nacos 日志，本轮没有删除或改写它。

## 7. 监听通信路径及回调验证结果

`addListener` 使用的 tenant、dataId、group 与读取相同：`mtx-rdp-probe-a`、`mtx-rdp-probe.yaml`、`MTX_RDP`。日志是 `[subscribe]` 和 `[add-listener] ok`。这只表示本地 `CacheData` 注册完成。

客户端监听不是长轮询 HTTP。`ConfigRpcTransportClient` 在 gRPC 连接建立后执行 `executeConfigListen`，发送 `ConfigBatchListenRequest`。循环在 `listenExecutebell.poll(5, SECONDS)` 之后运行。`config listener notify warn timeout millis use default 60000` 是慢回调告警阈值，不是监听等待时间。连接日志在 `remote.log`：gRPC 目标是 `127.0.0.1:19848`，成功时有 `Success to connect to server [127.0.0.1:18848]` 和 `Connected,notify listen context`。

只授予 `mtx-rdp-probe-a:MTX_RDP:*` 的读权限时，查询请求带有 group 和 dataId，返回成功。监听请求在鉴权资源里是 `namespaceId=mtx-rdp-probe-a, group='', name=''`，动作仍是 `r`。服务端 `config-client-request.log` 记录 `opType: listen`、`status: 403`。`core-auth.log` 记录 `ConfigBatchListenRequest` 的 `authorization failed`。此时回调不会发生。延长到 10 秒或 15 秒不能改变 403。

给同一角色增加 `mtx-rdp-probe-a:*:*` 的读权限后，同一请求变为 `status: 200`。这是探针账号上的权限，不是 ADR 里的正式账号模型。

回调测试在 gRPC 已连接且 listen 返回 200 之后进行：

| 步骤 | 服务端 md5 | 回调 | 分类 |
| --- | --- | --- | --- |
| 发布与当前内容相同的文档 | `057ceb64fa7797aa2d7562797c05837d`，与原文档相同 | 3 秒内回调次数仍为 0 | 实际通过 |
| 发布不同内容 | `78b77b211a0949cdbf4bdcd43b33066e` | 10 秒内 `receiveConfigInfo` 收到新内容 | 实际通过 |
| 测试结束前恢复原文档 | 回到 `057ceb64fa7797aa2d7562797c05837d` | 不要求再次回调 | 实际通过 |
| 已创建的 `ProbeSettings` | 名称仍是 `remote-a-111b185` | 没有做 Bean 刷新 | 符合本轮范围 |

10 秒覆盖两次 5 秒监听循环。15 秒作为回调判据是够的，前提是 listen 已经返回 200。第二轮 15 秒内没有回调，和本轮修复权限前的 403 一致，不是因为等得太短。

本轮没有打开 Spring Cloud 刷新，没有重建线程池或连接池。

## 8. 容器和临时文件清理情况

验证结束后只删除了 `mtx-rdp-nacos-probe-r3`。随后 `docker ps -a` 仍是：

- `dp-study-mysql`，`mysql:8.0.46`
- `dp-study-doris-be`，`apache/doris:be-4.0.7`
- `dp-study-doris-fe`，`apache/doris:fe-4.0.7`
- `dp-study-kafka`，`apache/kafka:4.1.2`

镜像 `nacos/nacos-server:v3.0.3` 与 `nacos/nacos-server:v2.5.1` 都还在。没有删除镜像。

临时目录 `/tmp/mtx-rdp-nacos-r3-probe`、`/tmp/mtx-rdp-nacos-r3-secrets`、`/tmp/mtx-rdp-nacos-r3-results` 已删除。没有自动提交或推送。

## 9. 已通过、实际失败、未验证项目

实际通过：

- 指定 Namespace 与 Data ID 的远程值覆盖本地 YAML 默认值。
- 远程源缺失、Server 不可达、注释型空文档、系统属性默认值，都会在 Bean 创建前失败。
- 远程源缺必需字段时，失败原因是该源缺少字段，不是本地默认值被拒绝。
- 远程批次为 0 时，由字段校验阻止启动。
- INFO 路径上的初始化参数行和登录失败正文不再进入探针收集的客户端日志，连接失败诊断仍在。
- 监听权限匹配后，相同内容不回调，不同内容在 10 秒内回调。

实际失败，或不能当成导入层能力：

- `NacosConfigDataLoader` 仍把 null 内容记为 `is empty`，不抛出导入异常。准入失败来自探针里的属性源检查。
- 只拥有 `MTX_RDP:*` 读权限时，`ConfigBatchListenRequest` 返回 403，回调不会发生。
- Nacos Server 3.0.3 拒绝空白 `content`。没有做成“发布空字符串后启动失败”的测试。
- 打码口令仍会保留首尾字符。未加过滤器时，登录失败日志会写出完整口令。

未验证：

- Admin 与 Worker 没有接入，因此没有验证正式应用的启动、配置绑定和日志配置。
- 没有验证 ADR-0006 的 `mtx-rdp-development`、`mtx-rdp-test`、`mtx-rdp-production`，也没有验证 `mtx-rdp-common.yaml`、`mtx-rdp-admin.yaml`、`mtx-rdp-worker.yaml`。
- 没有验证配置刷新白名单、Kafka 连接重建、数据库连接池重建或 Worker 执行器重建。
- 没有验证除启动、断连和监听发布之外的全部客户端日志路径。
- `nacos-basic` 消失的原因没有证据。

## 10. 是否满足正式 Admin/Worker 接入准入条件

三个阻断项都有隔离探针上的实际结果，不再停留在第二轮的失败状态。

正式接入还没有发生。Admin 与 Worker 若要使用这轮结论，需要同时带上三件事：

1. 在导入完成之后检查预期 `group@dataId` 属性源，不能只依赖业务字段默认值或 `Environment.getProperty`。
2. 用 Nacos 实际加载的 `nacos-logback14.xml` 过滤初始化参数行和任何带 `password=`、`accessToken=` 的客户端日志，并保持连接失败等诊断。
3. 客户端读权限必须能通过 `ConfigBatchListenRequest` 的鉴权。只授予具体 Group 的读权限时，本轮服务端把监听资源记成空 group、空 name 并返回 403。

在正式模块按这三项落地之前，不能写成 Admin 或 Worker 已经满足接入条件。本轮不修改那两个应用。
