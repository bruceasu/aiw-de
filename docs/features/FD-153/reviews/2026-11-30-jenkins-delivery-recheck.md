# FD-153 独立复验

- 来源事件 `FD-153-000006-implementation-ready`
- 复验会话 `codex-fd153-recheck-9b5e2f8a`
- FD 修订 6，差异基线 `29c212be`，复验当前工作区对首轮三项发现的修复
- 三项代码修复通过复验。FD 验收仍待两条隔离样例工单的员工执行证据。

## 复验结果

1. Jenkins 触发带上已持久化的操作编号及固定版本，登记与触发都检查参数名称。读取构建时比对 Job、队列、Build 编号、操作编号和 Git SHA。已通过的测试包含拒绝同 SHA 的旧队列回执。 [客户端](../../../../src/main/java/me/asu/aidev/delivery/jenkins/JenkinsClient.java#L105) · [构建与回执](../../../../src/main/java/me/asu/aidev/delivery/jenkins/JenkinsDelivery.java#L130)
2. 发送方仍存在时，等待时间不会改变 `SUBMITTING` 状态和 Job 互斥。持久化发送方的主机、进程号和启动时间，同主机同进程命名空间下才自动判定已停止。存活但记录过时的发送方有现有测试覆盖。部署范围保持在该试点约束内。 [互斥恢复](../../../../src/main/java/me/asu/aidev/delivery/jenkins/JenkinsDelivery.java#L153) · [覆盖互斥的测试](../../../../src/test/java/me/asu/aidev/delivery/jenkins/JenkinsDeliveryTest.java#L112)
3. Jenkins 链接已挂接在原有执行模板和 `controlButtons(data)` 调用路径。新版结果区存在时移动链接，原模板保持可独立渲染。核对了相对基线的入口差异，FD 的 Verification 另记录了 Worker 的独立应用检查。 [任务入口](../../../../src/main/resources/static/ui/workflows.js)

## 验收缺口及证据

FD 的 Acceptance 第 1 条要求通过员工实际执行两项隔离项目工单，并保存变更、检查和 Bug 前后证据。当前包含样例、任务输入和预设断言。FD 明确记录这两项执行尚未开展。代码复验和 Jenkins 替身测试可以确认修复，工单执行仍需留在待验收状态。真实 Jenkins、实际发布、浏览器和 PostgreSQL 本轮也未运行。

复验执行 `aiw fd show`、`aiw fd claim`、限定路径的 `git diff`、`git rev-parse`、`git status`、`rg` 与已有测试报告读取。现有 Surefire 记录为 5 项通过。复验会话未运行测试、构建或网络请求。
