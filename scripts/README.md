# 脚本

仓库脚本只做工程辅助，不包含业务数据处理。

- `verify.sh`：在 JDK 25 上执行 `mvn clean verify`。
- `start-company.sh admin|worker`：固定使用 `company` profile。仓库根目录存在仅所有者可读写的 `.env` 时只按行读取四个账号变量，不执行文件内容。否则使用已经导出的变量。缺少变量或账号为 root 时失败。地址来自 `application-company.yml`。不执行 DDL。
- `start-local.sh admin|worker`：固定使用 `local` profile。加载规则与公司脚本相同，不会改用公司配置。地址来自 `application-local.yml`。不执行 DDL。
- `run-company-ods-once.sh`：只在显式执行时开启 ODS，加载 `.env` 中的 ODS 变量，跑一次 Company 验收后退出。不作为 Worker 的默认启动方式。
- `run-devonly-chain.sh`：只在显式执行时加载 `MTX_RDP_DEV_*` 白名单并运行 `DevOnlyChainMain`。不启动 `WorkerApplication`，不读取 ODS 变量。

不要在脚本中写入令牌、密码或生产连接串。
