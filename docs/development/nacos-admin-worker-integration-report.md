# Admin / Worker 正式接入 Nacos

- 日期：2026-11-29
- 依据：[ADR-0006](../decisions/0006-nacos-config-center.md)、[接入方案](nacos-admin-worker-integration-plan.md)、[第三轮验证](nacos-third-integration-readiness-validation.md)
- 范围：`app-admin` 与 `app-worker` 读取 Nacos 配置，Data ID 准入，company / local 显式回退，双账号权限，客户端日志过滤。
- 不包含：Nacos 服务发现，动态刷新白名单，Task 配置快照，ADR-0006 的 Namespace 规划修改，Kafka、MySQL、Doris 业务链路，DEV_ONLY 链路。

本报告只记录本次已经执行的命令和已经通过的测试。没有连接公司或生产 Nacos。

## 1. 实际修改文件及各自职责

| 文件 | 职责 |
| --- | --- |
| `pom.xml` | 在 Spring Boot BOM 之后导入 Spring Cloud `2025.0.0` 与 Spring Cloud Alibaba `2025.0.0.0` |
| `app-admin/pom.xml`、`app-worker/pom.xml` | 只在这两个应用引入 `spring-cloud-starter-alibaba-nacos-config`。Surefire 关闭 fork 复用，并把 Nacos 客户端日志写到 `target/nacos-client-logs` |
| `app-admin/src/main/resources/application.yml`、`app-worker/src/main/resources/application.yml` | 按 common、应用 Data ID 的顺序导入。地址、Namespace、用户名和口令来自环境变量。显式关闭刷新和远程同步 |
| `platform-common` 的 `NacosConfigNames`、`RuntimeEnvironment` | 保存 Data ID、来源标记、Profile 与 Namespace 映射、回退开关。不依赖 Spring，不连接 Nacos |
| `platform-common` 的 `StartupChecklist.checkDeployment` | 部署 Profile 只核对进程身份和健康状态，不走 company / local 开发环境清单 |
| `AdminProcessStartup`、`WorkerProcessStartup` | development、test、production 走部署清单；company、local 仍走原有开发环境清单 |
| 两个应用各自的 `LocalFallbackNacosLocationResolver`、`SkippedNacosImportResource`、`SkippedNacosImportLoader` | 在 Profile 已知之后决定连接或跳过。跳过时返回已加载的空配置，避免非 optional 导入被当成缺失 |
| 两个应用各自的 `NacosRemoteAdmissionEnvironmentPostProcessor` | Bean 创建前检查远程属性源、来源标记、Namespace 和刷新开关 |
| 两个应用各自的 `NacosCredentialLogFilter`、`nacos-logback14.xml` | 拒绝初始化参数、口令和访问令牌日志，保留其他 Nacos INFO |
| 两个应用各自的 `META-INF/spring.factories` | 注册解析器、跳过加载器和准入处理器。Spring Boot 3.5.16 仍从这里加载 `EnvironmentPostProcessor` |
| `ModuleArchitectureTest` | 把两个应用新增的配置 Starter 记入已批准依赖，platform 模块仍不含该依赖 |
| `app-admin`、`app-worker` 的远程准入、回退和临时 Nacos 测试 | 用独立的 Nacos Server 3.0.3 覆盖第 9 节列出的路径 |
| 本文件 | 记录实施结果 |

`platform-common` 只增加名称和 Profile 规则。Nacos 客户端没有进入任何 `platform-*` 模块。没有新增 Maven 模块，没有引入 `spring-cloud-starter-alibaba-nacos-discovery`。

Admin 与 Worker 各有一份解析器、准入器和日志配置。它们不能放到 `platform-common` 或 `platform-pipeline`：前者不能依赖 Spring 或 Nacos，后者不能依赖具体基础设施。

## 2. 根 POM 依赖管理关系

导入顺序：

1. `org.springframework.boot:spring-boot-dependencies:3.5.16`
2. `org.springframework.cloud:spring-cloud-dependencies:2025.0.0`
3. `com.alibaba.cloud:spring-cloud-alibaba-dependencies:2025.0.0.0`

两个应用的依赖没有写版本号。`./mvnw -B -pl app-admin,app-worker -am dependency:tree` 只在这两个应用下解析出：

- `com.alibaba.cloud:spring-cloud-starter-alibaba-nacos-config:jar:2025.0.0.0:compile`
- `com.alibaba.nacos:nacos-client:jar:3.0.3:compile`

同一棵树里没有 `spring-cloud-starter-alibaba-nacos-discovery`。八个 `platform-*` 模块的依赖树没有这两个构件。

## 3. 变更前整体时序

变更前，Admin 与 Worker 只加载本地 YAML。没有 Nacos 导入，也没有远程准入。company 与 local 走开发环境清单。development、test、production 不是当时的启动路径。

```mermaid
sequenceDiagram
    participant Caller as 启动命令 [外部]
    participant App as Admin 或 Worker [复用]
    participant Yaml as application.yml 与环境 YAML [复用]
    participant Checklist as StartupChecklist [复用]
    Caller->>App: 指定 company 或 local
    App->>Yaml: 加载本地配置
    App->>Checklist: 核对进程身份与开发环境
    Checklist-->>App: 健康检查通过后完成启动
```

对既有 company / local 链路的影响：现有上下文测试通过 `ExplicitLocalFallbackExtension` 显式打开回退，仍走原来的开发环境清单。未设置回退变量时，这两个 Profile 不再把本地 YAML 当成远程配置成功。

## 4. Admin 配置加载时序

```mermaid
sequenceDiagram
    participant Caller as 启动命令 [外部]
    participant Boot as Spring Boot 3.5.16 [复用]
    participant Resolver as LocalFallbackNacosLocationResolver [新增]
    participant Server as Nacos Server [外部]
    participant Admission as NacosRemoteAdmissionEnvironmentPostProcessor [新增]
    participant Beans as Admin Bean [复用]
    Caller->>Boot: Profile 与 MTX_RDP_NACOS_* 
    Boot->>Boot: 加载 application.yml [复用]
    Note over Boot: resolve 阶段还没有 Profile，解析器返回空列表
    Boot->>Resolver: resolveProfileSpecific，common 然后 admin
    Resolver->>Server: 改写为 nacos: 并委托官方解析器 [修改]
    Server-->>Resolver: mtx-rdp-common.yaml、mtx-rdp-admin.yaml
    Resolver-->>Boot: 属性源 MTX_RDP@DataId，preference remote
    Boot->>Admission: Config Data 完成之后、创建 Bean 之前
    Admission->>Admission: 核对刷新关闭、Namespace、两份远程源和来源标记
    Admission-->>Beans: 通过后才创建 Bean
```

加载顺序是 `mtx-rdp-common.yaml`，然后 `mtx-rdp-admin.yaml`。后加载的应用配置覆盖 common 中的同名键。测试读到 `mtx.rdp.sample.owner=admin`，同时保留 common 独有的 `mtx.rdp.sample.shared=from-common`。

## 5. Worker 配置加载时序

Worker 使用同一套时序。差异只有三处：应用是 Worker，第二份 Data ID 是 `mtx-rdp-worker.yaml`，来源标记是 `worker`。测试读到 `mtx.rdp.sample.owner=worker`，common 独有键同样保留。

```mermaid
sequenceDiagram
    participant Caller as 启动命令 [外部]
    participant Boot as Spring Boot 3.5.16 [复用]
    participant Resolver as Worker 解析器 [新增]
    participant Server as Nacos Server [外部]
    participant Admission as Worker 准入器 [新增]
    participant Beans as Worker Bean [复用]
    Caller->>Boot: Profile 与 MTX_RDP_NACOS_*
    Boot->>Resolver: common 然后 worker
    Resolver->>Server: getConfig，Group MTX_RDP
    Server-->>Admission: MTX_RDP@mtx-rdp-common.yaml 与 MTX_RDP@mtx-rdp-worker.yaml
    Admission-->>Beans: 两份源和来源标记都存在后创建 Bean
```

## 6. 显式回退时序

Spring Boot 3.5.16 的 `ConfigDataEnvironment.processAndApply` 先处理无 Profile 导入，再进入 `resolveProfileSpecific`。更早的 `EnvironmentPostProcessor` 看不到、也不能改写 YAML 里的 `spring.config.import`。官方 `nacos:` 解析器还会在地址为空时使用 `127.0.0.1:8848`。

因此没有采用“启动早期改写 import”的原方案。最小替代是应用自己的前缀 `mtx-rdp-nacos:`：

1. `resolve()` 返回空列表，等 Profile 已知。
2. company 或 local 且 `MTX_RDP_CONFIG_LOCAL_FALLBACK=true` 时，返回 `SkippedNacosImportResource`。它的加载器给出空 `ConfigData`，不连接 Nacos。
3. 准入器在同一条件下把 `spring.cloud.nacos.config.enabled=false` 放到属性源最前，避免自动配置创建静态客户端。
4. 未设置该变量时，company 与 local 仍要求地址、Namespace、用户名和口令，并执行远程准入。
5. development、test、production 即使设置该变量，也继续走远程准入。YAML 不能打开这个开关。测试里用同名系统属性模拟环境变量。

```mermaid
sequenceDiagram
    participant Caller as 启动命令 [外部]
    participant Resolver as mtx-rdp-nacos 解析器 [新增]
    participant Admission as 准入器 [新增]
    participant Local as 本地 YAML [复用]
    Caller->>Resolver: company 或 local，且回退变量为 true
    Resolver-->>Local: 返回已加载的空导入，不访问 Nacos
    Admission->>Local: 写入 enabled=false 并返回
    Note over Local: development、test、production 不进入这条路径
```

`NacosLocalFallbackTest` 在 Admin 和 Worker 各证明四条：未设置变量时失败信息是 `Nacos 服务地址未配置`；显式回退后上下文启动且没有 `MTX_RDP@` 属性源；默认不回退；部署 Profile 设置变量后仍然要求远程地址。

## 7. 配置准入和失败路径

准入发生在 `EnvironmentPostProcessor`，顺序是 `LOWEST_PRECEDENCE`，早于 Bean 创建。它只查找名称为 `MTX_RDP@<dataId>` 的 `EnumerablePropertySource`，读取该源自己的 `mtx.rdp.config.source`。不调用 `Environment.getProperty` 判断来源。

| 路径 | 结果 |
| --- | --- |
| 两份远程源都存在，标记分别是 common 与 admin 或 worker | 继续启动 |
| common 或应用 Data ID 缺失 | `未加载远程配置 MTX_RDP@...` |
| 只含注释的空文档 | 加载器不产生属性源，同样是未加载 |
| 系统属性写入 `mtx.rdp.config.source` | 不能代替缺失的远程源 |
| Profile 与 Namespace 不一致 | `Profile ... 与 Namespace ... 不一致` |
| `refresh-enabled=true` | `Nacos 动态刷新必须关闭` |
| 地址、Namespace、用户名或口令为空 | 对应的“未配置”异常，不连接默认地址 |
| 连接失败或登录失败，且异常消息含口令或 `password=`、`accessToken=` | 改写成 `读取 Nacos 配置失败`，不保留原因链 |

Namespace 映射与 ADR-0006 一致：development、company、local 对应 `mtx-rdp-development`；test 对应 `mtx-rdp-test`；production 对应 `mtx-rdp-production`。多个部署 Profile、company 与 local 同时激活、部署 Profile 与工作站 Profile 同时激活，都会在计算 Namespace 时失败。

未知 Profile 不进入 Nacos 准入，仍由原有 `DevelopmentProfile` 拒绝。这样没有把“未选择 company 或 local”改成 Nacos 错误。

## 8. 双账号实际权限验证结果

每次远程测试新建自己的容器，名称前缀是 `mtx-rdp-nacos-stagec-`，镜像是本机已有的 `nacos/nacos-server:v3.0.3`。端口只绑定 `127.0.0.1`，gRPC 宿主机端口是 API 端口加 1000。测试结束执行 `docker rm -f`，只删除该容器。`./mvnw -B clean verify` 结束后，`docker ps -a --filter name=mtx-rdp-nacos-stagec` 没有残留。没有修改公司或生产 Nacos，也没有修改既有共享容器。

Namespace 使用 ADR-0006 的 `mtx-rdp-development`。Group 是 `MTX_RDP`。两个临时账号分别属于 `admin-reader-role` 与 `worker-reader-role`。授权资源是 `<namespace>:MTX_RDP:config/<dataId>`，动作是 `r`。没有授予 Namespace 级读取，也没有授予监听所需的 `config/*`。

Admin 与 Worker 的 `dataIdPermissionsFollowTheAccount` 都用 `NacosFactory` 的 `getConfig` 得到同一结果：

| 操作 | 实际结果 |
| --- | --- |
| Admin 读取 common | 成功 |
| Admin 读取 admin | 成功 |
| Admin 读取 worker | `NacosException`，错误码或消息包含 403 |
| Worker 读取 common | 成功 |
| Worker 读取 worker | 成功 |
| Worker 读取 admin | `NacosException`，错误码或消息包含 403 |

结果与方案 A 一致，没有放宽成 Namespace 级读权限。

动态监听：导入参数和 `spring.cloud.nacos.config.refresh-enabled` 都是 false，并设置 `enable-remote-sync-config: false`。成功启动后，`NacosPropertySourceRepository` 中每个源的 `isRefreshable()` 为 false。等待 2 秒后的客户端日志不含 `Listening config` 或 `ConfigBatchListenRequest`。

## 9. 日志安全验证结果

两个应用的 `nacos-logback14.xml` 基于 logback-adapter 1.1.4 的客户端配置。`CONFIG_LOG_FILE` 与 `REMOTE_LOG_FILE` 挂上 `NacosCredentialLogFilter`。过滤器拒绝包含下列片段的消息：

- `Nacos client key init properties`
- `Nacos client all init properties`
- `password=`
- `accessToken=`

其他消息返回 `NEUTRAL`，Nacos INFO 没有整体关闭。默认日志目录从用户主目录改为 `logs`。Surefire 再把 `JM.LOG.PATH` 指到构建目录。

`connectionFailureDoesNotLogPassword` 连接 `127.0.0.1:1`，日志包含连接失败文本，不包含测试口令、`password=` 或 `accessToken=`。`loginFailureDoesNotLogPassword` 使用错误口令，同样不包含这些内容。成功读取路径调用 `assertSecretsAbsent`，检查同一组片段。异常改写路径不把口令放进 `PlatformConfigurationException` 的消息。

报告和测试断言不记录口令、口令片段或 Token。

## 10. Maven 测试结果

命令：

```bash
./mvnw -B -pl app-admin,app-worker -am dependency:tree
./mvnw -B clean verify
```

`clean verify` 于 2026-11-29T17:09:20+08:00 结束，`BUILD SUCCESS`，总时间 01:03 min。Enforcer 要求 JDK `[25,26)` 并通过。

| 模块 | 结果 |
| --- | --- |
| platform-common | 31 个测试通过，含 `RuntimeEnvironmentTest` 3 个 |
| platform-core | 13 个通过 |
| platform-messaging | 3 个中 1 个跳过，跳过的是既有 `DevOnlyKafkaLiveTest` |
| platform-connector | 10 个通过 |
| platform-transform | 2 个通过 |
| platform-quality | 无测试，模块构建通过 |
| platform-writer | 9 个通过 |
| platform-pipeline | 4 个通过 |
| app-admin | 22 个通过。其中 `NacosRemoteAdmissionTest` 10 个，`NacosLocalFallbackTest` 5 个 |
| app-worker | 39 个通过。其中 `NacosRemoteAdmissionTest` 10 个，`NacosLocalFallbackTest` 5 个 |

14 项要求的对应关系：远程读取与覆盖顺序、缺少 common、缺少应用 Data ID、连接失败、空文档、伪造来源标记、Namespace 不匹配、company / local 默认不回退、显式回退、部署环境禁止回退、监听关闭、日志不含敏感字段、Data ID 权限隔离。Admin 与 Worker 各自覆盖这些路径。

## 11. 已实现、未实现和后续风险

已实现：

- 两个应用按 ADR-0006 读取 common 与各自 Data ID，后加载的应用配置覆盖 common。
- 地址、端口、Namespace、用户名和口令只来自配置或环境变量。
- 远程源缺失、空文档、连接失败和伪造标记都会阻止启动。
- company / local 只有显式回退变量才跳过 Nacos。部署环境不能用该变量绕过准入。
- 第一阶段关闭动态监听和配置刷新。
- Data ID 级读权限在临时 Server 3.0.3 上按账号隔离。

未实现，且本次不继续扩展：

- 动态刷新白名单。
- Task 配置快照。
- Nacos 服务注册与发现。
- 公司或生产 Namespace 的实际发布。测试 Namespace 只存在于随测试销毁的临时 Server。

后续风险：

- 监听授权在 Server 3.0.3 上会扩大成整个 Namespace 的配置读取。打开刷新前必须重新验证授权模型，不能补授 `*:config/*`。
- `NacosConfigManager` 是静态单例。正式进程每个 JVM 一份没有问题；测试必须在每个用例后关闭并清空，否则会复用上一台临时 Server。
- 配置 Starter 带入的 `HostInfoEnvironmentPostProcessor` 会调用本机主机名解析。这不是 Nacos 连接。
- Admin 与 Worker 的解析器、准入器和 logback 文件是两份拷贝。以后只改一边会让两个应用的失败语义分叉。
- 部署时必须提供四个 `MTX_RDP_NACOS_*` 变量。空默认值会失败，不会回退到 `127.0.0.1:8848`。

本任务到此停止。下一步回到 `platform-pipeline` 的单次内存编排，不再扩展 Nacos 调查。
