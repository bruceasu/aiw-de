# aiw-de Control Plane API

全部现行 API 统一使用 `/api/r1/...`。旧 r6/r7/r8、未编号 API 及 UI 下的旧 API 不保留兼容路由；外部客户端须同步升级。Worker 基础路径为 `/api/r1/worker-protocol/v1`。原计划编辑、问题答复和工作流计划 API 分别迁至 `/api/r1/plan-editor/...` 与 `/api/r1/workflow-plans/...`，继续要求原人工会话、CSRF 和角色校验。HTML 页面及表单重定向继续使用 `/ui/...`。

本文档描述仓库当前 Spring MVC 控制器实现的 HTTP 接口，作为独立、按接口和 DTO 查阅的参考，与现有 API 用户手册互补。目前项目未集成 springdoc/Swagger，也没有可供其生成的 OpenAPI 文档。路径以应用根路径为基准，部署时可替换主机和端口。

## 查找接口

| 用途 | 接口 |
| --- | --- |
| 对接员工注册、领取、续租与完成 | [Worker Protocol v1](#worker-protocol-v1) |
| 创建或查阅逐步委派计划 | [Workflow plans](#workflow-plans) |
| 查调度容量、任务和工程门禁 | [查询与 Fleet API](#查询与-fleet-api) |
| 核对审批目标和结果 | [Approval API](#approval-api) |
| 创建独立任务及查询尝试和交付 | [Task API](TASK-CONTROL-PLANE.md#task-api) |
| 查控制台或机器调用的身份要求 | [鉴权与错误](#鉴权与错误) |
| 接收业务事件、重送和查回执 | [外部工作流](#external-workflow) |

追溯审批或工程门禁使用记录中的原 sourceTaskId。按 subject 查询可定位最近的 Gate 结果，历史决定按原结果引用核对。

## 基本信息

- 默认地址：`http://localhost:8080`。服务绑定地址、端口分别由 `AIW_BIND_ADDRESS`、`AIW_PORT` 控制。
- JSON 接口使用 `Content-Type: application/json`；时间值为 ISO-8601 UTC 字符串。
- 下列 GET/POST 路径即实现注册的路径。无请求体的 POST 仍应发送空请求体或按客户端要求发送 `{}`。
- 示例中的 ID、token、时间和返回数据均为示意；省略字段是否为 `null` 取决于实际数据。

## 鉴权与错误

| 接口组 | 鉴权 |
| --- | --- |
| [独立任务](TASK-CONTROL-PLANE.md#task-api) `/api/tasks` 及其子路径 | 需要已认证的操作员会话，并核对任务或愿望归属。写入需 `X-CSRF-Token` 或 `_csrf`。 |
| `/api/r1/worker-protocol/v1/**` 中的注册、心跳、领取、启动、结果上报和输出操作 | `AIW_WORKER_TOKEN` 非空时需 `Authorization: Bearer <token>`。已登记的代理 ID 另需 `X-AIW-Delegate-Key`，Worker/lease 校验保留；这些机器操作不要求浏览器 session。 |
| `/api/r1/worker-protocol/v1/workers/{workerId}` 下的 Drain/Offline | 原 Worker bearer 和专用身份校验仍适用；它们属于管理写入，首次代理启用后另受下述持久人工认证要求保护。 |
| [外部工作流](#external-workflow) `/api/r1/workflows/{workflowId}/...` | 仅 `aiwde.external-workflow.enabled=true` 时注册。沿用控制台会话，写入需 Operator 及 CSRF。另用 `X-Workflow-Token` 区分 intake 请求凭证和提交凭证。查原报告需管理员会话。 |
| Agent API：`/api/r1/authority/**` | 人类路由要求已认证 session、CSRF 和当前动作角色；Agent 机器路由要求专属 Agent 凭据、声明的进程 boot、所有者/目标范围。LOCAL 通过本机 loopback 自动登记；REMOTE 使用 Agent 邀请并要求 HTTPS/mTLS。 |
| 控制台 JSON/文件 API：`/api/r1/goals`、`/api/r1/secretary`、`/api/r1/delegation`、`/api/r1/task-outputs`、`/api/r1/workflow-plans`、`/api/r1/plan-editor` 及其子路径 | 保留控制台 session 边界及认证关闭时原共享本地模式。启用登录时需已认证 session cookie；非 GET/HEAD 请求需 `_csrf`，并校验当前动作角色和所有者。首次代理启用要求已配置人工登录，启用后不能通过停用代理或重启取消此持久认证要求。 |
| 其余 `/api/r1/` 管理写入，包括 Fleet、审批、工程及知识操作 | 首次代理启用前保留原本地信任策略；首次启用后持久要求人工 session 与 CSRF（`X-CSRF-Token` 或 `_csrf`）：审批决定需 Approver，删除需 Admin，其余写入需 Operator。该写入规则不额外改变普通旧 GET 的读取认证策略。 |

Worker 协议和 Worker output 的错误格式：`{"code":"bad_request|state_conflict","message":"...","timestamp":"..."}`，分别对应 400 和 409；无效 token 返回 401。Fleet API 使用相同结构。Workflow Plan 管理 API 错误体是纯文本，常见状态为 400、403、404、409。具体状态也可能受底层 Spring 异常处理影响。

## Agent 配对与授权

Control Plane 将秘书等外部程序作为通用 Agent 管理，路由、身份和审计记录不使用“秘书”概念。Agent 通过 `/ui/agents` 建立一次性配对；Control Plane 不保存 Agent 回调地址，也不主动连接 Agent。人类权限管理和 Agent 授权控制位于 `/ui/authority`。

REMOTE 配对的 Agent 先处于 `PENDING` 且禁用，只能建立禁用进程会话并读取连接状态。一次受登录、CSRF 和角色保护的 Control Plane 确认会在同一事务中批准身份并启用当前进程；初始 Grant 可选。任何失败都保持待批准和禁用。待批准身份不能调用其它 Agent API。REMOTE Agent 重启后会声明新的进程 boot，默认禁用，必须由人类在 Control Plane 重新启用；证书轮换也须人工批准新指纹后建立新会话并重新启用。

LOCAL Secretary 无须交互式 Owner 登录或配对码。Plane 需预先配置管理员密码及 `ADMIN` 角色（默认用户名 `admin`）；秘书不会请求或保存该密码。它通过 `POST /api/r1/authority/agents/local/register` 直接从 loopback 登记，Control Plane 将其绑定到配置的管理员 Owner，并在新进程会话确认后自动启用当前进程及计划/任务默认权限。此端点拒绝浏览器来源和转发代理请求，不得经反向代理发布。LOCAL 的每个进程重启会重新确认会话；REMOTE 的手动审批流程不变。已撤销的凭据不能恢复；后续管理动作仍受对应权限控制。

LOCAL 自动登记只接受直接 loopback HTTP，不配置客户端证书，也不得通过任何反向代理发布。REMOTE 档案要求 HTTPS、受信任的 Agent 客户端证书、配对时固定的证书指纹，以及 Agent 对 Control Plane 服务端证书的校验；不得降级为 HTTP。服务器 keystore/truststore、Agent 证书环境变量和轮换边界见[远程 Agent mTLS 部署说明](AGENT-MTLS-DEPLOYMENT.md)。指南含 Windows PowerShell、Linux/macOS 的自建私有 CA 和证书签发示例；生产环境应使用组织 PKI。

Agent 状态变更消息仅包含固定事件类型、资源 ID、版本和投递元数据；Agent 使用当前授权的 API 拉取最新资源后确认消息。消息不携带可执行任务、私人对话、完整提示词、密钥或资源快照，也不会自行授权或执行动作。稳定契约见 [Control Plane API OpenSpec](../../openspec/specs/control-plane-api/spec.md) 与 [Secretary Agent OpenSpec](../../openspec/specs/secretary/spec.md)。

## Agent 普通文字任务

`GET /api/r1/authority/connection-state` 返回 `capabilities.ordinaryTasksV1: true` 表示 Plane 支持此接口。三个任务接口使用专用 `Authorization: Bearer <凭据>`、`X-AIW-Agent` 和 `X-AIW-Agent-Boot`，沿用现有 LOCAL／mTLS 及配对启用校验。

在「Agent 权限 → 动作授权」为目标 Agent 选择「创建普通文字任务」（`TASK_CREATE`），设置期限与累计次数。动作范围为 `ALL`，仅能在当前 Owner 下创建独立文字任务。首次创建检查授权有效性并计次；已启用的原 Agent 可继续读取已有回执和任务状态。此接口的业务范围限于创建与查看文字任务。

| 接口 | 用途 |
| --- | --- |
| `POST /api/r1/authority/tasks` | 接收 JSON。必填 `requestId` 为规范 UUID，`instruction` 最多 8,000 字符，`acceptance` 可选且最多 2,000 字符。首尾空白归一化，空验收项按省略处理。 |
| `GET /api/r1/authority/tasks/{taskId}` | 从该 Agent 和 Owner 的原创建记录查询任务状态。 |
| `GET /api/r1/authority/tasks/by-request/{requestId}` | 通过原提交 UUID 查回任务 ID 和当前状态。 |

三个接口成功均返回 `200`，字段为 `requestId`、`taskId`、`platformInstanceId`、`ownerId`、`agentId`、`state`、`version`、`summary` 和 `taskPath`。`summary` 取已完成任务的报告摘要，其余状态为 `null`。`taskPath` 是用户在 Plane 中打开任务的页面路径。

相同 Plane、Owner、Agent 和请求 ID 下，等效内容重送返回原任务及当前状态。首次受理将任务、回执和计次一并提交。连接中断、超时或服务返回 `5xx` 时，先查询原 `requestId`，必要时用原 ID 和内容重送。

| 状态 | 含义 |
| --- | --- |
| `401` | Agent 凭据、传输身份或进程 boot 校验失败。 |
| `403` | 身份未启用或缺少当前有效的创建授权。业务错误码为 `AGENT_TASK_DENIED`。 |
| `404` | 当前身份没有对应任务记录，或记录引用的任务已不可读取。错误码为 `AGENT_TASK_NOT_FOUND`。 |
| `409` | 原请求 ID 已用于不同内容。错误码为 `AGENT_TASK_CONFLICT`。 |
| `422` | 请求字段或内容无效。错误码为 `AGENT_TASK_INVALID`。 |
| `503` | 存储结果待核对。错误码为 `AGENT_TASK_UNCONFIRMED`。 |

## 员工复盘

路径前缀为 `/api/r1/team-members/{id}/reviews`。沿用控制台操作员会话，写入须附 `X-CSRF-Token`。服务端按当前账号、员工、工作流归属和节点任务绑定核对执行尝试。调用方不能指定账号或替换员工的原始结论。

| 方法与相对路径 | 用途 |
| --- | --- |
| `GET ?view=ALL&page=0` | 每页 12 次尝试，按结束时间和尝试 ID 倒序。筛选可用 `ALL`、`PENDING`、`REVIEWED`、`DISAGREEMENTS`、`FAILED`。返回 `cases`、`more` 及该员工所有记录按最新复盘计算的 `counts`。 |
| `POST` | 提交人工结论。相同提交的即时重试返回原复盘，修改时在锁内追加一个版本。 |
| `GET /history?attemptId=…` | 返回该次尝试最近 20 个复盘版本，最新在前。 |
| `GET /trial?commandId=…` | 在最近 30 个已复核的正式结论上试算增加一项检查，返回 `baseline`、`proposed`、`missingReceipts` 和 `changes`。仅查看既有回执，不产生执行请求。 |

提交时带上读取到的 `evidence.attemptId`、`evidenceDigest`、`expectedRevision`（首次为 0，之后用 `review.revision`）、`humanVerdict`、`rationale`（1 至 1000 字符）以及可选的 `lesson`（最多 2000 字符）。正式报告允许 `PASS` 或 `REPAIR_REQUIRED`，执行失败只允许 `FAILED`。无权访问的员工或尝试返回 404，证据、版本冲突或已解散员工写入返回 409，输入不合要求返回 422。

按原成员保存接口采用经验时，`settings.experience[]` 可在 `sourceRun` 和 `text` 之外附上 `review: {attemptId, revision}`。新增引用须与该员工最新复盘的来源和经验正文完全匹配。同一尝试只可引用一次，已保存的旧版本可原样保留。未带 `review` 的原有手工经验按既有规则处理。详见[员工复盘](WEB-CONSOLE.md#member-reviews)。

## 本次工作流的知识库引用

[启用只读连接](DEPLOYMENT-AND-OPERATIONS.md#workflow-knowledge)后，以下 POST 使用配置的管理员会话和 `X-CSRF-Token`。路径以 `/api/r1/workflows` 为前缀。

| 路径 | 输入和结果 |
| --- | --- |
| `/knowledge/search` | 传 `query`，1 至 200 字。返回最多 5 条可引用的 `items` 及 `complete`、`hasMore`。搜索摘要仅用于定位。 |
| `/knowledge/preview` | 传 `documentId`、`revision`。返回全文、来源和 `reference`，其中包含文档编号、版本和 `digest`。 |
| `/start` | 原请求可增加 `knowledge`，值为预览返回的 `reference`。服务端重新读取并比对，成功后以 `knowledge` 资料随本次执行交付，时间线增加 `KNOWLEDGE` 记录。 |

无权使用连接返回 403，引用参数无效返回 422。原库资料不可用、内容已变或版本不符返回 409，连接失败或响应无效返回 503。未选择资料的启动请求沿用原流程。详见[使用说明](TASKS-AND-WORKFLOWS.md#workflow-knowledge)。

## 每周项目简报核验

工作流定义可设 `spec.checkBrief=true`，默认关闭。[可用流程和处理步骤](TASKS-AND-WORKFLOWS.md#weekly-brief)要求每次手动提供原文，`location` 留空。派工时会给出 `source`，即启动输入的 UTF-8 SHA-256，或本次知识库快照在员工资料清单中的 `sourceId`（`knowledge-` 加快照 `digest`）。

员工交回一个 JSON 对象，包含 `source`、`progress`、`risk`、`decision`。后三项各有非空的 `text` 和 `quote`，每个字段最多 400 字符。引文须包含至少四个文字或数字，并完整出现在本期原文中。资料或权限不足时可返回 `{"blocked":"input"}` 或 `{"blocked":"permission"}`。

`POST /api/r1/workflows/brief/check` 用操作员会话和 `X-CSRF-Token` 试算。传原文 `input` 和报告字符串 `report`，分别最多 32000 和 8000 字符。响应禁止缓存，含 `version`、`passed`、`issue` 和逐项的 `items`。不创建执行。正式执行在员工报告 `PASS` 后写入同样内容的 `BRIEF_CHECK` 事件。未通过时写入 `DRAFT_RESULT` 并等待退修要求，通过后写入 `RESULT` 并等待本人验收。

## 经理巡察与委托摘要

`GET /api/r1/workflows/executions/{id}/progress` 只读当前操作员账号可见的执行记录，返回 `executionId`、派工目标 `goal`、执行状态 `state`、有效的 `taskId` 与 `taskState`、员工 `verdict`、最多 480 个 Unicode 码点的 `report` 及 `shortened`、查询时间 `observedMs`。过期租约可显示 `INTERRUPTED`。执行与任务状态可能不同。接口不推进工作流、不触发故障处置，也不返回客户验收或收款结论。

以下相对路径以 `/api/r1/team-members/improvements` 为前缀。使用当前控制台操作员会话，写入带 `X-CSRF-Token`，决定还需批准权限。账号来自会话。所有比较和采用都使用服务端保存的草稿与案例。

| 请求 | 行为与输入 |
| --- | --- |
| `GET ?page=0` | 先列待处理建议。每页 20 项，返回 `pending`、`items`、`more` |
| `POST /scan` | 传空对象，返回本账号新增建议数 `created`。不调用模型 |
| `GET /{id}` | 查看问题、证据、草稿、比较和决定。可编辑时用 `?ref=...` 从指定共用 Skill 预览新草稿，预览没有已保存的 `digest` |
| `POST /{id}/draft` | 传 `expectedRevision`、`memberRevision`、`ref`、`baseVersion`、`baseDigest`、`content`。草稿变化会清除旧比较 |
| `POST /{id}/evaluate` | 传 `expectedRevision`、`digest` 和 `language`（`zh` 或 `en`）。仅限已保存或上次比较失败的草稿。同步调用经理，需先获得用户对内容及可能费用的确认 |
| `POST /{id}/decision` | 传 `expectedRevision`、`action`（`APPROVE` 或 `DISMISS`）、可选 `note`（最多 1000 字符）。批准须带本次完整比较对应的 `digest` |

使用最近一次响应的 `item.revision`。版本冲突、进行中的重复提交和已关闭建议的重复决定会被拒绝。丢失响应后读取原建议核实。评估不在数据库事务中等待模型，只有保留相同草稿、相同案例和有效版本的完整结果可供批准。新 Skill 版本、决定与审计同一事务提交。参见[操作指南](WEB-CONSOLE.md#manager-improvements)。

## Worker Protocol v1

基础路径：`/api/r1/worker-protocol/v1`。Worker 注册及任务租约操作使用 POST。

| 方法与路径 | 功能 | 参数/请求体 | 成功返回 |
| --- | --- | --- | --- |
| `POST /workers/register` | 注册/更新 Worker | `workerId`、`runtimeType`、`capabilities` 字符串数组、`maxConcurrency` 整数 | Worker 状态对象 |
| `POST /workers/{workerId}/heartbeat` | 更新 Worker 心跳 | 路径 `workerId`；无业务请求体 | 空响应 |
| `POST /workers/{workerId}/drain` | 停止接收新任务 | 路径 `workerId` | 空响应 |
| `POST /workers/{workerId}/offline` | 将 Worker 标记离线 | 路径 `workerId` | 空响应 |
| `POST /tasks/claim` | 领取一个可执行任务 | `workerId` | 有任务返回领取对象；无任务返回 `204 No Content` |
| `POST /tasks/{taskId}/start` | 开始已领取任务 | `workerId`、`leaseToken`；可选 `externalSessionId`、`profileId`、`profileVersion`、`selectionReason` | 空响应 |
| `POST /tasks/{taskId}/heartbeat` | 更新任务租约并查询停止请求 | `workerId`、`leaseToken`；可选 `externalSessionId` | `stopRequested` 对象 |
| `POST /tasks/{taskId}/stop-acknowledgement` | 确认停止请求 | `workerId`、`leaseToken` | 空响应 |
| `POST /tasks/{taskId}/complete` | 提交任务完成结果 | `workerId`、`leaseToken`；可选 `externalSessionId`、`workspaceResult`、`report` | 完成任务 ID 及新就绪/生成任务 ID 列表 |
| `POST /tasks/{taskId}/fail` | 报告任务失败 | `workerId`、`leaseToken`；可选 `externalSessionId`、`failureReason`、`failureCategory` | 空响应 |

注册示例：

```http
POST /api/r1/worker-protocol/v1/workers/register
Authorization: Bearer <worker-token>
Content-Type: application/json

{"workerId":"worker-east-01","runtimeType":"codex","capabilities":["java","testing"],"maxConcurrency":2}
```

```json
{"workerId":"worker-east-01","status":"ONLINE","activeLeases":0,"maxConcurrency":2}
```

领取示例：

```http
POST /api/r1/worker-protocol/v1/tasks/claim
Authorization: Bearer <worker-token>
Content-Type: application/json

{"workerId":"worker-east-01"}
```

```json
{
  "taskId":"TASK-123",
  "taskType":"IMPLEMENTATION",
  "subjectType":"issue",
  "subjectId":"ISSUE-42",
  "requiredCapabilities":["java"],
  "skillRef":null,
  "instruction":"Implement the requested change.",
  "instructionRevision":1,
  "priority":50,
  "attemptId":"ATT-456",
  "attemptNo":1,
  "leaseToken":"<lease-token>",
  "leaseAcquiredAt":"2026-10-16T01:00:00Z",
  "leaseExpiresAt":"2026-10-16T01:05:00Z",
  "workspace":null,
  "inputs":[],
  "aiGuidance":null,
  "outputStore":null
}
```

`aiGuidance`、`outputStore` 和 `workspace` 内容取决于相应配置/任务数据；上例的空值不表示实现中永远为空。完成请求的嵌套对象字段如下：`workspaceResult={resultRevision, changedFiles, publicationRef?}`；`report={verdict, summary}`。失败上报字段为 `failureReason` 与 `failureCategory`。例如：

```json
{
  "workerId":"worker-east-01",
  "leaseToken":"<lease-token>",
  "externalSessionId":"session-789",
  "workspaceResult":{"resultRevision":"abc1234","changedFiles":["src/A.java"],"publicationRef":null},
  "report":{"verdict":"PASS","summary":"Implementation completed."}
}
```

完成响应示例：`{"taskId":"TASK-123","newlyReadyTaskIds":["TASK-124"],"generatedTaskIds":[]}`。枚举字段须使用服务识别的枚举名；无效状态或不匹配的租约会被拒绝。

## Worker task outputs

基础路径：`/api/r1/worker-protocol/v1/tasks/{taskId}/outputs`，使用 Worker token，并校验对应租约。

| 方法与路径 | 功能 | 请求体 | 成功返回 |
| --- | --- | --- | --- |
| `POST /api/r1/worker-protocol/v1/tasks/{taskId}/outputs` | 注册输出 bundle | `TaskOutputService.Registration`：按当前实现的输出注册模型提供 bundle 元数据和文件 | 已存储的 `TaskOutputBundle` JSON |
| `POST /api/r1/worker-protocol/v1/tasks/{taskId}/outputs/read` | 读取先前登记的文件清单 | `workerId`、`leaseToken`、`attemptId`、`bundleId` | 文件记录数组 |

读取请求示例：`{"workerId":"worker-east-01","leaseToken":"<lease-token>","attemptId":"ATT-456","bundleId":"BUNDLE-9"}`。响应文件结构由 `StoredFile` 定义；文件二进制通过 Web Console 文件下载接口获取。注册体具体字段以 `TaskOutputService.Registration` 当前 DTO 为准。

<a id="external-workflow"></a>

## External Workflow API

基础路径：`/api/r1/workflows/{workflowId}`。接口仅在 `aiwde.external-workflow.enabled=true` 时启用。`workflowId` 格式为小写字母开头、包含小写字母/数字/连字符，并以 `@v<数字>` 结尾（例如 `code-review@v1`）。

| 方法与路径 | 功能 | 参数/请求体 | 成功返回 |
| --- | --- | --- | --- |
| `POST /requests` | 创建 intake 请求 | `X-Workflow-Token` 使用 request token，JSON `capability`、`instruction` | 202，`workflowId`、`runId` |
| `POST /runs` | 直接提交一组步骤 | `X-Workflow-Token` 使用 submission token；JSON `steps` | 202，`workflowId`、`runId` |
| `POST /runs/{runId}/steps` | 在 intake 后物化步骤 | submission token；JSON `steps` | 202，原 `workflowId`、`runId` |
| `GET /runs/{runId}` | 查询运行状态 | `X-Workflow-Token` submission token | Workflow 状态及步骤状态 |
| `GET /runs/{runId}/attempts/{attemptId}/report` | 找回带编号事件的已完成报告 | submission token 和有效的控制台管理员会话 | `taskId`、`attemptId`、`verdict`、`summary` |

**按业务事件去重**　调用方在首次发送前保存一个稳定的事件编号。在 `POST /requests` 或 `POST /runs` 带上 `Idempotency-Key` 请求头，重送时沿用同一入口、工作流版本、编号和请求内容。编号区分大小写，长度 1–128，首字符为英文字母或数字，其余还可用 `._:/-`。多个来源共用一个工作流时，编号需包含来源代号。不要用客户原文、令牌或个人信息。

- 同一入口、同一 `workflowId` 和同一编号下，相同请求返回原 `runId`。更改内容返回 409，编号格式错误返回 400。回执和所有步骤一起提交，失败回滚。每次请求仍须通过原鉴权。
- 带编号的 intake 首次成功提交步骤后，整组步骤固定。原样重送返回原运行，追加、删减或更改步骤返回 409。执行中的 intake 收到停止请求或租约过期后，不再接受首次提交的计划。
- 未带编号仍按每次新建处理，沿用原租约恢复行为。不要把旧请求改成带编号请求重发。两种入口的编号彼此独立。

步骤数组长度须为 1–32。每个步骤包含 `key`、`capability`、`instruction`、可选 `repositoryRef`、`baseRevision`、`dependsOn`。能力须对应已登记的[技能配置](../../src/main/resources/worker-skills/index.json)。依赖必须指向请求中较早定义的步骤。intake 后的步骤若未指定依赖，会依赖 intake 步骤。

```http
POST /api/r1/workflows/code-review@v1/runs
Cookie: JSESSIONID=<console-session>
X-CSRF-Token: <csrf-token>
X-Workflow-Token: <submission-token>
Idempotency-Key: source-a:review:42
Content-Type: application/json

{"steps":[
  {"key":"inspect","capability":"software-code-reviewer","instruction":"Review the supplied change notes."},
  {"key":"report","capability":"general-work","instruction":"Summarize the findings.","dependsOn":["inspect"]}
]}
```

```json
{"workflowId":"code-review@v1","runId":"WF-5e96f8ed9f0e4b5ea7f3a4e8fa2c5e99"}
```

`GET /runs/{runId}` 返回聚合状态 `FAILED`、`COMPLETED` 或 `RUNNING`。每步含 `taskId`、`state`、最近一次 `attemptId`、可空的报告结论 `verdict` 和 `outcomeUnknown`。状态查询不返回租约令牌或报告正文。202 仅表示已接收，员工的 `PASS` 也不能证明客户已收到。

需要原报告时，管理员带上有效会话和提交凭证，用上一步取得的原运行及尝试编号读取 `/report`。工作流、运行和尝试必须匹配，同一次尝试和任务均须已完成。编号不匹配、没有报告或未带事件编号的运行返回 404。状态和报告均禁止缓存。

带编号的任务在开始前失联可以重新领取。开始后若租约过期或收到停止确认，平台保留原尝试，不自动重派。看到 `outcomeUnknown=true` 时先核对外部系统的回执。下游执行外部操作时也应按稳定的 `taskId` 去重。平台无法替外部系统确认实际结果。详见[中断处理](TASKS-AND-WORKFLOWS.md#workflow-recovery)。

## Approval API

前缀：`/api/r1/approvals`。

| 方法与路径 | 功能 | 参数/请求体 | 成功返回 |
| --- | --- | --- | --- |
| `POST /api/r1/approvals` | 为源任务创建审批请求 | `sourceTaskId`、`requestedBy`；可选 `channel`、`channelRef` | 审批记录 |
| `POST /{approvalRequestId}/decision` | 提交审批决定 | `decision`、`decidedBy`；可选 `note` | 更新后的审批记录 |
| `GET /{approvalRequestId}` | 按 ID 查询审批 | 路径 `approvalRequestId` | 审批记录或 404 |
| `GET /by-source/{sourceTaskId}` | 按源任务查询审批 | 路径 `sourceTaskId` | 审批记录或 404 |

`channel` 默认为 `API`；决定值和 channel 按枚举名解析。创建示例：`{"sourceTaskId":"TASK-123","requestedBy":"operator@example.com","channel":"API","channelRef":"ticket-77"}`。决定示例：`{"decision":"APPROVE","decidedBy":"operator@example.com","note":"Reviewed."}`。响应包括 `approvalRequestId`、源任务及 subject 信息、`status`、请求/决定人和时间、决定说明；尚未决定的 `decidedBy`、`decisionNote`、`decidedAt` 可为空。

```json
{
  "approvalRequestId":"APR-123",
  "sourceTaskId":"TASK-123",
  "subjectType":"issue",
  "subjectId":"ISSUE-42",
  "resultRevision":"abc1234",
  "engineeringGateClosedAt":"2026-10-16T01:00:00Z",
  "status":"PENDING",
  "requestedBy":"operator@example.com",
  "channel":"API",
  "channelRef":"ticket-77",
  "requestedAt":"2026-10-16T01:01:00Z",
  "decidedBy":null,
  "decisionNote":null,
  "decidedAt":null
}
```

## 查询与 Fleet API

### Fleet dashboard

`GET /api/r1/fleet/dashboard` 返回 Fleet 当前投影。可传可选整数查询参数 `detailLimit` 控制详情数量。响应类型是 `FleetDashboard`，包含 Worker、租约、就绪任务及汇总等投影字段；具体字段随该 DTO 版本变化。示例：

```http
GET /api/r1/fleet/dashboard?detailLimit=20
```

```json
{"workers":[],"activeLeases":[],"readyTasks":[]}
```

上例只展示响应形态；实际 `FleetDashboard` 还包含其他统计字段。

### Fleet scheduling

| 方法与路径 | 功能 | 参数/请求体 | 返回 |
| --- | --- | --- | --- |
| `GET /api/r1/fleet/scheduling` | 当前并发预算 | 无 | `maxParallelism`、`activeLeases`、`availableSlots`、`overcommittedSlots`、`saturated`、`updatedAt` |
| `POST /api/r1/fleet/scheduling` | 修改并发上限 | `maxParallelism`、`controlledBy`、`reason` | 更新后的预算对象 |
| `GET /api/r1/fleet/scheduling/events?limit=100` | 最近调度变更 | 可选整数 `limit`，默认 100 | 调度事件数组 |

更新示例：`{"maxParallelism":8,"controlledBy":"operator@example.com","reason":"Increase capacity"}`。响应示例：`{"maxParallelism":8,"activeLeases":3,"availableSlots":5,"overcommittedSlots":0,"saturated":false,"updatedAt":"2026-10-16T01:00:00Z"}`。

### Engineering Gate

- `GET /api/r1/engineering-gates/{sourceTaskId}`：按源任务查询 gate；无记录返回 404。
- `GET /api/r1/engineering-gates/latest-passed?subjectType=issue&subjectId=ISSUE-42`：按 subject 查询最近通过项；需要 `subjectType`、`subjectId`，无记录返回 404。

成功响应字段包括 `sourceTaskId`、`sourceTaskType`、`subjectType`、`subjectId`、`status`、repository/revision/publication 信息、`changedFiles`、`review` 与 `verification` 证据（各含 `taskId`、`verdict`、`summary`）及 `closedAt`。

### Knowledge documents

- `GET /api/r1/knowledge/documents`：查询文档。可选查询参数 `repositoryRef`、`runId`、`q`；`limit` 默认 50。
- `GET /api/r1/knowledge/documents/{id}`：读取文档；不存在返回 404。

两者返回 `KnowledgeDocument`（列表或单个对象）。属性由领域 DTO 定义，示意列表响应为 `[ {"id":"DOC-1"} ]`；此处不代表对象只有 `id` 一个属性。

## Web Console 管理 API

控制台接口使用已认证的 Web Console 会话，并核对角色和数据归属。非 GET/HEAD 请求需 `_csrf` 参数。HTML 页面与表单仍在 `/ui/**`，沿用相同会话和 CSRF 要求。

### Workflow plans

基础路径：`/api/r1/workflow-plans`。

| 方法与路径 | 功能 | 参数/请求体 | 成功返回 |
| --- | --- | --- | --- |
| `GET /api/r1/workflow-plans?view=current` | 列出计划；`view=archived` 列归档 | 可选 `view`，默认 `current` | WorkflowPlan 数组 |
| `GET /api/r1/workflow-plans/{id}` | 计划详情 | 路径 `id` | `{plan,tasks,controls}` |
| `POST /api/r1/workflow-plans` | 创建草稿 | WorkflowPlanSpec JSON | WorkflowPlan |
| `POST /{id}/copy` | 复制计划 | 无业务请求体 | WorkflowPlan |
| `POST /{id}/confirm` | 确认计划 | `{"version":<非负整数>}` | WorkflowPlan |
| `POST /{id}/withdraw`、`/stop`、`/complete`、`/cancel` | 改变计划控制状态 | `{"version":<非负整数>,"reason":"..."}` | WorkflowPlan |
| `POST /{id}/jump` | 跳转至步骤 | `version`、非负 `targetStep`、可选 `reason` | WorkflowPlan |
| `POST /{id}/resolve-stop` | 清除过期停止控制 | `{"version":<非负整数>}` | WorkflowPlan |
| `POST /{id}/archive` | 归档计划 | 无业务请求体 | 空响应 |
| `POST /{id}/schedule-delete`、`/undo-delete` | 安排删除/撤销 | 无业务请求体 | 空响应 |

上述写操作要求 operator role；安排删除和撤销要求 admin role。带版本号的变更用于防止基于过期状态更新。WorkflowPlanSpec 的字段以 `WorkflowPlanSpec` DTO 为准。

失败重试使用 `POST /api/r1/plan-editor/plans/{id}/tasks/{taskId}/retry`。补正后重新评审使用 `POST /api/r1/plan-editor/plans/{id}/resume-review`，在请求体额外提供 `taskId`。两者均要求 `planVersion`、`taskVersion`、`reason`、`warningConfirmed: true` 及有效的 Operator 会话与 CSRF。响应为当前 WorkflowPlan。计划详情中的 `reviewRecovery` 表示是否可以恢复评审。 [任务恢复](TASKS-AND-WORKFLOWS.md#execution-recovery)

### 来源问题与已确认答复

基础路径：`/api/r1/plan-editor/plans/{planId}/questions`。读取要求控制台登录会话；答复要求 operator 权限及 CSRF。这些是控制台接口，不是 Worker token 决策接口。以下例子用于说明契约，尚未实际调用。

| 方法与路径（相对基础路径） | 功能 | 参数/请求体 | 成功返回 |
| --- | --- | --- | --- |
| `GET` | 查看问题、来源文档及答复历史 | 路径 `planId` | Board 对象 |
| `GET /files/{fileId}` | 预览计划当前输出 | 路径 `planId`、`fileId` | `{path,content,truncated}`；内容最多 65,536 字符 |
| `POST /answers` | 显式确认答复并推进计划版本 | 下表 AnswerRequest | Answer 对象 |

AnswerRequest 各字段均必填：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `version` | 整数（Java long） | 面板返回的当前 `planVersion`。 |
| `questionKey` | 字符串 | 面板问题的 `key`，应直接复制。 |
| `sourceFileId` | 字符串 | 问题的 `source.file.id`。 |
| `sourceHash` | 字符串 | 问题的 `source.file.sha256`。 |
| `answer` | 字符串 | 非空，最多 2000 字符；不能包含已确认决定的保留分隔标记。 |
| `confirmed` | 布尔 | 必须为 `true`；草稿答复不具备决定效力。 |

`actor` 从会话取得，不由请求指定。来源必须仍然匹配；计划必须开放，且没有未结束任务、待处理控制或当前版本未过期的待处理修复授权。具体见[数据库流转说明](PLATFORM-IMPLEMENTATION.md#persistence)。

Board 字段：`planVersion`、可空的 `blockedReason`、`questions`、`documents`、`history`、`warnings`。问题对象包含 `key`、`id`、`question`、`impact`、`sourceState`、`affects`（字符串数组）、`context`、`source`、可空的 `decision`。来源/文档包含 `taskId`、`attemptId`、`reviewState`、输出 `file` DTO。`history` 和 `decision` 使用下文 Answer 响应结构。问题提取最多 256 个、单个 JSON 文件最多 1 MiB；提取失败或超限会出现在 `warnings`。

读取例子（使用已有登录会话的 cookie 文件）：

```sh
curl -b cookies.txt 'http://localhost:8080/api/r1/plan-editor/plans/FP-1/questions'
curl -b cookies.txt 'http://localhost:8080/api/r1/plan-editor/plans/FP-1/questions/files/FILE-1'
```

尚无输出问题的面板响应例子，以及已有输出文件时的预览响应例子：

```json
{"planVersion":1,"blockedReason":null,"questions":[],"documents":[],"history":[],"warnings":[]}
```

```json
{"path":"requirements.json","content":"{\"openQuestions\":[]}","truncated":false}
```

面板已有问题时，将其 key、来源文件 ID/哈希及当前版本填入请求文件。以下为示意值，调用前需替换；`CSRF_TOKEN` 为当前会话 token：

```json
{"version":7,"questionKey":"<board question key>","sourceFileId":"FILE-1","sourceHash":"<source SHA-256>","answer":"Use UTC for all report timestamps.","confirmed":true}
```

保存为 `answer.json` 后调用：

```sh
curl -b cookies.txt -H 'Content-Type: application/json' \
  --data-binary @answer.json \
  "http://localhost:8080/api/r1/plan-editor/plans/FP-1/questions/answers?_csrf=${CSRF_TOKEN}"
```

响应例子（生成的 ID、哈希及时间为示意）：

```json
{"id":"QD-example","planId":"FP-1","questionKey":"<board question key>","sourceTaskId":"FP-1~requirements~work-1","sourceFileId":"FILE-1","sourceHash":"<source SHA-256>","questionId":"Q-1","questionText":"Which time zone should reports use?","answer":"Use UTC for all report timestamps.","actor":"operator@example.com","planVersion":8,"decidedAt":"2026-10-16T01:00:00Z"}
```

错误码：`400` 答复无效或未确认；`401` 未登录读取；`403` 权限不足；`404` 计划不存在；`409` 版本/来源过期、状态阻塞或上下文超限。控制器处理的参数/冲突错误返回文本，例如 `Plan changed. Refresh before answering.`。答复追加历史，不改写旧报告，不启动任务，也不授予操作权限。重新答复需提交面板的新版本。

### 单轮修复授权

基础路径：`/api/r1/plan-editor/plans/{id}/repair-authorizations`。两项操作均要求 operator 权限和 CSRF。当前实现固定一轮、有效期一小时；可配置策略模板仍属独立需求方案。

| 方法与路径 | 功能 | 请求 | 返回 |
| --- | --- | --- | --- |
| `POST` 基础路径 | 直接授权修复，或委托指定 Worker 决策是否使用授权 | `planVersion`（long）、`taskId`（来源评审 ID）、`taskVersion`（long）、`reason`（1～2000 字符）、`scope`（1～4000 字符）、可选 `delegateWorkerId`、`warningConfirmed=true` | Authorization 对象 |
| `POST /{authorizationId}/revoke` | 撤销待处理授权 | 路径 ID，无业务请求体 | `{"status":"REVOKED"}` |

`repair.json` 例子：`{"planVersion":8,"taskId":"FP-1~coder~review-3","taskVersion":2,"reason":"Fix review findings","scope":"Correct the timestamp formatting only.","delegateWorkerId":"decision-worker-1","warningConfirmed":true}`。

```sh
curl -b cookies.txt -H 'Content-Type: application/json' --data-binary @repair.json \
  "http://localhost:8080/api/r1/plan-editor/plans/FP-1/repair-authorizations?_csrf=${CSRF_TOKEN}"
curl -b cookies.txt -X POST \
  "http://localhost:8080/api/r1/plan-editor/plans/FP-1/repair-authorizations/RA-example/revoke?_csrf=${CSRF_TOKEN}"
```

代理授权响应例子：`{"id":"RA-example","planId":"FP-1","planVersion":9,"sourceReviewId":"FP-1~coder~review-3","sourceTaskVersion":2,"scope":"Correct the timestamp formatting only.","reason":"Fix review findings","grantedBy":"operator@example.com","delegateWorkerId":"decision-worker-1","decisionTaskId":"RA-example~decision","repairTaskId":null,"status":"PENDING","createdAt":"2026-10-16T01:00:00Z","expiresAt":"2026-10-16T02:00:00Z"}`。响应 DTO 不含数据库字段 `round_budget` 和 `decided_at_epoch_ms`。不指定代理时服务立即尝试消费，因此返回状态不一定是 `PENDING`。

代理必须 ACTIVE、心跳有效、具备 `workflow-recovery-decision`，且不能是来源执行者/评审者。创建额外工作前检查版本、适用条件与授权状态；人工填写的范围传入决策和修复指令。当前文本范围尚不是由程序强制校验的结构化权限策略。状态及保留规则见[数据库字典](PLATFORM-IMPLEMENTATION.md#persistence)。

### Task outputs（Web Console）

| 方法与路径 | 功能 | 参数 | 成功返回 |
| --- | --- | --- | --- |
| `GET /api/r1/task-outputs/tasks/{taskId}` | 列出任务输出 bundle | 路径 `taskId` | `TaskOutputBundle[]` |
| `GET /api/r1/task-outputs/files/{fileId}` | 下载文件 | 路径 `fileId` | 原始二进制；附 `X-Content-SHA256` header |
| `POST /api/r1/task-outputs/files/{fileId}/publication-plans` | 创建发布计划 | `reviewTaskId`、`targetPath`、`reason` | WorkflowPlan JSON |

读接口需登录；创建发布计划需要 operator role。文件响应使用 `application/octet-stream`，下载名由文件路径生成。

## 浏览器页面路由

Web Console 页面包括 `/ui/tasks`、`/ui/workflows`、`/ui/plans`、`/ui/workers` 和 `/ui/login`。人工操作说明见 [Web Console](WEB-CONSOLE.md)。

## 代码来源与维护

本参考根据 `src/main/java/me/asu/aidev/**/protocol/http` 当前控制器及 DTO 整理。请求/响应 DTO 或路由变化时应同步更新本文档；动态领域 DTO（例如 `FleetDashboard`、`WorkflowPlanSpec`、`KnowledgeDocument`、输出注册模型）的完整字段仍以对应 Java 类型为准。
