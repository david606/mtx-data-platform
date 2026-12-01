# DEV_ONLY 原文完整性元数据实现报告

- 实现前基线：`a7a8ad1ed2f9c5ef67617b9303a076f0901f3c86`
- 已确认方案：方案 A。只改 DEV_ONLY 探针表 `mtx_rdp_dev_only.dev_only_raw_payload_probe`
- 本轮结论：保存在同一条 `INSERT` 写入长度和 SHA-256。Worker 用同一次 `SELECT` 做完整性校验。升级脚本已写入仓库，本轮没有执行。常规 Worker 没有启动

正式原文表仍然只有已确认的两列。本轮没有修改那张表的结构，也没有把 DEV_ONLY 列写进 `platform-core` 的通用读取结果。

## 1. 变更前

变更前没有业务上的“先写摘要再执行”链路。Worker 先按引用读取正文，再向 `PayloadDigestCheck` 要预期。常规生命周期没有这个 Bean 时，在打开连接前失败。Attempt 上的长度和 SHA-256 是完成后的观察值。

```mermaid
sequenceDiagram
    participant Entry as DevOnlyExecEntry [复用]
    participant Worker as DevOnlyExecWorker [复用]
    participant Store as RawPayloadStore.read [复用]
    participant Expect as PayloadDigestCheck [复用]
    participant Pipe as SinglePassPipeline [复用]
    participant Task as DevOnlyExecTaskStore [复用]
    participant Db as MySQL 探针表 [外部]

    Entry->>Worker: 领取已提交
    Worker->>Store: 读取 payload_bytes
    Store->>Db: SELECT payload_bytes
    Db-->>Store: 正文或没有行
    Worker->>Expect: expectedFor
    Note over Expect: 内存样本或空预期，不是探针表列
    alt 读取失败、预期为空或不一致
        Worker->>Task: 完成失败，不调用 Pipeline
    else 通过
        Worker->>Pipe: 使用读回正文
        Worker->>Task: 完成并写入观察长度和观察摘要
    end
```

手动验收在往返字节一致后，用调用方内存中的原始字节计算预期，再交给 Worker。Worker 不从探针表读取预期列。

## 2. 变更后

保存前用即将写入的字节计算长度和 SHA-256。两者与正文在同一条 `INSERT` 中写入。主键冲突不覆盖。摘要计算失败时不访问数据库。

Worker 只调用一次 `readIntegrity`。这一条 `SELECT` 同时返回 `payload_bytes`、`payload_length` 和 `payload_sha256`。比较使用这一行同一次返回的值。本次算出的摘要只作为实际值，不充当预期值，也不从 Attempt 观察列读取。

```mermaid
sequenceDiagram
    participant Entry as DevOnlyExecEntry [复用]
    participant Worker as DevOnlyExecWorker [修改]
    participant Reader as DevOnlyRawPayloadIntegrityReader [新增]
    participant Store as MysqlRawPayloadStore [修改]
    participant Pipe as SinglePassPipeline [复用]
    participant Task as DevOnlyExecTaskStore [复用]
    participant Db as MySQL 探针表 [外部]

    Entry->>Worker: 领取已提交 [复用]
    Worker->>Reader: readIntegrity [新增]
    Reader->>Store: 同一次读取 [新增]
    Store->>Db: SELECT payload_bytes, payload_length, payload_sha256 [新增]
    Db-->>Store: 同一行的三个字段
    alt 没有行或正文无法读取
        Worker->>Task: PAYLOAD_READ，不调用 Pipeline [修改]
    else 长度为 NULL、摘要为 NULL、超范围或不一致
        Worker->>Task: PAYLOAD_DIGEST，不调用 Pipeline [修改]
    else 正文、长度和摘要都一致
        Worker->>Pipe: 使用这一次读到的正文 [复用]
        Worker->>Task: 完成并只写观察值 [复用]
    end
```

手动验收仍从 `DevOnlyExecAcceptanceMain` 进入。往返字节一致后，验收自己做一次三列读取，核对调用方原始字节、读回正文、读回长度和读回 SHA-256。四者不一致则停止，不创建任务。通过后 Worker 再做自己的一次三列读取。验收不把 Worker 的查询拆成“先读正文、再读摘要”。

## 3. 节点清单

| 节点 | 状态 | 归属 | 职责 |
| --- | --- | --- | --- |
| `MysqlRawPayloadStore.save` | [修改] | `platform-writer` | 写入前计算长度和 32 字节 SHA-256，同一条 `INSERT` 写入四列 |
| `RawPayloadStore` 与 `RawPayloadReadResult` | [复用] | `platform-core` | 仍只表示保存和正文读取 |
| `DevOnlyRawPayloadIntegrity` 与 `DevOnlyRawPayloadIntegrityReader` | [新增] | `platform-writer` | DEV_ONLY 专用的一次读取结果 |
| `DevOnlyExecWorker` | [修改] | `app-worker` | 按一次读取结果决定是否调用 Pipeline |
| `DevOnlyExecAcceptance` | [修改] | `app-worker` | 用调用方样本核对同一次读回的正文、长度和 SHA-256 |
| `PayloadDigestCheck` | [修改] | `app-worker` | 不再接入 Worker 或常规生命周期 |
| `DevOnlyExecTaskStore` 与 Attempt 完成语句 | [复用] | `platform-writer` | 任务表不保存第二份预期摘要 |
| `SinglePassPipeline` | [复用] | `platform-pipeline` | 只接收已经通过校验的正文 |
| 探针表两列 | [外部] | `mtx_rdp_dev_only` | 脚本已写好。本轮没有执行 `ALTER` |

`PayloadDigestCheck` 仍留在源码中，避免把它改成另一条读取预期的路径。当前没有任何生产调用。

## 4. 对既有链路的影响

任务创建、领取、完成、提交结果未知和停机边界保持原语义。保存事务仍然只包住这一次 `INSERT` 和它的提交或回滚。增加两列没有把保存和创建任务合成一个事务，也没有在提交结果未知后重试或覆盖。

常规生命周期不再因为缺少 `PayloadDigestCheck` Bean 而拒绝打开连接。预期来自探针行。旧行的长度或摘要为 NULL 时，Worker 领到任务后记 `PAYLOAD_DIGEST`，不调用 Pipeline，也不回填。

停机等待和 `RUNNING` 遗留任务没有改。一条不返回的 JDBC 调用仍会让关闭一直等待。领取已提交但完成前进程退出时，任务仍会留在 `RUNNING`，重启不回收。

## 5. 升级脚本

文件：`app-worker/src/main/resources/dev-only/raw-payload-probe-integrity-upgrade.sql`。

使用前置条件：

1. 只针对 `mtx_rdp_dev_only.dev_only_raw_payload_probe`。
2. 执行入口先单独查询 `information_schema.COLUMNS`。
3. 两列都不存在时，才单独执行一次 `ALTER TABLE`，同时加入两个可空列。
4. 两列都存在，且分别是可空的 `int unsigned` 与 `binary(32)` 时，视为已经升级，不再执行 `ALTER`。
5. 只存在一列，或类型、空值属性不匹配时停止。脚本不自动改类型，不删列，不回填。

`raw-payload-probe.sql` 的建表语句现在包含这两列，供新表使用。`CREATE TABLE IF NOT EXISTS` 在表已存在时不会增加列，所以它不是升级手段。

本轮没有连接 MySQL，没有执行检查，也没有执行 `ALTER`。

## 6. 尚未完成

- 数据库升级没有执行。已有探针行还没有这两列，直到另行授权并按脚本前置条件执行。
- 常规 Worker 没有启动，也没有做真实运行验收。
- 停机无界等待仍然存在。
- 完成前退出留下的 `RUNNING` 任务仍然不会被重启回收。
- 同一数据库账号仍可以同时改正文和摘要。SHA-256 不能证明没有发生这种修改。
- 长度为 0 的正文可以通过完整性校验，Worker 会调用一次 Pipeline，也不会把它当成原文不存在。现有 `SinglePassPipeline` 仍把零长度输入拒绝在阶段之前，结果是 `INPUT_REJECTED`。本轮没有放宽这个正式编排规则。
