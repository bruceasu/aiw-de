# FD-155 独立静态複验

- 结论为 Verification passed。
- 来源事件为 `FD-155-000006-implementation-ready`，复审会话为 `codex-fd155-review-c91e`。
- 基线为 `deeab8f0eafaa23c53968e1e8384b18315ae5886`，複验对象为该事件对应的工作区修正。

## 结果

1. 普通工作流及任务启动共用保留请求键检查，拒绝 `agent-project:`。项目执行和回执读回使用同一保留键，A05 消费和绑定保留独立的 36 字符 UUID。普通任务的 422 拒绝由隔离样例验证，普通工作流入口由静态检查覆盖。
2. 项目授权改用通用 Agent 事件 `EXECUTION_POLICY_AGENT_PROJECT_CONFIRMED`，A05 理由使用通用 Agent 描述。审计可继续追溯实际 Agent 标识。
3. 较长的指令进入冻结资料，保留完整内容和 SHA-256，Worker 获得显式读取指令。隔离脚本断言实际 Worker 先在检索回执中取得仅出现在长愿望末尾的标识，再用编辑能力完成变更。最终回执列出 `order_totals.py` 和未配置检查的状态，独立折扣回归通过。

## 证据与限制

复审实际执行 `aiw fd show FD-155`、`aiw fd claim FD-155 FD-155-000006-implementation-ready --session codex-fd155-review-c91e`、`git rev-parse HEAD`、`git diff`、`Get-Content` 和 `rg`。本轮未执行编译或联调。实现会话的复验证据位于 `target/fd155-wish-pzndaefn`。浏览器、真实模型、用户项目及可选 Windows 执行审批未验证。
