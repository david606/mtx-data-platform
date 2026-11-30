# SC-1 历史最大报文字节数统计证据

- 状态：只读统计证据。本文件不决定 C，不选择列类型，不授权实施。
- 统计执行时间：2026-11-30。第 1 至第 9 节是上一轮已经返回的查询。第 10 节起是同一授权环境上的补充只读查询，用来补表名和最大值记录，没有重跑全库 `MAX`。
- 旧系统 trade-flow 的库表不是 MTX Data Platform V2 的目标结构。
- 本文件不修改 `docs/development/` 里已有的 SC-1 文档。

证据只分成三类：

| 标记 | 含义 |
| --- | --- |
| 数据库直接查询 | 当时用只读账号执行 SQL 后返回的结果 |
| 代码或 DDL | 从 trade-flow 当前源码或 `docs/sql/init/trade-flow-init.sql` 读到的定义 |
| 负责人提供、尚未独立核验 | 负责人给出的环境称呼或连接目标。库能打开，但没有用服务器配置证明“生产”这个词 |

## 1. 数据库和调查环境

负责人在 DBeaver 中把目标标成「统计 (Prod)」，并指定两台机器：

| 系统 | 负责人给出的地址 | 实际使用方式 | 登录结果 |
| --- | --- | --- | --- |
| MySQL | `81.70.59.128:3306` | SSH 主机别名 `statistics`。本机 `127.0.0.1:13306` 转发到远端 `127.0.0.1:3306` | `flink_cdc` 登录 `trade_flow`。`VERSION()` 为 `8.0.45`，`CURRENT_USER()` 为 `flink_cdc@%` |
| Doris | `101.42.134.44:9030` | SSH 主机别名 `doris`。本机 `127.0.0.1:19030` 转发到远端 `127.0.0.1:9030` | `doris_read_only` 登录。协议版本显示 `5.7.99`。能看到 `trade_warehouse` |

本机 Docker 当时占用了 `3306` 和 `9030`。统计没有走这两个端口，因此没有打到本机 Docker 里的库。没有使用 root。口令不写入本文件。

“这是生产库”来自负责人的连接名称和指定地址，标记为负责人提供、尚未独立核验。`VERSION()`、当前用户和库名是数据库直接查询。

最大字节数只统计 MySQL `trade_flow` 的 Storage 元数据。Doris 只用来按日期分区挑四笔已完成订单，没有参与 `MAX(payload_length)`。

## 2. 分表覆盖

代码和初始化脚本规定：`trade_storage` 与 `trade_storage_blob` 按 SHA-256 无符号值模 100，生成 `_00` 到 `_99`。依据是 `docs/sql/init/trade-flow-init.sql` 的模板表，以及同文件里创建 `_00` 到 `_99` 的存储过程。这是代码或 DDL，不是当时对库执行 `SHOW TABLES` 的完整清单。

实际统计循环是 `trade_storage_00` 到 `trade_storage_99`，共 100 张。每一张都返回了结果，进度输出到 `100`。没有查询 `trade_storage_blob_*` 的正文。

同一次 `information_schema.tables` 查询里，名字以 `trade_storage_` 开头、且不是 `trade_storage_blob_` 的表有 102 个。上一轮没有留下多出的 2 个名字。本轮已查明，见第 10 节。模板表 `trade_storage` 不匹配 `trade_storage_%`，不在这 102 个里面；它的 `table_rows` 估算值是 0，也没有纳入 `MAX`。

## 3. 实际统计 SQL

下面的 SQL 是单表示例。`FROM` 里的 `trade_storage_00` 只代表循环中的一张表。实际执行覆盖 `trade_storage_00` 到 `trade_storage_99` 全部 100 张，不是只查 `_00`。

```sql
SELECT source_system, MAX(payload_length)
FROM trade_storage_00
GROUP BY source_system;
```

执行时把 `trade_storage_00` 逐张换成 `trade_storage_01` 直到 `trade_storage_99`。没有 `WHERE`。没有同时取 `COUNT(*)`。四个只读连接并行执行，单次 `read_timeout` 为 120 秒。全部 100 张完成用了约 379 秒。

另有一次只针对 `trade_storage_00` 的计时查询，形式是：

```sql
SELECT source_system, MAX(payload_length), COUNT(*)
FROM trade_storage_00
GROUP BY source_system;
```

它的 `COUNT(*)` 只属于这一张分表，不能加总成全库记录数。

挑订单用的 Doris 语句是在 `dwd_trade_order_fact_v1` 上按 `order_created_date = '2026-11-29'`、`platform_code`、`order_status = 'COMPLETED'` 各取 `LIMIT 1`。堂食再加 `business_scene = 'DINE_IN'`。这是抽样，不是最大报文那一行。

## 4. 四个来源系统的最大值

来源编号来自初始化脚本字段注释：`1` 富智云，`2` 淘宝闪购，`3` 美团外卖，`4` 京东秒送。这是 DDL。下面的最大值是 100 张分表 `MAX(payload_length)` 再取最大，属于数据库直接查询。

| 来源系统 | 编号 | 100 张分表中的最大 `payload_length` | 全库记录数 | 达到该最大值的行数 |
| --- | --- | --- | --- | --- |
| 富智云 | 1 | 176940 | 未统计 | 本轮核到 1 行，见第 11 节 |
| 淘宝闪购 / 饿了么 | 2 | 22687 | 未统计 | 本轮核到 1 行，见第 11 节 |
| 美团外卖 | 3 | 77224 | 未统计 | 本轮核到 1 行，见第 11 节 |
| 京东秒送 | 4 | 257398 | 未统计 | 本轮核到 8 行并列，见第 11 节 |

富智云的 176940 不是“堂食最大值”。堂食没有单独的 `source_system`。收银机堂食和小程序堂食都在富智云编号 `1` 里，旧外卖聚合订单也在这个编号里。

`trade_storage_00` 单独一次查询的结果只说明这一张分表，不能外推：

| source_system | 该分表最大 `payload_length` | 该分表行数 `COUNT(*)` |
| --- | --- | --- |
| 1 | 79895 | 353718 |
| 2 | 16755 | 172649 |
| 3 | 44317 | 310913 |
| 4 | 200672 | 90151 |

这里的行数是该分表该来源的全部行，不是“长度等于最大值”的行数。

## 5. 最大值对应记录的可追溯信息

上一轮没有。当时的统计脚本只保留了四个整数，没有分表号、`id` 或 `payload_sha256`。本轮按这四个长度回表定位，结果在第 11 节。上一轮“不能回溯”只描述上一轮脚本，不再代表当前文件。

## 6. `payload_length` 的字段语义

初始化脚本把 `trade_storage.payload_length` 定义成 `INT UNSIGNED NOT NULL DEFAULT 0`，注释是“原始请求体字节长度”。正文在 `trade_storage_blob.content`，类型是 `MEDIUMBLOB`，注释是“原始请求体字节”。这是 DDL。

写入代码在 `LocalStorageAdapter.doInsert`：`storage.setPayloadLength(content.length)`，随后把同一个 `content` 写入 BLOB。同一来源、同一 SHA-256 再次到达时，如果已存 `payload_length` 和本次 `content.length` 不同，会抛出“已存原文与本次正文长度不一致”。这是代码证据。它说明字段记的是写入 Storage 的 Java `byte[]` 长度。它不单独证明这份数组等于平台套接字上的原始 HTTP 字节。回调入口是否先把正文变成 `String` 再按 UTF-8 取字节，见已有的 `docs/development/SC-1-最大报文字节数C专项调查.md` 第 2 节；本文件不改那份文档，也不把那一节提升成这次数据库测量。

对第 7 节抽中的报文，元数据 `payload_length` 与读出的 `content` 字节数一致，且 `content_storage_type = 1`（BLOB）。这只证明这些抽样行，不证明最大值那一行。

## 7. 四笔真实订单的交叉核验

四笔都从 Doris `dwd_trade_order_fact_v1` 的 `2026-11-29` 分区取出，事实状态是 `COMPLETED`。随后用订单号回 MySQL 事件表和 Storage。事件查询按已有索引点查。正文按 SHA-256 无符号值模 100 定位分表，再用 `source_system + payload_sha256` 读取。抽样行的 `content` 字节数都等于该行 `payload_length`。

这些订单不是第 4 节的最大报文。正文不复制进本仓库。

| 渠道 | 订单号 | Doris 观察 | MySQL 原文核对 |
| --- | --- | --- | --- |
| 京东 | `3697210016136595` | `DELIVERY`，退款状态 `NONE`。创建 09:11:39，完成 09:24:42 | 回调从 `newOrder` 到 `finishOrder`，中间有配送状态 10、20、23、30、40、42。订单详情先是状态 `32000`，完成后是 `90000`。金额拆分有 7 份，字节数都是 50898，SHA-256 不同。结算报文 3857 字节 |
| 美团 | `1802409132403816693` | `PRE_ORDER`，`DELIVERY` | 回调状态依次出现 `2`、`4`、`8`。配送状态依次出现 `0`、`5`、`10`、`15`、`20`、`40`。订单详情先是 `status=4`，完成后是 `status=8`。没有退款查询行 |
| 饿了么 / 淘宝闪购 | `8000400403039403341` | `NORMAL`，`DELIVERY` | 回调类型顺序是 `217`、`12`、`51`、`52`、`53`、`54`、`55`、`56`、`18`。订单详情 `status=valid`，`refundStatus=noRefund`，5463 字节 |
| POS 堂食 | `7314792955` | `business_scene=DINE_IN`，`channel_category=DINE_IN` | 唯一订单推送 4732 字节。字段是 `orderType=03`（收银机）、`pushType=1`、`orderState=05`。没有更早状态的订单事件，也没有查到单独支付事件。支付事件那次查询超时，所以“没有支付事件”只对这次失败的查询成立，不能写成全表不存在 |

`orderType=03` 表示收银机订单，来自 `FuiouSourceEnums.SourceOrderType`。这是代码。Doris 把它归到 `DINE_IN`，是这行事实的数据库结果。

## 8. 统计限制和未核实事项

1. 全库每个来源的记录数仍然没有统计。达到最大值的行数已由本轮点查补上，见第 11 节。
2. 最大值的分表号和主键已在第 11 节。富智云那一行的归档文件在授权主机上已经不存在，介质字节数仍未测到。
3. 富智云最大值没有拆成堂食、收银机或旧外卖。堂食单独的历史最大值仍未核实。
4. 多出的 2 张表已在第 10 节排除，不进入 `payload_length` 最大值。
5. 上一轮只统计元数据 `payload_length`，没有逐行再量正文。本轮只对达到最大值的 11 行做了正文长度核验，见第 12 节；其余行仍未逐行核对。
6. `information_schema.tables.table_rows` 是估算，本文件没有把它当作记录数。
7. 四笔订单只证明抽样路径能对上，不证明最大值。
8. POS 堂食这一单只有一条已完成推送。协议里还有创建、支付、接单等状态，这单没有对应的多条原文。
9. “统计 (Prod)” 这个环境名称没有用数据库变量或部署配置独立证实。
10. 本文件不决定 V2 的 C，也不建议 BLOB 或列类型。

## 9. 证据等级和结论

可以直接使用的数据库结果只有这一句：在当时连上的 MySQL `trade_flow` 中，`trade_storage_00` 到 `trade_storage_99` 的 `payload_length` 最大值是富智云 176940、淘宝闪购 22687、美团 77224、京东 257398。

不能直接使用的说法：

- 不能把 176940 说成堂食最大值。
- 不能给出四个来源的全库行数。最大值各有几行、属于哪条记录，改以第 11 节的本轮查询为准。
- 不能把富智云那条归档记录的 `content_length` 说成已经测量过的文件字节。
- 不能把这个最大值写成 V2 应采用的 C。

## 10. 本轮：多出的两张表

本轮重新查询 `information_schema.tables`。条件是库 `trade_flow`，表名像 `trade_storage_%`，再排除 `trade_storage_blob_%`。返回 102 个名字。其中 `trade_storage_00` 到 `trade_storage_99` 共 100 个，没有缺号。多出的两个准确名称是：

| 表 | 字段里有没有 `source_system`、`payload_length`、`payload_sha256`、`id`、`received_time` | 和分表比 | 是否纳入最大值 |
| --- | --- | --- | --- |
| `trade_storage_archive_control` | 五个都没有。列是 `task_name`、`lease_owner`、`lease_until`、`create_time`、`update_time` | 和 `trade_storage_00` 没有共同的报文列 | 不纳入 |
| `trade_storage_blob` | 有 `id`、`payload_sha256`，没有 `source_system`、`payload_length`、`received_time`。另有 `content` | 这是正文模板，不是元数据分表 | 不纳入 `payload_length` 统计 |

排除依据来自字段，不来自表名。

`trade_storage_archive_control` 的初始化脚本注释是“Storage归档任务跨Ingress实例租约”，主键是 `task_name`。代码实体是 `StorageArchiveControlDO`。本轮只读到 1 行，`task_name` 为 `blob-archive`。这行没有报文字段，不能参加 `payload_length` 比较。

`trade_storage_blob` 的表注释是“原始内容热存储模板表”。`information_schema` 估算 `table_rows` 为 0，本轮 `COUNT(*)` 也是 0。它没有 `payload_length`，即使将来有行，也不能用它改写元数据最大值。真正的热正文在 `trade_storage_blob_00` 到 `trade_storage_blob_99`，本轮确认这 100 张表名都在。

分片规则仍是代码证据：SHA-256 的 32 字节按无符号整数模 100。本轮 11 条最大值记录的 SHA-256 模 100，都等于它们所在的元数据分表号。

## 11. 本轮：四个最大值落在哪一行

定位语句对每一张 `trade_storage_00` 到 `trade_storage_99` 执行。下面仍是单表示例，不是只查 `_00`。`EXPLAIN` 显示 `type=ALL`，单张约检查 92 万行。这和上一轮 `MAX` 同级，所以只做这一次定位，并发降到 2。100 张约 113 秒返回。没有读取 `content`。

```sql
SELECT source_system, id, HEX(payload_sha256), received_time, payload_length,
       content_type, content_storage_type, content_length,
       CHAR_LENGTH(content_ref), content_offset
FROM trade_storage_00
WHERE (source_system=1 AND payload_length=176940)
   OR (source_system=2 AND payload_length=22687)
   OR (source_system=3 AND payload_length=77224)
   OR (source_system=4 AND payload_length=257398);
```

`content_storage_type`：`1` 是热 BLOB，`2` 是本地归档。这是 DDL 注释。11 行的 `content_type` 都是 `1`（订单）。

| source_system | 最大长度 | 分表 | 主键 | payload_sha256 | received_time | 存储 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 176940 | `trade_storage_91` | `356943056936906752` | `DACAD0EA0A313394BBDB9922585D7DB363D1E6BEEB50D70FBBBC8B20238CF243` | 2026-09-12 07:24:16.455 | 归档，1 行 |
| 2 | 22687 | `trade_storage_11` | `365644332780490752` | `799C2CF7F595261F5EB4D79D5628B37F977C1C89C379C91F808CF992894F3633` | 2026-10-06 07:40:02.279 | 归档，1 行 |
| 3 | 77224 | `trade_storage_76` | `380877195964596224` | `13B3FD2C9FE32EA47C4C70DBA96C0909239258C9BB34240BC723F9E20D5D69A8` | 2026-11-17 08:29:59.874 | 热 BLOB，1 行 |
| 4 | 257398 | 见下表 | 见下表 | 见下表 | 见下表 | 归档，8 行并列 |

京东有 8 条不同正文，长度同为 257398。不是只留第一条。

| 分表 | 主键 | payload_sha256 | received_time |
| --- | --- | --- | --- |
| `trade_storage_24` | `377603273487822848` | `281608C895A55C5E5FE4B16642A49ED44E937A0011FD58A3C02E9A2EC77D163C` | 2026-11-08 07:40:35.929 |
| `trade_storage_27` | `377583448011059200` | `51C8D2550828ECE7B8F6A1848EA9783FE76209779F61215B473EDCD7C7733A2F` | 2026-11-08 06:21:49.167 |
| `trade_storage_28` | `377588276221194240` | `23F9DDF33D571D842E4F852D013C1B3EF760C9C024A03CFB2B4CA0F68DCDFC98` | 2026-11-08 06:41:00.302 |
| `trade_storage_44` | `377586881954852864` | `F6ECEBEC77912FAAE9AEDCC20A531DBFFAB3DDF3A045E6B2284C376C1EB8A328` | 2026-11-08 06:35:27.883 |
| `trade_storage_46` | `377594063584768000` | `A408B9E4EF7EC19FBEA1659BDEFA082C8E70E0939556575E3AA3183F63E6646E` | 2026-11-08 07:04:00.117 |
| `trade_storage_53` | `377594095222403072` | `D3ACF015B3FBCB8D46BE77FE37AC7AF6DFFC9505EBD9E78881C8135B80ED5E79` | 2026-11-08 07:04:07.660 |
| `trade_storage_59` | `377603324507336704` | `5635B19838005C9CB79314661A04AFDB413CE0A4F194587EAEF225D98A10CE0F` | 2026-11-08 07:40:48.093 |
| `trade_storage_92` | `377583456680685568` | `3D4E16076890B79D99C028BA8C42100ECB345797528155795BE5EDFEF3687900` | 2026-11-08 06:21:51.234 |

两张非分表没有 `payload_length`，没有并进这张表。

## 12. 本轮：正文长度核验

热 BLOB 用主键和 SHA-256 点查，只取 `OCTET_LENGTH(content)`，不取 `content`。归档行先确认对应 `trade_storage_blob_NN` 没有这一对 `id + payload_sha256`。归档相对路径来自 `content_ref`。归档根目录使用这台已授权 MySQL 主机上的 `/mnt/storage_archive/trade-storage-archive`。只从偏移量读取指定长度并计数，不把字节写进终端或本文件。

| 来源 | 结果 |
| --- | --- |
| 美团 77224 | `content_storage_type=1`。`OCTET_LENGTH(content)=77224`，与 `payload_length` 一致。未归档，所以 `content_length=0`，这和字段注释“未归档时为 0”一致 |
| 淘宝闪购 22687 | 热 BLOB 行不存在。归档文件 `2026/10/06/trade-storage-11.arc` 存在。从偏移 4531519 读到 22687 字节，与 `payload_length` 和 `content_length` 一致 |
| 京东 257398，8 行 | 8 条热 BLOB 行都不存在。8 个 `2026/11/08/trade-storage-*.arc` 都存在。各自从记录的偏移读到 257398 字节，与 `payload_length` 和 `content_length` 一致 |
| 富智云 176940 | 热 BLOB 行不存在。元数据 `content_ref` 是 `2026/09/12/trade-storage-91.arc`，`content_length` 记着 176940。该目录存在，但是空的，文件不在。没有测到介质字节数，不能把元数据长度当成文件还在 |

## 13. 本轮：记录数

没有补充全库记录数。按 `source_system` 过滤时，执行计划仍要检查该来源在分表里的全部索引行，和上一轮全表 `MAX` 同级。本轮不再为计数加扫。第 4 节的“全库记录数”保持未统计。`trade_storage_00` 的那次 `COUNT(*)` 仍然只属于那一张分表。

## 14. 本轮之后仍不能确认的事

1. 四个来源各自的全库行数。
2. 富智云 176940 那一行的归档文件已经不在授权主机的归档根下，介质字节数没有测到。
3. 176940 是否属于堂食。本轮没有读正文，不能看 `orderType`。
4. 京东 8 条长度相同，但是否业务上重复，本轮没有读正文，不能判断。
5. 这些最大值仍不决定 V2 的 C。
