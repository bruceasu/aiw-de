# FD-155 独立复审

- 结论为 Changes requested。
- 来源事件为 `FD-155-000004-review-requested`，复审会话为 `codex-fd155-review-c91e`。
- 基线为 `deeab8f0eafaa23c53968e1e8384b18315ae5886`，复审针对申请时的 FD-155 工作区改动。

## 发现

1. **P2 · 愿望任务回执可串到同账号的普通执行。** `WorkflowRuns.java:418` 和 `:445` 的普通工作流及任务启动接受调用方提供的执行请求 ID，仅禁止已有的内部前缀。愿望请求在 `:468` 派生成普通 UUID，`:518` 按同账号和该 UUID 读取执行，没有验证执行属于愿望派工渠道。若同账号已有普通执行使用此键，`SecretaryWishes.java:104` 会在派工确认和项目授权检验前直接返回该普通执行，原愿望因此会展示其他文件与报告。请保留仅内部可用的愿望执行键命名空间，并在普通启动入口拒绝它。A05 的消费及关联字段仍为 `VARCHAR(36)`，应继续使用独立的 36 字符 UUID，避免只在 SQLite 通过。
2. **P2 · Plane 审计将通用 Agent 标为秘书。** `ExecutionGuard.java:93` 记录 `EXECUTION_POLICY_SECRETARY_WISH` 并同时保存对应 Agent ID。稳定合同 `openspec/specs/secretary/spec.md:7` 明确要求 Plane 审计事件不得标识 Agent 为秘书，平台可以替换此客户端。请以通用 Agent 项目授权事件记录来源。`BusinessActionPermissions.java:161` 的动作理由也可使用通用业务语义。
3. **P2 · 已接受的长愿望无法派工，准备页仍提供确认。** `GoalProposals.java:56` 支持 16000 字符的愿望正文，`SecretaryWishes.java:117` 又追加经理建议和已答澄清。`WorkflowRuns.java:510` 将完整结果限为 8000 字符。正文达到 8000 字符的合法愿望一旦加上建议就会在确认后失败。界面只收到通用无效输入，原对话无法判断如何修正。请在显示可派工状态前用与派工相同的冻结输入及限制验证，并显示可操作的阻塞原因，或采用现有受限资料通道保留完整输入。

## 已核对的证据与限制

静态核对机器路由与个人会话、原愿望回执与 Agent 归属、逐次确认及项目 ID、A05 父权限与 Plan 绑定关系、执行策略写权限和审计、仓库与交付读取范围，以及当前工作区差异。联调脚本包含无确认及错误项目拒绝、原愿望的外来 Agent 拒绝、同一确认重放、真实 Python Worker 修改和独立回归检查。已有输出记录同一隔离执行完成、返回 `order_totals.py` 及一个通过的回归用例。

复审实际执行 `aiw fd claim FD-155 FD-155-000004-review-requested --session codex-fd155-review-c91e`、`git status --short`、`git rev-parse HEAD`、`git diff`、`aiw fd show FD-155`、`Get-Content` 和 `rg`。本轮未执行编译或联调。联调由实现会话运行，经理和生成模型使用本机固定输出。浏览器、真实模型、真实项目和可选的 Windows 检查命令未验证。
