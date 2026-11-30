# SC-1 原始报文最大字节数 C 专项调查报告

- 状态：只读调查。不批准 C，不选择列类型，不授权实施。
- 执行 Agent：`571a6023-144a-44e6-bc93-d4210265009a`
- 调查日期：2026-11-30
- 旧系统 trade-flow 不是 V2 的目标设计。

本报告把三件事分开：

| 代号 | 问题 | 本报告结论 |
| --- | --- | --- |
| A | 已经有可信证据的线上持久化报文最大字节数 | **257398**。京东，8 条并列。证据等级 E2 |
| B | 当前 V2 技术链路实际能够支持的最大字节数 | **未验证，不能给出一个数** |
| C | V2 业务上允许的最大原始报文字节数 | **当前证据不足，不能负责任地确定 C** |

A 不是 HTTP 套接字上的原始字节，也不是堂食单独的最大值，更不是 C。

## 1. 范围和排除项

纳入：

- 已提交的 `trade_storage_00` 到 `trade_storage_99` 统计。不重跑全表扫描。
- trade-flow 提交 `f261de83c8ef8e1f0d52a32b87aff328761137d2` 上，四个平台从 HTTP 入口到 `StorageWriteCommand` 的代码。
- 样本目录的磁盘复查。
- V2 仓库里已经写明的 Connector/J、本地 MySQL 和启动脚本事实。本任务禁止构建，没有重跑 `mvn dependency:tree`。

排除：

- 生产全表扫描、全量 `OCTET_LENGTH`、正文导出、大范围排序、临时表、写入。
- 把 `mtx_message_outbox.payload` 算进 A。该列是待发消息编码，见 [容量重新统计报告](SC-1历史原始报文容量重新统计报告.md) 第 12 节。
- Doris 事实表字段长度。那里没有完整原始正文。
- DEV_ONLY 的 `LONGBLOB` 测试表。

## 2. Git 基线

| 仓库 | 本调查开始时 | 说明 |
| --- | --- | --- |
| `mtx-data-platform` | `380b3ac61d3e80f58e2bfc32c2869dc29f2ba748`，`main`，工作区干净 | 报告写在这个仓库 |
| `trade-flow` | `f261de83c8ef8e1f0d52a32b87aff328761137d2`，`main`，比远端落后 23 个提交 | 下面的行号都属于这一提交。没有拉取，没有改代码 |

本调查没有连接生产 MySQL。上一轮容量扫描连接的是负责人已授权的 `81.70.59.128:3306`，版本 `8.0.45`，用户 `flink_cdc`。那次结果已经提交在历史统计报告里。本任务禁止再做高成本扫描，所以没有新的生产 SQL。

## 3. 四个平台的接入和存储

共同存储点是 `LocalStorageAdapter.doInsert`（`trade-storage-local/.../LocalStorageAdapter.java` 第 47–83 行）。它把 `StorageWriteCommand.content()` 的 `content.length` 写入 `payload_length`，并把同一个 `byte[]` 写入 `trade_storage_blob.content`。因此 `payload_length` 是当时交给 Storage 的字节数组长度，不是字符数。

Spring 的 `@RequestBody String` 会先按字符集把 HTTP 正文解成 Java 字符串，随后代码再 `getBytes(UTF_8)`。这条链路保存的是解码后再按 UTF-8 编码的字节，不是套接字上未经处理的原始字节。所以下面四条链路最高只能支撑 E2，不能标成 E1。

### 3.1 POS 堂食（富智云的一部分）

| 步骤 | 位置 | 发生了什么 |
| --- | --- | --- |
| 入口 | `OrderController.storePush`，`/order/store-push`，第 80–81 行 | `@RequestBody String payload` |
| 验签 | 同方法第 100–102 行 | 解析并校验签名。失败则不写 Storage |
| 转字节 | `writeStorage`，第 214–220 行 | `payload.getBytes(StandardCharsets.UTF_8)`，来源系统 `SourceSystem.FUIOU`（1），内容类型订单 |
| 落库 | `LocalStorageAdapter.doInsert` | 同上 |

堂食没有单独的 `source_system`。小程序堂食、收银机和旧外卖聚合都在富智云编号 1 里，`orderType` 在正文中。本调查不读正文，不能把 176940 拆成堂食最大值。

### 3.2 京东外卖

回调：

| 步骤 | 位置 | 发生了什么 |
| --- | --- | --- |
| 入口 | `JdController.gateway`，`POST /jd/djsw/{messageType}`，第 40–51 行 | 要求 `application/x-www-form-urlencoded`，正文是 `@RequestBody String` |
| 转字节 | `ThirdpartyCallbackIngressTemplate.ingest`，第 60 行 | `rawBody.getBytes(UTF_8)`。空正文变成 0 字节数组，随后 `requirePayload` 会拦住空正文 |
| 落库 | 同方法第 76–78 行 | `StorageWriteCommand`，来源 `adapter.sourceSystem()`。京东适配器对应编号 4 |
| 核对 | 同方法第 80–82 行 | 京东要求 Storage 返回的 SHA-256 与这次原始字节的摘要一致，否则抛异常 |

主动查询不是同一份字节。`JdOrderPickupService` 第 122–129 行先 `json.writeValueAsBytes(payload)`，再写入 Storage。这是 Jackson 重新序列化，不是回调表单，也不是 `JdOrderApiClient` 第 302–303 行捕获的 HTTP 响应字符串。京东 257398 的 8 行只证明持久化字节数，没有读正文，不能判断它们是回调还是查询重序列化结果。

### 3.3 美团外卖

| 步骤 | 位置 | 发生了什么 |
| --- | --- | --- |
| 入口 | `MeituanController.acceptCallback`，`POST /mt/{eventType}`，第 50–62 行 | 空 POST 只返回成功，不进 Storage |
| 转字节和落库 | `ThirdpartyCallbackIngressTemplate.ingest` 第 60、76–78 行 | 与京东回调相同，来源编号 3 |
| 订单详情查询 | `MeituanOrderPickupService` 第 152–159 行 | 保存的是 `acceptance.envelope()` 的 UTF-8 字节，不是回调表单 |

### 3.4 淘宝闪购 / 饿了么

| 步骤 | 位置 | 发生了什么 |
| --- | --- | --- |
| 入口 | `TaobaoController.acceptOrder`，`POST /tb/acceptOrder`，第 35–40 行 | 事件类型不在白名单时直接成功，不进 Storage |
| 回调落库 | `ThirdpartyCallbackIngressTemplate.ingest` | 来源编号 2，UTF-8 字节 |
| 订单详情 | `TaobaoOrderPickupService` 第 83–88 行 | `objectMapper.writeValueAsBytes(order)`。这是 SDK 对象的重新序列化 |
| 退款商品 | `TaobaoRefundFoodPickupService` 第 80–89 行 | `writeValueAsBytes(new QueryPayload(...))`。这是查询包装，不能代替订单详情原文 |

## 4. MySQL 物理表

依据已提交的只读调查和 `docs/sql/init/trade-flow-init.sql`，不是本调查新跑的 SQL。

| 对象 | 事实 |
| --- | --- |
| 元数据 | `trade_flow.trade_storage_00` 到 `trade_storage_99`，100 张，字段类型一致 |
| 长度字段 | `payload_length INT UNSIGNED NOT NULL`，注释是原始请求体字节长度 |
| 热正文 | `trade_storage_blob_00` 到 `_99` 的 `content MEDIUMBLOB NOT NULL` |
| 归档 | `content_storage_type=2` 时热 BLOB 可以不在，长度仍留在元数据和归档切片 |
| 模板和租约 | `trade_storage`、`trade_storage_blob`、`trade_storage_archive_control` 不参加最大值 |
| 统计范围 | 五组 `source_system` 合计 **92661519** 行。这只是这 100 张分表，不是整个 MySQL 实例 |

`MEDIUMBLOB` 的类型上限是 16777215 字节。已观测的 257398 小于这个上限，也大于 `BLOB` 的 65535。类型上限是手册事实，不是已测的系统上限。

## 5. 历史统计

来源是 [SC-1历史原始报文容量重新统计报告](SC-1历史原始报文容量重新统计报告.md)。扫描时间 2026-11-30 15:30–15:47（UTC+8），100 张分表全部返回，用时 499.6 秒。SQL 是按 `source_system` 做 `COUNT`、`MIN`、`MAX`、`SUM` 和长度阈值计数，字段是 `payload_length`，没有读 `content`。

| source_system | 含义 | 记录数 | 最大 `payload_length` | 达到最大值的行数 | 正文是否再量过 |
| --- | --- | --- | --- | --- | --- |
| 0 | 未知，内容类型是历史主数据快照 | 2 | 223683 | 2 行分别是 223683 和 223301 | 归档文件不在，介质未测到 |
| 1 | 富智云，含堂食但未拆开 | 35368490 | 176940 | 1 | 归档文件不在，介质未测到 |
| 2 | 淘宝闪购 | 17248024 | 22687 | 1 | 归档切片读到 22687 |
| 3 | 美团 | 31038667 | 77224 | 1 | 热 BLOB `OCTET_LENGTH(content)=77224` |
| 4 | 京东 | 9006336 | 257398 | 8 | 8 个归档切片都读到 257398 |

这 100 张表里最大的是京东 257398。来源 0 的 223683 更短，而且不是四个平台的订单报文。

没有 E1。没有任何一行被证明等于套接字上的原始 HTTP 字节。京东、美团、淘宝闪购的最大值有持久化字节复核，等级是 E2。富智云 176940 只有 `payload_length` 和 `content_length` 元数据，归档文件缺失，不能把介质字节数写成已测到。

## 6. 样本

检查路径 `trade-flow/investigation/round-01/payload-samples/`。`investigation/` 目录不存在。四个来源的文件数都是 0，SHA-256 计算数是 0。

| 平台 | 文件数 | 字节数 | SHA-256 | 等级 | 限制 |
| --- | --- | --- | --- | --- | --- |
| POS 堂食 | 0 | 未测 | 未测 | 不能定级 | 没有文件。金额投影或会话记录不能代替原始推送 |
| 京东 | 0 | 未测 | 未测 | 不能定级 | 没有文件。不能把回执长度和保存件长度当成同一报文 |
| 美团 | 0 | 未测 | 未测 | 不能定级 | 没有文件，不能证明线上传输长度 |
| 淘宝闪购 / 饿了么 | 0 | 未测 | 未测 | 不能定级 | 没有文件。退款查询响应也不能代替订单详情 |

E3、E4 都没有可打开的文件。DEV_ONLY 数据不作为 A。

## 7. 技术容量

| 项 | 观察到的事实 | 等级 | 能不能当成 B |
| --- | --- | --- | --- |
| MySQL `BLOB` / `MEDIUMBLOB` / `LONGBLOB` 类型上限 | 65535 / 16777215 / 4294967295 字节。MySQL 8.0 参考手册 “The BLOB and TEXT Types” | E5 | 不能。这是列类型上限，不是整条 V2 链路的实测上限 |
| 旧系统热正文列 | `MEDIUMBLOB` | 代码和初始化脚本 | 只说明旧系统列能装下已观测的 257398 |
| 旧系统调查库 `max_allowed_packet` | `8.0.45` 上读到 67108864 | 已提交的只读查询 | 不能。那不是 V2 库，也没有做大包写入 |
| V2 LOCAL 开发库 | 已有调查记录 `VERSION()` 为 `8.0.46`，库 `mtx_rdp_dev_only`，`max_allowed_packet` 为 67108864，`SHOW TABLES` 为 0 | 见 [技术容量验证方案](SC-1-V2原始报文技术容量验证方案.md)。本任务没有重连 | 不能。空库上的包变量不是保存和读回测试 |
| Connector/J | `app-worker/pom.xml` 声明 `com.mysql:mysql-connector-j`，没有写版本。已有文档记录依赖树解析为 9.7.0 | 本任务禁止构建，没有重跑依赖树 | 不能。没有大 BLOB 的 `setBytes` / 读回测试 |
| Worker 堆 | `scripts/start-local.sh`、`scripts/start-company.sh` 没有 `-Xmx` | 脚本事实 | 不能。没有保存、读回、哈希和逐字节比较的内存测量 |
| V2 正式原文写入 | 仓库没有已实现的 `raw_payload_ref` 加正文字节的端到端 MySQL 写入 | 技术容量验证方案第 2 节 | 正式链路是 NOT_IMPLEMENTED |

有效报文还要同时小于列类型上限和 `max_allowed_packet`，并且 JVM 要装得下写入、读回和比较时的多份副本。这三层没有一起测过。

## 8. A

**257398 字节。**

依据：100 张 `trade_storage` 分表的 `payload_length` 最大值，京东 8 行并列，归档切片实际读到的字节数与元数据一致。接收时间都在 2026-11-08。主键和分表见容量重新统计报告第 7 节。

不能外推成：

- 所有 HTTP 入口的套接字原始字节最大值。
- 堂食最大值。富智云记录值是 176940，且介质文件缺失，堂食未拆开。
- 来源 0 那两行快照。它们更短，也不属于四个平台订单。
- V2 应该保存的业务上限。

## 9. B

未验证。不能写“系统最多支持 N 字节”。

已有材料只说明：旧系统 `MEDIUMBLOB` 和 64MiB 量级的 `max_allowed_packet` 都大于已观测的 257398；V2 正式写入和读回还没有做。测试方案已经写在技术容量验证方案里，本调查不执行该方案。

## 10. C

当前证据不足，不能负责任地确定 C。

257398 是旧系统持久化观测值。它没有覆盖未落库的入口，也没有经过 V2 链路的容量测试。业务上是否要留更大余量、是否拒绝超限，需要负责人决定。本调查不给建议数字。

## 11. MEDIUMBLOB 和 LONGBLOB

| 类型 | 和现有证据的关系 |
| --- | --- |
| `BLOB`（最多 65535） | 装不下已观测的京东 257398，也装不下富智云 176940 和美团 77224。不能作为能覆盖 A 的列 |
| `MEDIUMBLOB`（最多 16777215） | 装得下目前观察到的全部 `payload_length`。旧系统热正文已经是这个类型。这不表示 V2 已经选定它 |
| `LONGBLOB`（最多 4294967295） | 类型上限大于已观测值和手册默认的 64MiB 包大小。DEV_ONLY 用过它，那不是正式模型。C 未确定前不批准 |

先有 C，再选能够放下 C 的最小二进制类型。现在不能选。

## 12. 查询记录

本调查新执行的数据库语句：无。

未执行及原因：

| 查询 | 原因 |
| --- | --- |
| 再扫 100 张分表的 `MAX` / `COUNT` | 已在 2026-11-30 15:30–15:47 完成并提交。本任务禁止重复高成本扫描 |
| 全量 `OCTET_LENGTH(content)` | 会读取全部热正文。未批准 |
| `ORDER BY payload_length` 的新排序 | 上一轮已经用 `payload_length >= 170000` 取出前 20。本调查不重复 |
| `SHOW CREATE TABLE mtx_message_outbox` | 不改变 A/C。上一轮登录已是 `1045`，本调查不重试凭据 |
| V2 LOCAL / COMPANY 的再次只读 | 技术容量验证方案已记录 LOCAL 结果和 COMPANY 认证失败。本任务不改连接、不重试 |

## 13. 未解决

1. 没有 E1。UTF-8 重编码和 Jackson 重序列化使保存件可以不同于线上传输字节。
2. 堂食最大值未拆出。
3. 富智云 176940 和来源 0 两条快照的归档文件不在，介质字节数未测到。
4. 样本目录缺失，没有 SHA-256。
5. 京东 8 条 257398 是回调表单还是查询重序列化，未读正文，未知。
6. 第 20 名 226776 是否还有未展开的并列，未再计数。
7. P50 到 P99 未计算。
8. B 的写入、读回、哈希和堆峰值未测。
9. C 待负责人决定。

## 14. 决策建议

采用 A = 257398（E2，京东持久化保存件，8 条并列）作为当前可信的历史观测最大值。不要把这个数写成 B 或 C。

B 保持未验证。C 保持待决。列类型保持未选。下一步若要测量 B，按已有技术容量验证方案授权写入和读回；若要决定 C，由负责人在 A 之外给出业务余量。这两件事都不是本调查能代替的。
