# Worker 接入与示例

`workers/` 保存 AIW-DE 控制平面使用的 Worker 协议导航和参考 Demo。生产 Python Worker 的源码、部署和运行手册属于独立的 [employ 项目](../../employ/README.md)；这些 Demo 通过公开协议接入，不复制或引用 employ 的实现代码。

## 接入流程

1. 在控制平面「Agent 工厂 → 外部员工接入」为每个进程创建唯一 Worker ID 和专属凭据。凭据只放在运行该 Worker 的主机环境中，不要提交到仓库。
2. 在 Worker 主机设置控制平面地址和 Worker ID。使用控制平面发放的机器凭据时设置 `AIW_WORKER_TOKEN`；本机开发可连接 `http://127.0.0.1:8080`，跨机器连接应使用可验证证书的 HTTPS 地址。
3. 按对应 Demo 的说明准备语言运行环境、模型凭据和场景配置，再启动 Worker 进程。每种实现的具体变量和命令以各自 README 为准。
4. Worker 通过 `Worker Protocol v1` 注册运行时、并发数和能力，随后发送心跳、领取任务、开始租约并提交结果。到控制台「员工」页确认注册与心跳，再用一项低风险文本任务核对领取和回报。
5. 只有实际支持的技术能力才填写 `AIW_WORKER_CAPABILITIES`。场景能力来自 Worker 已加载的配置；额外声明不能替代实现相应的任务结果契约。

接入所需 API 路径、认证、请求体和响应见 [Worker Protocol v1](../docs/current-zh/CONTROL-PLANE-API.md#worker-protocol-v1)；能力如何影响任务匹配见[Worker 能力与分配](../docs/current-zh/WORKER-CAPABILITIES.md)。自定义 Worker 的最小开发步骤见 [Worker 接入手册](../../employ/docs/WORKER-GUIDE.md#worker-development)。

## Demo

| 项目 | 展示内容 | 说明 |
| --- | --- | --- |
| [Go Worker](demo-workers/demo-worker-go/README.md) | Go 进程注册、领取任务、调用运行时并提交结果 | 可作为独立语言实现的协议参考。 |
| [TypeScript Worker](demo-workers/demo-worker-typescript/README.md) | TypeScript 进程接入、运行时和任务交付 | 可作为 Node.js Worker 的协议参考。 |
| [Python SDK 检查](demo-workers/demo-python-with-openai-agents/README.md) | Responses API 和函数调用检查 | 只验证模型服务，不注册为控制平面 Worker。 |
| [部署工作流 Demo](demo-workers/demo-deployer/README.md) | 外部流程提交固定步骤，由 acceptor 通过 Worker Protocol 领取 intake 任务 | 展示工作流 API 与 Worker 协议的组合；它不是通用部署员工。 |

Demo 的依赖、启动参数、模型设置和验收范围各不相同；开始前先阅读对应项目的 README。完整协议定义以控制平面 API 文档为准。

## 生产 Worker

- 安装和启动独立 Python Worker： [employ 部署指南](../../employ/README.md#install)
- 平台托管、运行契约和问题排查： [employ Worker 手册](../../employ/docs/WORKER-GUIDE.md)
- 控制平面页面及机器认证： [Worker Protocol v1](../docs/current-zh/CONTROL-PLANE-API.md#worker-protocol-v1)