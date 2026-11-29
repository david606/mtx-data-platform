# Nacos 第一轮兼容性验证

- 日期：2026-11-29
- 依据：[ADR-0006](../decisions/0006-nacos-config-center.md)
- 范围：JDK 25、Spring Boot 3.5.16、Spring Cloud Alibaba 2025.0.0.0、Nacos Client 3.0.3 的依赖解析和最小上下文启动。
- 不包含：Admin、Worker 接入，Nacos Server 部署，远程配置读取成功，动态刷新实现，数据库或消息基础设施。

结果分成四类：已实际验证通过、有官方资料支持但本机尚未验证、验证失败、当前无法验证。

## 1. 目的和仓库状态

验证 ADR-0006 的建议版本能否在当前 JDK 和 Spring Boot 基线上解析并启动一个最小 Spring 上下文。验证在仓库外的临时目录完成。正式十模块的 POM、YAML 和启动代码没有修改。

开始时 HEAD 是 `bf1d8708d44603efa9f8fb47198917198c3073c8`，工作区干净。根 POM 只导入 Spring Boot `3.5.16`，`maven.compiler.release` 为 25，并打开 `parameters`。十个模块没有 Spring Cloud 或 Nacos 依赖。Admin 与 Worker 只依赖各自的 platform 模块和 `spring-boot-starter`。

本机 Maven 缓存里已有 `spring-cloud-alibaba-dependencies` 2025.0.0.0 的 POM，以及 `spring-cloud-starter-alibaba-nacos-config` 2025.0.0.0。缓存中的 `nacos-client` 目录原先没有 3.0.3，本次解析时下载了该版本。

## 2. 验证环境

| 项 | 实际值 | 分类 |
| --- | --- | --- |
| JDK | Temurin 25.0.5.1+2，`JAVA_HOME` 指向该运行时 | 已实际验证通过 |
| Maven | Apache Maven 3.9.6，使用仓库 Wrapper 同一发行包 | 已实际验证通过 |
| 操作系统 | macOS 26.7，aarch64 | 已实际验证通过 |

`java -version` 与 `./mvnw -version` 都报告 25.0.5.1。本报告不引用其他 JDK 的结果。

## 3. 官方资料与本机尚未证明的部分

| 资料 | 原文范围 | 分类 |
| --- | --- | --- |
| [Spring Cloud Alibaba 2025.0.0.0 发布说明](https://github.com/alibaba/spring-cloud-alibaba/releases/tag/2025.0.0.0) | Spring Boot 3.5.0、Spring Cloud 2025.0.0、Nacos 3.0.3。发布日期 2025-10-17 | 有官方资料支持。发布说明没有写 Spring Boot 3.5.16 |
| [2025.0.x 分支说明](https://github.com/alibaba/spring-cloud-alibaba/tree/2025.0.x) | Spring Boot 3.5.x、Spring Cloud 2025.0.x、JDK 17 或更高 | 有官方资料支持。不是本仓库的启动记录 |
| [2025.x 版本说明](https://sca.aliyun.com/en/docs/2025.x/overview/version-explain/) | 2025.1.0.0 对应 Spring Boot 4.0.0 和 Nacos 3.1.1 | 不采用。会改变已接受的 Spring Boot 3.5.16 基线 |
| 已发布的 `spring-cloud-starter-alibaba-nacos-config` 2025.0.0.0 POM | 直接依赖 `nacos-client` 3.0.3、`spring-cloud-commons` 4.3.0，并把可选的 `spring-boot-actuator-autoconfigure` 写成 3.5.0 | 已从本机缓存的 POM 读到 |

Spring Cloud Alibaba BOM 的父 POM 是 `spring-cloud-dependencies-parent` 4.3.0。该 BOM 管理 `nacos-client` 3.0.3，但没有 import `spring-cloud-dependencies`。因此临时工程额外 import 了 Spring Cloud `2025.0.0`，与 starter 上写死的 `spring-cloud-commons` 4.3.0 对齐。

## 4. 实际依赖解析

临时工程先 import Spring Boot `3.5.16`，再 import Spring Cloud `2025.0.0`，最后 import Spring Cloud Alibaba `2025.0.0.0`。命令：

```text
mvn -B -DskipTests dependency:tree
```

结果是 BUILD SUCCESS。依赖树没有 `omitted for conflict`。最终解析版本：

| 构件 | 解析版本 |
| --- | --- |
| `spring-boot` / `spring-boot-starter` | 3.5.16 |
| `spring-core` | 6.2.19 |
| `spring-cloud-starter-alibaba-nacos-config` | 2025.0.0.0 |
| `spring-alibaba-nacos-config` | 2025.0.0.0 |
| `nacos-client` | 3.0.3 |
| `spring-cloud-commons` / `spring-cloud-context` | 4.3.0 |
| `jackson-databind` / `jackson-core` | 2.21.4 |
| `jackson-annotations` | 2.21 |

starter POM 把可选的 Boot actuator 写成 3.5.0。因为 Spring Boot 3.5.16 BOM 排在前面，实际树里的 Boot 构件仍是 3.5.16，没有被降到 3.5.0。

依赖树里没有独立的 Netty 或 gRPC 坐标。Nacos Client 3.0.3 使用自己 shade 的 gRPC 和 Netty。这不是第二套版本并列，而是客户端内部打包。

`spring-alibaba-nacos-config` 传递引入 `druid-spring-boot-starter` 1.2.27。这不是版本冲突。V2 还没有选定连接池，下一轮接入时不能把这条传递依赖当成已经接受的连接池。

## 5. 最小上下文启动

临时目录是 `/tmp/mtx-rdp-nacos-jdk25-probe`，验证结束后已删除。应用使用 `@ConfigurationProperties` 绑定 `probe.runtime`。配置导入是：

```text
spring.config.import: optional:nacos:mtx-rdp-probe.yaml
spring.cloud.nacos.config.server-addr: 127.0.0.1:1
```

地址使用无效端口，账号使用 `invalid-user` / `invalid-password`。没有连接公司或家庭的 MySQL、Kafka、Doris，也没有部署 Nacos Server，没有伪造服务端响应。

成功命令：

```text
mvn -B clean test
```

JDK 25.0.5.1 上 Tests run: 3，Failures: 0，Errors: 0，BUILD SUCCESS。Spring Boot banner 为 3.5.16。上下文完成启动并关闭。

`optional:nacos` 不能证明远程配置读取成功。日志实际是：

- `NacosConfigDataLoader` 报告 `mtx-rdp-probe.yaml` / `MTX_RDP` 为空。
- shade gRPC 连接 `127.0.0.1:1001` 被拒绝。客户端主端口配置是 1，gRPC 端口按客户端规则变成 1001。
- 随后记录 `Fail to connect server`，最后一次目标是 `127.0.0.1` 主端口 1。
- 绑定到对象的 `probe`、2 秒超时和批次 10 来自本地 YAML，不是来自 Nacos。

同一进程还出现 `sun.misc.Unsafe::objectFieldOffset` 废弃警告，调用类在 `nacos-client-3.0.3.jar` 内。警告没有阻止这三次测试启动。它不是 JDK 25 兼容性已经关闭的证据。

第一次未执行 `clean` 的测试失败，原因是主类没有用 `-parameters` 重新编译，构造绑定找不到参数名。`mvn -B clean test` 在打开 `parameters` 后通过。正式工程根 POM 已经打开该编译参数。这次失败不属于 Nacos 版本冲突。

## 6. 配置绑定和校验

| 检查 | 结果 | 分类 |
| --- | --- | --- |
| 本地合法值绑定到类型化对象 | 名称为 `probe`，超时 2 秒，批次 10 | 已实际验证通过 |
| 名称为空 | 启动失败，原因是 `probe.runtime.name 不能为空` | 已实际验证通过 |
| 批次为 0 | 启动失败，原因是 `probe.runtime.batch-size 必须大于 0` | 已实际验证通过 |
| 从 Nacos 读到非空配置后再绑定 | 没有发生 | 当前无法验证 |

## 7. 动态刷新

| 能力 | 本轮看到的事实 | 分类 |
| --- | --- | --- |
| 配置加载类进入上下文 | `NacosConfigDataLoader` 执行了导入 | 已实际验证通过。导入结果是空配置和连接失败 |
| 注册监听 | 日志有 `NacosContextRefresher` Listening，以及 `add-listener` | 已实际验证通过的是注册动作 |
| 收到配置变更并更新 Bean | 随后 `ConfigBatchListenRequest` 失败，原因是 `Client not connected` | 当前无法验证 |
| `RefreshScope` 类存在 | 测试能加载 `org.springframework.cloud.context.scope.refresh.RefreshScope` | 已实际验证通过的是类在类路径上 |
| Bean 安全刷新 | 没有发布变更，也没有观察 Bean 重建 | 当前无法验证 |
| Worker 执行器安全重建 | 临时工程没有 Worker 执行器 | 当前无法验证 |

注册监听不等于应用已经安全完成动态刷新。

## 8. 本轮未验证

- 真实 Nacos Server 上的读取、发布、历史版本和回滚。
- development、test、production Namespace 隔离。
- 非 optional 导入在服务器不可用时是否按 ADR-0006 启动失败。
- Admin 与 Worker 的正式配置接入。
- Kafka、数据库连接池和 Worker 并发参数的受控重建。
- Task 开始后关键配置保持不变。
- Spring Boot 3.5.16 与 Spring Cloud Alibaba 2025.0.0.0 的官方组合测试。官方条目仍是 Spring Boot 3.5.0。

## 9. 准入和建议

本轮准入条件里，JDK 25 运行、Maven 解析、Spring Boot 3.5.16 最小上下文、Nacos Client 3.0.3、本地 ConfigurationProperties 绑定和校验均已通过。依赖树没有未解释的版本冲突。远程 Nacos 读取没有通过。

可以进入下一轮 Admin 与 Worker 的接入准备，但第一项仍是连接隔离的 Nacos Server 做非 optional 读取。在那之前，不要把本轮的 `optional:nacos` 空结果写成配置中心已经可用。

下一轮建议：

1. 根 POM 显式 import Spring Boot 3.5.16、Spring Cloud 2025.0.0、Spring Cloud Alibaba 2025.0.0.0，并确认 Boot 构件不被 starter POM 中的 3.5.0 覆盖。
2. 只把 `spring-cloud-starter-alibaba-nacos-config` 加到 `app-admin` 和 `app-worker`。不新增模块，不把 Nacos 放入 Core 或 Pipeline，不引入 Nacos Discovery。
3. 单独决定是否排除传递进来的 Druid。不要把它写成已接受的连接池。
4. development、test、production 不使用 `optional:nacos`。服务器不可用时必须启动失败。
5. 动态刷新仍按 ADR-0006 保持默认关闭，直到有单独的白名单测试。
