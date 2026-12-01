# Stage C / P1 DEV_ONLY 夹具端到端验收报告

- 状态：P1 实链路验收未通过。写操作在登录核验失败后停止。
- 时间：2026-12-01。
- 环境：Company。MySQL `192.168.1.50:3306`，Doris FE `192.168.1.50:9030` 与 HTTP `8030`，Kafka `192.168.1.51:9092`。客户端地址显示为 `192.168.1.85`。
- Git HEAD：`a15e685fa91491be23f72527fc33889238819f79`。
- 本轮不是正式生产链路验收，也不改变正式 ODS、DWD、DWS、ADS、正式 Topic 或正式任务执行。

## 1. 入口和配置来源

计划入口是 `com.mtx.rdp.worker.devonly.DevOnlyChainMain`，无参数时调用 `DevOnlyChainRunner.run`。`WorkerApplication` 不调用它。

配置来自仓库 `.env` 中已有的 `MTX_RDP_DEV_*` 变量。数据库名是 `mtx_rdp_dev_only`，MySQL 与 Doris 用户名都是 `mtx_rdp_dev`，都不是 root。`.env` 没有 `MTX_RDP_DEV_DORIS_BE`。代码要求这个变量，没有默认值。

代码中的目标是：

| 对象 | 名称 |
| --- | --- |
| Kafka Topic | `mtx.dev-only.raw-message` |
| Kafka 消费组 | `mtx.dev-only.raw-message-worker` |
| MySQL 表 | `dev_only_raw_message`、`dev_only_task`、`dev_only_task_run` |
| Doris 表 | `dev_only_result` |
| 夹具 | `dev-only-snapshot`、`dev-only-family`、`dev-only-v1`、`dev-only-contract`、字段 `DEV_ONLY fixture field` |

`applySchema` 只对这些 DEV_ONLY 名称执行 `CREATE TABLE IF NOT EXISTS`。本轮没有执行它。

## 2. 登录核验

使用 `mtx_rdp_dev` 连接 MySQL `3306` 返回 `1045`，`using password: YES`。使用同一用户名连接 Doris `9030` 也返回 `1045`。没有改用 root，没有改用 ODS 账号，也没有重试其他口令。

因此没有核对表结构、历史行、Doris 查询权限或 Kafka 位点，也没有发送报文、建表或清理数据。

## 3. 代码里的既有关系

这些关系来自当前代码，不是本轮实跑结果：

1. 虚构报文先发到 DEV_ONLY Topic。收到的字节必须与发送字节一致，然后才插入 MySQL 并 `commitSync` 测试 Offset。
2. 原文和任务按 `raw_message_ref` 关联。同一 Topic、分区和 Offset 已有非 `READY` 任务时，本次不自动重试。
3. 契约解析使用夹具快照和 `ContractVersionUniqueness.resolve`。唯一结果是 `dev-only-contract` 时才透传字段。透传返回原文本，不计算金额。
4. Doris 只写 `mtx_rdp_dev_only.dev_only_result`。查询按 `dev_run_id` 核对任务、原文引用和契约版本。核对通过后才把任务标成 `COMPLETED`。
5. Doris 写入失败、查询失败或核对不一致时，已领取任务标成 `FAILED`，不标完成。
6. `rerun-failed` 只接受 `dev_only = 1` 且状态为 `FAILED` 的任务。它不读取 Kafka，也不把已完成任务重新打开。

## 4. 正常链路

没有执行。没有 Kafka、MySQL 或 Doris 的本轮证据，也没有任务 ID、运行 ID 或原文引用。

## 5. 失败路径

本轮没有在 Company 上制造失败。下列结论只来自 `a15e685` 已通过的自动化测试，不是实链路证据：

| 场景 | 实链路 | 已有测试 |
| --- | --- | --- |
| 字节不一致不提交 Offset | 未验证 | 入口在核对失败时于 `commit` 之前返回 |
| MySQL 原文和任务写入回滚 | 未验证 | 插入使用同一事务；本轮没有触发失败 |
| Doris 写入失败不标完成 | 未验证 | `DevOnlyChainReviewTest.dorisWriteFailureDoesNotComplete` |
| Doris 查询或核对失败不标完成 | 未验证 | `DevOnlyChainReviewTest` 中的查询失败和字段不一致用例 |
| 只有 FAILED 的 DEV_ONLY 任务可重跑 | 未验证 | `DevOnlyRetryGuard` 与 `DevOnlyChainReviewTest` |
| 已完成或非 DEV_ONLY 任务不能重跑 | 未验证 | 同一组测试拒绝 `COMPLETED` 和非 DEV_ONLY |
| 重跑不读 Kafka | 未验证 | `rerunFailed` 不创建 Kafka 客户端 |

## 6. 清理

没有创建本轮数据，因此没有清理。历史数据没有被访问或删除。

## 7. CI

GitHub Actions 运行 [46597882939](https://github.com/david606/mtx-data-platform/actions/runs/46597882939) 对应 `a15e685`，Maven verify 结论是 success，`BUILD SUCCESS`。合计 418 个测试，失败 0，错误 0，跳过 3。跳过项仍是 Kafka 实连、DEV_ONLY 原文实连和未打开的 Company Doris Writer 验收。这次没有另起本地构建。

## 8. 结论

没有发现需要本轮修改的代码缺陷。阻断是 `mtx_rdp_dev` 不能登录 Company MySQL 和 Doris，以及 `.env` 缺少 `MTX_RDP_DEV_DORIS_BE`。P1 实链路验收标准没有达到。

本轮只新增本报告。工作区另有三处未纳入本轮的格式差异：`ContractSnapshot.java`、`ContractMemoryAssemblyTest.java` 和 `DorisOdsIndexRecord.java`。它们没有被还原，也没有被当作 P1 修改。
