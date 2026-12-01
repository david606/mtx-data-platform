# Stage C / P1 DEV_ONLY 启动入口整改与 Company 环境复核报告

- 时间：2026-12-01。
- 起点：`640b4a94c0805fcdffc0e6d93dc383f564ec2f11`。
- 本轮没有执行 DEV_ONLY 实链路，没有发送 Kafka 消息，没有提交 Offset，没有写入数据库。

## 1. 启动脚本安全整改

状态：PASS。

`scripts/run-devonly-chain.sh` 已删除 `RDP_DEVONLY_LAUNCHER` 和 `RDP_DEVONLY_ENV_FILE`。脚本固定读取仓库根目录 `.env`，固定执行仓库里的 `./mvnw`，再执行本机 `java`。不能再用环境变量替换启动命令或配置文件路径。

`.env` 权限改为数值检查。macOS 使用 `stat -f '%Lp'`，Linux 使用 `stat -c '%a'`，只接受 `600` 或 `0600`。符号链接直接拒绝。macOS 用 `ls -le` 识别 ACL，Linux 优先用 `getfacl`。其他操作系统拒绝加载。脚本不打印口令，也不读取白名单以外的变量。

变更前，脚本可以用两个环境变量替换配置文件和 `mvnw`，并用 `./mvnw -pl app-worker -am spring-boot:run` 启动。

```mermaid
sequenceDiagram
    participant Operator as 操作者 [外部]
    participant Script as run-devonly-chain.sh [修改]
    participant Maven as mvnw [复用]
    participant Worker as WorkerApplication [复用]
    Operator->>Script: 可能设置替换命令或配置路径
    Script->>Maven: -pl app-worker -am spring-boot:run
    Note over Maven: 实测先在根工程执行 spring-boot:run
    Maven->>Worker: 单独对 app-worker 执行时启动默认主类
```

变更后，脚本只读固定 `.env`，先安装依赖，再直接启动 `DevOnlyChainMain`。

```mermaid
sequenceDiagram
    participant Operator as 操作者 [外部]
    participant Script as run-devonly-chain.sh [修改]
    participant Env as .env [外部]
    participant Maven as mvnw [复用]
    participant Main as DevOnlyChainMain [复用]
    participant Worker as WorkerApplication [复用]
    Operator->>Script: 无参数，或 rerun-failed testTaskId
    Script->>Env: 普通文件、0600、无 ACL 时读取白名单
    Script->>Maven: install 与 dependency:build-classpath
    Script->>Main: java -cp 启动 DevOnlyChainMain
    Note over Worker: 默认主类不变，脚本不调用它
```

| 状态 | 节点 | 模块 | 职责 |
| --- | --- | --- | --- |
| [修改] | `scripts/run-devonly-chain.sh` | 仓库脚本 | 去掉命令替换，改为类路径启动 |
| [修改] | `DevOnlyChainLaunchScriptTest` | `app-worker` | 在临时仓库复制真实脚本并使用伪造 `mvnw` |
| [复用] | `DevOnlyChainMain` | `app-worker` | 仍是唯一链路入口 |
| [复用] | `WorkerApplication` | `app-worker` | POM 默认主类未改 |
| [外部] | `.env`、Company MySQL、Doris、Kafka | 环境 | 只读复核，没有写入 |

对既有链路没有功能改变。`scripts/start-company.sh` 没有修改。

## 2. 测试

状态：PASS。

`DevOnlyChainLaunchScriptTest` 12 个测试通过。覆盖正常加载、调用者变量覆盖、缺少 `.env`、空行和注释、非白名单变量、不执行文件中的命令、非 `0600`、符号链接、ACL、缺少 BE、root、错误库名、无参数和 `rerun-failed` 透传，以及忽略已删除的两个替换变量。测试使用临时仓库、临时 `.env` 和伪造的 `mvnw`、`java`，没有连接 Company。

`sh -n scripts/run-devonly-chain.sh` 通过。脚本源码不再包含 `RDP_DEVONLY_LAUNCHER`、`RDP_DEVONLY_ENV_FILE` 或 `spring-boot:run`。

`./mvnw -B clean verify` 结果是 `BUILD SUCCESS`。合计 430 个测试，失败 0，错误 0，跳过 3。跳过项仍是 Kafka 实连、DEV_ONLY 原文实连和未打开的 Company Doris Writer 验收。

## 3. Maven 启动方式

状态：PASS。结论来自实际命令，不是参数推测。

`./mvnw -pl app-worker -am spring-boot:run -Dspring-boot.run.main-class=com.mtx.rdp.worker.devonly.DevOnlyChainMain` 在缺少口令时首先构建根工程 `mtx-data-platform`，并在那里执行 `spring-boot:run`。结果是 `ClassNotFoundException: DevOnlyChainMain`，没有进入 `app-worker`。

随后只用 `./mvnw -pl app-worker spring-boot:run` 并带上同一个主类参数。日志出现 `Starting WorkerApplication`。POM 里的 `mainClass` 没有被该参数替换。该进程已经退出，不是 DEV_ONLY 链路，也没有继续使用这条命令。

因此脚本改为两段命令：

```bash
./mvnw -pl app-worker -am -DskipTests install
./mvnw -pl app-worker -DincludeScope=runtime dependency:build-classpath
java -cp app-worker/target/classes:<运行时类路径> com.mtx.rdp.worker.devonly.DevOnlyChainMain
```

`dependency:build-classpath` 的结果包含 `platform-common`、`platform-core`、`platform-messaging`、`platform-connector`、`platform-transform`、`platform-quality`、`platform-writer` 和 `platform-pipeline`。在清空 `MTX_RDP_*` 后执行该类，进程退出码是 2，输出缺少环境变量，没有出现 `WorkerApplication`，也没有出现 Company 地址。`app-worker/pom.xml` 的默认主类没有修改。

## 4. MySQL

状态：PASS。

`192.168.1.50:3306` TCP 可连接。`mtx_rdp_dev` 登录成功，`CURRENT_USER()` 是 `mtx_rdp_dev@192.168.%`。连接没有默认库；`mtx_rdp_dev_only` 存在。三张表都在：`dev_only_raw_message`、`dev_only_task`、`dev_only_task_run`。列名、类型和可空性与 `dev-only/mysql-schema.sql` 一致。主键和两个唯一索引的 `NON_UNIQUE` 是 0，任务运行表的普通索引 `NON_UNIQUE` 是 1。引擎是 InnoDB，排序规则是 `utf8mb4_0900_ai_ci`。

当前授权是 `mtx_rdp_dev_only.*` 上的 `SELECT`、`INSERT`、`UPDATE`、`DELETE`、`CREATE`、`INDEX`、`ALTER`，另有全局 `USAGE`。这覆盖链路需要的查询、插入、更新和建表。没有执行写入或授权变更。

## 5. Doris

登录、库表和权限：PASS。BE 配置一致性：BLOCKED。Stream Load 实际重定向：NOT_VERIFIED。

`192.168.1.50:8030` TCP 可连接，`GET /api/bootstrap` 返回 `HTTP/1.1 200 OK`。`9030` TCP 可连接。`mtx_rdp_dev` 登录成功，`CURRENT_USER()` 是 `'mtx_rdp_dev'@'192.168.%'`。库 `mtx_rdp_dev_only` 和表 `dev_only_result` 存在。列与脚本一致；`result_payload` 在 `DESC` 中显示为 `text`，这是 Doris 对 `STRING` 的展示。表属性是 `replication_allocation = tag.location.default: 3`，脚本原文写的是 `replication_num=2`。表已经存在，`CREATE TABLE IF NOT EXISTS` 不会改这张表。

`SHOW BACKENDS` 返回三台 BE，`Alive` 都是 `true`：

| HTTP 地址 | Alive |
| --- | --- |
| `192.168.1.50:8040` | true |
| `192.168.1.51:8040` | true |
| `192.168.1.52:8040` | true |

`.env` 没有 `MTX_RDP_DEV_DORIS_BE`，所以不能和上述地址比对。账号在 `internal.mtx_rdp_dev_only` 上有 `Select_priv`、`Load_priv`、`Alter_priv`、`Create_priv`，没有全局权限。没有执行 Stream Load，因此实际重定向目标未验证。

## 6. Kafka

状态：PASS。

`192.168.1.51:9092` 可连接。Metadata 请求显示 Topic `mtx.dev-only.raw-message` 存在，错误码 0，分区数 1，分区 0 的 leader 是 broker 1。`ListGroups` 找到 `mtx.dev-only.raw-message-worker`。`DescribeGroups` 显示状态 `Empty`，没有活动成员。`OffsetFetch` 读到分区 0 的已有位点 5，错误码 0。没有发送消息，没有加入消费组，没有提交 Offset。

## 7. 配置一致性

脚本和这次只读复核都读取仓库根目录 `.env`。当前进程没有导出这些 `MTX_RDP_DEV_*` 变量。除 `MTX_RDP_DEV_DORIS_BE` 外，必需地址、端口、库名和账号都存在且非空。口令非空，本文不记录取值。调用者环境变量仍优先于 `.env`。

## 8. 未解决事项与执行前置条件

实链路前置条件：BLOCKED。

阻断项只有一项：`.env` 仍缺少 `MTX_RDP_DEV_DORIS_BE`。脚本不会自动填入。三台 BE 都存活，但本轮没有发出 Stream Load，不能证明 FE 会重定向到哪一台。建议允许名单包含上面三台 HTTP 地址；确认前不写入配置。

建议的下一步，需确认后才执行：

1. 把确认后的 BE 名单写入 `.env` 的 `MTX_RDP_DEV_DORIS_BE`，保持文件权限 `0600`。
2. 执行 `scripts/run-devonly-chain.sh` 一次。
3. 不启动 `WorkerApplication`，不另建 Topic，不手动提交 Offset。

在第 1 步确认之前，不启动 `DevOnlyChainMain`。
