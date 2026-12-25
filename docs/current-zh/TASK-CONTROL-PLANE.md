# 任务入口与执行核心清理

## 源码审查

| 处理 | 依据 |
| --- | --- |
| KEEP | `WorkTaskService` 建立任务和固定依赖，`DependencyResolver` 在前置任务完成后释放任务。Worker 领取、尝试、租约、停止回执和结果由同一套服务记录。 |
| SIMPLIFY | 「任务」页直接调用 Task 服务创建普通任务。每个独立任务分配自己的交付位置。 |
| REMOVE | `workflow.graph` 负责持久化图版本、Region、Activation、GOTO、循环及运行时修改。其软件交付汇总完全依赖图来源。保留原 Task、Attempt、Guard 和 Handoff 记录，以及工具审批、人工答复使用的固定来源和交付摘要。 |

控制台统一使用 `/ui/tasks`。旧 Workflow、Flexible Plan 及外部工作流的创建与调度入口已停用。当前任务入口支持文字任务和独立工作目录中的受控文件交付。独立工作目录任务可以附带固定的必需命令检查，审批和接续仍使用现有 Guard。外部工具及凭据由员工或 Agent 在自己的运行环境管理。工作区任务创建时固定授权范围和执行输入。命令审批、租约及结果不明时的核对以该任务为准。Agent 工厂管理角色、Skills 和验收要求。新建普通任务时可以选择一个本账号的在用角色，也可以从工厂打开预选角色的任务表单。任务保存角色版本、职责、验收要求，并随领取发放当时的 Skills 与参考资料。暂停接单会阻止新领取。任务交付后，在工厂角色的「员工复盘」核对 Worker 报告并记录人工验收。复盘中的经验可加入角色草稿，经保存后用于后续任务。角色提供的内容不授予工具或工作区权限。具有强制模型配置范围的角色暂不能用于普通任务。「经理运行配置」设置经理使用的执行方式和模型。Worker 由各自部署独立启动并注册，在「员工」页面查看在线状态和管理接入凭据。任务与角色版本的绑定由初始数据库结构建立。

## Task API

秘书侧接入见[秘书任务对接规格](SECRETARY-TASK-INTEGRATION.md)。

启动命令为 `.\scripts\startup.bat` 或 `bash scripts/startup.sh`。在控制台打开「任务」。接口沿用控制台会话和操作员权限，写请求使用该会话的 `X-CSRF-Token`。通过同一账号提交的独立任务可以互相依赖。

| 方法与路径 | 用途 |
| --- | --- |
| `GET /api/tasks` | 列出当前账号可见的任务及历史执行中的任务记录 |
| `GET /api/tasks?execution=<id>` | 查看本人历史执行关联的任务 |
| `GET /api/tasks?view=console` | 保留相同筛选，另返回当前尝试的租约、心跳及执行进展，供控制台使用 |
| `POST /api/tasks` | 创建任务，可提供 `requestId` 去重、`memberId` 选择执行角色、`reviewerId` 指定同账号的另一名验收员工。管理员可指定 `workspace: true`。本机控制台可再提供 `workingDirectory` |
| `GET /api/tasks/{id}` | 查询任务、角色版本、前置任务、最近 100 个尝试、结果和交付引用 |
| `POST /api/tasks/{id}/manager-acceptance` | 提交当前 `version`，由已配置的经理核对该次交付，保存验收结论 |
| `GET /api/tasks?view=console&page=1&pageSize=40` | 从第 1 页起，页大小为 20、40、80 或 100，可带 `execution`、`state`、`q`。按当前账号筛选，返回当页任务及进度、待返工编号、`page`、`pageSize`、`total`、`totalPages`。超出末页时返回末页。省略 `page` 时保留原控制台响应。 |
| `POST /api/tasks/{id}/corrections` | 提交原任务 `version`、`reason` 与新任务 `task`，为需要修正或证据不足的交付建立一条可追踪的修正任务 |
| `POST /api/tasks/{id}/resolve-rework` | 提交当前 `version`、`outcome`（`CONFIRMED` 人工确认通过或 `CANCELLED` 取消返工）和可选 `reason`（最多 2000 字符）。仅限本轮仍待返工且未关联修正任务的交付。详情保留原 `managerAcceptance`，另以 `reworkResolution` 记录人工结论、操作人、理由及时间。原任务仍为 `COMPLETED` |
| `POST /api/tasks/{id}/retry` | 提交当前 `version` 和 `reason`，可选 `instruction`（最多 64 KB，按 UTF-8 字节计），替换任务详情返回的 `editableInstruction`。下次领取建立新 Attempt |
| `POST /api/tasks/{id}/pause` | 提交当前 `version` 和 `reason`。阻止待领取任务被领取，或请求支持暂停的员工在下一处安全位置暂停 |
| `POST /api/tasks/{id}/resume` | 提交当前 `version` 和 `reason`。解除暂停或撤回请求，保留原有前置条件和执行轮次 |
| `POST /api/tasks/{id}/cancel` | 提交当前 `version` 和 `reason`。已领取的任务等待员工确认停止。已取消任务可用 `editableInstruction` 填写新任务草稿，重新确认设置后按正常创建流程提交 |

```json
{
  "requestId": "8fad59df-bd28-41ba-9b41-b05c889d433b",
  "memberId": "member-00000000-0000-0000-0000-000000000001",
  "instruction": "Review the requirements and record gaps.",
  "acceptance": "List missing decisions and cite their source.",
  "dependsOn": [{"value": "task-previous-task-id"}]
}
```

可省略 `memberId`、`acceptance` 和 `dependsOn`。外部调用方建议保存 `requestId`，断线后用同一请求内容重送。依赖指向已存在的任务，在创建后固定。执行完成与业务验收分开，`REPAIR_REQUIRED` 仍可作为审查任务的有效结果。运行中失联的未知结果需要先核对。Task 查看接口返回交付路径和摘要，接收员工凭授权的上游结果读取清单。

### 秘书直接创建普通任务

确认配对后，秘书代表当前账号调用同一套普通任务 API。`POST /api/tasks` 支持角色、依赖和受控工作目录等任务参数，服务端使用相同的业务规则校验。

当前秘书的文字派工也可沿用 `POST /api/r1/authority/tasks`，它会返回稳定回执，支持按任务 ID 或原 `requestId` 跟进。任务和首次回执在同一事务保存，连接超时后可查询原请求。 [秘书任务提交接口](CONTROL-PLANE-API.md#秘书任务提交回执)

## 新建任务界面

任务说明与验收条件合成一份 Markdown，合计最多 64 KB（65,536 个 UTF-8 字节，含分隔标题）。可将篇幅按任务需要分配给两栏。

管理员从任务表单新建任务时，默认使用可读写工作区，由已接入的受控 Worker 执行。Plane 和 Worker 在同一部电脑时，可在「工作目录」粘贴已有文件夹的完整路径，员工直接在该目录工作并交付文件。留空则在领取时自动分配独立目录。同一个已有目录可以指定给多项任务。需要按顺序修改同一批文件时，使用任务依赖。Windows 本机管理员可从任务详情点击「打开工作目录」。分析或报告任务可以切换为只读。说明里的路径不会改变写入范围。

任务详情的「执行日志」按执行记录显示 Plane 已接收的模型、工具、验证和交付事件。运行期间自动更新，重试后可以切换到上一条执行记录。未上报详细事件的 Worker 仍会显示 Plane 记录的开始和结束状态。

本机 Coding Agent 的租约过期后，经理会核对原执行。如果证据确认模型因超时停止，且本次执行只有模型和读取操作，经理会自动关闭该次执行并保留未知用量。存在未确认的写入、命令、外部操作或缺少停止证据时，经理保留执行现场，不会自动重跑。

Plane 暂时无法连接时，Coding Agent 和 General Agent 会暂停领取并重连。进行中的执行按原有租约和操作收据处理；重连不会重发结果或重放未确认的外部操作。

点击任务列表中的任务，打开详情弹窗，以只读 Markdown 查看任务说明及员工报告。文字任务明确报告失败后，可点击详情标题旁的铅笔图标，在编辑弹窗修改原有说明和验收条件，填写操作理由，再点击「保存并重试」。系统保留任务编号、之前的执行记录和角色说明。工作区任务和验收任务失败后只能按原输入重试。

任务详情分开显示最后心跳、最后记录的进展、当前操作和租约到期时间。控制台定时更新活动任务。租约过期时，列表和详情显示「中断，待核对」。原执行记录保留，已有的停止确认和操作对账规则继续生效。

普通任务交付提交后自动安排验收，无须打开任务页。新建任务时，可在「高级设置」指定与执行角色不同的验收员工。系统按交付轮次派发只读文字任务，附上任务要求、员工报告、已有检查回执与交付引用。验收任务本身不再触发下一层验收。未指定验收员工、角色已停用或不再支持普通任务、证据超出文字任务上限时，由已配置的经理验收。自动验收队列在内存中，服务重启、模型不可用或验收任务失败时，可在原任务点击「交给经理验收」。每轮交付只保存首个结论。执行完成仍会释放下游依赖。

「需要修正」表示已发现未满足的要求。「证据不足」表示现有材料无法证实结果。两者均可点击「补充资料并返工」核对预填的验收意见，补充证据、输入或检查要求，再保存并重试。操作理由仅作记录，需要发给模型的内容请写进任务说明。普通任务没有三次重试上限，也不会自动重复执行。工作区输入已锁定或已有下游任务时，点击「新建修正任务」并重新选择工作区和检查命令。原任务保留交付和修正任务链接。

在「任务」页点击「新建任务」，先填写说明和选填的验收条件，再按需打开「高级设置」。前置任务可逐项移除或清空，任务提交后才固定依赖。任务说明和验收条件使用本机部署的 Cherry Markdown 编辑器，默认使用单栏编辑，可在工具栏切换到预览、双栏或全屏。工具栏也提供 Mermaid 图种模板、Markdown 导入和下载，以及图形画布入口。Mermaid 优先显示 Archyne 从本机画布导出的图，普通图导出不成功时使用 Mermaid 自带的预览。含 Archyne 手动布局的图在导出失败时提供对应的画布入口，以免显示与草稿不同的位置。点击「图形画布」可在 Archyne 选择一段 Mermaid 或新建图，拖放形状并用「写回草稿」保存选中的图块。关闭画布会丢弃尚未写回的修改。保存给任务的是 Markdown 原文。仍可下载与导入 `.md` 文件，用本机编辑器编辑。

工作区命令检查填写程序、逐行参数、相对工作目录和超时秒数。`commandApprovalMode` 默认为 `ALWAYS`，每次运行前由任务所有者审批。`RISK` 仅自动放行 `python --version`、`git --version`、`rg --version`、`node --version`、`java -version`，测试、构建和其他命令仍需审批。`NEVER` 在创建任务时授权所有列出的固定命令，运行时无需逐次批准。使用预授权命令时，Worker 必须声明 `preauthorized-command-checks-v1`。租约、命令参数和执行回执仍由 Guard 核对。

工作区任务可在「手动计价」填写计价单位及每百万 Token 的输入、缓存输入及输出单价。单价只保存在确认任务的 Plane 进程。已知费用和用量会记录，重启后无法核实的费用显示为待核对。费用不参与任务领取或重试。

## Skills 目录

控制台使用 `/api/skills` 管理可版本化 Skills。`/api/skills/builtin` 列出内置 Skill，`/api/skills/{ref}/versions` 读取版本，`/api/skills/manager-review` 送经理评审。接口沿用操作员会话和写入 CSRF 校验。

## Worker Protocol 变化

- 保留 Worker Protocol v1 的 Register、Heartbeat、Claim、Start、Complete、Fail、Stop Acknowledgement、Drain、Offline 和 Handoff 路径。Worker 凭据、租约和写入校验沿用现有机制。
- 独立文字任务是 `EXTERNAL_WORK`，能力至少为 `general-work` 和 `skill-files-v1`，`skillRef` 为 `general-work`。新任务的 `subjectType` 为 `user-task`。现有 `planId` 字段在此类领取响应中为任务 ID，供已有 Handoff 代码识别执行范围，无须查询计划记录。已完成的依赖通过 `inputs` 传递。
- 角色任务仍使用现有 Claim 结构。发放冻结的 `skillFiles` 和 `referenceMaterials`，有角色参考资料时要求 `task-materials-v1`。Worker 照常提交 `report` 和 `handoff`；人工复盘使用对应的 Attempt。
- General Agent 可使用现有 TypeScript Worker 的文字任务路径。共享交付位置须在员工的允许根目录内，且 Plane 和 Worker 的存储 ID 相同。文字任务没有开启文件写入、命令、图片或凭据委派。
- Coding Agent 可领取独立的 `workspace-work` 任务。Claim 沿用现有 Guard、工作目录及 Skill bundle。Guard 的 `planId` 字段在此模式表示 Task ID。必需检查要求 Worker 声明 `required-command-checks-v1` 和 `guarded-command-v1`。开启 `AIW_GUARD_COMMAND_ENABLED=true` 后，已配置的受控 Coding Agent 会在启动时检查命令适配器，Codex host-actions 模式亦可使用。
- 删除 `POST /api/r1/authority/workflow-graphs/{read,change,decide,recommend}` 和 `POST /api/r1/authority/software-development/read`。原软件交付汇总是图的只读视图，正式任务交付与审计记录仍可按原授权读取。
- 删除 `/api/r1/workflows/schedules` 定时安排入口和界面。已派发的执行仍以原记录为准。

## 数据库

空数据库从 [V1](../../src/main/resources/db/migration/V1__initial_schema.sql)，初始化 Task、Attempt、Handoff 和审计等现行结构。新结构省去六个图元数据表及工作流定时安排表。原库的保留及新库配置见[数据库初始化与备份](DEPLOYMENT-AND-OPERATIONS.md#database-upgrade)。
