# Trade Flow 数仓分层梳理

- 状态：只读梳理。不改 Java、SQL、DDL，不决定 V2 模型。
- 对象：旧系统 trade-flow，基线 `f261de83`。权威设计是 `docs/design/doris/多平台CDM基础事实表设计.md`。
- 日期：2026-12-02
- 名称说明：行业里常见的是 ODS、DWD、DWS、DIM、ADS。下文把提问里的 **DWW** 按汇总层 **DWS** 理解。trade-flow 仓库里没有名为 DWW 的层。

结论先说：当前真正落地的是「原文层 + 统一明细事实 + 维度」。汇总层和报表结果层还没有独立物化。设计方向合理，终端现在直接查明细事实，口径还没有收口成指标字典。

## 1. 现有分层对应什么

经典分层是：ODS 保存源系统原样数据，DWD 做成业务明细，DIM 是维度，DWS 是按天/小时汇总，ADS 是某个页面或某个应用的结果表。

trade-flow 没有按这五个前缀各建一套同构表。它用的是 CDM（Common Data Model，公共数据模型）：各平台先在 Java 里消化差异，再写入同一组跨平台事实表。设计文档自己写明：不依赖各平台先写一套同构 DWD。

| 经典层 | trade-flow 实际落点 | 是否已建设 |
| --- | --- | --- |
| ODS | MySQL Storage：`trade_storage_*` 元数据 + `trade_storage_blob_*` / 归档文件。来源 event 只存双键，不存正文 | 已建设。不叫 ODS |
| DWD | Doris `dwd_trade_*_fact_v1`，查询走 `*_current` 视图 | 已建设。这是当前分析主层 |
| DIM | `dim_trade_*`、平台门店资料、商品六表副本、`dim_unified_shop_wide` | 已建设。维护源在 MySQL，Doris 是副本 |
| DWS / DWW | 设计里写了门店小时、门店日报、商品日报 | **未物化**。TODO STAT-011 仍要求先确认指标口径再做 DWS |
| ADS | 设计写「特定页面或固定结果，按需建设」 | **没有 `ads_*` 表**。终端走查询模板，SQL 直接打 DWD current |

还有两条不要和当前 CDM 混在一起：

1. 旧 Flink CDC 六张 `dwd_order_version` 一类表。按 event 版本留历史行，不是当前订单快照。设计标注已废弃，init SQL 仍创建这些表。
2. 现行 CDC 只复制主数据：shop 六表、商品六表、品牌会员、门店会员。这是行复制，不是订单报文加工。

这样分层是否合理：对「多平台统一经营分析」是合理的。原因有三条。

1. 订单、商品、优惠、支付、退款粒度不同。做成一张宽表后，直接 `SUM` 会把订单金额按商品行放大。设计要求每个指标只从一个归属事实聚合。
2. 平台报文结构差很大。先 adapter、再公共字段，比每个平台先做一套 DWD 再对齐，更适合继续加京东、美团。
3. 原文永久可追溯。报表口径改了可以从 Storage 重算，不把 Doris 当前值当权威。

不合理或未完成的部分也要说清楚：

- 名义上有 ODS→ADS 全链路，实际上查询停在 DWD。没有公共汇总表，每个模板自己算营业额、订单数。
- 旧版本表和 CDM 事实表都叫 `dwd_`，新人容易当成同一层。
- 投诉、结算事实表已经建了，当前没有对应来源 FactMapper。团购核销是独立同步，不经过订单 Mapper。
- Storage 保存的是 Java 字符串再 UTF-8 编码后的字节，查询结果还会 Jackson 重序列化。它是可追溯保存件，不是套接字原始字节。

## 2. 报文 / CDC 到模型的映射是否合理

有两条完全不同的入仓路径。

### 2.1 交易报文：Ingress → Analytics → CDM-DWD

```text
第三方回调或主动查询
  -> 验签
  -> Storage 原文（storageId + payload_sha256）
  -> 来源 event + Analysis Outbox
  -> Redis 通知（HTTP Pull 兜底）
  -> 来源 Adapter / FactMapper
  -> Canonical ChangeSet
  -> Reducer 按 Domain 裁决
  -> Doris *_v1
  -> *_current
```

映射总规则在 CDM Design 第 13 节，每个字段必须落在下面一种状态，不允许含糊的「有/无」：

| 状态 | 含义 | 写入 |
| --- | --- | --- |
| DIRECT | 真实报文已确认字段和单位 | 校验后写入 |
| DERIVED | 已确认字段按无歧义公式计算 | 带公式版本写入 |
| NULL_NA | 这个平台或场景不适用 | `NULL`，报表显示 `--` |
| NULL_UNAVAILABLE | 接口确认不提供 | `NULL` |
| PENDING_MAPPING | 来源有字段，跨平台语义未确认 | CDM 列 `NULL` |
| PENDING_PAYLOAD | 接口可能有，但还没有真实报文 | `NULL`，`*_ready=false`，禁止报表依赖 |
| DROP | 整条记录不进本模型 | 不写 CDM，原文仍在 Storage |

配套文档 `多平台Fact字段映射.md` 按平台列出七类事实：订单、商品、优惠、支付、充值、退款、退款商品。

| 平台 | 进 DWD 的主要来源 | 明确不做的事 |
| --- | --- | --- |
| 富智云 | 订单推送、支付回调。`orderType=02` 外卖在进 Mapper 前排除 | 堂食专属指标不外卖填 0 |
| 淘宝 | `217` 新订单触发详情查询；稳定 `refundOrderId` 才写退款 | 外卖不写充值 |
| 美团 | 代运营确认回调触发详情；部分退款走退款详情查询 | 外卖不写充值 |
| 京东 | 回调只触发查询；详情 + 金额拆分对账后写订单/商品/优惠；金融包写支付退款 | 不生成充值 |

这条映射规则整体合理：未知写 `NULL` 而不是编造 `0`；旧状态不能靠接收时间压过新状态；读取原文必须同时用 `storageId` 和 SHA-256。

仍有限制：淘宝退款、美团部分能力、京东原收款，TODO 里还登记着未完成契约。这些不能写成「四平台事实已经同样完整」。

### 2.2 主数据 CDC：MySQL → Doris DIM / 会员事实

| 作业 | 源 | 目标 | 规则 |
| --- | --- | --- | --- |
| `trade-shop-cdc` | MySQL shop 六表 | Doris 门店维度副本 | 完整行 + 物理删除，不读 Storage |
| `trade-goods-cdc` | MySQL 商品六表 | `dim_goods_*_v1` | 同上 |
| `trade-member-cdc` 品牌支路 | `mms_manage.member_info` | `dwd_member_info_fact_v1` | 按来源 `id` 保留当前行，逻辑删除原样保留 |
| `trade-member-cdc` 门店支路 | `trade_analytics.dwd_store_member_info_fact` | Doris 同名表 | 查询缺席不删除 |

这是复制，不是交易 ETL。会员 `tenant_id` 不等于交易 `brand_id`，关联前还要租户映射。合理，但不能把 CDC 表当成订单 ODS。

旧 `trade-cdc` 从 event binlog 解报文写六张版本表，已废弃，不是当前映射。

## 3. ETL 实际用了哪些规则

这里没有独立的 SQL 调度仓。加工在 `trade-analytics` 的 Java 里完成。可以把它理解成「实时 ETL」。

1. **来源投影。** 各平台 EventHandler / FactMapper 把报文变成 Canonical 变更。金额：富智云本身是分；其他元转分是乘 100 再 HALF_UP。非法数字和时间变成 `NULL`，不用处理时间冒充平台时间。
2. **Domain 水位。** `CanonicalOrderReducer` 不按整行谁新谁旧。订单状态、履约、配送、支付、预约、取消、退款流程、退款摘要各有版本。新版本才覆盖对应字段组。相等版本且内容指纹相同视为幂等；指纹不同报冲突，不拿 SHA 或 event ID 更大的去覆盖。
3. **快照与补丁。** 回调常常只带状态。CORE / DETAIL 快照才能改商品和优惠集合。缺详情的补丁不能把旧明细清空。
4. **必要状态初值。** 首次建单 skeleton 会补 CREATED、NONE、ORDERED 这类占位状态，金额未知仍是 `NULL`。
5. **写仓序号。** 协调后的订单使用冻结时分配的 `meta_sink_sequence`。来源业务版本只判断内容新旧，不用 event ID 当权威顺序。
6. **Doris 覆盖。** Unique Key + Sequence。查询层看 `*_current`。不兼容的字段语义必须升物理版本 `*_vN`。
7. **回灌。** 完整 ORDER 回灌从 Ingress 事件和 Storage 原文重算，不拿旧 Doris 业务值当基线。
8. **补偿。** 写仓后按门店、日期、ORDER/REFUND 登记 `GOODS_FACT`，补内部商品 ID 和平台分类。这是异步补齐，不是第一次写仓的前提。

CDC 侧没有这些裁决，只是把 MySQL 行镜像到 Doris。

## 4. 质量验证用了哪些规则

分三层，不要把「有规则」理解成「线上都在跑」。

### 4.1 写入时自带的完整性

订单行上有 `meta_detail_ready`、`meta_discount_ready`、`meta_payment_ready`、`meta_refund_ready` 和 `meta_data_quality_status`。枚举是 COMPLETE、PARTIAL、INVALID、PENDING_MAPPING。没有 DETAIL 来源时 Writer 记 PARTIAL。报表不该把 PARTIAL 行当成完整明细。

字段缺失用第 13 节那套 DIRECT / NULL / PENDING，禁止用 `0` 冒充「适用且为零」。适用且真实为零才写 `0`。

### 4.2 旁路质检（设计有，执行关）

CDM Design 12.2：首批内置规则是 `FZY_ORDER_REFUND_CONSISTENCY` 和 `FZY_ORDER_PAYMENT_CONSISTENCY`。成熟延迟 30 分钟后，按 180 天自然日复查订单、支付、退款是否互相领先、孤儿流水、金额不一致、超额退款、状态和金额矛盾。

代码门禁 `QualityExecutionPolicy` 固定禁用。`trade.analytics.quality.enabled=true` 也不能跑。规则还能查、还能编辑，不能自动扫、不能手工跑。发现差异只记异常，不许把 ORDER 和 PAYMENT 互相改写。

### 4.3 查询侧保护

模板必须只读、带品牌和时间分区。发布前 `EXPLAIN` 限制扫描规模。每个指标只能从归属事实聚合，禁止 Join 一对多明细后再 `SUM` 订单金额。

## 5. 从原文到终端经过哪些阶段，是否真实可用

```text
ODS 角色：Storage 原文 + 来源 event
    -> 验签失败不写分析；验签后先存原文再解析
    -> Analytics 适配和 Reducer
    -> DWD 当前事实（Doris *_current）
    -> 查询模板（暂代 ADS）
    -> 终端页面
DWS 这一跳目前不存在
DIM 在写仓和查询时关联门店、商品、归组
```

能保证的：

- 分析用的每一行都能回到 `storageId + payload_sha256`。
- 乱序回调不会用旧状态盖新状态。
- 平台没给的字段保持 `NULL`，并有 ready / quality 标记。
- 回灌可以脱离 Doris 当前值，从原文重建。
- 外卖富智云在进模型前被丢掉，不会混进堂食。

不能保证、或只能部分保证的：

- 保存件不等于线上 TCP 原始字节。
- 旁路质检没有在跑，跨表金额对账不是自动日清。
- DWS 没有，同一指标可能在多个模板里各写一遍公式。
- 部分平台能力仍是 PENDING，TODO 未关。
- 商品内部 ID 可能先空着，等 GOODS_FACT 补偿。
- 查询模板若 Join 不当，仍可能把金额放大。这是模板纪律，不是表结构自动防住。

所以：**原文可追溯、明细事实可用、经营报表口径尚未完全收口。** 不能说从 ODS 到 ADS 已经闭环。

## 6. 终端需要哪些指标

设计范围来自五类下游：统计订单、统计商品、商品排行、门店风云榜、订单列表。没有单独的 Java 报表接口，终端通过 `trade-query` 执行已发布模板。

归属关系（CDM 6.7）是终端取数的硬规则：

| 终端指标类型 | 只能从这张事实聚合 |
| --- | --- |
| 订单金额、订单数、订单预计收入、营业额 | `dwd_trade_order_fact_current` |
| 商品销量、SKU / 父商品、商品预计收入 | `dwd_trade_order_item_fact_current` |
| 优惠构成、承担方 | `dwd_trade_order_discount_fact_current` |
| 支付渠道、实付流水 | `dwd_trade_payment_fact_current` |
| 退款金额、退款件数 | `dwd_trade_refund_fact_current` / `dwd_trade_refund_item_fact_current` |
| 结算收入 | `dwd_trade_settlement_entry_fact_current`（当前缺来源 Mapper） |

还没有指标字典。STAT-011 仍待确认：营业额、顾客实付、门店收入、预计收入、有效订单、客单价分母、创建/支付/完成日期归属、部分退款回冲、外卖优惠承担方。未确认前，模板 SQL 不能当成跨平台标准口径。

商品查询另有编码 `goods-product-summary`、`goods-spec-detail`、`goods-spec-list`：销售按订单创建日，退款按退款日，两流分开查，禁止把多笔退款 Join 到销售行。淘宝、京东没有独立退款商品时返回 `NO_INDEPENDENT_REFUND_ITEM`，零值不表示没有退款。

运维屏上的实时链路指标（发布耗时、积压、终态）是 Prometheus，不是经营 ADS。

## 7. 总评

| 问题 | 判断 |
| --- | --- |
| 模型分层是否合理 | CDM-DWD + DIM + 原文层合理。DWS/ADS 只有方向没有表。旧 `dwd_*_version` 不要当现行层 |
| 映射是否合理 | 交易走 adapter 状态机合理。CDC 只复制主数据也合理。未确认字段保持 NULL 是对的 |
| ETL | Java Reducer 字段组水位，不是 SQL 作业。回灌从原文重算 |
| 质量 | 行级 ready/PARTIAL 在用。旁路一致性质检代码禁用 |
| 真实可用 | 明细可追溯、可重建。跨表自动对账和统一报表口径未完成 |
| 终端指标 | 五类页面，必须按事实归属聚合。指标字典和 DWS 未建 |

对 V2 的含义只有一句：旧系统证明「跨平台统一 DWD + 原文可重算」这条路能跑；不证明 DWS/ADS 已经存在，也不把 trade-flow 表结构当成 V2 目标。
