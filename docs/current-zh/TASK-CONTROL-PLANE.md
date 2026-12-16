# 独立任务与图执行清理

## 源码审查

| 处理 | 依据 |
| --- | --- |
| KEEP | `WorkTaskService` 建立任务和固定依赖，`DependencyResolver` 在前置任务完成后释放任务。Worker 领取、尝试、租约、停止回执和结果由同一套服务记录。 |
| SIMPLIFY | 原「简单任务」入口在 `WorkflowRuns.simpleWithImages` 建立单节点执行。新增独立文字任务入口直接复用现有 Task 服务。每个独立任务分配自己的交付位置。 |
| REMOVE | `workflow.graph` 负责持久化图版本、Region、Activation、GOTO、循环及运行时修改。其软件交付汇总完全依赖图来源。保留原 Task、Attempt、Guard 和 Handoff 记录，以及工具审批、人工答复使用的固定来源和交付摘要。 |

这批改动移除了 Graph Engine 和工作流定时安排。现有 `WorkflowRuns`、Flexible Plan 及外部工作流入口仍待拆分。它们承载业务派工、秘书委派、共享工具授权、必需检查和受控编码等调用。当前独立入口覆盖文字任务，受控编码、工具配置和预算尚未迁入新入口。

## Task API

启动命令为 `.\scripts\startup.bat` 或 `bash scripts/startup.sh`。在控制台打开「独立任务」，或在愿望详情打开「这个愿望的任务」。接口沿用控制台会话和操作员权限，写请求使用该会话的 `X-CSRF-Token`。通过同一账号提交的独立任务可以互相依赖。关联愿望的任务只可依赖该愿望下的任务。

| 方法与路径 | 用途 |
| --- | --- |
| `GET /api/tasks` | 列出当前账号的独立任务 |
| `GET /api/tasks?goalId=<id>` | 列出本人愿望下的独立任务 |
| `POST /api/tasks` | 创建任务，可提供 `requestId` 去重 |
| `GET /api/tasks/{id}` | 查询任务、前置任务、最近 100 个尝试、结果和交付引用 |
| `POST /api/tasks/{id}/retry` | 提交当前 `version` 和 `reason`，重排已明确报告失败的任务。下次领取建立新 Attempt |
| `POST /api/tasks/{id}/cancel` | 提交当前 `version` 和 `reason`。已领取的任务等待员工确认停止 |

```json
{
  "requestId": "8fad59df-bd28-41ba-9b41-b05c889d433b",
  "instruction": "Review the requirements and record gaps.",
  "acceptance": "List missing decisions and cite their source.",
  "dependsOn": [{"value": "task-previous-task-id"}]
}
```

可省略 `goalId`、`acceptance` 和 `dependsOn`。外部调用方建议保存 `requestId`，断线后用同一请求内容重送。依赖指向已存在的任务，在创建后固定。执行完成与业务验收分开，`REPAIR_REQUIRED` 仍可作为审查任务的有效结果。运行中失联的未知结果需要先核对。Task 查看接口返回交付路径和摘要，接收员工凭授权的上游结果读取清单。

## Worker Protocol 变化

- 保留 Worker Protocol v1 的 Register、Heartbeat、Claim、Start、Complete、Fail、Stop Acknowledgement、Drain、Offline 和 Handoff 路径。Worker 凭据、租约和写入校验沿用现有机制。
- 独立文字任务是 `EXTERNAL_WORK`，能力至少为 `general-work` 和 `skill-files-v1`，`skillRef` 为 `general-work`。新任务的 `subjectType` 为 `user-task` 或 `goal-task`。现有 `planId` 字段在此类领取响应中为任务 ID，供已有 Handoff 代码识别执行范围，无须查询计划记录。已完成的依赖通过 `inputs` 传递。
- General Agent 可使用现有 TypeScript Worker 的文字任务路径。共享交付位置须在员工的允许根目录内，且 Plane 和 Worker 的存储 ID 相同。新入口没有开启文件写入、命令、图片、共享工具或凭据委派。
- Coding Agent 的受控执行仍使用现有配置和权限路径。接入独立编码任务还需将当前 Guard、工作区、必需检查、人工问题和预算策略移到 Task 范围。本批改动不要求修改独立 Worker 源码。
- 删除 `POST /api/r1/authority/workflow-graphs/{read,change,decide,recommend}` 和 `POST /api/r1/authority/software-development/read`。原软件交付汇总是图的只读视图，正式任务交付与审计记录仍可按原授权读取。
- 删除 `/api/r1/workflows/schedules` 定时安排入口和界面。已派发的执行仍以原记录为准。

## 数据库

空数据库只执行 [V1](../../src/main/resources/db/migration/V1__initial_schema.sql)，初始化 Task、Attempt、Handoff 和审计等现行结构。新结构省去六个图元数据表及工作流定时安排表。原库的保留及新库配置见[数据库初始化与备份](DEPLOYMENT-AND-OPERATIONS.md#database-upgrade)。
