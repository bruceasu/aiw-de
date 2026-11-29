# FD-157 独立复审

- 结论：退回 Worker 修复
- Reviewer 会话：`codex-fd157-review-732b`
- 来源事件：`FD-157-000004-review-requested`
- 比较基线：`20739f83da24289f39f0ab67028e6d5283683ec7`，复审 FD 修订 4 对应的工作区差异。

## 发现

1. **P2，愿望提交动作超过既有 Authority 正文上限。** `openspec/specs/control-plane-api/spec.md:69` 要求 Authority 动作正文最多 32 KiB。`src/main/java/me/asu/aidev/software/GoalProposals.java:15` 与 `src/main/java/me/asu/aidev/software/SoftwareDevelopmentController.java:17` 将既有 `/api/r1/authority/goal-proposals` 动作上限改为 3 MiB，`personal-secretary/platform_client.py:178` 向同一路由发送 Base64 正文。一份 32 KiB 的普通日志编码后就超过动作上限。请将附件正文放进独立、受同一 Agent 与清单约束的有界传输，或使用各自低于 32 KiB 的分块动作。业务提交继续携带原始愿望清单摘要，确认文件齐全后在同一事务落库。

## 其他核对

- 当前 Java 与 Python 路径会在保存前核对数量、长度、SHA-256。回执查询仍按 Owner、Agent 和请求编号约束。Spring 提案事务包住愿望、附件和回执。SQLite 定向测试覆盖带附件提交、变动拒绝、精确字节、回执重查和重复提交；测试直接构造服务，运行证据未覆盖后续附件写入失败时的 Spring 回滚。
- 命令提示只读取相同 Owner 与同一计划的有效待审命令。新页面复用现有 Plane 登录会话、CSRF、审批角色和精确审批绑定。审批页面查询按当前登录账号及计划编号过滤，决定仍经既有服务核对 Owner、修订、绑定摘要与 Worker 已停止的状态。Qt 按既有外链机制用系统浏览器打开该页面。
- 实际执行 `aiw fd show`、`aiw fd claim`、`git status`、`git rev-parse`、`git diff`、`git diff --check`，以及用 `rg`、`Get-Content` 核对调用路径、规格与本地测试报告。工作区 diff 静态检查通过，仅有 CRLF 转换提醒。复用 FD 记录的离线编译与 `SecretaryWishIntakeTest` 结果，JUnit 报告为 1 项通过。本轮未重新运行编译或测试，未启动浏览器、Plane 或 Worker，也未核对实际 Windows 命令续接。
