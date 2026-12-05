# 开发员工并接入控制平面

员工是主动向控制平面（Plane）领取任务的进程。控制平面管理调度、租约、审批和任务状态，员工负责准备执行环境、完成分配的任务并回报结果。实现员工可以使用任意语言，模型调用和本地工具由实现自行选择。

- 写新的员工时，先接通下面的最小工作流。
- 想先读实现，可以从 [`demo-workers/`](demo-workers/) 里的 Go 或 TypeScript 示例开始。
- 要部署现有 Python 员工，请看 [Python 员工部署说明](process-python/README.md#install)。

## 一、准备开发环境

准备可访问的开发控制平面，以及一个专门用于联调的员工标识。程序建议从环境读取以下配置。远程接入须使用 HTTPS，并由管理员发放与员工标识绑定的机器凭据。

| 配置 | 用途 |
| --- | --- |
| `AIW_CONTROL_PLANE_URL` | 控制平面基址，例如 `http://127.0.0.1:8080`。客户端在其后拼接协议前缀。 |
| `AIW_WORKER_ID` | 员工唯一标识。多个实例分别使用各自的标识。 |
| `AIW_WORKER_TOKEN` | 员工机器凭据。需要认证时发送 `Authorization: Bearer <员工令牌>`。 |
| `AIW_WORKER_MAX_CONCURRENCY` | 建议先设为 `1`，跑通后再增加并发槽。 |

这些是现有实现采用的启动变量。自定义员工也可以从自己的配置文件取值，最终仍须按协议传入相同字段。模型凭据由各模型后端配置，员工令牌用于接入控制平面。

## 二、实现最小工作流

下列接口使用 `POST`，路径都相对于 `/api/r1/worker-protocol/v1`。带请求体时使用 `Content-Type: application/json`。

| 阶段 | 路径 | 客户端要做什么 |
| --- | --- | --- |
| 注册 | `/workers/register` | 提交 `workerId`、`runtimeType`、`capabilities` 和 `maxConcurrency`。 |
| 员工心跳 | `/workers/{workerId}/heartbeat` | 定期更新员工在线状态，空闲时也继续发送。 |
| 领取任务 | `/tasks/claim` | 提交 `workerId`。`200` 表示领到任务，`204` 表示暂时没有可领任务，等待后再轮询。 |
| 开始 | `/tasks/{taskId}/start` | 提交 `workerId` 和该次领取返回的 `leaseToken`。如果任务有批准的模型指导，按要求同时提交模型选择和版本。 |
| 任务心跳 | `/tasks/{taskId}/heartbeat` | 执行期间携带当前租约续租。有运行时会话时附上 `externalSessionId`。 |
| 完成 | `/tasks/{taskId}/complete` | 携带当前租约和非空的 `report`。按交付契约提供 `handoff` 或 `gitResult`。 |
| 失败 | `/tasks/{taskId}/fail` | 仍持有租约时提交 `failureReason`，必要时附协议支持的 `failureCategory`。 |
| 排空和下线 | `/workers/{workerId}/drain`、`/workers/{workerId}/offline` | 停止领取，等在途执行收尾，再报告下线。 |

### 注册一个能力

以下是需求分析员工的注册请求示例。`runtimeType` 和能力必须对应实际实现，并符合待领取任务的要求。能力只能声明已实现且可用的功能。

```json
{
  "workerId": "requirements-dev-1",
  "runtimeType": "codex-app-server:requirements",
  "capabilities": ["requirement-analysis"],
  "maxConcurrency": 1
}
```

支持基本领取的客户端可以发送 `{"workerId":"requirements-dev-1"}`。如果登记了 `worker-loop-turn-v1`，领取时还须提供 `capabilitiesDigest`。摘要是已注册能力去重并排序后按 UTF-8 JSON 数组编码计算的 SHA-256。

### 执行并回报

领取响应包含任务和执行尝试标识、`skillRef`、`instruction`、`requiredCapabilities`、租约及有效期。使用任务声明的工作位置和冻结输入。遇到实现不了的任务契约时，报告明确原因，避免执行未经支持的操作。

一项报告任务的完成请求可以是：

```json
{
  "workerId": "requirements-dev-1",
  "leaseToken": "<本次领取返回的租约令牌>",
  "report": {
    "verdict": "PASS",
    "summary": "已完成分析，结论和待确认事项如下。"
  }
}
```

`report.verdict` 可为 `PASS` 或 `REPAIR_REQUIRED`。后者适用于任务已得出可交付的判定，但结论要求补正。执行本身失败时使用 `/fail`。Git 交付物按任务契约返回，只有确实生成修订时才填写 `gitResult`。执行说明和审批范围由任务决定，技能、模型输出和工具响应都不能自行扩大授权。

### 处理租约和停止

- 员工心跳和任务心跳分别发送。租约丢失时停止活动并停止提交结果。令牌不写入常规日志。
- 如果任务心跳返回 `stopRequested: true`，请求停止当前模型和工具。在确定活动操作已经结束后调用 `/tasks/{taskId}/stop-acknowledgement`，提交 `workerId` 和 `leaseToken`。
- 提交终态时若连接中断，先核对控制平面记录。响应丢失不能说明任务执行失败，也不应触发整项任务重跑。

## 三、从示例开始

<a id="角色--语言--后端支持矩阵"></a>

从仓库根目录进入 `workers/demo-workers/<示例目录>`，再执行示例的构建和启动命令。

| 示例 | 适合参考的内容 | 从哪里读 |
| --- | --- | --- |
| [Go 员工](demo-workers/demo-worker-go/README.md) | 使用 Go 标准库 HTTP 客户端接入协议，管理续租、工作区和结果交付。 | [`main.go`](demo-workers/demo-worker-go/main.go) 的 `Client`、`slotLoop` 和 `executeTask`。 |
| [TypeScript 员工](demo-workers/demo-worker-typescript/README.md) | 将员工生命周期与模型适配分开，处理执行槽、停止和交接。 | [`src/index.ts`](demo-workers/demo-worker-typescript/src/index.ts) 与 [`runtime-core/attempt.mjs`](demo-workers/demo-worker-typescript/runtime-core/attempt.mjs)。 |
| [Python 模型接口示例](demo-workers/demo-python-with-openai-agents/README.md) | 验证 Responses API 的文本响应和函数调用。这个示例无需注册员工。 | [`agent_worker.py`](demo-workers/demo-python-with-openai-agents/agent_worker.py) 和 [`test_tool_call.py`](demo-workers/demo-python-with-openai-agents/test_tool_call.py)。 |
| [Java 项目部署流程示例](demo-workers/demo-deployer/README.md) | 看 TypeScript 进程怎样为部署请求验收、打包和复制产物，由控制平面组织任务依赖。 | 示例的部署流程和各进程启动说明。 |

也可以直接读 [Python 员工的生命周期实现](process-python/aiw_worker/worker/process_worker.py)。这个实现启动时无需选择专用角色，领取任务后再根据场景和冻结配置加载技能及工具。

## 四、联调顺序和扩展能力

1. 先实现一项报告任务，启动员工，在控制台的「员工」页核对在线状态和能力。
2. 由开发控制平面创建匹配该员工技能和能力的任务，核对 `claim → start → heartbeat → complete` 的状态变化。
3. 再验证空队列、执行失败、停止以及租约丢失。日志用 `workerId`、`taskId` 和 `attemptId` 关联。
4. 基本协议跑通后，再按需接入工作目录和交接、固定技能文件集、模型配置或受控工具。每项能力都按对应契约单独实现并验证，再登记给控制平面。

| 主题 | 资料 |
| --- | --- |
| 字段、状态和 HTTP 接口 | [控制平面接口实现](../src/main/java/me/asu/aidev/worker/protocol/http/WorkerProtocolV1Controller.java) |
| 员工的任务处理和安全边界 | [员工公共执行契约](docs/WORKER_RUNTIME_CONTRACT.md) |
| 工作目录、输入与交接 | [执行位置和交接协议](docs/PLAN-LOCATIONS-AND-HANDOFFS.md) |
| 读取冻结技能文件 | [员工技能文件集](docs/WORKER-SKILL-FILES.md) |
| 工具授权和宿主执行 | [受控执行指南](docs/EXECUTION-GUARD.md) |
| 连接、模型和运行预算 | [员工环境变量](docs/ENVIRONMENT.md)与[运行维护说明](docs/WORKER_OPERATIONS.md) |
