# SC-1 历史原始报文容量重新统计报告

- 状态：只读证据。不决定 C，不选择列类型，不授权实施。
- 执行 Agent：`571a6023-144a-44e6-bc93-d4210265009a`
- 执行时间：容量扫描是 2026-11-30 15:30–15:47（UTC+8）。同日稍后的 Outbox 定向核验见第 12 节，没有重扫这 100 张分表。
- 原工程：`/Users/waynegao/Workspace/projects/pbzProjects/trade-flow`，当时 HEAD `f261de83`。本轮没有改它的代码、配置或样本。
- 目标工程：`/Users/waynegao/Workspace/projects/learn/mtx-data-platform`
- 旧系统 trade-flow 的表不是 V2 的目标结构。

本轮重新连上了授权的 MySQL 和 Doris，并重新读取了磁盘。下面的数字都来自这次查询或这次读文件。上一份 [SC-1历史最大报文字节数统计证据](SC-1历史最大报文字节数统计证据.md) 只作为对照，不拿来填本轮没查到的格子。

## 1. 结论

100 张 `trade_storage_00` 到 `trade_storage_99` 的 `payload_length` 已全部扫完。四个渠道的历史最大值与上一轮相同，而且各自的并列行数也相同。

| 渠道 | source_system | 本轮最大字节数 | 达到最大值的行数 | 正文介质 |
| --- | --- | --- | --- | --- |
| 富智云 | 1 | 176940 | 1 | 归档文件不在，介质字节数未测到 |
| 淘宝闪购 / 饿了么 | 2 | 22687 | 1 | 归档切片读到 22687 |
| 美团外卖 | 3 | 77224 | 1 | 热 BLOB `OCTET_LENGTH(content)=77224` |
| 京东秒送 | 4 | 257398 | 8 | 8 个归档切片都读到 257398 |

另外有来源编号 `0`（代码里的“未知”）2 行，最长 223683。内容类型是历史主数据快照，不是堂食、京东、美团或淘宝闪购。在这 100 张分表里，字节数最大的仍然是京东那 8 行。这个范围不是整个 MySQL 实例。

`investigation/round-01/payload-samples/` 在磁盘上不存在。四个来源的文件数都是 0，SHA-256 没有可计算的文件。

Doris `trade_warehouse` 没有保存完整原始正文的列。它的结果不和 MySQL 相加。

P50、P90、P95、P99 本轮没有计算。精确分位数要给约 9266 万个长度排序，库里也没有现成直方图。

## 2. 连接

只执行了 `SELECT`、`INFORMATION_SCHEMA`、`EXPLAIN` 和 `SHOW`。没有 DDL、DML，没有锁表，没有改服务器。

| 项 | 本轮实际看到的值 |
| --- | --- |
| MySQL | `81.70.59.128:3306`，经 SSH 转到本机 `127.0.0.1:13306`。`VERSION()` 为 `8.0.45`。`CURRENT_USER()` 为 `flink_cdc@%`。当前库 `trade_flow`。主机名 `VM-0-7-ubuntu` |
| MySQL 库 | 能看到 `trade_flow`、`trade_analytics`，也能看到 `oms`。本轮没有查询 `oms` |
| Doris | `101.42.134.44:9030`，经 SSH 转到本机 `127.0.0.1:19030`。协议版本 `5.7.99`。`version_comment` 为 `doris version doris-4.0.7-rc02-35854e7e92a`。用户 `doris_read_only`。当前库 `trade_warehouse` |

凭据没有写入本仓库。`@@max_allowed_packet` 在这台 MySQL 上读到 67108864。这只是服务器变量，不是写入、读回或压测，不能当成技术容量上限。

## 3. 文件样本

检查路径：

```text
/Users/waynegao/Workspace/projects/pbzProjects/trade-flow/investigation/round-01/payload-samples/
```

`investigation/` 这一层目录当前就不存在。`jd`、`meituan`、`eleme`、`dinein` 因此都不存在。在 trade-flow 和 mtx-data-platform 两棵工程树里按目录名查找，没有 `payload-samples`。

| 来源 | 文件数 | 最小字节数 | 最大字节数 | SHA-256 已计算数 | 异常数 |
| --- | --- | --- | --- | --- | --- |
| dinein | 0 | 无文件 | 无文件 | 0 | 目录不存在 |
| jd | 0 | 无文件 | 无文件 | 0 | 目录不存在 |
| meituan | 0 | 无文件 | 无文件 | 0 | 目录不存在 |
| eleme | 0 | 无文件 | 无文件 | 0 | 目录不存在 |

逐文件明细：没有文件，所以没有文件名、字节数、SHA-256 或文件状态。空文件、截断、扩展名不符、同名不同内容、不同名相同 SHA-256，都无法从磁盘验证。会话里曾经出现过的文件名不记入本轮文件结果。

## 4. 原始正文存在哪里

代码 `SourceSystem` 的编号是：`0` 未知，`1` 富智云，`2` 淘宝闪购，`3` 美团外卖，`4` 京东秒送。初始化脚本对 `trade_storage.source_system` 的注释与此一致。

堂食没有单独编号。富智云报文里的 `orderType` 才区分小程序堂食、旧外卖聚合和收银机。那个值在正文里。本轮不读正文，所以不能把富智云再拆成堂食。堂食在库内统计中标为不能可靠区分，不并进富智云最大值，也不另造一个堂食最大值。

分片规则仍是代码和 DDL：完整 SHA-256 按无符号整数模 100，对应 `trade_storage_00` 到 `trade_storage_99`，热正文对应 `trade_storage_blob_00` 到 `trade_storage_blob_99`。

本轮 `information_schema` 结果：

- 元数据分表 100 张，没有缺号。13 个字段的类型在 100 张表上一致。`payload_length` 是 `int unsigned NOT NULL`。
- 热正文分表 100 张。`content` 是 `mediumblob NOT NULL`。
- 另外三张不是分表：`trade_storage`、`trade_storage_blob`、`trade_storage_archive_control`。前两张是模板，`table_rows` 估算为 0。租约表没有报文字段。
- 写入代码 `LocalStorageAdapter.doInsert` 把 `payload_length` 设为 Java `byte[]` 的 `content.length`，再把同一段字节写入 BLOB。所以这个字段记的是字节数，不是字符数。归档后热 BLOB 可以删掉，长度仍留在元数据的 `payload_length` 和 `content_length`。

因此全量统计使用 `payload_length`。没有对全部热 BLOB 执行 `OCTET_LENGTH(content)`，因为那会把正文从磁盘读出来。只对已经定位的美团最大行做了一次 `OCTET_LENGTH(content)`。

没有纳入原始报文统计、也没有读取正文的对象：

| 对象 | 本轮看到的事实 | 为什么没有把它的长度算进来 |
| --- | --- | --- |
| `trade_analytics` 里的 `payload_sha256`、`payload_json` | 哈希列，或死信表上的 JSON | 不是原始正文。JSON 长度没有查询 |
| `mtx_message_outbox.payload` | 上一轮只看到 `trade_flow` 里该列类型是 `longblob`，`table_rows` 估算约 39.8 万，`data_length` 估算约 2.7 GiB。这两个数都是估算。定向核验见第 12 节 | 不纳入 A。脚本里的 `payload` 是待发消息编码，不是入站原始报文。没有长度字段，不能把 `data_length` 当成正文字节总和 |
| Doris 各事实表的 `src_*_payload_sha256` | `char` 或 `varchar` | 只是哈希引用 |
| Doris `platform_raw`、`member_platform_raw` | `varchar(128)` | 字段上限 128 字符，不是完整报文。没有读取字段值 |

## 5. MySQL 统计口径

数据库 `trade_flow`。表范围 `trade_storage_00` 到 `trade_storage_99`，100 张全部返回，没有超时。字段 `payload_length`。时间范围不是事先划定的，而是每组记录自己的最小和最大 `received_time`。扫描用 2 个只读连接，单条 `MAX_EXECUTION_TIME` 为 180 秒。开始前 `Threads_running` 为 7。全部完成用了 499.6 秒。

`EXPLAIN` 显示单张分表走 `uk_source_sha256` 索引扫描，`trade_storage_00` 估算约 92.1 万行。没有 `payload_length` 直方图。

统计 SQL 的单张形式：

```sql
SELECT source_system,
       COUNT(*),
       SUM(payload_length = 0),
       MIN(payload_length),
       MAX(payload_length),
       SUM(payload_length),
       SUM(payload_length > 65536),
       SUM(payload_length > 131072),
       SUM(payload_length > 262144),
       SUM(payload_length > 524288),
       MIN(received_time),
       MAX(received_time),
       SUM(content_storage_type = 1),
       SUM(content_storage_type = 2),
       SUM(content_storage_type = 3)
FROM trade_storage_00
GROUP BY source_system;
```

`trade_storage_00` 逐张换成 `_01` 直到 `_99`。65536、131072、262144、524288 分别是 64 KiB、128 KiB、256 KiB、512 KiB。京东最大值 257398 小于 262144，所以“大于 256 KiB”的行数是 0，这不表示 257398 没有被统计到。

空正文按 `payload_length = 0` 计。该列是 `NOT NULL`。归档行的热 BLOB 可以不在，只要 `payload_length` 大于 0，就计为非空。平均长度是 `SUM(payload_length) / COUNT(*)`。

大于 170000 字节的行另做了一次同样范围的索引扫描，用来列出最大的前 20 条并核对并列。这一次用了 106.9 秒，100 张都返回，共 171 行。前 20 条都在这 171 行里面。

## 6. 各来源统计结果

`content_storage_type`：`1` 热 BLOB，`2` 本地归档，`3` OSS。本轮 OSS 行数是 0。

| source_system | 含义 | 记录数 | 长度 0 | 最小 | 最大 | 平均 | >64 KiB | >128 KiB | >256 KiB | >512 KiB | 最早接收 | 最晚接收 | 热 BLOB | 本地归档 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 0 | 未知 | 2 | 0 | 223301 | 223683 | 223492.00 | 2 | 2 | 0 | 0 | 2026-09-08 16:20:00.126 | 2026-09-11 11:00:00.048 | 0 | 2 |
| 1 | 富智云 | 35368490 | 0 | 652 | 176940 | 3748.94 | 30 | 2 | 0 | 0 | 2026-07-27 18:47:18.537 | 2026-11-30 15:43:17.903 | 4144715 | 31223775 |
| 2 | 淘宝闪购 | 17248024 | 0 | 311 | 22687 | 1444.60 | 0 | 0 | 0 | 0 | 2026-08-05 16:16:12.525 | 2026-11-30 15:43:35.365 | 2491006 | 14757018 |
| 3 | 美团外卖 | 31038667 | 0 | 159 | 77224 | 3602.19 | 3 | 0 | 0 | 0 | 2026-08-22 15:00:01.027 | 2026-11-30 15:43:25.400 | 5732887 | 25305780 |
| 4 | 京东秒送 | 9006336 | 0 | 191 | 257398 | 8520.02 | 77962 | 1337 | 0 | 0 | 2026-09-02 11:29:21.028 | 2026-11-30 15:43:39.128 | 2234362 | 6771974 |

92661519 是这 100 张元数据分表上五个 `source_system` 分组的记录数合计。它不是 MySQL 实例的总记录数，也不包含 `mtx_message_outbox`、事件表或 Doris。非空 92661519，空 0。热 BLOB 与本地归档相加等于各来源记录数。

堂食：不能从 `source_system` 分出来。文件样本也不存在。堂食单独的记录数、最大字节数都未验证。

P50、P90、P95、P99：未执行，不是近似值。

## 7. 最大记录

前 20 条都来自京东，`content_type=1`（订单）。数据库是 `trade_flow`。表名是对应分表。标识是 Storage 主键，授权复查时按分表加主键即可。

| 名次 | 来源 | 表 | 记录标识 | 接收时间 | 字节数 | 存储 |
| --- | --- | --- | --- | --- | --- | --- |
| 1–8 | 京东 | 见下 | 见下 | 见下 | 257398 | 本地归档 |
| 9 | 京东 | `trade_storage_09` | `370865207284862976` | 2026-10-20 17:25:55.759 | 242910 | 本地归档 |
| 10 | 京东 | `trade_storage_11` | `370862716841365504` | 2026-10-20 17:16:01.991 | 242910 | 本地归档 |
| 11 | 京东 | `trade_storage_32` | `370864700147372032` | 2026-10-20 17:23:54.848 | 242910 | 本地归档 |
| 12 | 京东 | `trade_storage_37` | `370862255983824896` | 2026-10-20 17:14:12.114 | 242910 | 本地归档 |
| 13 | 京东 | `trade_storage_58` | `370862256000602112` | 2026-10-20 17:14:12.118 | 242910 | 本地归档 |
| 14 | 京东 | `trade_storage_69` | `370866963595137024` | 2026-10-20 17:32:54.496 | 242910 | 本地归档 |
| 15 | 京东 | `trade_storage_74` | `370865238230437888` | 2026-10-20 17:26:03.137 | 242910 | 本地归档 |
| 16 | 京东 | `trade_storage_01` | `376906208017395712` | 2026-11-06 09:30:42.570 | 228817 | 本地归档 |
| 17 | 京东 | `trade_storage_30` | `376906193551241216` | 2026-11-06 09:30:39.121 | 228817 | 本地归档 |
| 18 | 京东 | `trade_storage_26` | `380914893915963392` | 2026-11-17 10:59:47.766 | 226776 | 热 BLOB |
| 19 | 京东 | `trade_storage_33` | `380891777722499072` | 2026-11-17 09:27:56.436 | 226776 | 热 BLOB |
| 20 | 京东 | `trade_storage_51` | `380903610491617280` | 2026-11-17 10:14:57.588 | 226776 | 热 BLOB |

257398 的 8 行并列，不是只留一条：

| 表 | 记录标识 | 接收时间 |
| --- | --- | --- |
| `trade_storage_24` | `377603273487822848` | 2026-11-08 07:40:35.929 |
| `trade_storage_27` | `377583448011059200` | 2026-11-08 06:21:49.167 |
| `trade_storage_28` | `377588276221194240` | 2026-11-08 06:41:00.302 |
| `trade_storage_44` | `377586881954852864` | 2026-11-08 06:35:27.883 |
| `trade_storage_46` | `377594063584768000` | 2026-11-08 07:04:00.117 |
| `trade_storage_53` | `377594095222403072` | 2026-11-08 07:04:07.660 |
| `trade_storage_59` | `377603324507336704` | 2026-11-08 07:40:48.093 |
| `trade_storage_92` | `377583456680685568` | 2026-11-08 06:21:51.234 |

第 18 到第 20 名长度同为 226776。171 行里是否还有更多 226776，本轮没有单独再数，所以不把“只有 3 条”写成结论。

其他来源的最大值不在这 20 条里，因为更短。主键点查结果：

| 来源 | 表 | 记录标识 | 接收时间 | payload_length | 存储 |
| --- | --- | --- | --- | --- | --- |
| 富智云 | `trade_storage_91` | `356943056936906752` | 2026-09-12 07:24:16.455 | 176940 | 本地归档，且大于等于 176940 的富智云行只有这 1 条 |
| 淘宝闪购 | `trade_storage_11` | `365644332780490752` | 2026-10-06 07:40:02.279 | 22687 | 本地归档。全来源 `MAX` 只有这一档，上一轮已是单行 |
| 美团 | `trade_storage_76` | `380877195964596224` | 2026-11-17 08:29:59.874 | 77224 | 热 BLOB |
| 未知 | `trade_storage_36` | `356634958435201024` | 2026-09-11 11:00:00.048 | 223683 | 本地归档，`content_type=3` |
| 未知 | `trade_storage_62` | `355628325802348544` | 2026-09-08 16:20:00.126 | 223301 | 本地归档，`content_type=3` |

`content_type=3` 在初始化脚本里是“历史主数据快照兼容值”。

正文长度抽查，没有输出正文：

| 记录 | 结果 |
| --- | --- |
| 美团 77224 | `OCTET_LENGTH(content)=77224`，与 `payload_length` 一致 |
| 淘宝闪购 22687 | 热 BLOB 未再读。归档文件存在，从偏移读到 22687 字节 |
| 京东 8 条 257398 | 8 个归档文件都存在，各自从记录偏移读到 257398 字节 |
| 富智云 176940 | 元数据 `content_length=176940`。归档目录 `2026/09/12` 存在但是空的，文件不在。介质字节数未测到 |
| 未知 223683、223301 | 元数据长度分别等于 `content_length`。两个归档目录存在但是空的，文件不在。介质字节数未测到 |

## 8. Doris

`trade_warehouse` 有 37 张表，都是维度表或 `dwd_*` 事实表。和报文有关的列是 `src_*_payload_sha256`，类型是 `char` 或 `varchar`，保存的是哈希。`platform_raw` 和 `member_platform_raw` 是 `varchar(128)`。

没有 `BLOB`、`MEDIUMBLOB` 或同等的原始正文字段。因此 Doris 没有按原始报文字节做 COUNT、最大长度或分位数。不能把事实表里的业务字段长度当成原始报文长度。也没有发现一份可按时间范围核对的原始正文落地副本。

## 9. 和上一份历史报告对照

| 上一份报告 | 本轮 | 结论 |
| --- | --- | --- |
| 京东 257398，8 条并列 | `MAX` 仍是 257398，大于等于 170000 的结果里这 8 条都在 | 再次确认 |
| 美团 77224 | `MAX` 仍是 77224，热 BLOB 字节数仍是 77224 | 再次确认 |
| 淘宝闪购 22687 | `MAX` 仍是 22687，归档切片仍是 22687 | 再次确认 |
| 富智云 176940，1 条 | `MAX` 仍是 176940，大于等于这个长度的富智云行仍是 1 条 | 再次确认。它仍不是堂食最大值 |
| 富智云归档文件缺失 | 目录仍是空的 | 维持未测到介质字节数 |
| 全库记录数未统计 | 已统计的是 100 张 `trade_storage` 分表的五组合计 92661519，不是整个 MySQL 实例 | 范围见第 6 节。Outbox 不计入这个数 |
| 未单列来源 0 | 2 行，最长 223683，内容类型是历史快照 | 新观察到的事实。不把它归进四个渠道 |
| 样本文件曾导出 | 目录现在不存在 | 不能用旧文件名或旧长度充当本轮磁盘证据 |

没有为了贴近旧数字而改口径。四个渠道最大值是同一套 `payload_length` 全分表 `MAX` 重新算出来的。

## 10. A / B / C

### A. 历史实际观测值

A 的完成边界是 `trade_flow.trade_storage_00` 到 `trade_storage_99` 的 `payload_length`，加上第 7 节实际读到的热 BLOB 和归档切片。92661519 只属于这个范围。文件样本没有观测值。Doris 没有原始正文观测值。富智云和来源 0 的归档介质字节数没有观测值。`mtx_message_outbox.payload` 不纳入 A，理由见第 12 节。

### B. 技术容量验证

未验证。本轮没有做写入、读回、逐字节比较，也没有测量 Connector/J 或 Worker 内存。MySQL 上读到的 `max_allowed_packet` 不是这项验证。

### C. V2 业务上限

未批准，本轮不决定。176940、22687、77224、257398 都不是 C。也不据此选择 `MEDIUMBLOB` 或 `LONGBLOB`。

## 11. 仍未解决

1. 样本目录缺失，四个来源都没有文件、字节数和 SHA-256。
2. 样本和数据库记录之间没有可复核的文件关联。
3. 堂食不能从现有来源编号拆出。
4. 富智云 176940、未知来源 223683 和 223301 的归档文件不在授权主机的归档根下。
5. P50、P90、P95、P99 未计算。
6. 本轮没有重新连上 MySQL，所以没有重读 `mtx_message_outbox` 的线上 DDL，也没有按 topic 统计行数。不需要为了 A 去读取 `payload`。
7. 第 20 名 226776 是否还有未列入表中的并列行，未再计数。
8. B 和 C 都未验证、未批准。`max_allowed_packet` 仍然只是当时读到的服务器变量，不是技术容量上限。

## 12. Outbox 定向核验

这一节是容量扫描之后的补充。没有重跑第 5 节的 100 张分表统计，没有 `SELECT payload`，没有读取 BLOB。

### 12.1 本轮数据库

尝试用只读账号连接上一轮同一个隧道 `127.0.0.1:13306`。MySQL 返回 `ERROR 1045 (28000): Access denied for user 'flink_cdc'@'localhost' (using password: YES)`。只试了一次，没有改服务器，没有继续重试。因此本轮没有执行 `SHOW CREATE TABLE`、`SHOW TABLE STATUS`、`EXPLAIN` 或任何行数查询。

上一轮已经查过、本轮没有重跑的元数据是：库 `trade_flow`，表 `mtx_message_outbox`，列 `payload` 的类型是 `longblob`，字段注释为空。`information_schema.tables.table_rows` 约 398390，`data_length` 约 2887204864 字节。这两个都是估算。`data_length` 是表占用的估算，包含索引和其他列，不能当成 `payload` 字节总和。上一轮没有查 `oms` 或其他库是否还有同名表，本轮也没有补查。

### 12.2 源码

trade-flow 仓库里搜不到 `mtx_message_outbox`。`trade-common/pom.xml` 依赖的是 `com.mtx.core:mtx-messaging:1.1.1`。本机 Maven 仓库只有这个版本的 `.lastUpdated`，没有 jar，所以没有反编译 1.1.1。

同名表的建表脚本和写入代码在 `sample_repository/ruoyi-common/mtx-messaging`，组件版本是 1.3.0。该仓库历史里，这张表随 messaging 1.2.0 出现。1.3.0 不能直接当成 trade-flow 所声明的 1.1.1 已加载的类。下面的判断只覆盖已经读到的 1.3.0 源码。

| 证据 | 路径 | 说明 |
| --- | --- | --- |
| 建表 | `sample_repository/ruoyi-common/mtx-messaging/src/main/resources/mtx-messaging/mysql/outbox.sql` | 注释写的是发布应用业务库里的 Outbox，和业务写入共用本地事务。`payload LONGBLOB NOT NULL`。主键是 `(expiry_partition, message_id)`。没有 `source_system`、`storage_id`、`payload_sha256` 或长度列。同文件还有 `mtx_message_delivery`，那张表没有 `payload` |
| 写入 | `KafkaOutbox.publish` | `INSERT INTO mtx_message_outbox` 写入调用方传入的 `byte[] payload`，同时写入 `topic`、`message_id`、`published_at`、`expires_at` |
| 编码 | `KafkaFallback.saveToOutbox` | 调用 `codec.encode(message)` 后再交给 `publish`。失败信息是“Outbox 消息无法编码” |
| 编码规则 | `MessageCodec.encode` | `byte[]` 原样返回，`String` 按 UTF-8 取字节，其他对象用 Jackson 写成 JSON |
| trade-flow 分析通知 | `AnalysisEventDeliveryService` 约第 162 行 | `publisher.publish(ANALYSIS_EVENT_CHANNEL, message)`。通道在 `TradeMessagingConstants` 里是 Redis `channel:trade-analysis-event`，不是这张 MySQL Outbox |
| 运输消息内容 | `AnalysisEventTransportMessage` | 类注释写明消息只定位已经持久化的原文，不携带业务原文。字段有 `storageId` 和 `storageSha256` |
| trade-flow Kafka 通知 | `PickupKafkaConfiguration.afterCommit` | 发布的是 `PickupTaskWakeup`。该记录只有 `taskId`、`source`、`type`、`attempts`、`dueMillis`，注释写明查询参数和结果仍在 MySQL |
| Analytics 装配 | `TradeAnalyticsApplication` | `excludeName` 排除了 `KafkaFallbackAutoConfiguration`。按当前源码，这条 Kafka 发布不走 Outbox |

Ingress 的 `TradeIngressApplication` 没有排除 `KafkaFallbackAutoConfiguration`。当前源码里没有找到 Ingress 把供应商原始请求体传给 `KafkaOutbox.publish` 的调用。

### 12.3 判定

`mtx_message_outbox.payload` 在已读到的 1.3.0 组件里保存的是待发送消息的编码结果，不是入站供应商原始报文的存储表。它不纳入 A。

和 `trade_storage` 没有相同的 SHA-256 或 Storage ID 列，不能按这两列判断重复。已读到的 trade-flow 调用也不会把原始正文放进这张表，所以不把两边的长度相加。`MessageCodec` 对 `byte[]` 会原样保存；如果另有未读到的调用方传入原始字节，那些字节可能和 Storage 重复。当前 trade-flow 源码里没有这种调用。这是源码边界，不是线上 topic 清单。

不需要为了 A 补充这张表的历史长度。表脚本没有长度字段。要得到长度只能读 `payload`，本轮禁止这样做。`data_length` 也不能拿来填这个空缺。

若以后要核对线上表是不是这份 1.3.0 脚本、以及 `topic` 和发送状态的分布，需要一次新的只读授权连接，只查非正文列。那一次仍然不要读取 `payload`。
