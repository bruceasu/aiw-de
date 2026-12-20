# 秘书接入 AIW-DE 任务

本规格使用当前 Plane 的 Task API。秘书负责整理任务说明、验收条件和前置任务，并向用户展示任务状态及结果。Plane 负责派工、权限、租约、执行记录与交接。Worker 负责执行。

## 接入身份

当前 `/api/tasks` 接受已登录的 Plane 操作员会话。读请求使用该用户的会话 Cookie，写请求还要带从同一会话页面读取的 `X-CSRF-Token`。任务查询及控制按当前账号过滤。任务 ID 本身不代表访问授权。

## 独立 Agent 进程

先查询 `GET /api/r1/authority/connection-state`。如果部署报告 `capabilities.ordinaryTasksV1: true`，已启用的 Agent 可以使用普通文字任务接口。请求带专用 `Authorization: Bearer <凭据>`、`X-AIW-Agent` 和 `X-AIW-Agent-Boot`。创建需要 Owner 授予 `TASK_CREATE`。

- `POST /api/r1/authority/tasks` 提交 `requestId`（UUID）、`instruction` 和可选的 `acceptance`。任务进入相同的 Task Management 队列，匹配 `general-work` 员工。
- `GET /api/r1/authority/tasks/{taskId}` 查询原 Agent 创建的任务，完成后读取 `summary`。用返回的 `taskPath` 带用户打开 Plane 详情。
- 提交超时或断线时，先用 `GET /api/r1/authority/tasks/by-request/{requestId}` 核对。需要重送时，沿用原 ID 和内容。

当前 Agent 接口只接受上述创建字段并提供查询。目标关联、角色选择、前置任务、工作区、工具、预算、取消及重试均由用户通过 Plane 操作。部署未报告此能力时，由秘书准备草稿，再交用户在「任务」页提交。Worker Bearer Token 用于 Worker 协议。避免记录凭据、会话 Cookie、CSRF Token 及聊天原文。

## Plane 同源界面建立与查询

| 方法 | 用途 |
| --- | --- |
| `GET /api/r1/team-members` | 读取本账号角色，使用 `members[].id`，只向用户提供 `state=ACTIVE` 的角色。 |
| `POST /api/tasks` | 建立普通任务。返回 `id.value`、`state` 和 `version`。 |
| `GET /api/tasks/{id}` | 读取 `task`、`role`、`dependsOn` 和 `attempts`。尝试由新到旧排列。 |
| `GET /api/tasks?goalId={id}` | 查询本人指定目标的任务。 |
| `POST /api/tasks/{id}/cancel` | 按版本请求取消。已领取的任务需等 Worker 确认停止。 |
| `POST /api/tasks/{id}/retry` | 经用户决定后重排明确报告失败的任务。下次领取会建立新 Attempt。 |
| `/ui/tasks?task={id}` | 提供用户可打开的详情链接。 |

建立任务示例

```json
{
  "requestId": "8fad59df-bd28-41ba-9b41-b05c889d433b",
  "instruction": "Summarize the weekly status and list decisions for the owner.",
  "acceptance": "Use three bullets and name each decision owner.",
  "memberId": "member-00000000-0000-0000-0000-000000000001",
  "dependsOn": [{"value": "task-previous-task-id"}]
}
```

`instruction` 必填，最多 8,000 字符。`acceptance` 可选，最多 2,000 字符。`memberId`、`goalId`、`dependsOn` 均可省略。角色须属于当前账号且正在接单。具有强制模型配置范围的角色暂不能用于普通任务。角色和 Skills 版本在创建时保存。

秘书为每条已确认的任务草稿生成一个 UUID 作为 `requestId`。遇到超时或连接断开，用同一个 ID 及相同请求重送。用户修改内容或角色后须生成新的 ID。前置任务最多 32 个，只能引用已存在且与新任务同属一个目标或同一账号独立任务范围的任务。依赖创建后固定。

## 跟进和结果通知

- `READY` 等待领取，`BLOCKED` 等待前置任务，`CLAIMED` 或 `RUNNING` 表示 Worker 已接单。
- `COMPLETED` 时读取最新 Attempt 的 `verdict`、`summary` 和 `handoff`。Worker 报告的 `PASS` 仍可由用户在 Plane 中复盘。需要修正时用新任务表达。
- `FAILED` 时展示最新的 `failureCategory` 和 `error`。遇到租约过期或外部结果未知，先由用户核对。停止请求以 `stopAcknowledged` 或终态为准。
- 主动跟进期间可轮询详情。通知用任务 ID、Attempt ID 和所报告的状态去重。给用户短摘要及 Plane 详情链接。交接路径和哈希用于标识成果，文件仍须从受授权的交付位置读取。
- 取消及重试请求体为 `{"version":12,"reason":"Requested by the owner."}`。遇到 `409` 先刷新详情再由用户决定。遇到 `401` 重新登录，`403` 核对操作员权限或 CSRF，`404` 核对任务归属。对 `400` 提示修正输入。

普通 Task 可承接文字任务、角色和交接。需要写代码、运行命令、申请共享工具或消耗受强制预算约束的工作，当前须在 Plane 对应的受控入口提交。此规格只使用 Task 和 Attempt ID，秘书程序无需读取工作流图、节点或执行契约。
