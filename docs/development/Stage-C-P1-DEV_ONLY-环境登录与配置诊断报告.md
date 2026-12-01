# Stage C / P1 DEV_ONLY 环境登录与配置诊断报告

- 状态：只读诊断。没有写数据库，没有发送 Kafka 消息，没有启动 `DevOnlyChainMain`，没有修改账号、权限或配置。
- 时间：2026-12-01。
- Git HEAD：`c2cd7d32cb47c45bb6b670442e5ac2bde211abb8`，分支 `main`，与 `origin/main` 一致。工作区干净。

## 1. 提交与验收报告

`c2cd7d3` 的实际文件是：

- `docs/development/Stage-C-P1-DEV_ONLY-夹具端到端验收报告.md`
- `platform-core/.../ContractSnapshot.java`
- `app-worker/.../ContractMemoryAssemblyTest.java`
- `platform-writer/.../DorisOdsIndexRecord.java`

后三个文件只是空白和 `get(0)` 改成 `getFirst()`。验收报告第 8 节写这三处“没有被当作 P1 修改”。对当时未提交的工作区，这句话成立；对已经形成的 `c2cd7d3`，它不完整。提交说明也写“只新增验收报告”，与实际 diff 不一致。

## 2. MySQL 配置

`.env` 中存在且非空：

| 变量 | 值 |
| --- | --- |
| `MTX_RDP_DEV_MYSQL_HOST` | `192.168.1.50` |
| `MTX_RDP_DEV_MYSQL_PORT` | `3306` |
| `MTX_RDP_DEV_MYSQL_DATABASE` | `mtx_rdp_dev_only` |
| `MTX_RDP_DEV_MYSQL_USER` | `mtx_rdp_dev` |
| `MTX_RDP_DEV_MYSQL_PASSWORD` | 已配置，非空。本文不记录取值 |

`DevOnlyChainMain` 只读 `System.getenv()`。它不读取 `.env`，也不读取 Spring profile。当前进程没有导出这些变量。库名缺省时代码回退到 `mtx_rdp_dev_only`；主机、端口、用户和密码没有缺省值。用户名是 root 时直接拒绝。

JDBC URL 由 `DevOnlyMysqlStore.open` 拼成 `jdbc:mysql://主机:端口/`，密码放在连接属性里，不放进 URL。本轮验证使用同一主机、端口、用户和密码，没有把密码写入 URL。

## 3. MySQL 1045

`192.168.1.50:3306` 的 TCP 连接成功。使用 `.env` 中的 `mtx_rdp_dev` 登录失败：

```text
1045 Access denied for user 'mtx_rdp_dev'@'192.168.1.85' (using password: YES)
```

服务器收到了密码并拒绝该来源主机上的这个用户。口令错误、用户不存在，或用户存在但不允许 `192.168.1.85`，这三种可能本轮无法区分。没有使用 root 或其他账号重试。库、表和权限因此未验证。

## 4. Doris 配置

`.env` 中存在且非空：

| 变量 | 值 |
| --- | --- |
| `MTX_RDP_DEV_DORIS_HOST` | `192.168.1.50` |
| `MTX_RDP_DEV_DORIS_HTTP_PORT` | `8030` |
| `MTX_RDP_DEV_DORIS_QUERY_PORT` | `9030` |
| `MTX_RDP_DEV_DORIS_DATABASE` | `mtx_rdp_dev_only` |
| `MTX_RDP_DEV_DORIS_USER` | `mtx_rdp_dev` |
| `MTX_RDP_DEV_DORIS_PASSWORD` | 已配置，非空。本文不记录取值 |
| `MTX_RDP_DEV_DORIS_BE` | 不存在 |

查询连接使用 FE 查询端口 `9030`，密码同样不进入 URL。Stream Load 先请求 `http://FE主机:8030/api/库/表/_stream_load`。FE 若返回重定向，目标必须是 `MTX_RDP_DEV_DORIS_BE` 里的 `主机:端口`，多个地址用逗号分隔。这个变量不是 Stream Load 的首选地址，而是允许跟随的 BE 名单。缺少它时，`DevOnlyChainSettings.from` 在登录之前就会失败。

## 5. Doris 1045

`192.168.1.50:9030` 和 `8030` 的 TCP 连接成功。使用 `.env` 中的 `mtx_rdp_dev` 登录 `9030` 失败：

```text
1045 Access denied for user 'mtx_rdp_dev@192.168.1.85' (using password: YES)
```

原因范围与 MySQL 相同，本轮不能确定是哪一种。没有查询库、表或 `SHOW BACKENDS`。当前集群实际会把 Stream Load 重定向到哪台 BE，本轮未验证。

仓库文档和 Company YAML 里出现过 `192.168.1.50:8040`、`192.168.1.51:8040`、`192.168.1.52:8040`。这三台 `8040` 的 TCP 连接都成功。端口开放不等于它们就是本次 DEV_ONLY 应写入的 BE 名单，本轮不选择其中任何一个填进配置。

## 6. Kafka 配置

| 项 | 来源 | 值 |
| --- | --- | --- |
| Bootstrap | `.env` 的 `MTX_RDP_DEV_KAFKA_BOOTSTRAP` | `192.168.1.51:9092` |
| Topic | `DevOnlyKafkaSettings.TOPIC` | `mtx.dev-only.raw-message` |
| Consumer Group | `DevOnlyKafkaSettings.GROUP_ID` | `mtx.dev-only.raw-message-worker` |

`192.168.1.51:9092` 的 TCP 连接成功。Topic 是否已经存在、消费组是否有位点，本轮未验证。没有创建 Topic，没有发送消息，也没有提交 Offset。

## 7. `.env` 加载关系

`.env` 不会被 `DevOnlyChainMain` 或 Spring Boot 自动加载。`scripts/start-company.sh` 只在文件权限符合要求时导出四个账号变量，不导出主机、端口、库名、Kafka 或 `MTX_RDP_DEV_DORIS_BE`。因此即使 DBA 修好账号，直接运行 `DevOnlyChainMain` 仍会因进程环境缺少变量而在登录前退出。上一轮 `1045` 是诊断程序直接读取 `.env` 后连接得到的，不是 `DevOnlyChainMain` 已经加载 `.env` 的结果。

## 8. 需要 DBA 或环境管理员处理

1. 确认 `mtx_rdp_dev`@`192.168.1.85` 在 Company MySQL `192.168.1.50:3306` 上是否存在，以及口令是否与 `.env` 一致。账号不存在或主机不匹配时，由 DBA 处理。本轮没有执行 `GRANT`。
2. 对 Doris FE `192.168.1.50:9030` 做同样确认。MySQL 账号修复不会自动修复 Doris 账号。
3. 确认该账号只访问 `mtx_rdp_dev_only`，不扩大到业务库。
4. 确认 DEV_ONLY Stream Load 允许跟随的 BE HTTP 地址。本轮不代为选定。

## 9. 需要用户确认

1. 运行 `DevOnlyChainMain` 前，由操作者把 `.env` 中的 DEV_ONLY 变量导出到进程环境。不要依赖 `start-company.sh` 带入地址和 BE。
2. 补上 `MTX_RDP_DEV_DORIS_BE` 之前，先确认应使用的 BE 名单。格式是 `主机:端口`，多个地址用逗号分隔。
3. 是否修订 `c2cd7d3` 的说明，使它包含那三个格式文件。本轮不改历史提交。

## 10. 下一轮 P1 前置条件

1. `mtx_rdp_dev` 能从 `192.168.1.85` 登录 Company MySQL 和 Doris 查询端口。
2. 进程环境包含全部 `MTX_RDP_DEV_*` 地址、账号和 `MTX_RDP_DEV_DORIS_BE`。
3. 数据库名保持 `mtx_rdp_dev_only`，账号不是 root。
4. 仍使用现有 `DevOnlyChainMain`，不改正式 Worker 启动。
5. 登录成功后，先只读核对 DEV_ONLY 表和历史行，再决定是否发送一条夹具报文。
