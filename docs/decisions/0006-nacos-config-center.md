# 0006. Nacos 配置中心

- 状态：已接受
- 日期：2026-11-29
- 范围：MTX Data Platform V2 的配置来源、环境分层、命名和动态刷新边界。不包含本轮的依赖引入、应用接入、Nacos Server 部署或密钥值。

本决策不修改 [ADR-0001](0001-technology-baseline.md) 到 [ADR-0005](0005-mysql-doris-storage-baseline.md) 的既有决策正文。模块数量和依赖方向仍以 [ADR-0002](0002-v2-module-architecture.md) 为准。

## 现状

2026-11-29 核对的仓库事实：

- 根 POM 导入 Spring Boot `3.5.16` BOM，`java.version` 与 `maven.compiler.release` 为 25。没有导入 Spring Cloud 或 Spring Cloud Alibaba BOM。
- 十个模块的 POM 都没有 Nacos 依赖。`platform-common` 与 `platform-core` 不依赖 Spring。
- Admin 与 Worker 各有 `application.yml`、`application-company.yml`、`application-local.yml`。已有 profile 是 `company` 与 `local`，没有 `development`、`test`、`production`。
- 地址和超时写在 profile YAML。账号密码使用环境变量。绑定方式是 `@ConfigurationProperties`。没有 Nacos 加载，也没有动态刷新。
- `trade-flow` 调查文档里的 Nacos 文件是旧系统证据，不是 V2 配置。

## 决策

采用 Nacos 作为 V2 的统一配置中心，覆盖 `development`、`test` 和 `production`。Admin 与 Worker 使用同一套命名和加载规则，各自保留独立的应用配置。

不新增一级 Maven 模块。Nacos 客户端以后只进入 `app-admin` 与 `app-worker`。`platform-common`、`platform-core` 和 `platform-pipeline` 不依赖 Nacos、Spring Cloud 或配置中心客户端。本决策不引入 Nacos 服务注册与发现。

### 环境模式

| 模式 | 配置来源 | Nacos 不可用时 |
| --- | --- | --- |
| 本地开发 | 现有 Spring Boot YAML。`company` 与 `local` 继续表示公司开发机和本机 | 允许独立启动，但必须显式打开本地回退。回退不是所有环境的默认值 |
| development、test、production | Nacos 中该环境的配置 | 启动失败。不使用旧配置，也不使用未经确认的本地默认配置继续运行 |

配置缺失或校验失败时，上述三种部署环境同样启动失败。

本地回退只对 `company` 或 `local` 有效。`development`、`test`、`production` 即使带有回退开关，也必须拒绝启动。

### 三层职责

| 层 | 职责 | 不负责 |
| --- | --- | --- |
| Spring Boot Profile | 环境身份、本地运行模式、配置中心接入参数 | 业务运行参数和凭据 |
| Nacos | 环境相关的应用运行配置 | 数据库密码、密钥、Token 等敏感凭据 |
| 环境变量或受保护的密钥管理 | 敏感凭据和部署注入信息 | 作为普通配置的副本 |

普通 Nacos 配置不得直接写入敏感凭据。

### 命名

使用 Nacos 自身的 Namespace、Group 和 Data ID。不另建配置注册中心或抽象层。

| 项 | 取值 |
| --- | --- |
| Namespace | `mtx-rdp-development`、`mtx-rdp-test`、`mtx-rdp-production`。不使用空 Namespace，也不使用 `public` |
| Group | `MTX_RDP` |
| Data ID | `mtx-rdp-common.yaml`、`mtx-rdp-admin.yaml`、`mtx-rdp-worker.yaml` |

公共配置只放在 `mtx-rdp-common.yaml`。Admin 与 Worker 的差异放在各自的 Data ID。变更历史和回滚使用 Nacos 对每个 Data ID 已有的历史版本，不另建版本服务。

### 动态刷新

默认不刷新全部配置。只有明确列入白名单的键可以动态刷新。

可以列入白名单的类别：

- 轮询间隔。
- 普通超时时间。
- 不影响已开始 Task 的非关键运行参数。

以下配置可以变更，但必须经过受控重建后才对新执行生效，不在热刷新白名单中：

- Kafka 连接参数。
- 数据库连接池参数。
- Worker 并发执行器参数。

以下内容不得通过动态配置变化绕过既有约束：

- 一个 Task 执行期间已经固定的关键配置。
- 契约版本和 Snapshot 选择结果。
- 数据一致性规则。
- 已接受 ADR 的约束。
- 数据模型和物理结构。

Task 开始执行时固定其关键配置。同一次执行的前后阶段使用这份副本。配置中心随后的变更不改变该 Task 已经固定的关键配置。

具体键名尚未实现。本决策只确定类别边界，不把某一组键写成已经启用的白名单。

### 配置优先

环境地址、端口和连接参数不写死在 Java 中。批次大小、超时、并发数和重试参数优先放在配置中。读取使用 `@ConfigurationProperties` 做类型绑定和校验，避免散落的 `@Value` 和重复配置。数据格式、协议约束、一致性规则和安全校验留在代码中。

不为配置灵活性增加插件体系、多层代理或不必要的配置接口。

## 建议版本与兼容性证据

以下坐标是建议，不是已经写入根 POM 的基线。接入前必须在 JDK 25 上完成启动验证。验证通过前不得把它们写成已经兼容。

| 组件 | 建议 | 证据 | 尚未证明 |
| --- | --- | --- | --- |
| Spring Cloud Alibaba | `2025.0.0.0` | [发布说明](https://github.com/alibaba/spring-cloud-alibaba/releases/tag/2025.0.0.0) 写明适配 Spring Boot 3.5.0、Spring Cloud 2025.0.0，Nacos 3.0.3。发布日期 2025-10-17 | 没有针对本仓库 Spring Boot 3.5.16 的官方条目 |
| Spring Cloud Alibaba 2025.0.x | 只走这一分支 | [2025.0.x 分支说明](https://github.com/alibaba/spring-cloud-alibaba/tree/2025.0.x) 写明对应 Spring Boot 3.5.x、Spring Cloud 2025.0.x，JDK 17 或更高 | JDK 25 上的本仓库启动 |
| Spring Cloud Alibaba 2025.1.x | 不采用 | [版本说明](https://sca.aliyun.com/en/docs/2025.x/overview/version-explain/) 将 2025.1.0.0 对应 Spring Boot 4.0.0 | 不能为了更新的 Nacos 3.1.1 升到 Spring Boot 4 |
| Nacos Server 与客户端 | Server 3.x，客户端与 `2025.0.0.0` 对齐为 3.0.3 | [快速开始](https://sca.aliyun.com/en/docs/2025.x/user-guide/nacos/quick-start/) 写明 2025.0.x 使用 `public` 或空 Namespace 时 Server 必须是 3.x。本决策不使用这两个 Namespace | 本仓库没有部署或连接过 Nacos Server |
| 客户端 JDK | 官方要求 JDK 8 或更高 | [Java SDK](https://nacos.io/en/docs/latest/manual/user/java-sdk/usage/) | 该页示例坐标是 3.3.0，不能据此替换 3.0.3 |
| JDK 25 运行 | 只记录已知告警 | [nacos#13939](https://github.com/alibaba/nacos/issues/13939) 记录 nacos-client 3.1.0 在 JDK 25 上出现 `sun.misc.Unsafe` 废弃告警 | 告警不等于 3.0.3 已在 JDK 25 上通过配置加载测试 |
| 接入方式 | `spring.config.import`，配置中心 starter 为 `spring-cloud-starter-alibaba-nacos-config` | 同上快速开始。2023.0.1.3 起废弃默认按应用名加载和旧的 shared-configs 写法 | 本仓库尚未加入该依赖 |

不采用 `2025.0.0.1-SNAPSHOT`。它不是已发布的稳定版本。

## 后续实施顺序

1. 在两个应用中接入 Nacos 配置加载，版本只使用上表建议，并先做 JDK 25 启动验证。
2. 接入 Admin 的 `mtx-rdp-common.yaml` 与 `mtx-rdp-admin.yaml`。
3. 接入 Worker 的 `mtx-rdp-common.yaml` 与 `mtx-rdp-worker.yaml`。
4. 验证显式本地回退可以在 Nacos 不可用时用现有 YAML 启动，且部署环境拒绝该回退。
5. 验证 development 与 test 的 Namespace 隔离。
6. 实现并测试动态刷新白名单，确认非白名单项不会热更新。
7. 验证 production 在 Nacos 不可用、配置缺失或校验失败时启动失败。

每一步仍不新增模块，不把 Nacos 依赖放入 Core 或 Pipeline。

## 后果

- `.cursor/rules/08-configuration.mdc` 中“不建设独立配置中心”改为遵守本决策：Nacos 是已接受的配置中心，不再另建第二套配置框架。
- 根 POM 和两个应用在本决策接受时都还没有 Nacos 依赖。接受决策不等于已经接入。
- 具体刷新键、Nacos 地址、Namespace 创建和权限仍待实施任务确定。地址和凭据不写入本文件。

## 规划中的启动路径

变更前，两个应用只读取本进程的 YAML 和环境变量，没有配置中心。

```mermaid
sequenceDiagram
    participant App as Admin 或 Worker [复用]
    participant Yaml as 本地 YAML [复用]
    participant Env as 环境变量 [外部]
    App->>Yaml: 按 company 或 local 读取地址
    App->>Env: 读取账号密码
    App->>App: ConfigurationProperties 校验后启动
```

变更后的路径尚未编码。

```mermaid
sequenceDiagram
    participant App as Admin 或 Worker [规划中]
    participant Profile as Spring Profile [规划中]
    participant Nacos as Nacos [外部]
    participant Yaml as 本地 YAML [复用]
    participant Env as 环境变量 [外部]
    App->>Profile: 判断环境身份和本地回退开关
    alt development、test 或 production
        App->>Nacos: 读取 Namespace 内的 common 与应用 Data ID
        Nacos-->>App: 不可用、缺失或校验失败则启动失败
    else company 或 local 且显式回退
        App->>Yaml: 读取现有 profile 文件
    else 未显式回退
        App->>App: 启动失败
    end
    App->>Env: 读取敏感凭据
    App->>App: 绑定并校验，Task 开始时固定关键配置
```
