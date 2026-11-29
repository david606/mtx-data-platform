# Nacos 第二轮验证：远程配置读取

- 日期：2026-11-29
- 依据：[ADR-0006](../decisions/0006-nacos-config-center.md)、[第一轮兼容性验证](nacos-first-integration-compatibility-validation.md)
- 范围：隔离的 Nacos Server 3.0.3 上的真实配置读取、Namespace 隔离、非 optional 启动失败和监听观察。
- 不包含：Admin、Worker 接入，生产或公司 Nacos，MySQL、Kafka、Doris，动态刷新白名单，Worker 执行器重建。

结论只使用三类：实际通过、实际失败、未验证。

## 1. 运行环境

| 项 | 实际值 | 分类 |
| --- | --- | --- |
| JDK | Temurin 25.0.5.1+2 | 实际通过 |
| Maven | 3.9.6，与仓库 Wrapper 同一发行包 | 实际通过 |
| 操作系统 | macOS 26.7，aarch64 | 实际通过 |
| Spring Boot | 3.5.16 | 实际通过 |
| Spring Cloud | 2025.0.0 | 实际通过 |
| Spring Cloud Alibaba | 2025.0.0.0 | 实际通过 |
| Nacos Client | 3.0.3 | 实际通过 |
| Nacos Server | 3.0.3。`/v3/console/server/state` 的 `version` 为 `3.0.3` | 实际通过 |

Docker Desktop 29.8.0 启动前没有运行。本机已安装 Docker，本次只启动已有应用，没有安装新软件。正在运行的 MySQL、Kafka 和 Doris 容器在验证结束后仍在。开始时还有一个已退出的 `nacos-basic`（`nacos/nacos-server:v2.5.1`）。本次显式删除的容器只有新建的 `mtx-rdp-nacos-probe-303`。结束时 `docker ps -a` 已没有 `nacos-basic`，`nacos/nacos-server:v2.5.1` 镜像仍在。没有对它执行按名称删除，也没有重建。

临时 Server 是新建容器 `mtx-rdp-nacos-probe-303`，镜像 `nacos/nacos-server:v3.0.3`，单机嵌入式存储。端口只绑定 `127.0.0.1`：18080、18848、19848、19849。客户端鉴权已打开。验证结束后只按名称删除了 `mtx-rdp-nacos-probe-303`。没有删除镜像，也没有改动上述数据库和消息容器。

## 2. 测试命名

没有使用空 Namespace 或 `public`。控制台里原有的 `public` 只作为默认项存在，探针账号读取它返回 403。

| 项 | 值 |
| --- | --- |
| Namespace | `mtx-rdp-probe-a`、`mtx-rdp-probe-b`。创建参数是 `customNamespaceId`。只传 `namespaceId` 时 Server 会生成 UUID，不能当成 ADR 里的 Namespace ID |
| Group | `MTX_RDP` |
| Data ID | `mtx-rdp-probe.yaml`；非法值使用 `mtx-rdp-probe-invalid.yaml`；缺失测试使用从未发布的 `mtx-rdp-absent.yaml` |
| 账号 | `mtx-rdp-probe-a`、`mtx-rdp-probe-b`。登录结果 `globalAdmin` 为 false。权限只有各自 Namespace 上 `MTX_RDP:*` 的读权限 |

这些名字只存在于已删除的临时 Server 上，不是 ADR 中的 development、test 或 production Namespace。口令只放在本机模式 600 的临时文件，没有写入 Git。报告不记录口令。

配置正文只有探针标记，没有数据库口令、Token 或密钥。A 的标记是 `remote-a-111b185`，来源 `nacos-namespace-a`，超时 7 秒，批次 17。B 的标记是 `remote-b-111b185`，来源 `nacos-namespace-b`，超时 9 秒，批次 19。本地 `application.yml` 不含这些标记。

## 3. 真实读取

临时工程在 `/tmp/mtx-rdp-nacos-remote-probe`，验证后已删除。导入是 `nacos:mtx-rdp-probe.yaml?group=MTX_RDP`，没有使用 `optional:`。

每个测试单独启动一次 Maven，避免前一个 Nacos 客户端的 gRPC 连接留在同一 JVM。

| 检查 | 结果 | 分类 |
| --- | --- | --- |
| Namespace A 绑定 `remote-a-111b185`、7 秒、批次 17、`nacos-namespace-a` | 通过。日志为 `Load config[dataId=mtx-rdp-probe.yaml, group=MTX_RDP] success` | 实际通过 |
| 同一标记不在本地 YAML | 测试读取 classpath 上的 `application.yml`，不含该标记 | 实际通过 |
| Namespace B 绑定 `remote-b-111b185`、9 秒、批次 19、`nacos-namespace-b` | 通过 | 实际通过 |
| 直接使用 Nacos Client 3.0.3 读取 A | 返回内容包含 `remote-a-111b185` | 实际通过 |

绑定值来自远程配置。本地 YAML 没有这些字段，类里也没有默认值。

## 4. Namespace 隔离

| 检查 | 结果 | 分类 |
| --- | --- | --- |
| HTTP：账号 A 读取 A | 200，内容含 A 的标记，不含 B 的标记 | 实际通过 |
| HTTP：账号 B 读取 B | 200，内容含 B 的标记，不含 A 的标记 | 实际通过 |
| HTTP：A 读取 B、B 读取 A、A 读取 `public`、A 使用空 Namespace | 都是 403，`authorization failed` | 实际通过 |
| Spring：账号 A 指向 Namespace B | 非 optional 导入失败，上下文没有启动。失败说明是配置资源不存在，Namespace 为 `mtx-rdp-probe-b`。异常链不含 B 的标记 | 实际通过 |

## 5. 缺失、断连和非法值

`NacosConfigDataLoader` 在 `getConfig` 返回 null 时只记录 `is empty`，不抛出 `ConfigDataResourceNotFoundException`。连接失败和 Data ID 不存在都走了这条路径。没有默认值的 `@ConfigurationProperties` 随后因为 `probe.runtime.name 不能为空` 拒绝启动。

| 检查 | 结果 | 分类 |
| --- | --- | --- |
| 只导入不存在的 `mtx-rdp-absent.yaml` | 日志先是 `is empty`。上下文没有进入可用状态，原因是名称为空 | 启动被阻止：实际通过。导入层把缺失当成空配置：实际失败 |
| Server 地址改为 `127.0.0.1:1` | gRPC 连接 `127.0.0.1:1001` 被拒绝。加载器仍记录 `is empty`。上下文因名称为空而没有启动 | 本探针没有启动成功：实际通过。导入层没有把连接失败当成致命错误：实际失败 |
| 远程批次为 0 | `Load config[dataId=mtx-rdp-probe-invalid.yaml, group=MTX_RDP] success`，随后 `probe.runtime.batch-size 必须大于 0`，上下文没有启动 | 实际通过 |

因此，这一版 starter 不能单独保证“服务器不可用或配置缺失时，带有本地默认值的应用会启动失败”。正式应用如果给同一键提供默认值，空的远程结果不会由导入层拦住。

## 6. 凭据和日志

| 检查 | 结果 | 分类 |
| --- | --- | --- |
| 探针账号不是全局管理员 | 登录返回 `globalAdmin=false` | 实际通过 |
| 完整口令、鉴权 Token、身份值出现在测试日志 | 对临时日志检索这几项，均未出现 | 实际通过 |
| Nacos Client INFO 日志 | 初始化属性时打印了打码后的口令，首尾字符仍可见 | 实际失败 |
| 口令写入 Git | 没有 | 实际通过 |

正式接入前需要把该客户端日志降到不输出口令片段，并再次检查启动日志。

## 7. 动态监听

| 检查 | 结果 | 分类 |
| --- | --- | --- |
| `addListener` 注册 | 日志有 `add-listener ok`，tenant 为 `mtx-rdp-probe-a`，Data ID 和 Group 正确 | 实际通过 |
| 发布新标记后，监听回调在 15 秒内到达 | 没有到达 | 实际失败 |
| 发布后再次 `getConfig` | 读到 `remote-a-updated-111b185` | 实际通过 |
| `@ConfigurationProperties` Bean 被刷新 | 回调没有到达，测试没有进入 Bean 断言。`refresh-enabled` 为 false | 未验证 |
| Worker 执行器重建 | 临时工程没有 Worker | 未验证 |

收到注册日志，或随后能再次读到新值，都不等于 Bean 或 Worker 已经安全刷新。

## 8. 未验证

- development、test、production 三个正式 Namespace。
- Nacos 历史版本和回滚。
- 带本地默认值时，缺失和断连是否仍会启动。
- 监听回调在更长等待、集群 Server 或打开刷新开关后的行为。
- Admin 与 Worker 的正式接入。
- 动态刷新白名单和任务开始后的配置固定。

## 9. 准入

真实远程读取和 Namespace 隔离已经通过。非法远程值会阻止启动。完整口令没有进入日志。

正式 Admin / Worker 接入的条件还没有同时满足：

1. 非 optional 导入在连接失败和 Data ID 缺失时不会自行失败，只留下空配置。
2. 监听可以注册，但这次没有收到变更回调。
3. 客户端 INFO 日志仍露出打码口令的首尾字符。

下一轮不要把依赖加入 `app-admin` 或 `app-worker`。先决定空远程配置必须失败的应用层检查，压低客户端口令日志，并单独重试监听。只有这三项有实际通过的结果后，才进入正式应用接入。
