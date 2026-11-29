# FD-154 独立复审

- 结论：Changes requested
- 评审会话：`codex-fd154-review`
- 来源事件：`FD-154-000004-review-requested`
- 比较基线：`29c212be0d354a089b7ccc6fc6513c01e203b8a9`。评审对象为申请复审时的 FD-154 工作区改动（含新增 `SecretaryWishes.java`）。

## 发现

1. **P2 · 旧版本的澄清仍可阻塞经理或被回答。** `src/main/java/me/asu/aidev/software/SecretaryWishes.java:54` 和 `:64` 通过 `DiscussionBoard.wishQuestion` 取整个愿望最新的一条问题。该查询只按 wish ID 定位，经理问题 ID 已包含产生它的愿望版本（`DiscussionBoard.java:180`、`:220`）。Plane 编辑愿望后，旧版未答问题依然出现并阻止评估。答复使用新版愿望的 revision 和旧问题 ID，可通过两层现有校验，违反“过期问题不能代答”。请用问题来源版本对状态查询、重新评估以及事务中答复校验执行一致约束。
2. **P2 · 永久删除对话后仍保留未送出的私人内容。** `personal-secretary/selected_goals.py:21` 将消息原文副本保存在与工作绑定的 `SELECTED_GOAL` 决策。现有 `personal-secretary/store.py:260` 的删除清单未包括此类，导致永久删除后，用户仅预览、从未确认公开的文本仍留在当前记录、历史及后续备份中。请清除已删除对话的未发送预览。对需对账及已发送的记录，区分并保留核对所需数据，与现有“平台回执会保留”的说明一致。
3. **P2 · 慢速经理评估的身份检查和发送可能经由不同连接。** `personal-secretary/main.py:257` 将评估放到共享锁外，合理避免阻塞聊天，但 `personal-secretary/selected_goals.py:101` 在身份检查前后分别解析可变 `PlatformConnection` 的请求方法。并发配置连接可在两次调用之间更换后端，如 `personal-secretary/platform_setup.py:297`，发送因此不一定指向经原回执核对的实例。请在同一次操作中固定用于身份探测和正式请求的 transport，并维持同一 owner/worker/instance 校验。

## 检查与交付风险

静态走查私人会话登录、CSRF、选定内容确认、提案提交与查询、机器路由、回执与 owner/worker 作用域、调度超时、愿望版本和讨论落库。正常提案提交前保存本地确认快照，发送结果未知沿用原请求查询。平台账号和进程检查继续生效。未发现附加的无关改动被归入这次复审。

实际执行 `aiw fd claim FD-154 FD-154-000004-review-requested --session codex-fd154-review`，及 `git status`、`git diff`、`git rev-parse`、`git log`、`Get-Content` 和 `rg` 静态取证。编译和语法结果来自 FD 的实现记录，本轮未重新执行。浏览器、模型、Worker 和数据库迁移未运行。

交付依赖当前工作区的经理建议历史服务及 V8 迁移。它们仍未纳入基线，应在本功能交付前或同批交付验证，避免编译或状态查询依赖缺失。真实任务执行结果回传仍在本 FD 范围外。

