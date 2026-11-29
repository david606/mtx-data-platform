# Nacos Admin / Worker 最小接入方案

状态：修订后的实施设计。本文只更新方案，不修改正式代码、POM、正式 YAML 或 ADR-0006。

依据是 [ADR-0006](../decisions/0006-nacos-config-center.md)、[第三轮验证](nacos-third-integration-readiness-validation.md)，以及本轮对 Spring Boot 3.5.16 与 Spring Cloud Alibaba `2025.0.0.0` 的最小启动探针。监听权限的结论来自 Nacos Server 3.0.3 标签源码和第三轮已复现的 403 / 200。

本修订对照的原方案提交是 `d91b3d5e1ba705c94973fb0d7f9772524fffd1d3`。工作区里另有一份尚未提交的自定义 `mtx-rdp-nacos:` 解析器实现。那份实现不是本方案，正式接入不沿用它。

## 结论

配置的连接、读取、合并、Environment 集成和类型转换交给 Spring Boot 与 Spring Cloud Alibaba。自定义代码只留三处：显式回退开关、远程属性源准入、已验证泄露路径上的日志过滤。

Admin 和 Worker 仍采用方案 A 的只读形态：共享环境 Namespace，独立账号，只授予各自 Data ID 的读权限，并且显式关闭配置监听。不调整 ADR-0006 的 Namespace。

## 1. 与 d91b3d5 方案的差异

| 项 | d91b3d5 | 本修订 |
| --- | --- | --- |
| 配置加载 | 应用自己的导入前缀和位置解析器 | 标准 `optional:nacos:`。框架负责连接、Group、Data ID、合并和绑定 |
| 本地回退 | 早期处理器改写 YAML 中的 `spring.config.import` | 早期处理器只在允许回退时写入 `spring.cloud.nacos.config.enabled=false`。它读不到、也不改 YAML 导入 |
| 非 optional 导入 | 作为强制远程配置 | 不采用。`enabled=false` 时官方解析器不再认 `nacos:`，Spring 会把非 optional 位置交给标准文件解析器并启动失败 |
| 断连是否靠导入失败 | 认为导入层只记空内容 | 本轮探针确认：地址为空时客户端连接 `127.0.0.1:8848`，日志出现 `is empty`，进程仍然启动。部署环境靠准入失败，不靠导入异常 |
| 准入 | Admin、Worker 各写一套处理器 | 同一套延迟检查。两个应用只声明自己的 Data ID 和来源标记 |
| Profile 与 Namespace | 单独放在准入里 | 仍放在同一套延迟检查里。不另建环境识别框架，也不单靠 Jakarta Validation |
| 日志 | 两个应用各带一份过滤配置 | 保留，但覆盖范围只写第三轮已经出现的路径 |
| 动态刷新、监听、缓存、版本 | 第一段不做 | 不变 |

方案 A、B、C 的选择不变。仍不采用每应用一个 Namespace，也不采用两个应用共享一个账号。

## 2. ADR-0006 配置命名

| 项 | 已接受取值 |
| --- | --- |
| Namespace | `mtx-rdp-development`、`mtx-rdp-test`、`mtx-rdp-production`。不使用空 Namespace，不使用 `public` |
| Group | `MTX_RDP` |
| Data ID | `mtx-rdp-common.yaml`、`mtx-rdp-admin.yaml`、`mtx-rdp-worker.yaml` |
| 环境身份 | Spring Profile：`development`、`test`、`production`、`company`、`local` |
| 本地回退 | 只对单独的 `company` 或 `local` 有效，必须显式打开。部署环境即使打开也必须拒绝启动 |
| 动态刷新 | 第一段关闭。不实现白名单、监听器、缓存或变更事件 |
| 凭据 | 用户名和口令来自环境变量或受保护的本地配置，不进入 Git、Nacos 配置正文或日志 |

| Profile | Namespace |
| --- | --- |
| `development`、`company`、`local` | `mtx-rdp-development` |
| `test` | `mtx-rdp-test` |
| `production` | `mtx-rdp-production` |

`company` 与 `local` 不是新的 Namespace。未回退时连接 development Namespace。

## 3. 框架负责的加载

两个应用的 `application.yml` 使用官方前缀，顺序固定。Admin 的第二份是 `mtx-rdp-admin.yaml`，Worker 的第二份是 `mtx-rdp-worker.yaml`：

```yaml
spring:
  config:
    import:
      - optional:nacos:mtx-rdp-common.yaml?group=MTX_RDP&refreshEnabled=false
      - optional:nacos:mtx-rdp-admin.yaml?group=MTX_RDP&refreshEnabled=false
  cloud:
    nacos:
      config:
        server-addr: ${MTX_RDP_NACOS_SERVER_ADDR:}
        namespace: ${MTX_RDP_NACOS_NAMESPACE:}
        username: ${MTX_RDP_NACOS_USERNAME:}
        password: ${MTX_RDP_NACOS_PASSWORD:}
        group: MTX_RDP
        file-extension: yaml
        refresh-enabled: false
        enable-remote-sync-config: false
        preference: remote
```

`optional:` 只为了让显式回退能跳过位置。它不表示部署环境可以缺少配置。后导入的应用 Data ID 覆盖 common 的同名键。`preference: remote` 让远程属性源覆盖本地 YAML。`refresh-enabled` 与每条导入上的 `refreshEnabled=false` 都要写出，不使用 starter 的默认值 `true`。

依赖只放在根 POM 的 BOM 和两个应用里：

- Spring Cloud `2025.0.0`
- Spring Cloud Alibaba `2025.0.0.0`
- 应用依赖 `spring-cloud-starter-alibaba-nacos-config`，由 BOM 解析出 Nacos Client 3.0.3

不引入 Nacos 服务发现。Nacos 客户端不进入任何 `platform-*` 模块。不新增 Maven 模块。

本轮只检查了本地已解析的 `spring-alibaba-nacos-config-2025.0.0.0` 源码和下面的探针，没有改 POM。

## 4. 必须保留的自定义代码

`platform-common` 不能依赖 Spring。下面两类处理器在 Admin 与 Worker 各放一份相同逻辑，差异只有必需 Data ID。不把它们做成新的配置框架。

### 4.1 早期回退开关

`ConfigDataEnvironmentPostProcessor` 的顺序是 `HIGHEST_PRECEDENCE + 10`。回退开关使用 `HIGHEST_PRECEDENCE`，因此跑在配置导入之前。

本轮探针在这个时点读到：

- `getActiveProfiles()` 为空。
- 命令行上的 `spring.profiles.active` 已经能读到。
- `spring.config.import` 为 null。YAML 尚未加载。

因此开关只读命令行、环境变量和系统属性里的 Profile，以及 `MTX_RDP_CONFIG_LOCAL_FALLBACK`。值为 `true`，并且 Profile 属性恰好是 `company` 或 `local` 时，把 `spring.cloud.nacos.config.enabled=false` 放到属性源最前。官方 `NacosConfigDataLocationResolver.isResolvable` 在该值为 false 时不再认 `nacos:`。`optional:nacos:` 随后被跳过，不连接服务器。

YAML 不能打开这个开关。Profile 写在 `application.yml` 里时，早期开关看不见它，于是不会回退。这保持“不自动回退”。正式运行的 Profile 必须来自命令行或环境变量。

### 4.2 延迟属性源准入

顺序是 `LOWEST_PRECEDENCE`，跑在 Config Data 完成之后、Bean 创建之前。检查只查找名称为 `MTX_RDP@<dataId>` 的属性源，不调用 `Environment.getProperty`，也不解析 YAML。

通过条件：

1. 显式回退已经生效时直接返回。
2. `spring.cloud.nacos.config.refresh-enabled` 的布尔值是 `false`。
3. Namespace 等于第 2 节的 Profile 映射。多个部署 Profile，或部署 Profile 与 company、local 同时出现，都失败。
4. common 源存在、非空，且源内 `mtx.rdp.config.source=common`。
5. 应用源存在、非空。Admin 的标记是 `admin`，Worker 的标记是 `worker`。

本地 YAML、环境变量和系统属性里的同名标记位于别的属性源，不能代替 `MTX_RDP@<dataId>`。

Jakarta Validation 能在绑定阶段比较 Profile 和 Namespace，但那时 Bean 已经开始创建，而且它不能证明值来自远程属性源。Namespace 检查留在这一个准入器里，不并行再做一套声明式校验。

远程文档中的来源标记是准入约定，不是新的配置加载器。已有 `@ConfigurationProperties` 继续负责业务值的类型和范围。

## 5. 不再采用的自定义逻辑

- 自定义前缀 `mtx-rdp-nacos:`、跳过导入资源和对应加载器。
- 早期处理器改写 `spring.config.import`。
- 非 optional 的 `nacos:` 导入。本轮把 `enabled=false` 与非 optional 导入放在一起时，进程以 `StandardConfigDataLocationResolver` 的 `IllegalStateException` 失败，并没有跳过连接。
- Admin 与 Worker 各写一套不同的加载或合并逻辑。
- 自研 Nacos 客户端、配置缓存、配置版本、监听器和热更新。
- 为了日志安全而关闭全部 Nacos INFO。
- 用 Namespace 级读权限换取 Data ID 隔离。

## 6. 本轮启动时序探针

探针位于临时目录，使用 `app-admin` 在 JDK 25 上解析出的 Spring Boot 3.5.16 与 Spring Cloud Alibaba `2025.0.0.0` 类路径。它不是 Admin 或 Worker 应用，也不能当作正式应用已经验证。

| 场景 | 实际结果 |
| --- | --- |
| 早期处理器读取 `spring.config.import` | 值为 null |
| 早期处理器读取命令行 Profile | `spring.profiles.active=company` 可见，`getActiveProfiles()` 仍为空 |
| 地址为空，optional 或非 optional 导入，不回退 | 日志出现 `config[dataId=mtx-rdp-common.yaml, group=MTX_RDP] is empty`，客户端连接 `127.0.0.1:9848`，进程启动成功，没有 `MTX_RDP@` 属性源 |
| `company` 且回退系统属性为 `true`，导入为 `optional:nacos:` | 早期动作为 `disable-nacos`，最终 `enabled=false`，进程启动成功。输出中没有 `127.0.0.1:9848` |
| 同上，但导入不是 optional | 进程失败。原因是标准文件位置解析器被选中 |
| `development` 且回退系统属性为 `true` | 早期动作为 `leave-enabled`，仍然连接 `127.0.0.1:9848`，并且在没有准入器时启动成功 |
| Profile 属性为 `company,development` | 不关闭 Nacos，仍然连接 `127.0.0.1:9848` |

因此部署环境必须靠延迟准入失败。只把导入写成非 optional，挡不住本轮看到的空结果启动。

## 7. 权限

授权资源保持 `namespace:MTX_RDP:config/<dataId>`，动作是 `r`。不授予写权限，不授予 `namespace:*:*` 或 `namespace:*:config/*`。

监听请求在 Server 3.0.3 上匹配的是 `<namespace>:*:config/*`。任何能通过监听的权限都会同时允许读取该 Namespace 的全部配置。第一段不注册监听，所以不需要这笔权限。

本轮实际执行了工作区中尚未提交的 `NacosRemoteAdmissionTest#dataIdPermissionsFollowTheAccount`。它用 `NacosFactory` 对临时 Nacos Server 3.0.3 调用 `getConfig`，容器只绑定 `127.0.0.1`，结束后删除。命令于 2026-11-29 19:34:24 结束，`BUILD SUCCESS`，该测试 1 个、失败 0。这不是两个正式应用启动后的验证。

| 操作 | 本轮结果 |
| --- | --- |
| Admin 账号读取 common | 成功 |
| Admin 账号读取 admin | 成功 |
| Admin 账号读取 worker | 拒绝，异常为 403 |
| Worker 账号读取 common | 成功 |
| Worker 账号读取 worker | 成功 |
| Worker 账号读取 admin | 拒绝，异常为 403 |

六项都在这一次服务端授权中执行。没有把权限放宽到 Namespace。

## 8. 日志

本轮没有重跑日志用例，也没有在 Nacos Client 3.0.3 中找到一个只关闭口令行、同时保留其他 INFO 的官方开关。结论沿用第三轮已经执行的观察：初始化参数日志会保留长度不少于 8 的口令的首尾片段；登录失败日志会写出未打码口令。

正式接入仍保留最小过滤器，只拒绝已经看到的这些文本：

- `Nacos client key init properties`
- `Nacos client all init properties`
- `password=`
- `accessToken=`

过滤器挂在客户端配置日志和远程日志的 Appender 上。它不降低其他 INFO。覆盖边界就是这几类文本。本方案不声称连接串、配置正文里的其他敏感字段或全部日志实现都已检查。

`JM.LOG.PATH` 指向应用日志目录，不使用用户主目录下的默认位置。

## 9. 时序

### 变更前

当前已提交代码没有 Nacos 链路。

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

### 变更后

以下新增节点仍是 [规划中]。本文没有把它们写进正式代码。

```mermaid
sequenceDiagram
    participant Main as 启动类 [复用]
    participant Boot as Spring Boot 3.5.16 [复用]
    participant Switch as 回退开关 [新增][规划中]
    participant Nacos as Nacos Config Data [外部][规划中]
    participant Guard as 属性源准入 [新增][规划中]
    participant Beans as 配置绑定 [修改][规划中]

    Main->>Boot: 命令行 Profile 与环境变量
    Boot->>Switch: 配置导入之前
    alt company 或 local，且回退变量为 true
        Switch->>Boot: enabled=false
        Boot->>Beans: optional 导入被跳过，只使用现有 YAML
    else 默认路径
        Switch->>Boot: 不改 enabled
        Boot->>Nacos: optional:nacos common，再导入本应用 Data ID
        Nacos-->>Boot: MTX_RDP@DataId 或空结果
        Boot->>Guard: Config Data 之后
        alt 源缺失、标记不符、Namespace 不符或刷新被打开
            Guard-->>Boot: 停止启动
        else 通过
            Guard->>Beans: 绑定框架已经合并的配置
        end
    end
```

对既有链路的影响：未打开回退变量时，company 与 local 也要通过远程准入。打开回退变量时，只有单独的 company 或 local 继续使用现有 YAML。Core 与 Pipeline 不参与配置加载。

## 10. 正式接入前要补的测试

本轮没有执行 `./mvnw -B clean verify`，也没有用修订后的类启动 Admin 或 Worker。正式代码提交前执行该命令，并补上这些应用级测试：

| 测试 | 期望 | 本轮 |
| --- | --- | --- |
| company 或 local，未设置回退变量 | 连接 Nacos；地址为空时启动失败 | 只在探针上看到会连接默认地址并启动，准入尚未接到应用 |
| company 或 local，回退变量为 true | 不连接 Nacos，使用现有 YAML 启动 | 探针已看到 optional 导入被跳过。正式应用未跑 |
| development、test、production，即使变量为 true | 启动失败 | 探针看到 development 仍会连接并在没有准入时启动 |
| 缺少任一 Data ID、空文档、连接失败 | Bean 创建前失败 | 第三轮和本轮探针都看到空结果不会自行失败。应用级准入未按本方案重跑 |
| 本地属性伪造来源标记 | 仍然失败 | 本轮未跑 |
| Profile 与 Namespace 不一致 | 启动失败 | 本轮未跑 |
| `refresh-enabled=false` | 不注册监听 | 本轮未跑 |
| 六个 Data ID 读写组合 | 第 7 节的结果 | 已在临时 Server 上用客户端执行 |
| 日志不含第三轮已见的口令文本 | 过滤后的配置日志和远程日志 | 本轮未重跑 |

测试不连接公司或生产 Nacos。

## 11. 风险和是否阻断正式接入

可以按本方案进入正式接入。下面几项不改变方案，但没有它们就不能把正式应用说成已验证：

- 延迟准入还没有接到 Admin 或 Worker 上。探针证明没有它时，部署环境会在 Nacos 不可用时启动。
- Profile 与 Namespace 的失败路径本轮没有执行。
- 日志过滤的有效性沿用第三轮，本轮没有重新取证。
- 工作区里的自定义前缀实现与本方案冲突。正式接入应替换那份未提交实现，而不是在它上面继续加处理器。

不阻断的前提是正式接入只实现第 3 节到第 5 节，不恢复自定义位置解析器，也不打开监听。
