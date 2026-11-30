# DEV_ONLY Task / Attempt 建表前只读预检报告

- 预检时间：2026-11-30 19:55 +0800
- 设计基线：`bb831bd03f67f5de61a975de91800bcfd394ff85`
- 设计文档：[DEV_ONLY-Task-Worker本机闭环设计与DDL草案.md](DEV_ONLY-Task-Worker本机闭环设计与DDL草案.md)
- 状态：只读预检。不是建表许可，也不是执行权 ADR。

本次只执行了 `SELECT`。没有执行 `USE`、`CREATE`、`ALTER`、`DROP`、`TRUNCATE`、`INSERT`、`UPDATE`、`DELETE`、`REPLACE`，也没有执行草案中的建表语句。没有修改数据库、表、数据、索引、约束或用户权限。没有修改 Java、Maven 或 DDL 草案。

## 1. 配置来源

地址以 `app-worker/src/main/resources/application-local.yml` 为准。该文件声明 `placement: LOCAL`、`scope: DEV_ONLY`，MySQL 主机 `127.0.0.1`，端口 `3306`，数据库 `mtx_rdp_dev_only`。账号和密码只引用环境变量，文件中没有凭据值。

`scripts/start-local.sh` 只在 `.env` 权限为仅所有者可读写时加载四个账号变量，并设置 `SPRING_PROFILES_ACTIVE=local`。它不从 `.env` 读取地址。Spring Boot 本身不读取 `.env`。

本次进程环境没有 MySQL 变量。只读解析了仓库根目录、权限 `0600`、已被 Git 忽略的 `.env`。其中主机、端口和数据库与 `application-local.yml` 一致，都是 `127.0.0.1:3306` / `mtx_rdp_dev_only`。账号非空且不是 `root`。报告不记录用户名、密码或连接凭据。

未使用的路径：

| 路径 | 目标 | 本次处理 |
| --- | --- | --- |
| `application-company.yml` | `192.168.1.50:3306`，库名仍是 `mtx_rdp_dev_only` | 未加载，未连接 |
| `application.yml` 的可选 Nacos 导入 | 默认服务器地址为空。`production` 属于另一套 Profile 和 Namespace | 未激活，未连接 |

本地 YAML 和 `.env` 都没有生产主机或生产库名。本次没有发现会被这次连接实际用到的生产配置。

## 2. JDBC URL

现有 `DevOnlyMysqlStore` 把 URL 拼成：

```text
jdbc:mysql://127.0.0.1:3306/?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC
```

`connectionTimeZone=UTC` 已显式设置。URL 路径没有数据库名，因此这条现有连接的默认库为空，不能用它证明目标库。它的 SQL 依赖调用方自行加上库名。

本次预检为了让 `SELECT DATABASE()` 有明确结果，使用同一主机、端口、参数，并在 URL 路径中写上已核对的目标库：

```text
jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC
```

客户端是本机 Temurin 25.0.5.1 和已有的 Connector/J 9.7.0。没有新增依赖。没有执行 `USE`，也没有调用切换默认库的语句。

## 3. 数据库实际信息

连接建立后，`Connection.getCatalog()` 与 `SELECT DATABASE()` 都是 `mtx_rdp_dev_only`。随后才继续查询。

| 项目 | 实际值 |
| --- | --- |
| `SELECT DATABASE()` | `mtx_rdp_dev_only` |
| `SELECT VERSION()` | `8.0.46` |
| `SELECT @@version_comment` | `MySQL Community Server - GPL` |
| 库字符集 | `utf8mb4` |
| 库默认排序规则 | `utf8mb4_0900_ai_ci` |
| `@@session.time_zone` | `SYSTEM` |
| `@@global.time_zone` | `SYSTEM` |
| `@@system_time_zone` | `CST` |

服务器版本与 ADR-0005 接受的 MySQL 8.0.46 一致。会话时区仍是系统时区 `CST`，不是 UTC。草案要求由 JDBC URL 的 `connectionTimeZone=UTC` 解释 `DATETIME(3)`，不能改靠会话时区。

## 4. request_key 排序规则

`information_schema.COLLATIONS` 的实际结果：

| `COLLATION_NAME` | `CHARACTER_SET_NAME` | `PAD_ATTRIBUTE` |
| --- | --- | --- |
| `utf8mb4_0900_bin` | `utf8mb4` | `NO PAD` |

该排序规则存在，且 `PAD_ATTRIBUTE` 是 `NO PAD`。没有替换成 `utf8mb4_bin`。

库默认排序规则 `utf8mb4_0900_ai_ci` 不区分大小写。草案已给 `request_key`、`worker_id`、`status`、`outcome`、`failure_category` 和 `pipeline_outcome` 单独指定 `utf8mb4_0900_bin`。没有显式排序规则的列会沿用 `utf8mb4` 的默认规则 `utf8mb4_0900_ai_ci`。这与草案当前写法一致，不构成结构冲突。

## 5. 目标表

以下查询结果都是 0 行：

- `information_schema.TABLES`
- `information_schema.COLUMNS`
- `information_schema.STATISTICS`
- `information_schema.TABLE_CONSTRAINTS` 与 `CHECK_CONSTRAINTS`
- `information_schema.KEY_COLUMN_USAGE` 与 `REFERENTIAL_CONSTRAINTS`

| 表 | 结果 |
| --- | --- |
| `mtx_rdp_dev_only.dev_only_exec_task` | 不存在 |
| `mtx_rdp_dev_only.dev_only_exec_attempt` | 不存在 |

没有列、索引、`CHECK`、外键或引擎可以对照。没有结构差异，也没有因为差异而修改任何对象。

## 6. DDL 兼容性

结论只来自本次读到的版本和元数据，以及 MySQL 8.0 手册中的版本范围。没有通过插入非法行验证 `CHECK`，也没有执行 `FOR UPDATE`。

| 草案内容 | 结论 |
| --- | --- |
| `CHECK` | 8.0.16 起强制执行。当前服务器是 8.0.46，版本上支持。本次未做写入验证 |
| `utf8mb4_0900_bin` | 已存在，`PAD_ATTRIBUTE` 为 `NO PAD` |
| `ENGINE=InnoDB` 与外键 | MySQL 8.0.46 支持 InnoDB 外键。本次没有建表，因此没有取得实际外键元数据 |
| `BINARY(16)`、`DATETIME(3)`、`INT UNSIGNED` | 8.0.46 支持这些类型。本次没有建表 |
| `SELECT ... FOR UPDATE SKIP LOCKED` | `SKIP LOCKED` 自 MySQL 8.0.1 起可用。当前 8.0.46 在该范围内。本次没有执行加锁语句 |

## 7. 问题与阻断项

没有触发停止条件：

- 实际连接目标是本机 `127.0.0.1:3306` 的 `mtx_rdp_dev_only`。
- `utf8mb4_0900_bin` 存在且为 `NO PAD`。
- 两张目标表都不存在，没有结构不一致。
- 本次使用的配置不是生产配置。
- 预检不需要写操作。

需要在获准建表时继续遵守的条件：

1. 现有 `DevOnlyMysqlStore` 的 URL 没有默认库。Task / Attempt 语句必须继续使用完整库名，并在发语句前确认目标库。不能靠那条空路径 URL 证明目标。
2. 会话时区是 `SYSTEM` / `CST`。实施时必须保留 `connectionTimeZone=UTC`，不能改用会话时区解释 `DATETIME(3)`。
3. 公司配置 `192.168.1.50` 和 Nacos `production` 路径本次没有使用。建表连接仍只能走已核对的本机目标。

## 8. 结论

有条件通过。

本机 MySQL 8.0.46 上，`utf8mb4_0900_bin` 的 `PAD_ATTRIBUTE` 是 `NO PAD`，两张目标表都不存在，草案中的类型、`CHECK`、InnoDB 外键和 `SKIP LOCKED` 与该版本兼容。可以进入人工审批。审批前不建表。

条件是：沿用显式库名和 `connectionTimeZone=UTC`，不把现有无默认库 URL 或 `CST` 会话时区当作目标证明。

本次没有执行任何写操作、DDL 或数据修改。
