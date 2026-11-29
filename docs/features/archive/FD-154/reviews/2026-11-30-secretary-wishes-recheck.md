# FD-154 修复複验

- 结论：Changes requested
- 评审会话：`codex-fd154-review`
- 来源事件：`FD-154-000006-implementation-ready`
- 比较基线：`29c212be0d354a089b7ccc6fc6513c01e203b8a9`，复验该事件交付的工作区差异。

## 发现

1. **P2 · 不同问题重用答复请求 ID 会串写正文。** `DiscussionBoard.java:204` 使用 `secretary-wish-<请求 UUID>` 创建 BBS 帖子。若已答复的 Q1 使用请求 R，后续对当前 Q2 再使用 R，现有校验只核对当前问题的 answerId。旧帖冲突被 `:271` 忽略，`:145` 随即把 Q2 标记已答并链接 Q1 正文。用户确认的 Q2 正文未写入。请在同一主题的事务锁内拒绝原请求跨问题复用，并保留相同问题、相同请求、相同正文的幂等响应。

## 首轮三项复验

- 通过。状态查询和评估只读取当前愿望版本的澄清，答复持有愿望及主题锁并再次校验当前版本的问题。
- 通过。删除对话时清除未发送预览。其他投影从当前和历史本地记录移除正文、标题与会话键，原始请求及回执仍可从界面核对。
- 通过。跟进保存同一绑定方法，身份和后续请求共用一个连接，响应再次核对愿望 ID。

## 验证与交付边界

执行 `aiw fd claim`、`git status`、`git diff`、`git ls-files`、`git show`、`rg` 和 `Get-Content`。静态核对 Python 两个定向回归的测试断言，编译、语法检查和两项定向回归通过来自实现交接，本轮没有重跑。浏览器、真实经理模型与 Worker 验收未进行。

`SecretaryWishes` 编译依赖工作区尚未跟踪的 `GoalManagerAdvice.java`，进度和落库运行依赖 `V8__goal_manager_advice_history.sql`。即使仅交付本功能，这两项也须先行或同批提交。浏览器侧的经理评估若也要在秘书内可见，需随同交付 `GoalController.java` 中已存在的经理历史写入调用。现有 `DiscussionBoard.managerClarification` 和 `answers` 方法在 HEAD 已有，其他讨论区删除改动与经理推理错误诊断改动未发现本功能的编译依赖。

