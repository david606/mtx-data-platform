# SC-1 最大报文字节数 C 专项调查

- 状态：只读调查。不决定 C，不授予 Java、DDL 或服务器操作。A/B/C 矩阵的现行写法见 [SC-1 V2 样本核验与容量证据矩阵](../investigation/sc-1/SC-1-V2样本核验与容量证据矩阵.md)
- V2 仓库基线：矩阵整合时为 `9baec5541daf`；本文件正文仍保留更早各轮记录
- trade-flow HEAD：`f261de83c8ef8e1f0d52a32b87aff328761137d2`。矩阵整合时该仓库没有 `investigation/round-01/payload-samples/`
- 调查日期：2026-11-30
- 旧系统行为不是 V2 设计决定

本轮没有确定 C。当前不能负责任地给出一个业务字节数。

## 1. 调查范围

核对了 trade-flow 的原文接收入口、Storage 写入和读取、初始化 DDL 里的分表规则，以及三份已跟踪文件的字节数。尝试连接任务中给出的 MySQL，握手失败，随后停止数据库访问。没有连接 Doris。没有执行测试，没有修改 Java、SQL、配置或服务器。

## 2. trade-flow 调用链

保存进 `trade_storage_blob.content` 的是调用方交给 `StorageWriter` 的 `byte[]`。回调入口先得到 Java `String`，再 `getBytes(UTF_8)`。查询补拉有的路径会把解析后的 JSON 重新写成字节。因此不能把表里的每一行都当成平台 HTTP 原始字节。

```mermaid
sequenceDiagram
    participant Http as 平台回调或查询响应 [外部]
    participant Entry as Ingress 入口 [外部]
    participant Tmpl as ThirdpartyCallbackIngressTemplate 或各 Pickup/Receipt [外部]
    participant Writer as LocalStorageAdapter [外部]
    participant Meta as trade_storage_NN [外部]
    participant Blob as trade_storage_blob_NN [外部]
    Http->>Entry: HTTP 正文
    Entry->>Tmpl: String 或已经是 byte[]
    Tmpl->>Writer: StorageWriteCommand.content
    Writer->>Writer: SHA-256 后按无符号值模 100
    Writer->>Meta: 元数据，payload_length = content.length
    Writer->>Blob: content 原数组写入 MEDIUMBLOB
```

### 2.1 四个平台的接收入口

| 平台 | 入口 | 交给 Storage 的字节 | 是否平台 HTTP 原始字节 |
| --- | --- | --- | --- |
| POS 堂食，富智云订单 | `OrderController.storePush`，`trade-ingress/.../OrderController.java` 第 80–81、214–218 行 | `payload.getBytes(UTF_8)` | 否。先是 `String`，再按 UTF-8 编码。验签用同一份字符串，不另造 JSON |
| POS 支付 | `PaymentController.writeStorage`，同模块 `PaymentController.java` 第 211–214 行 | 同样 `getBytes(UTF_8)` | 同上 |
| 美团外卖回调 | `MeituanController.acceptCallback`，第 50–62 行，再进模板 | 模板第 60 行把 `String` 编成 UTF-8 | 空正文只回成功，不入库。非空正文不重新序列化 JSON |
| 京东外卖回调 | `JdController.gateway`，第 40–51 行。`consumes` 是 `application/x-www-form-urlencoded` | 同一模板，UTF-8 字节 | 保存的是解码成 `String` 之后再编码的正文，不是未解码的表单套接字字节 |
| 淘宝闪购 / 饿了么回调 | `TaobaoController.acceptOrder`，第 35–40 行 | 同一模板 | 不在白名单的正文直接成功返回，不入库 |
| 京东订单查询补拉 | `JdOrderPickupService` 第 122–129 行 | `json.writeValueAsBytes(payload)` | 否。这是解析后再序列化的 JSON |
| 京东订单回执 | `JdOrderReceiptService.capture` 第 106–108 行 | 先存 `response.wire()`，再存 `JdOrderReceiptEvidence.pack(...)` | 两行都进 Storage。wire 与包装包不是同一份字节 |
| 京东售后包 | `JdAfsPackageService.store` 第 280–284 行 | 调用方传入的 `byte[]`，并限制长度 | 见第 2.4 节的代码上限，不是观测最大值 |
| 淘宝退款补拉 | `TaobaoRefundFoodPickupService` 第 88 行 | `StorageWriteCommand`，来源码 2 | 需要对照该方法的字节来源后才能说是不是原始响应。本轮没有把它写成订单详情原文 |

`ThirdpartyCallbackIngressTemplate.ingest` 在验签之后、解析之前写入 Storage（第 75–78 行）。解析失败时原文已经按这次 `rawBytes` 保存。模板不压缩、不 Base64、不把回执追加进这份字节。

Spring Boot 3.3.5 的 `StringHttpMessageConverter` 使用 `server.servlet.encoding`，该类默认字符集是 UTF-8（`org.springframework.boot.web.servlet.server.Encoding` 第 37 行）。trade-flow 父 POM 是 Spring Boot 3.3.5。仓库 YAML 没有另写 `server.servlet.encoding`。因此回调保存的是「按该字符集解码得到的 String」的 UTF-8 字节。请求字符集与此不一致时，库内字节不等于套接字字节。本轮没有读取运行中的 Ingress 配置来确认部署是否覆盖了这个默认值。

### 2.2 存储实现

| 步骤 | 位置 | 行为 |
| --- | --- | --- |
| 端口 | `StorageWriter.putIfAbsent`，由 `StorageWriteService` 第 28–33 行转发 | 不改字节 |
| 哈希 | `LocalStorageAdapter.sha256`，第 138–143 行 | 对 `content` 做 SHA-256 |
| 分片 | `Sha256ShardingAlgorithm.shardIndex`，第 38–45 行 | 32 字节按无符号大整数模 100。不是去重键本身，去重是唯一索引 |
| 元数据 | `LocalStorageAdapter.doInsert`，第 47–86 行 | `payload_length = content.length`。`content_storage_type` 先写 BLOB |
| 正文 | `StorageBlobMapper.saveOrRefreshContent`，第 10–14 行 | 列 `content`。重复键时覆盖 `content` |
| 相同哈希 | 第 70–75、90–98 行 | 同一 `source_system + payload_sha256` 复用 id。长度不一致则失败。不按业务订单号去重 |
| 读取 | `LocalStorageReaderAdapter.readResolvedContent`，第 210–225 行 | BLOB 返回 `content.clone()`。本地归档按偏移读取并校验 SHA-256。归档长度必须等于 `payload_length` |

热 BLOB 的读取路径本身不再算一次 SHA-256。字节一致依赖写入时哈希的就是这同一份数组，以及归档读取时的校验。京东售后读取在 `JdAfsPackageService.read` 第 272–278 行会再比对长度和摘要。这是该业务的读取校验，不是所有平台的读取路径。

初始化 DDL 在 `docs/sql/init/trade-flow-init.sql`：

- `trade_storage` 第 17–38 行。`payload_sha256 BINARY(32)`，唯一键 `uk_source_sha256 (source_system, payload_sha256)`。`source_system` 注释：1 富智云，2 淘宝闪购，3 美团外卖，4 京东秒送。
- `trade_storage_blob` 第 40–47 行。`content MEDIUMBLOB NOT NULL`。`id` 与元数据相等。
- 第 378–414 行创建 `trade_storage_00` 到 `_99`，以及对应的 `trade_storage_blob_00` 到 `_99`。这是脚本意图。本轮没有从数据库确认这 100 张表是否都存在、编号是否连续。

归档可以把正文移出 BLOB（`StorageArchiveService`）。统计若只扫 `trade_storage_blob.content`，会漏掉已经归档的行。`payload_length` 仍在元数据上，但它记录的是当时写入的 `byte[]` 长度，不证明该数组是 HTTP 原始字节。

SHA-256 同时用于分片、查找和同一来源下的内容幂等。它不是 V2 `raw_payload_ref`。

## 3. MySQL 访问记录

| 项 | 结果 |
| --- | --- |
| 目标 | 任务中给出的 `81.70.59.128:3306`，库名参数 `trade_flow`，账号 `flink_cdc` |
| 客户端 | 本机没有 `mysql` 命令。使用本机 Maven 仓库里的 Connector/J `9.7.0` |
| 尝试 | `sslMode=REQUIRED`、`PREFERRED`、`DISABLED` 各一次。JDBC 都在握手阶段失败：`CommunicationsException`，服务器没有返回完整握手包。随后对同一地址的 TCP 连接超时：`connectx to 81.70.59.128 port 3306 (tcp) failed: Operation timed out` |
| 实际 SQL | 没有。`SELECT`、`SHOW GRANTS`、`information_schema` 都没有执行 |
| 权限 | 未证实。不能把该账号写成只读 |
| Doris `101.42.134.44:9030` | 没有连接 |
| 凭据 | 不写入本报告 |

按任务边界，连接目标和只读权限都没有确认，数据库访问在此停止。下面的表清单来自初始化脚本，不是 `information_schema` 的结果。

## 4. 脚本中的物理表

| 项 | 脚本声明 | 本轮能证明 |
| --- | --- | --- |
| 库 | `trade_flow` | 不能证明服务器上的库、账号和脚本一致 |
| 元数据表 | `trade_storage_00` … `_99` | 未证实实际数量和编号连续性 |
| 正文表 | `trade_storage_blob_00` … `_99` | 同上 |
| 正文列 | `content MEDIUMBLOB NOT NULL` | 只证明脚本这样写。类型上限是值最多 16777215 字节。不是业务 C |
| 长度列 | `payload_length INT UNSIGNED` | 脚本有这一列。没有用它做出分布 |
| 行数、`DATA_LENGTH`、`INDEX_LENGTH`、`AVG_ROW_LENGTH` | 无 | 未查询。不能用 `AVG_ROW_LENGTH` 推断最大正文 |
| `trade_analytics` | 初始化脚本里有引用 `storage_id` 的分析表 | 那些表保存的是分析事实，不是本调查要测的原文字节。没有查询 |

四个平台按 `source_system` 分，不是按分表分。同一张分表可以混合多个平台。漏掉任何一张 `_NN` 都会让分布不完整。归档行不在 BLOB 表里。

## 5. 文件样本复核

本轮用 `wc -c` 重测三份跟踪文件，没有把正文写入本报告，也没有重算 SHA-256。先前哈希前缀仍以 [证据验证](SC-1-最大报文字节数证据验证.md) 第 2.1 节为准。

| 对象 | 本轮 `wc -c` | 能否作为真实观测最大值 |
| --- | --- | --- |
| `docs/runtime_example_data/order_detail_query/meituan.json` | 6389 | 否。一份文件。没有线上传输记录 |
| `docs/runtime_example_data/refunds_query/taobao-refund.json` | 3036 | 否。退款查询，不是订单详情 |
| `trade-analytics/src/test/resources/fuiou/item-amount-source-projections.json` | 72155 | 否。金额投影文件，不是一条堂食推送 |
| 京东保存件与回执 9633 | 本轮没有打开该文件 | 否。证据验证已记录 7406 与 9633、两个哈希前缀不一致。不能当成同一份传输原文 |
| DEV_ONLY 104 与 22 字节 | 本轮不重测 | 否 |

没有各平台的样本数量、最小值、P50、P90、P95、P99，也没有 NULL 或空正文计数。这些都需要数据库统计。本轮没有做。

## 6. 技术容量

| 层级 | 本轮结论 | 依据 | 不是 |
| --- | --- | --- | --- |
| `BLOB` / `MEDIUMBLOB` / `LONGBLOB` 类型上限 | 值最多 65535、16777215、4294967295 字节 | 证据验证第 5 节所引 MySQL 8.0 手册。本轮没有改这组手册事实 | 业务 C，也不是这台服务器的实测 |
| 服务器版本 | 未证实 | 握手失败。任务说明写 8.0.45。ADR-0005 的目标是 8.0.46。两边都不是本轮的查询结果 | 已测量的 `max_allowed_packet` |
| `max_allowed_packet` | 未读取 | 没有会话 | 手册默认 64MiB |
| Connector/J | 本机仓库有 `mysql-connector-j-9.7.0.jar`。V2 BOM `spring-boot-dependencies` 3.5.16 写 `<mysql.version>9.7.0</mysql.version>`。`app-worker` 只声明构件 | 源码 `ClientPreparedStatement.setBytes` 第 1637–1641 行把数组交给 `QueryBindings`。`NativeQueryBindings.setBytes` 第 315–322 行 `binding.setBinding(x, MysqlType.BINARY, ...)`。`ResultSetImpl.getBytes` 第 754–757 行返回 `thisRow.getBytes` | 没有证明发送或取行时是否再复制一份。没有连上服务器，驱动会话值未测 |
| Worker 堆 | V2 `app-worker` 没有 `-Xmx` 或 `MaxRAMPercentage` | 检索 `app-worker` 的 yml 与 Java | 未证实的运行堆 |
| 旧系统代码上限 | 京东回执响应 `MAX_RESPONSE_BYTES = 2097152`，包装 `MAX_PACKAGE_BYTES = 4194304`（`JdOrderReceiptEvidence.java` 第 28–29 行）。美团补拉信封超过 `2 * 1024 * 1024` 即拒绝（`MeituanOrderPickupTaskService.java` 第 364–366 行） | 这些是部分路径的拒绝阈值 | 不是库里已经出现的最大值，也不是 V2 的 C |

保存、读回和逐字节比较至少会同时碰到：调用方持有的数组、绑定参数里的同一引用或后续副本、读回的 `getBytes` 数组、比较时的第二份。具体副本数未在 9.7.0 的发送路径上逐行证完，不能写成一个内存公式。

## 7. A、B、C

现行矩阵以 [SC-1 V2 样本核验与容量证据矩阵](../investigation/sc-1/SC-1-V2样本核验与容量证据矩阵.md) 为准。下面是本文件原先写法之后的更新摘要，不决定 C。

### A. 历史实际报文大小

旧系统 `trade_flow` 在 `trade_storage_00` 到 `trade_storage_99` 上的 `MAX(payload_length)` 已由 [历史最大报文字节数统计证据](../investigation/sc-1/SC-1历史最大报文字节数统计证据.md) 记录：富智云 176940（1 行，归档文件缺失）、淘宝闪购 22687（1 行，归档已核）、美团 77224（1 行，热 BLOB 已核）、京东 257398（8 行并列，归档已核）。这是旧系统观察事实，不是 V2 的 C，也不是堂食最大值。

本仓库与 trade-flow 当前都没有 `investigation/round-01/payload-samples/`。四笔 V2 真实样本的文件字节数和 SHA-256 本轮无法核验。不能用历史最大值代替样本大小。先前证据验证里的 6389、7406、3036、72155 等文件样本仍不是这组 V2 订单样本。

### B. 技术可支持上限

不能给出一个数。缺 V2 / 开发库的 `max_allowed_packet`、Connector/J 会话行为、Worker 实际堆，以及保存加读回比较的内存峰值。类型上限和旧系统里 2MiB、4MiB 的局部拒绝阈值都不能填进 B。历史统计时连上的 MySQL 版本是 8.0.45，ADR-0005 目标是 8.0.46，二者都不能代替未测的包大小。

### C. V2 业务最大值

当前不能负责任地确定 C。不编造建议字节数。2026-11-30 已经决定：C 有数之后再选能容纳它的最小二进制类型；在此之前不批准 `LONGBLOB`。本调查不改变该决定，也不把历史最大值自动写成 C。

若以后突破已批准的 C，仍要单独做容量升级，不能截断或拆分。这一点已经是 SC-1 的超限决定，不是本轮新决定。

### 列类型

不推荐现在选定 `MEDIUMBLOB` 或 `LONGBLOB`。trade-flow 脚本使用 `MEDIUMBLOB`，只说明旧系统的声明，不是 V2 已经批准的类型。

## 8. 仍缺的证据与下一步

最少还要：

1. 先指定唯一的开发 MySQL 主机、端口、库名，以及一个非 root 的只读账号。第 9 节说明当前仓库不能同时满足这几项。指定之后再执行只读身份查询：`CURRENT_USER()`、`SHOW GRANTS`、`@@version`、`@@global.max_allowed_packet` 与会话值。权限不是只读就停止。
2. 只查 `information_schema.TABLES` 中 `trade_storage` 与 `trade_storage_blob` 的实际表名、`TABLE_ROWS`、`DATA_LENGTH`、`INDEX_LENGTH`、`AVG_ROW_LENGTH`。用行数估算决定能不能做下一步。`AVG_ROW_LENGTH` 不拿来当最大正文。
3. 得到批准后，按分表汇总元数据上的 `payload_length`，分组至少包括 `source_system`、`content_type`、`content_storage_type`。先不要 `OCTET_LENGTH(content)`，也不要导出正文。空、NULL 和长度不一致要分开计数。
4. 抽查时只比对 `payload_length` 与 `OCTET_LENGTH(content)` 是否相等，不取出正文。范围、分表号和超时要事先写明。
5. 四个平台各需要能对上传输或保存口径的完整订单原文。POS 推送、京东与回执一致的原文、美团带传输对照的订单详情、淘宝闪购订单详情，现在都没有。

在第 1 步完成之前，不查询正文，也不确定 C。

## 9. 2026-11-30 开发目标核实

本轮没有发起数据库连接，没有扫描其他地址，也没有改用上一轮的公网地址。上一轮的 `81.70.59.128:3306` 不在下面的开发配置里，本轮不连接。

| 来源 | 地址与库 | 账号 | 能证明什么 | 不能证明什么 |
| --- | --- | --- | --- | --- |
| V2 `application-company.yml` | `192.168.1.50:3306`，库 `mtx_rdp_dev_only` | 环境变量占位，文件里没有账号值 | 公司开发配置声明了这个 DEV_ONLY 库 | 不是 `trade_flow`，也没有 Storage 分表声明。Nacos 是否覆盖它，未查 |
| V2 `application-local.yml` | `127.0.0.1:3306`，库 `mtx_rdp_dev_only` | 同上，环境变量占位 | 本机开发配置声明了另一个 DEV_ONLY 库 | 同上。本机 3306 上实际有没有这个库，未查 |
| V2 `application.yml` | Nacos 地址是空的环境变量占位 | 不记录 | 未设置时不会指向一个具体配置中心 | 没有读取运行中的 Nacos |
| trade-flow `nacos-local/trade-ingress-infra-dev.yaml` | `192.168.1.161:3306/trade_flow` | 文件中的用户名是 `root` | 这份已入库的本地配置声明了该库 | 不是只读账号。本轮禁止用 root 连接 |
| trade-flow `nacos-test/trade-ingress-infra-test.yaml` | 同一主机、端口和库 `trade_flow` | 同样是 `root` | 测试配置与本地配置指向同一台 MySQL | 不能把这台机器单独叫成当前开发环境。文件头注释仍写「本地 dev」 |
| trade-flow `nacos-local` 与 `nacos-test` 的 analytics、query YAML | 同样是 `192.168.1.161:3306` 的 `trade_flow` 或 `trade_analytics` | 本轮不抄录口令 | 仓库里的本地和测试数据源声明一致 | 没有核对 Nacos 上正在发布的内容 |
| trade-flow 生产 YAML | Ingress 与 Analytics 写 `127.0.0.1:3306`。Query 写 `172.21.0.7:3306`。Flink CDC 属性写 `172.21.0.7` 与 `172.21.0.9` | 不记录 | 这些是生产配置声明 | 本轮不连接。它们也不是已证明的开发地址 |

因此没有一个同时满足这些条件的目标：配置明确属于开发、不是测试或生产、库是 `trade_flow`、账号是已授权的非 root 只读账号、并且能证明它就是当前正在运行的开发 MySQL。

本轮没有执行第 4 节到第 7 节的查询。`max_allowed_packet`、实际分表、`TABLE_ROWS` 和 `payload_length` 分布仍然未证实。A、B、C 的结论与第 7 节相同：不能确定 C，也不选择 `MEDIUMBLOB` 或 `LONGBLOB`。

下一步只需要负责人给出一项：开发 MySQL 的主机、端口、库名，以及非 root 只读账号的使用授权。不要把 root 或生产地址填进来。授权写明之后，再从只读身份查询开始。
