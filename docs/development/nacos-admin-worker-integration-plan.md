# Nacos Admin / Worker 最小接入方案

状态：实施设计。本文不修改正式代码、POM、正式 YAML 或 ADR-0006。

依据是 [ADR-0006](../decisions/0006-nacos-config-center.md)、[第三轮验证](nacos-third-integration-readiness-validation.md)，以及 Nacos Server 3.0.3 标签中的授权实现。监听权限的结论来自该标签源码和第三轮已复现的 403 / 200，不是对 ACL 的猜测。

## 结论

Admin 和 Worker 可以使用两个独立账号。正式接入的第一段关闭监听，因此可以按 Data ID 限制读取范围。Nacos 3.0.3 不能把监听限制到单个 Data ID。一旦打开监听，授权必然覆盖该 Namespace 下的全部配置读取。本方案接受这个事实，并在第一段不打开监听。

不调整 ADR-0006 的环境 Namespace。`mtx-rdp-development`、`mtx-rdp-test`、`mtx-rdp-production` 继续按环境划分，不按应用划分。

推荐方案 A 的只读形态：共享环境 Namespace，Admin、Worker 使用独立账号，只授予各自需要的 Data ID 读权限，并且显式关闭配置监听。

## 1. ADR-0006 配置命名

| 项 | 已接受取值 |
| --- | --- |
| Namespace | `mtx-rdp-development`、`mtx-rdp-test`、`mtx-rdp-production`。不使用空 Namespace，不使用 `public` |
| Group | `MTX_RDP` |
| Data ID | `mtx-rdp-common.yaml`、`mtx-rdp-admin.yaml`、`mtx-rdp-worker.yaml` |
| 环境身份 | Spring Profile：`development`、`test`、`production`、`company`、`local` |
| 本地回退 | 只对 `company`、`local` 有效，必须显式打开。部署环境即使打开也拒绝启动 |
| 动态刷新 | 默认关闭。第一段不实现白名单 |
| 凭据 | 用户名和口令来自环境变量或受保护的本地配置，不进入 Git、Nacos 配置正文或日志 |

`company` 与 `local` 仍使用对应环境的 Namespace，只是允许在显式回退时不连接 Nacos。

## 2. Admin 与 Worker 的加载关系

当前两个应用都没有 Nacos 依赖，也没有 `spring.config.import`。启动只读取本模块的 `application.yml`，以及已激活 Profile 对应的 `application-company.yml` 或 `application-local.yml`。

正式接入后：

| 应用 | 加载的 Data ID | 不加载 |
| --- | --- | --- |
| Admin | `mtx-rdp-common.yaml`，然后 `mtx-rdp-admin.yaml` | `mtx-rdp-worker.yaml` |
| Worker | `mtx-rdp-common.yaml`，然后 `mtx-rdp-worker.yaml` | `mtx-rdp-admin.yaml` |

后导入的应用配置覆盖 common 中的同名键。common 放两边都需要、且允许被应用配置覆盖的参数。只属于一个应用的参数放进该应用的 Data ID。

Namespace 由环境变量选择，取值必须与 Profile 对应：

| Profile | Namespace |
| --- | --- |
| `development`、`company`、`local` | `mtx-rdp-development` |
| `test` | `mtx-rdp-test` |
| `production` | `mtx-rdp-production` |

`company` 和 `local` 在未回退时连接 development Namespace。它们不是新的 Namespace。

Group 固定为 `MTX_RDP`，写在应用 YAML 中。地址、端口、Namespace、用户名和口令只来自环境变量，不写进 Java。

## 3. Nacos 3.0.3 权限机制

### 监听请求如何形成资源

`ConfigChangeBatchListenRequestHandler`（标签 `3.0.3`，`config/.../ConfigChangeBatchListenRequestHandler.java`）对整个 `ConfigBatchListenRequest` 标注 `@Secured(action = READ, signType = CONFIG)`。它不按监听列表里的每一条 Data ID 分别鉴权。

`ConfigGrpcResourceParser` 只对 `AbstractConfigRequest` 读取 Group 和 Data ID。`ConfigBatchListenRequest` 不是其子类，Group 和 Data ID 在子对象 `ConfigListenContext` 中。解析器因此得到空 Group、空 Name。第三轮服务端日志里的 `group=''`、`name=''` 与这段实现一致。

### 空资源在匹配前被改写

`AbstractCheckedRoleService.joinResource`（`plugin-default-impl/nacos-default-auth-plugin/.../AbstractCheckedRoleService.java`）在比较前改写资源：

- Namespace 为空时使用默认 Namespace。
- Group 为空时写成 `*`。
- Name 为空时写成 `类型/*`。配置类型是 `config`，因此是 `config/*`。
- 分隔符是 `:`（`plugin/auth/.../constant/Constants.java` 的 `Resource.SPLITTER`）。

监听请求实际参与匹配的字符串是：

```text
<namespace>:*:config/*
```

具体配置查询仍使用真实 Group 和 Data ID，例如：

```text
mtx-rdp-development:MTX_RDP:config/mtx-rdp-admin.yaml
```

已保存的权限字符串先把每个 `*` 替换成 `.*`，再用 `Pattern.matches` 做整串匹配。`*` 没有字面量转义，不能表示“Group 必须是星号字符、但不是任意 Group”。

按同一替换规则核对：

| 已保存的读权限 | 能否通过监听 | common | admin | worker |
| --- | --- | --- | --- | --- |
| `<namespace>:MTX_RDP:config/mtx-rdp-admin.yaml` | 否 | 否 | 能 | 否 |
| `<namespace>:MTX_RDP:config/mtx-rdp-common.yaml` | 否 | 能 | 否 | 否 |
| `<namespace>:MTX_RDP:*` | 否 | 能 | 能 | 能 |
| `<namespace>:*:config/*` | 能 | 能 | 能 | 能 |
| `<namespace>:*:*` | 能 | 能 | 能 | 能 |

第三轮已经复现前两行的行为：只授予 `mtx-rdp-probe-a:MTX_RDP:*` 时，具体查询成功，监听返回 403；再授予 `mtx-rdp-probe-a:*:*` 后监听返回 200。源码说明 403 的原因是监听被改写成 `namespace:*:config/*`，而 `MTX_RDP:*` 匹配不到它。

因此不存在“只允许监听某几个 Data ID”的授权。任何能通过监听的权限，都会同时允许读取该 Namespace 中的全部配置。`namespace:*:config/*` 与 `namespace:*:*` 对本项目的配置读取范围相同；前者不覆盖命名服务，本项目也不启用 Nacos 服务发现。

具体查询可以按 Data ID 授权。`MTX_RDP:*` 不是 Data ID 边界，它覆盖该 Group 下的 common、admin 和 worker。

Spring Cloud Alibaba `2025.0.0.0` 的 `NacosConfigProperties.refreshEnabled` 默认是 `true`。不显式关闭时，客户端会注册监听，启动账号就必须拥有 Namespace 级配置读权限。

## 4. 三种方案

### 方案 A：共享 Namespace，应用独立账号

Admin、Worker 各有一个账号，使用同一个环境 Namespace。

第一段关闭监听时：

- Admin 只授予 `mtx-rdp-common.yaml` 与 `mtx-rdp-admin.yaml` 的读权限。
- Worker 只授予 `mtx-rdp-common.yaml` 与 `mtx-rdp-worker.yaml` 的读权限。
- Admin 读不到 worker 配置，Worker 读不到 admin 配置。common 两边都能读，这是 ADR 的共享配置。

打开监听之后，两个账号都必须获得 `<namespace>:*:config/*` 读权限。此时两个应用都能读取对方的 Data ID。独立账号仍然分开口令和失效范围，但不能再声称 Data ID 隔离。

### 方案 B：每个应用一个 Namespace

可以让监听权限停在各自 Namespace。这与 ADR-0006 冲突。ADR 的 Namespace 表示环境，不表示应用。common 还需要第三个 Namespace，或者复制到两个 Namespace。复制后，同一环境的公共配置有两份，刷新和漏改都不再有单一来源。

不采用，也不为此修改 ADR-0006。

### 方案 C：环境内共享一个账号

实现最少。两个应用使用同一口令，任何一方的配置、日志或进程都能取出该口令并读取全部 Data ID。口令轮换会同时影响两个应用。第三轮已经证明口令会进入客户端日志，除非过滤器拦住。共享账号把这个失败面扩到两个进程。

不采用。

## 5. 推荐方案

采用方案 A，并且第一段保持监听关闭。

原因：

- Namespace 继续按环境隔离，不改 ADR-0006。
- 两个账号的口令和授权可以分别轮换。
- 关闭监听后，Data ID 读权限能够限制 Admin 与 Worker 的读取范围。
- common 只有一份，由两个应用按固定 Data ID 加载。
- 不把“将来打开监听就必须放弃 Data ID 隔离”提前做成现在的授权。

监听留到 ADR-0006 后续顺序的第 6 步。那一步开始前必须接受：监听账号拥有整个环境 Namespace 的配置读权限。在那之前不授予 `namespace:*:*` 或 `namespace:*:config/*`。

## 6. 缺失、断连和非法配置

`spring.cloud.nacos.config.refresh-enabled` 在两个应用的公共 YAML 中写成 `false`。不依赖 starter 的默认值。

导入使用非 optional 的 `spring.config.import`，顺序是 common，然后本应用 Data ID。Group 使用 `group=MTX_RDP`。

导入层在连接失败或 Data ID 不存在时会记为空内容，不抛出配置缺失异常。第三轮已验证。因此每个应用增加一个 `EnvironmentPostProcessor`，顺序晚于 `ConfigDataEnvironmentPostProcessor`。它只检查属性源名称：

- Admin：`MTX_RDP@mtx-rdp-common.yaml`、`MTX_RDP@mtx-rdp-admin.yaml`
- Worker：`MTX_RDP@mtx-rdp-common.yaml`、`MTX_RDP@mtx-rdp-worker.yaml`

任一属性源不存在，或源内没有任何键，就抛出 `IllegalStateException` 并停止启动。检查只读取该属性源，不调用 `Environment.getProperty`。空注释文档不会形成属性源，同样失败。

每个远程 Data ID 放入一个非敏感标记：

| Data ID | 标记 |
| --- | --- |
| `mtx-rdp-common.yaml` | `mtx.rdp.config.source=common` |
| `mtx-rdp-admin.yaml` | `mtx.rdp.config.source=admin` |
| `mtx-rdp-worker.yaml` | `mtx.rdp.config.source=worker` |

本地 YAML 不提供这三个值。标记缺失或取值不符时停止启动。已有 `@ConfigurationProperties` 的类型和范围校验继续负责非法值；本段不新增业务配置模型。

Profile 与 Namespace 不一致时停止启动。例如 `production` 却拿到 `mtx-rdp-development`。

`development`、`test`、`production` 不接受本地回退。`mtx.rdp.config.local-fallback=true` 在这三个 Profile 上仍然停止启动。

## 7. 日志

Nacos Client 3.0.3 在 INFO 打印初始化参数，口令只做部分打码。登录失败时，`HttpLoginProcessor` 会在错误日志中写出未打码口令。第三轮已验证。

两个应用各自在 `src/main/resources` 提供 `nacos-logback14.xml`。运行时适配器加载这个类路径资源，应用内的同名文件覆盖客户端 jar 中的默认文件。只在配置文件 Appender 上增加过滤器，拒绝包含以下文本的事件：

- `Nacos client key init properties`
- `Nacos client all init properties`
- `password=`
- `accessToken=`

过滤器不降低其他 INFO，不断开 `get from server error` 或 `Fail to connect`。不把 `com.alibaba.nacos.client.config.impl` 调到 DEBUG。

`JM.LOG.PATH` 指向应用日志目录，不使用用户主目录下的默认 `logs/nacos`。

## 8. 监听权限

第一段不注册配置监听，因此不授予监听所需的 Namespace 级读权限。

两个账号的权限：

| 账号 | 读权限 | 写权限 |
| --- | --- | --- |
| Admin | `<namespace>:MTX_RDP:config/mtx-rdp-common.yaml`，`<namespace>:MTX_RDP:config/mtx-rdp-admin.yaml` | 无 |
| Worker | `<namespace>:MTX_RDP:config/mtx-rdp-common.yaml`，`<namespace>:MTX_RDP:config/mtx-rdp-worker.yaml` | 无 |

每个环境各建这一对账号。development、test、production 的账号不交叉授权。

客户端权限字符串使用 `namespace:group:config/dataId`。控制台里的 `namespace:group:*` 会覆盖该 Group 的全部 Data ID，不用于这两个账号。

## 9. 本地回退

公共 YAML 写 `mtx.rdp.config.local-fallback: false`。`application-company.yml` 和 `application-local.yml` 不把它改成 `true`。

回退只通过启动前的环境变量 `MTX_RDP_CONFIG_LOCAL_FALLBACK=true` 打开。一个顺序早于配置导入的 `EnvironmentPostProcessor` 仅在 Profile 是 `company` 或 `local` 且该值为 `true` 时，把 Nacos 导入改为跳过。部署 Profile 上忽略该变量。

未设置变量时，`company` 和 `local` 也连接 Nacos。回退不是默认启动方式。

## 10. Task 执行期间的配置

本段不打开动态刷新，不重建连接池或线程池，也不新增 Task 配置副本。

ADR-0006 已经要求 Task 开始时固定关键配置。当前还没有 Task 执行实现，具体键也尚未确定。Nacos 接入不提前实现这套副本。后续 Pipeline 执行开始时读取当时已经绑定的配置并保留到该次执行结束。配置中心之后的变化不进入这份额定副本。

## 11. 正式代码涉及的文件

本文件完成时，以下文件都还没有修改。

| 文件 | 职责 |
| --- | --- |
| `pom.xml` | 在 Spring Boot BOM 之后导入 Spring Cloud `2025.0.0` 与 Spring Cloud Alibaba `2025.0.0.0`。不把客户端写进 platform 模块 |
| `app-admin/pom.xml`、`app-worker/pom.xml` | 只增加 `spring-cloud-starter-alibaba-nacos-config` |
| 两个 `application.yml` | 非 optional 导入、Group、`refresh-enabled: false`、回退默认 `false`、标记键不在本地提供 |
| `app-admin` 与 `app-worker` 的回退 `EnvironmentPostProcessor` | 仅 `company`、`local` 且环境变量为 `true` 时跳过 Nacos 导入 |
| `app-admin` 与 `app-worker` 的准入 `EnvironmentPostProcessor` | 检查两个命名属性源、标记值和 Namespace |
| 两个 `META-INF/spring.factories` | 注册上述处理器。Spring Boot 3.5.16 不从 `META-INF/spring/*.imports` 加载它 |
| 两个 `nacos-logback14.xml` 与对应过滤器 | 去掉初始化参数和登录正文中的口令 |
| 两个应用的测试 | 覆盖第 12 节 |

Nacos 依赖不进入 `platform-common`、`platform-core`、`platform-pipeline` 或其他 platform 模块。不新增模块。不修改 ADR-0006。

## 12. 配置加载时序

### 变更前

当前没有 Nacos 链路。

```mermaid
sequenceDiagram
    participant Main as AdminApplication 或 WorkerApplication [复用]
    participant Boot as Spring Boot 3.5.16 [复用]
    participant Yaml as application.yml 与 Profile YAML [复用]
    participant Beans as 应用配置绑定 [复用]

    Main->>Boot: main
    Boot->>Yaml: 读取本模块 YAML
    Yaml-->>Boot: 本地属性
    Boot->>Beans: 绑定并启动
```

没有远程配置、准入检查或本地回退开关。Nacos 不可用对这条链路没有影响。

### 变更后

以下组件都是 [规划中]，本文不实现。

```mermaid
sequenceDiagram
    participant Main as 启动类 [复用]
    participant Boot as Spring Boot [复用]
    participant Fallback as 回退处理器 [新增][规划中]
    participant Nacos as Nacos Server 3.0.3 [外部][规划中]
    participant Guard as 准入处理器 [新增][规划中]
    participant Beans as 配置绑定 [修改][规划中]

    Main->>Boot: main
    Boot->>Fallback: company 或 local 且回退变量为 true
    alt 显式回退
        Fallback->>Boot: 跳过 Nacos 导入
        Boot->>Beans: 只使用现有 YAML
    else 默认路径
        Boot->>Nacos: 读取 common，再读取本应用 Data ID
        Nacos-->>Boot: 配置正文或空内容
        Boot->>Guard: 检查两个属性源、标记和 Namespace
        alt 源缺失、断连、标记不符或部署环境要求回退
            Guard-->>Boot: 停止启动
        else 通过
            Guard->>Beans: 绑定远程配置
        end
    end
```

对既有链路的影响：部署环境从“只依赖本地 YAML 即可启动”变为“两个远程属性源必须通过准入”。`company` 与 `local` 在未打开回退变量时同样改为远程准入。已打开回退变量时，这两个 Profile 保持现有 YAML 启动。Core 与 Pipeline 的调用关系不变，因为它们不参与配置加载。

## 13. 测试计划

正式代码提交前执行 `./mvnw -B clean verify`。另加两个应用内的测试，不连接公司或生产 Nacos。

| 测试 | 期望 |
| --- | --- |
| 回退默认值 | 未设置环境变量时为关闭 |
| `company` 或 `local` 且变量为 `true` | 不连接 Nacos，使用现有 YAML 启动 |
| `development`、`test`、`production` 即使变量为 `true` | 启动失败 |
| 缺少任一 Data ID、连接失败、空文档 | 创建 Bean 前失败 |
| 标记被本地 YAML 或系统属性提前放入环境 | 仍然失败，因为检查的是 Nacos 属性源 |
| Admin 账号读取 worker Data ID | 被服务端拒绝 |
| Worker 账号读取 admin Data ID | 被服务端拒绝 |
| 两个账号读取 common 和本应用 Data ID | 成功 |
| `refresh-enabled=false` | 不出现监听 403，也不注册配置监听 |
| 日志 | 成功、断连路径都不出现口令或 accessToken |
| Namespace 与 Profile 不一致 | 启动失败 |

权限四项使用独立的临时 Nacos 3.0.3，沿用第三轮的隔离方式。不修改现有容器和镜像。

## 14. 接入之后回到 Pipeline

1. 按第 11 节修改两个应用和根 POM 的 BOM 导入。
2. 完成第 13 节，并补齐 ADR-0006 后续顺序中的 development、test、production 启动验证。
3. 回到 `platform-pipeline` 的执行实现。
4. 执行实现确定 Task 关键配置键之后，再做刷新白名单。白名单不得包含 Kafka 连接、数据库连接池和 Worker 执行器参数。
5. 打开监听之前，先接受 Namespace 级配置读权限，并单独调整两个账号的授权。那次调整不和 Pipeline 执行实现放在同一次变更里。

## 15. 已验证与未验证

已验证：

- JDK 25 上，Spring Cloud Alibaba `2025.0.0.0` 与 Nacos Client 3.0.3 可以读取远程配置。
- 命名属性源准入可以拦住缺失、空文档和断连。
- Appender 过滤器可以去掉初始化参数和登录错误中的口令。
- 只授予 Group 范围读权限时，监听返回 403。Namespace 级读权限下，监听返回 200，内容变化后回调到达。
- 3.0.3 源码说明监听匹配串是 `<namespace>:*:config/*`，Data ID 读权限匹配不到它。

未验证，留在正式代码变更中完成：

- Admin 与 Worker 模块本身尚未加入依赖、导入、处理器和过滤器。
- Data ID 级双账号授权还没有在临时服务器上用 `config/<dataId>` 资源串执行。匹配规则来自源码；正式测试计划包含这一项。
- development、test、production 三个 Namespace 尚未创建，生产失败路径尚未在正式应用上执行。

## 16. 正式接入建议

按方案 A 进入正式代码。第一段只做配置读取、准入、显式回退和日志过滤，并关闭监听。Admin 与 Worker 使用独立账号和 Data ID 读权限。Namespace 保持 ADR-0006 的环境划分。

不要为了监听去授予整个 Namespace 的读权限，也不要改成每个应用一个 Namespace。监听和刷新白名单放到 Pipeline 执行实现之后的单独变更。
