# Stage C / P1 DEV_ONLY 启动入口说明

- 状态：已增加手动启动脚本。本轮没有执行 P1 实链路，没有连接 Company 数据库，没有发送 Kafka 消息。
- 脚本：`scripts/run-devonly-chain.sh`
- 主类：`com.mtx.rdp.worker.devonly.DevOnlyChainMain`

这个脚本不是正式 Worker 启动入口。它不调用 `WorkerApplication`，不改变 `scripts/start-company.sh`。

## 1. 时序

变更前，操作者要自己把地址和账号导出到进程环境，再另行指定 `DevOnlyChainMain`。`DevOnlyChainMain` 只读 `System.getenv()`。`.env` 不会被它或 Spring Boot 读取。`WorkerApplication` 不调用这条链路。

```mermaid
sequenceDiagram
    participant Operator as 操作者 [外部]
    participant Main as DevOnlyChainMain [复用]
    participant Runner as DevOnlyChainRunner [复用]
    participant Worker as WorkerApplication [复用]
    Operator->>Main: 自行导出环境变量后指定主类
    Main->>Runner: 无参数 run，或 rerun-failed
    Note over Worker: 默认启动不进入 DevOnlyChainMain
```

变更后，操作者运行 `scripts/run-devonly-chain.sh`。脚本只解析仓库根目录 `.env` 的白名单，检查必需项，先安装 `app-worker` 及其依赖，再用 `java` 直接启动 `DevOnlyChainMain`。不使用 `spring-boot:run`。正式 Worker 的默认主类仍然是 `WorkerApplication`。

```mermaid
sequenceDiagram
    participant Operator as 操作者 [外部]
    participant Script as run-devonly-chain.sh [修改]
    participant Env as .env [外部]
    participant Maven as mvnw [复用]
    participant Main as DevOnlyChainMain [复用]
    participant Worker as WorkerApplication [复用]
    Operator->>Script: 无参数，或 rerun-failed testTaskId
    Script->>Env: 仅在普通文件且权限为 0600、没有 ACL 时读取白名单
    Note over Script: 调用者环境变量优先。脚本不连接数据库，不发送 Kafka
    Script->>Maven: 安装 app-worker 及依赖，并解析运行时类路径
    Script->>Main: java -cp 只启动 DevOnlyChainMain
    Note over Worker: 默认启动不进入 DevOnlyChainMain
```

| 状态 | 节点 | 模块 | 职责 |
| --- | --- | --- | --- |
| [修改] | `scripts/run-devonly-chain.sh` | 仓库脚本 | 加载白名单、拒绝不完整配置，并用 java 启动已有主类 |
| [复用] | `DevOnlyChainMain` | `app-worker` | 读取进程环境并执行一次链路或重新执行失败任务 |
| [复用] | `DevOnlyChainSettings`、`DevOnlyDatabaseName`、`DorisBeEndpoint` | `app-worker`、`platform-writer` | 继续校验账号、库名和 BE 地址 |
| [复用] | `WorkerApplication` | `app-worker` | 默认主类不变，不调用 DEV_ONLY 链路 |
| [外部] | `.env` | 本机文件 | 只在权限为 0600 时由新脚本读取白名单 |

对既有链路的影响：`start-company.sh` 仍只读取四个账号变量并启动 Spring Boot。`WorkerApplication` 的默认主类没有改。脚本本身不执行 DDL、不清理数据、不创建 Topic、不提交 Offset。真正执行 `DevOnlyChainMain` 时，后续数据库和 Kafka 行为仍由已有 Java 代码决定；本轮测试在进入 Java 之前停住。

## 2. 配置文件

`.env` 放在仓库根目录。脚本不使用 `source`，也不把文件内容交给 `eval`。只识别 `KEY=VALUE`。空行和以 `#` 开头的行忽略。引号按字面值保留，不按 Shell 引号处理。

文件必须是普通文件，权限数值为 `0600`，并且不能带 ACL。符号链接直接拒绝。macOS 使用 `stat -f '%Lp'`，Linux 使用 `stat -c '%a'`。其他系统拒绝加载。文件不存在时，改用调用者已经导出的环境变量，仍然检查必需项。

只加载这些变量：

- `MTX_RDP_DEV_KAFKA_BOOTSTRAP`
- `MTX_RDP_DEV_MYSQL_HOST`
- `MTX_RDP_DEV_MYSQL_PORT`
- `MTX_RDP_DEV_MYSQL_DATABASE`
- `MTX_RDP_DEV_MYSQL_USER`
- `MTX_RDP_DEV_MYSQL_PASSWORD`
- `MTX_RDP_DEV_DORIS_HOST`
- `MTX_RDP_DEV_DORIS_HTTP_PORT`
- `MTX_RDP_DEV_DORIS_QUERY_PORT`
- `MTX_RDP_DEV_DORIS_DATABASE`
- `MTX_RDP_DEV_DORIS_USER`
- `MTX_RDP_DEV_DORIS_PASSWORD`
- `MTX_RDP_DEV_DORIS_BE`

其他名称，包括 `MTX_RDP_ODS_*` 和测试替身变量，都不会从 `.env` 进入进程。调用者已经设置的同名变量优先于文件。

`MTX_RDP_DEV_MYSQL_DATABASE` 和 `MTX_RDP_DEV_DORIS_DATABASE` 可以不写。未写时由 `DevOnlyChainSettings` 使用 `mtx_rdp_dev_only`。写成其他库名时，脚本拒绝启动。

MySQL 与 Doris 用户名都不能是 `root`，大小写不限。`MTX_RDP_DEV_DORIS_BE` 必须由调用者或 `.env` 给出，格式是 `主机:端口`，多个地址用逗号分隔。脚本不填默认地址。

## 3. 命令

正常执行一次：

```bash
scripts/run-devonly-chain.sh
```

重新执行一个失败的 DEV_ONLY 测试任务：

```bash
scripts/run-devonly-chain.sh rerun-failed task123
```

任务标识沿用现有 Java 限制，只接受 1 到 64 位字母和数字。脚本不重新实现领取、核对或失败重跑规则。

实际进程分两步。先执行：

```bash
./mvnw -pl app-worker -am -DskipTests install
```

这一步只构建并安装内部模块，不启动应用。然后再解析 `app-worker` 的运行时类路径，执行：

```bash
java -cp app-worker/target/classes:<运行时类路径> com.mtx.rdp.worker.devonly.DevOnlyChainMain
```

重新执行时在主类后追加 `rerun-failed <testTaskId>`。不能使用 `./mvnw -pl app-worker -am spring-boot:run`：该命令会先在根工程执行 `spring-boot:run`。单独对 `app-worker` 执行 `spring-boot:run` 时，POM 里的 `mainClass` 会启动 `WorkerApplication`，命令行里的 `spring-boot.run.main-class` 没有覆盖它。因此脚本改为直接调用 `DevOnlyChainMain`，不修改 `app-worker/pom.xml` 的默认主类。

## 4. 常见配置错误

| 现象 | 原因 |
| --- | --- |
| 拒绝加载 | `.env` 不是 `0600`、是符号链接、带有 ACL，或当前系统无法判断权限 |
| 缺少环境变量 | 必需项没有出现在调用者环境或白名单文件中 |
| 不能使用 root | MySQL 或 Doris 用户名是 root |
| Doris BE 地址无效 | 缺少逗号分隔的 `主机:端口`，或端口不在 1 到 65535 |
| 只允许 mtx_rdp_dev_only | 数据库名写成了其他库 |
| 用法错误 | 参数不是空，也不是 `rerun-failed` 加一个任务标识 |

脚本输出只包含入口名称和主类，不打印口令、Token 或连接串。

## 5. 本轮没有处理的环境事项

`MTX_RDP_DEV_DORIS_BE` 仍要由环境管理者确认允许跟随的 BE HTTP 地址。脚本不会从 Company YAML 里挑选地址。本轮没有登录 MySQL 或 Doris，也没有复查账号。

自动化测试把真实脚本复制到临时仓库，并用临时 `mvnw` 和 `java` 记录参数。生产脚本不接受替换启动命令或配置文件路径的环境变量。
