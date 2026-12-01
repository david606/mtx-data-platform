# 脚本

仓库脚本只做工程辅助，不包含业务数据处理。

- `verify.sh`：在 JDK 25 上执行 `mvn clean verify`。
- `start-company.sh admin|worker`：固定使用 `company` profile。仓库根目录存在仅所有者可读写的 `.env` 时只按行读取四个账号变量，不执行文件内容。否则使用已经导出的变量。不读取 `.env.local`。缺少变量或账号为 root 时失败。地址来自 `application-company.yml`。不执行 DDL。
- `start-local.sh admin|worker`：固定使用 `local` profile，并设置 `MTX_RDP_CONFIG_LOCAL_FALLBACK=true`。只读取仅所有者可读写的 `.env.local` 中四个账号变量。文件缺失、权限不对或变量缺失时失败，不读取 `.env`。调用方壳层中的主机和 BE 会被丢掉。地址只来自 `application-local.yml`，必须是 `127.0.0.1`。不执行 DDL。IDE 直接启动时要自己加载 `.env.local`，并保证其中有 `MTX_RDP_CONFIG_LOCAL_FALLBACK=true`。
- `run-company-ods-once.sh`：只在显式执行时开启 ODS，加载 `.env` 中的 ODS 变量，跑一次 Company 验收后退出。不作为 Worker 的默认启动方式。
- `run-devonly-chain.sh`：只在显式执行时从 `.env` 加载 `MTX_RDP_DEV_*` 白名单并运行 `DevOnlyChainMain`。不启动 `WorkerApplication`，不读取 `.env.local` 或 ODS 变量。
- `run-devonly-chain.sh local`：只读取 `.env.local`。文件缺失或主机、BE 不是 `127.0.0.1` 时失败，不回退到 `.env`。

不要在脚本中写入令牌、密码或生产连接串。
