# 任务入口与执行核心清理

## 源码审查

| 处理 | 依据 |
| --- | --- |
| KEEP | `WorkTaskService` 建立任务和固定依赖，`DependencyResolver` 在前置任务完成后释放任务。Worker 领取、尝试、租约、停止回执和结果由同一套服务记录。 |
| SIMPLIFY | 原「简单任务」入口在 `WorkflowRuns.simpleWithImages` 建立单节点执行。新增独立文字任务入口直接复用现有 Task 服务。每个独立任务分配自己的交付位置。 |
| REMOVE | `workflow.graph` 负责持久化图版本、Region、Activation、GOTO、循环及运行时修改。其软件交付汇总完全依赖图来源。保留原 Task、Attempt、Guard 和 Handoff 记录，以及工具审批、人工答复使用的固定来源和交付摘要。 |

控制台统一使用 `/ui/tasks`，旧任务页和工作流编辑器已移除。Graph Engine 和工作流定时安排也已移除。现有 `WorkflowRuns`、Flexible Plan 及外部工作流入口仍待拆分。它们承载业务派工、秘书委派、共享工具授权、必需检查和受控编码等调用。当前任务入口支持文字任务和独立工作目录中的受控文件交付。独立工作目录任务可以附带固定的必需命令检查，审批和接续仍使用现有 Guard。共享工具版本授权及工作区预算已接到 Task。其他旧 Plan 专用的审批和编排场景仍待拆分。Agent 工厂管理角色、Skills 和验收要求。新建普通任务时可以选择一个本账号的在用角色，也可以从工厂打开预选角色的任务表单。任务保存角色版本、职责、验收要求，并随领取发放当时的 Skills 与参考资料。暂停接单会阻止新领取。任务交付后，在工厂角色的「员工复盘」核对 Worker 报告并记录人工验收。复盘中的经验可加入角色草稿，经保存后用于后续任务。角色提供的内容不授予工具、工作区或预算权限。具有强制模型配置范围的角色暂不能用于普通任务。「模型与连接」单独管理 Plane 使用的运行配置。Worker 由各自部署独立启动并注册，在「员工」页面查看在线状态和管理接入凭据。Flyway V4 增加任务与角色版本的绑定表，已有迁移文件照常校验。

## Task API

秘书侧接入见[秘书任务对接规格](SECRETARY-TASK-INTEGRATION.md)。

启动命令为 `.\scripts\startup.bat` 或 `bash scripts/startup.sh`。在控制台打开「任务」，或在目标详情打开相关任务。接口沿用控制台会话和操作员权限，写请求使用该会话的 `X-CSRF-Token`。通过同一账号提交的独立任务可以互相依赖。关联愿望的任务只可依赖该愿望下的任务。

| 方法与路径 | 用途 |
| --- | --- |
| `GET /api/tasks` | 列出当前账号可见的任务及历史执行中的任务记录 |
| `GET /api/tasks?goalId=<id>` | 列出本人目标下的任务 |
| `GET /api/tasks?execution=<id>` | 查看本人历史执行关联的任务 |
| `GET /api/tasks?view=console` | 保留相同筛选，另返回当前尝试的租约、心跳及执行进展，供控制台使用 |
| `POST /api/tasks` | 创建任务，可提供 `requestId` 去重及 `memberId` 选择角色。管理员可指定 `workspace: true`。本机控制台可再提供 `workingDirectory` |
| `GET /api/tasks/{id}` | 查询任务、角色版本、前置任务、最近 100 个尝试、结果和交付引用 |
| `POST /api/tasks/{id}/manager-acceptance` | 提交当前 `version`，由已配置的经理核对该次交付，保存验收结论 |
| `POST /api/tasks/{id}/corrections` | 提交原任务 `version`、`reason` 与新任务 `task`，为需要修正的交付建立一条可追踪的修正任务 |
| `POST /api/tasks/{id}/retry` | 提交当前 `version` 和 `reason`，可选 `instruction`（最多 64 KB，按 UTF-8 字节计），替换任务详情返回的 `editableInstruction`。下次领取建立新 Attempt |
| `POST /api/tasks/{id}/cancel` | 提交当前 `version` 和 `reason`。已领取的任务等待员工确认停止 |

```json
{
  "requestId": "8fad59df-bd28-41ba-9b41-b05c889d433b",
  "memberId": "member-00000000-0000-0000-0000-000000000001",
  "instruction": "Review the requirements and record gaps.",
  "acceptance": "List missing decisions and cite their source.",
  "dependsOn": [{"value": "task-previous-task-id"}]
}
```

可省略 `goalId`、`memberId`、`acceptance` 和 `dependsOn`。外部调用方建议保存 `requestId`，断线后用同一请求内容重送。依赖指向已存在的任务，在创建后固定。执行完成与业务验收分开，`REPAIR_REQUIRED` 仍可作为审查任务的有效结果。运行中失联的未知结果需要先核对。Task 查看接口返回交付路径和摘要，接收员工凭授权的上游结果读取清单。

### 秘书直接创建普通任务

Plane 与秘书已确认首版交接范围。用户在秘书中明确交办且该秘书的 `TASK_CREATE` 授权有效时，Plane 直接创建普通文字 Task，用户在秘书中跟进进度和结果。图片、文件、角色、目标和前置任务留待后续对齐。

- [x] Plane 复用专用 Agent 凭据、配对与启用状态、当前 boot、Owner 绑定和 LOCAL／mTLS 传输校验。首次创建时检查 `TASK_CREATE` 的归属、有效期和用量，复用普通 Task 调度。
- [x] Plane 提供创建、按任务 ID 跟进和按原请求 ID 核对接口。任务、请求摘要、回执和授权计次在同一事务保存。具体接口与错误见 [Agent 普通文字任务](CONTROL-PLANE-API.md#agent-普通文字任务)。
- [x] 秘书的新派工统一使用普通 Task API。Plane 尚未声明 `capabilities.ordinaryTasksV1: true` 时，秘书暂停提交并提示需要支持该接口的 Plane。旧委派回执供只读跟进。普通 Task 请求超时或结果未知时按原 `requestId` 对账，Plane 或 Agent 变化时暂停自动恢复。
- [ ] 两端联测授权后直接派工、权限拒绝、丢失回执后只创建一次任务、Plane 未声明支持时暂停提交，以及历史委派回执的只读跟进。

`workspace: true` 由管理员明确授权。Plane 冻结可用的文件读写、搜索和模型能力。本机控制台可通过 `workingDirectory` 指定已有目录的绝对路径，留空则自动分配独立目录。任务创建时依赖必须已经完成。已审批接续的依赖使用最终执行的结果。部署使用 `AIW_EXECUTION_ACCOUNTING_MODE=enforce` 时，工作区任务必须提交完整 `budget`，含总时间、任务数、总费用、单次时间及费用额度和计价快照。任务、审批接续和重试共用原预算；增加额度走既有人工审批入口。普通文字任务未接上强制模型预算，因此强制模式下仅预算化工作区任务可添加共享工具。`record-only` 模式只记录用量。任务详情列出实际变更文件、检查结果、报告及交接。可传 `requiredChecks`，使用现有 Guard 的固定命令格式（`id`、`argv`、`cwd`、`permissionProfile`、`timeoutMs`、`outputBytes`、`memoryBytes`、`processLimit`）。命令由支持相应审批模式的 Worker 执行。拒绝审批后可取消等待中的任务。通过审批会继续使用原工作目录，接续任务保留自己的 Attempt 和交付记录。

## 新建任务界面

任务说明与验收条件合成一份 Markdown，合计最多 64 KB（65,536 个 UTF-8 字节，含分隔标题）。可将篇幅按任务需要分配给两栏。

管理员从任务表单新建任务时，默认使用可读写工作区，由已接入的受控 Worker 执行。Plane 和 Worker 在同一部电脑时，可在「工作目录」粘贴已有文件夹的完整路径，员工直接在该目录工作并交付文件。留空则在领取时自动分配独立目录。Windows 本机管理员可从任务详情点击「打开工作目录」。分析或报告任务可以切换为只读。说明里的路径不会改变写入范围。

任务详情的「执行日志」按执行记录显示 Plane 已接收的模型、工具、验证和交付事件。运行期间自动更新，重试后可以切换到上一条执行记录。未上报详细事件的 Worker 仍会显示 Plane 记录的开始和结束状态。

本机 Coding Agent 的租约过期后，经理会核对原执行。如果证据确认模型因超时停止，且本次执行只有模型和读取操作，经理会自动关闭该次执行并保留未知用量。存在未确认的写入、命令、外部操作或缺少停止证据时，经理保留执行现场，不会自动重跑。

Plane 暂时无法连接时，Coding Agent 和 General Agent 会暂停领取并重连。进行中的执行按原有租约和操作收据处理；重连不会重发结果或重放未确认的外部操作。

点击任务列表中的任务，打开详情弹窗，以只读 Markdown 查看任务说明及员工报告。任务明确报告失败后，可点击详情标题旁的铅笔图标，在编辑弹窗修改原有说明和验收条件，填写操作理由，再点击「保存并重试」。系统保留任务编号、之前的执行记录，以及附加的工作区限制和角色说明。

任务详情分开显示最后心跳、最后记录的进展、当前操作和租约到期时间。控制台定时更新活动任务。租约过期时，列表和详情显示「中断，待核对」。原执行记录保留，已有的停止确认和操作对账规则继续生效。

员工提交报告后，点击「交给经理验收」。经理核对任务要求、员工报告和已有检查回执，记录「已验收」「需要修正」或「证据不足」。验收结论与员工报告分开保存。需要新工作区的修正使用有独立授权的关联任务；旧任务详情保留修正任务入口。

在「任务」页点击「新建任务」，先填写说明和选填的验收条件，再按需打开「高级设置」。前置任务可逐项移除或清空，任务提交后才固定依赖。任务说明和验收条件使用本机部署的 Cherry Markdown 编辑器，默认使用单栏编辑，可在工具栏切换到预览、双栏或全屏。工具栏也提供 Mermaid 图种模板、Markdown 导入和下载，以及图形画布入口。Mermaid 优先显示 Archyne 从本机画布导出的图，普通图导出不成功时使用 Mermaid 自带的预览。含 Archyne 手动布局的图在导出失败时提供对应的画布入口，以免显示与草稿不同的位置。点击「图形画布」可在 Archyne 选择一段 Mermaid 或新建图，拖放形状并用「写回草稿」保存选中的图块。关闭画布会丢弃尚未写回的修改。保存给任务的是 Markdown 原文。仍可下载与导入 `.md` 文件，用本机编辑器编辑。

工作区命令检查填写程序、逐行参数、相对工作目录和超时秒数。`commandApprovalMode` 默认为 `ALWAYS`，每次运行前由任务所有者审批。`RISK` 仅自动放行 `python --version`、`git --version`、`rg --version`、`node --version`、`java -version`，测试、构建和其他命令仍需审批。`NEVER` 在创建任务时授权所有列出的固定命令，运行时无需逐次批准。使用预授权命令时，Worker 必须声明 `preauthorized-command-checks-v1`。租约、预算、命令参数和执行回执仍由 Guard 核对。

任务预算用分钟和常用计价单位填写总额及单次上限。在「计价快照」填写实际模型费率，金额转换由页面处理。每个必需命令检查自动预留一次审批接续，可在计价快照中增加额外接续次数。典型短任务可先用单次 15 分钟、总计 45 分钟，再按模型实际费率和可接受的花费确定费用上限。

## Skills 目录

控制台使用 `/api/skills` 管理可版本化 Skills。`/api/skills/builtin` 列出内置 Skill，`/api/skills/{ref}/versions` 读取版本，`/api/skills/manager-review` 送经理评审。接口沿用操作员会话和写入 CSRF 校验。

## Worker Protocol 变化

- 保留 Worker Protocol v1 的 Register、Heartbeat、Claim、Start、Complete、Fail、Stop Acknowledgement、Drain、Offline 和 Handoff 路径。Worker 凭据、租约和写入校验沿用现有机制。
- 独立文字任务是 `EXTERNAL_WORK`，能力至少为 `general-work` 和 `skill-files-v1`，`skillRef` 为 `general-work`。新任务的 `subjectType` 为 `user-task` 或 `goal-task`。现有 `planId` 字段在此类领取响应中为任务 ID，供已有 Handoff 代码识别执行范围，无须查询计划记录。已完成的依赖通过 `inputs` 传递。
- 角色任务仍使用现有 Claim 结构。发放冻结的 `skillFiles` 和 `referenceMaterials`，有角色参考资料时要求 `task-materials-v1`。Worker 照常提交 `report` 和 `handoff`；人工复盘使用对应的 Attempt。
- General Agent 可使用现有 TypeScript Worker 的文字任务路径。共享交付位置须在员工的允许根目录内，且 Plane 和 Worker 的存储 ID 相同。文字任务没有开启文件写入、命令、图片或凭据委派。未启用强制预算时，管理员可为支持共享工具的员工明确授权。
- Coding Agent 可领取独立的 `workspace-work` 任务。Claim 沿用现有 Guard、工作目录及 Skill bundle。Guard 的 `planId` 字段在此模式表示 Task ID。必需检查要求 Worker 声明 `required-command-checks-v1` 和 `guarded-command-v1`。开启 `AIW_GUARD_COMMAND_ENABLED=true` 后，已配置的受控 Coding Agent 会在启动时检查命令适配器，Codex host-actions 模式亦可使用。新任务可用 `sharedTools` 指定确切的 `id` 和 `revision`，Worker 需声明 `shared-http-tools-v1`。任务详情可撤销授权、读取操作回执及核对结果未知的调用。Worker 在租约有效时才能发起新调用。
- 删除 `POST /api/r1/authority/workflow-graphs/{read,change,decide,recommend}` 和 `POST /api/r1/authority/software-development/read`。原软件交付汇总是图的只读视图，正式任务交付与审计记录仍可按原授权读取。
- 删除 `/api/r1/workflows/schedules` 定时安排入口和界面。已派发的执行仍以原记录为准。

## 数据库

空数据库从 [V1](../../src/main/resources/db/migration/V1__initial_schema.sql)，初始化 Task、Attempt、Handoff 和审计等现行结构。新结构省去六个图元数据表及工作流定时安排表。原库的保留及新库配置见[数据库初始化与备份](DEPLOYMENT-AND-OPERATIONS.md#database-upgrade)。
