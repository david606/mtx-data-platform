# L1 任务快照模板

复制下面的块，填完后作为一次 Cursor 任务的正文。一份快照只对应一个可独立验收的工作单元。不要在这里重写工程介绍；稳定约束看 [L0-engineering-baseline.md](L0-engineering-baseline.md)。

```markdown
## L1 任务快照

- 任务 ID：
- 任务目标：
- 当前 Git HEAD：
- 前置提交：

### 允许修改

-

### 禁止修改

- Java、测试、POM、ADR、AGENTS.md、.cursor/rules/、.gitignore、.cursorignore 中，本次没有点名的文件
- 数据库、生产环境和正式写入，除非本快照明确授权

### 需要读取的 L2

| 路径 | 读取原因 |
| --- | --- |
|  |  |

未列入的文件默认不读。若执行中发现必须核对的依赖，先补一行路径和原因，再定向读取。

### 已知事实

-

### 未决问题

-

### 实施步骤

1.
2.

### 定向测试

无代码变更时写「不跑构建」，并说明原因。

有代码变更时从下面选一条，删掉其余行：

- `./mvnw -B -pl <module> -Dtest=<TestClass> test`
- `./mvnw -B -pl <module> -am test -Dtest=<TestClass> -Dsurefire.failIfNoSpecifiedTests=false`
- `./mvnw -B -pl <module> -am test`
- `./mvnw -B -pl <module-a>,<module-b> -am test`

准备把本单元写成通过之前，另有一次 `./mvnw -B clean verify`。没有执行的命令不写成通过。

### 验收标准

-

### 交付摘要

报告只写：结论、改动文件、命令和实际结果、未决项、工作区状态。附上结束时的 HEAD。不复述 L0。

### 会话

- 是否需要独立新会话：是 / 否
- 理由：
```

使用说明：

- `当前 Git HEAD` 填写任务开始时的 `git rev-parse HEAD`，不要沿用上一份方案里的旧提交。
- `前置提交` 只列本单元直接依赖的提交。没有则写「无」。
- 一个单元可以改多个文件。不要按单个文件再拆一份快照。
- 下一个验收目标使用新会话，并把本快照的交付摘要放到新会话第一条消息。
