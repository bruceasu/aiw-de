# 平台实现与扩展

## 组件与权威状态

Control Plane 是 Java 模块化单体。构建由根目录 Maven 项目管理，仓库当前声明 Java 25 与 Spring Boot 4.0.8。服务使用 JDBC 与 Flyway，默认支持 SQLite，也可配置 PostgreSQL。员工和个人秘书是独立进程。 [构建配置](../../pom.xml) · [Java 源码](../../src/main/java/me/asu/aidev)

| 模块 | 负责的数据和行为 |
| --- | --- |
| `work` | 任务、前置依赖、就绪状态、角色及技术能力要求、工作目录和结果引用。 |
| `worker` | 员工身份、注册能力、心跳、管理状态、并发和活动租约。 |
| `execution` | 原子领取、租约令牌、Attempt、续租、完成与失败上报、到期恢复。 |
| `workflow` | 工作流定义及执行、Plan 确认与推进、图编排和人工节点；流程记录引用具体任务。 |
| `development`、`software` | 工程评审、验证和 Gate，以及软件交付的原始证据投影。 |
| `approval`、`authority` | 人工审批、代理动作、授权和身份边界。Telegram 可转送审批。 |
| `fleet` | 飞队的容量、任务阻塞分类、调度设置及其历史。 |

平台数据库保存业务状态及其变更。员工持有执行环境，通过协议提交有租约的变化。领取时先筛选就绪和能力，再检查策略、并发与容量，最后用事务将 `READY` 原子更新为 `CLAIMED`。改动排序不会代替领取的并发控制。对于旧式 Run，请同时查看 Run、Fleet 和员工准入；全局容量调整不抢占已有租约。 [Worker Protocol](16-CONTROL-PLANE-API.md#worker-protocol-v1) · [Fleet 调度](16-CONTROL-PLANE-API.md#fleet-scheduling)

任务完成须匹配原员工、任务和租约。报告可用于推动业务流程，或者通过 formal verdict 提出返工。新尝试独立保留，依赖和审核继续引用原来确定的生产者。需要审批时，按 `sourceTaskId` 对照 Gate、结果版本和对应的审批请求。 [工作流执行契约](../WORKFLOW-GRAPHS.md) · [Approval API](16-CONTROL-PLANE-API.md#approval-api)

<a id="persistence"></a>

## 数据与迁移

[V1](../../src/main/resources/db/migration/V1__initial_schema.sql) 建立初始表、外键、索引与初始记录。[V2](../../src/main/resources/db/migration/V2__worker_team_review.sql) 增加员工复盘表及索引，以尝试编号和复盘版本作为主键。复盘只保存人工标注、证据摘要和来源关联，任务报告仍由原执行记录提供。物理删除执行尝试时关联复盘一并删除。已使用旧迁移链的数据库须保留匹配的应用版本和迁移历史。

[V3](../../src/main/resources/db/migration/V3__member_skill_improvements.sql) 增加经理建议和索引。相同问题只能有一条活动建议。草稿保存后，基准内容、候选内容、案例节选、人工标签和来源版本作为快照保留。删除执行记录不会自动清除这些快照，制定数据保留和备份策略时应包括它们。批准只向已有员工 Skill 历史追加版本。详见[经理复盘专项](MANAGER-IMPROVEMENTS.md)。

[V4](../../src/main/resources/db/migration/V4__goal_business_revision.sql) 新增 `goal_business_revision`。一项愿望的业务变更以 `(goal_id, revision)` 为主键按次追加。写入在同一事务锁定所属愿望并核对愿望及业务修订号，保留约定、确认和跟进快照。愿望正文、修订号、任务和模型输入均不随之改变。按各时区的当地日期计算排序时间。愿望软删除后业务记录保留且只读。详见[业务接口](16-CONTROL-PLANE-API.md#goal-business-api)。

工作目录、Git worktree 和共享交接位于数据库之外。数据库保存受平台管理的状态、批准、执行摘要和产物引用；平台注册的附件或文档入库另遵循对应契约。跨员工交接通过固定生产者尝试、SHA-256 和共享引用追溯。 [输出接口](16-CONTROL-PLANE-API.md#worker-task-outputs) · [交接文件](../../workers/docs/worker.md#plan-locations)

默认 SQLite profile 将连接池固定为 1，事务模式为 `IMMEDIATE`。避免在持有连接的 JDBC 回调内嵌套查询。PostgreSQL 共享模式使用数据库锁与事务实现准入，计划多 Plane 部署时按实际环境验证并发和恢复。 [部署与备份](DEPLOYMENT-AND-OPERATIONS.md)

[V5](../../src/main/resources/db/migration/V5__goal_delivery.sql) 按愿望及序号追加[交付记录](TASKS-AND-WORKFLOWS.md#goal-delivery)，外键引用当时的业务修订。写入复用愿望锁，同时核对愿望修订、业务修订和登记条数。核验及登记发送时服务端核对任务、尝试、报告全文及已有产物清单的摘要。平台不读取或验证未登记的外部原件。

## 扩展任务与员工

新增任务类型先明确创建方、前置依赖、必需能力、工作目录和输出语义。需要派生后续任务时，为该类型指定唯一的完成处理入口，在原完成事务内以稳定标识幂等创建后续任务及依赖。后续员工通过相同的领取协议执行。 `EXTERNAL_WORK` 的不同业务主题由 `WorkflowStepCompletedHandler` 分发，恢复授权决策由 `WorkflowRepairDecisionHandler` 处理。

添加员工时，从注册、心跳、领取、开始、续租、丢失租约处理和结果上报实现最小闭环。涉及文件工作时，补上执行位置、产物证据和收尾。接受的角色以既有能力契约为准，仓库亲和使用 `repo:<repositoryRef>`。组件安装与进程环境在组件 README 中维护。 [员工开发指南](../../workers/docs/worker.md#worker-development) · [实例和参考实现](../../workers/docs/worker.md#worker-examples) · [Python 执行链](../../workers/process-python/docs/IMPLEMENTATION.md)

## 验证与文档维护

扩展任务时优先验证依赖就绪、并发领取、重复完成、失效租约和输出回执。迁移单独验证新库、适用旧库、失败恢复及实际目标方言。按当前仓库规则使用定向检查，记录精确命令和结果。源码核对、离线测试和部署验证分别记录。

模块事实以源码和配置为准，运行边界见[身份与权限](../ACTION-PERMISSIONS.md)。详细操作在对应主题维护。移动章节后同步处理 README、组件指南和锚点引用。
