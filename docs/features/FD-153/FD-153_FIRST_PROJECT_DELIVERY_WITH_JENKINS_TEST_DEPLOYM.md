# FD-153：项目开发交付与 Jenkins 测试环境发布

**Status:** In Progress
**Revision:** 7
**Review policy:** Independent
**Priority:** Medium
**Evidence policy:** Markdown

## Problem

当前任务可以基于固定工作区修改文件并交付执行证据。操作员还需要把确认后的源码版本交给 Jenkins 构建和发布，并从任务查到对应的队列、Build 和测试环境结果。已有 Jenkins Job 和新项目首次配置都要覆盖。

## Options and decision

复用现有任务、验收条件、工作区和交付记录。在 Plane 增加 Jenkins 专用操作，使用后台配置的地址、测试目录、授权仓库和凭据。管理员登记已有 Job 或从 Git 中的 Jenkinsfile 创建 Pipeline Job。操作员从已完成任务确认固定 Git 提交，或确认当前任务输入所对应的、已供 Jenkins 检出的提交。用户确认创建与触发后才发出外部写请求。

## Solution

- 首期每个 Plane 配置一个 Jenkins 连接、一个已存在的测试资料夹、一份允许的 Git 仓库配置和一个固定环境。Jenkins 凭据只从服务配置读取，只有管理员能登记或创建 Job。Git 凭据通过配置好的 Jenkins 凭据 ID 引用。
- 目标按登录账号保存。登记时查询指定 Job。创建使用固定 Pipeline SCM 配置，用户确认 Job 名称、仓库、分支与 Jenkinsfile。创建和首次构建有独立回执。
- Plane 为每次操作保存确认人、请求标识、目标、任务、固定版本与状态。相同请求标识和输入返回原操作。同一个 Job 只允许一个未结算的写操作。发出请求前持久化意图与发送进程身份。接收不到回执时保留原记录；仍可能发出请求的进程保持锁定，同主机及进程命名空间内确认原发送方已退出后可进入恢复。跨主机或无法判定时继续锁定。
- 现有和新建 Job 均需要声明 `RELEASE_REF`、`AIW_OPERATION_ID`。查询及补录均核对准确的 Job、队列、Build、提交和本次操作标识。管理员可在验证未执行后记录证据，结束未知状态。
- 发布只有在构建成功并取得匹配版本的健康证据后才标为已验证。首版由操作员核对配置的目标环境并在 Plane 记录版本和证据引用。任务详情提供发布入口，Jenkins 页面展示记录。

## Scope

试点只发布到测试环境，仅配置好的仓库和任务目标。涉及外部连接凭据、认证、审计、迁移与并发状态，因此在交付前独立复审。定时巡逻、数据分析及培训见总计划的后续阶段。

## Work items

- [x] 1.1 复用任务执行通路，定义隔离样例、任务输入与两类交付的验收证据。
- [x] 1.2 实现 Jenkins 连接、已有 Job 登记、确认后创建 Pipeline Job，以及对同名和未知创建结果的处理。
- [x] 1.3 从已完成任务触发固定 Job，持久化回执、查询该次 Build、核对超时和发布结果。
- [x] 1.4 提供操作员可使用的页面和配置说明。

## Acceptance

1. 隔离项目各完成一次需求修改和 Bug 修复。交付有文件变更、目录与检查记录。Bug 有可重复的前后结果。
2. 模拟 Jenkins 可读已有 Job，可在测试资料夹创建 Pipeline。重复请求和同名 Job 不产生第二次写入，创建不自动发起构建。
3. 操作员确认完整版本后，触发返回 Queue ID 或待核对。能通过 Queue ID 查询固定 Build，区分排队、失败、构建成功与发布已核实。重启或请求结果不明时不会自动重发外部写请求。
4. 已完成任务可以访问本账号的发布记录。其他账号和未获授权角色不能读取、创建或触发相应操作。

### 隔离项目任务

将 [隔离样例](../../../tests/fd153/order_totals.py) 复制到两个独立的临时工作目录。各从原样例开始，方便区分需求开发和缺陷修复的证据。测试自带验收断言。

| 工单 | 输入给员工的任务说明 | 验收命令 |
| --- | --- | --- |
| 需求 | Charge 500 cents for shipping below 5000 cents. Shipping is free at 5000 cents or more. Keep the discount function unchanged. | `python order_totals.py PilotAcceptance.test_shipping_requirement` |
| Bug | A 500-cent order with an 800-cent discount returns -300 cents. Show the failure first. Make the amount due zero when the discount is larger than the subtotal. Keep normal discounts unchanged. | `python order_totals.py PilotAcceptance.test_discount_bug` |

## TODO

- 用户已确认先用隔离样例。当前缺两条样例工单的实际 Worker 运行证据，FD 保持 In Progress。真实 Jenkins、项目工单和发布环境联调留待单独验收。
- 真实联调留待试点环境就绪，届时确认 Jenkins 版本、Job 或测试目录、测试环境证据来源、实际项目与工单。
- Flyway `V8` 经理建议历史迁移来自前一项本地修改。上线包含 `V9` 的版本前，核对目标库已应用 `V8`，或将两项迁移按序随同一版本发布。

## Verification

- `mvn -o -Dmaven.repo.local=D:/.m2/repository -DskipTests compile` 通过。
- `mvn -o -Dmaven.repo.local=D:/.m2/repository -Dtest=JenkinsDeliveryTest test` 首次因测试替身的通配符泛型编译失败。修正测试后通过，4 项使用内存 SQLite 与 Jenkins 应答替身，核对建立登记、幂等、活动操作拦截、队列位置校验、构建与发布状态分离，以及丢回执不重发。未发出 HTTP 请求。
- [独立复核](reviews/2026-11-30-jenkins-delivery-review.md)请求修改，发现同版本旧构建可误归因、超时可提前放开写入和任务入口依赖旧的未提交改动。已使用操作标识关联 Jenkins 构建、用发送进程生命周期决定恢复，并将入口移到已有执行控件。相同 Maven 测试命令复验通过 5 项，包括拒绝同 SHA 的旧操作回执及过时但仍有活跃提交方时保持互斥。独立应用到 HEAD 的入口差异检查、`node --check` 和 `git diff --check` 通过。
- 隔离样例及两条任务输入已保存，未用 Worker 跑这两条任务。真实 Jenkins、真实发布和浏览器端验收待环境。
- [独立复验](reviews/2026-11-30-jenkins-delivery-recheck.md)确认三项代码修复通过，未发现新的代码阻塞。事件 `FD-153-000007-changes-requested` 保留验收第 1 条的实际执行证据待补，FD 尚无整体验收通过或归档记录。

## Sources

- [总体推进计划](../../PRODUCT-ROADMAP.md)
- [首期计划](../../PHASE-1-DELIVERY-PLAN.md)
- [Jenkins API 调研](../../research/jenkins-test-environment-api-2026-11-30.md)
