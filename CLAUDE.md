# Claude Code 适配入口

本仓库的通用工程规则在 `AGENTS.md`。Claude Code 开始任何任务前，按顺序读取：

1. [AGENTS.md](AGENTS.md)
2. [工程当前状态](docs/development/工程当前状态.md)
3. 任务相关的 ADR、设计原文或已接受阶段记录
4. [AI 协作任务规范](docs/development/AI协作任务规范.md)

本文件只做入口指引，不复制、不修改上述权威内容。若 Claude Code 已经自动加载 `AGENTS.md`，仍以该文件为准；本文件不建立第二套规则。
