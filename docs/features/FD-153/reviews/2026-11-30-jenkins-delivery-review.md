# FD-153 独立复核

- 来源事件 `FD-153-000004-review-requested`
- 复核会话 `codex-fd153-review-8ad30f04`
- 版本为 FD 修订 4，差异基线 `29c212be`，检查当前工作区中 FD-153 范围内的未提交文件和变更
- 结论为请求修改

## 阻塞发现

1. **高 · 补录队列无法证明该构建由本次提交产生。** [JenkinsDelivery.java](../../../../src/main/java/me/asu/aidev/delivery/jenkins/JenkinsDelivery.java#L155) 补录时将操作员输入的队列交给 `readQueue`。该方法仅比对目标 Job、队列号、构建号和 `RELEASE_REF`。同一个 Job 可以多次发布同一 SHA。若这次请求丢了回执，一个此前在 Jenkins 发起且未被 Plane 登记的同版本构建可以被记录为本次构建成功。现有回执也可能指向 Jenkins 合并过的排队项。请为构建提供本次持久化操作标识，并核对 Jenkins 构建回显的标识与 Git SHA。该发现阻塞验收第 3 条。
2. **高 · 超时转待核对可能让仍存活的提交失去同一 Job 的互斥。** [JenkinsDelivery.java](../../../../src/main/java/me/asu/aidev/delivery/jenkins/JenkinsDelivery.java#L100) 的提交线程持有旧操作快照，并在后续发出远端写入。[刷新与核对](../../../../src/main/java/me/asu/aidev/delivery/jenkins/JenkinsDelivery.java#L139) 单凭 60 秒经过即可转为 `UNKNOWN`，管理员再确认未生效便释放部分唯一索引。若提交线程在发送前停顿，或创建分支的预检读取超时窗口很长，另一个会话可以判定尚无远端变化并开始新操作，旧线程随后仍能发送写入。在发送仍可能发生期间要保留互斥，等发送方确实退出或可证明其发起资格已撤销后才开放核对结案。该发现阻塞验收第 3 条。
3. **中 · 任务详情入口依赖 FD 范围外的未提交改动。** 本次添加的 [JS 入口](../../../../src/main/resources/static/ui/workflows.js#L1095) 位于 `renderTaskSummary`，[模板入口](../../../../src/main/resources/templates/ui/workflows.html#L167) 位于新增的 `data-wf-task-result`。比较基线中没有这两个承载点。若只交付 FD-153 改动，不能在基线中接入入口；若把整个混合 hunk 纳入 FD，则交付会夹带旧工作。请将入口放在基线已存在的任务控件，确保可独立交付。该发现阻塞验收第 4 条的页面入口。

## 验证证据

- 静态追踪了控制器及会话、角色、CSRF 拦截，Jenkins 客户端固定 URL 范围，操作持久化和状态转换，迁移索引，以及任务入口和恢复界面。检查中未发现当前 API 可绕过会话权限或把 API Token 发给任意回执地址的路径。
- 阅读了测试源码和 Maven Surefire 现有报告。报告为 4 项通过，覆盖建立后登记、不自动触发构建、重复请求、活动操作拦截、位置校验、持久化待核对和成功后的人工核实。测试替换了 Jenkins 客户端，不涵盖真实 HTTP/XML，现有用例也没有覆盖生命周期并发和未知回执与原操作绑定。
- 复核实际执行 `aiw fd show`、`aiw fd claim`、`git rev-parse`、`git status`、限定文件的 `git diff` 和静态内容读取。
- 隔离项目的两条员工任务没有运行证据。真实 Jenkins、部署、浏览器操作和 PostgreSQL 本轮未运行。
