# AI Worker: Digital Employee

让 AI 团队把想法变成明确需求，再通过可观察、可控制的工作流完成工作。

**AI Worker** 由 Control Plane、Worker 和可独立使用的私人秘书组成。许愿池帮助澄清需求，简单任务把目标交给 Worker 自主执行，工作流保存可重复执行的业务规则、人工确认和显式 Agent 步骤。平台保留真实过程、结果、资源记录与人工决定。

软件开发是应用场景之一，也可以处理文字分析和业务流程。Worker 的名称、职责、工作方法、Skills 和参考资料可不同，执行进程按需启动或复用。人通过 Web Console 观察和干预执行；秘书在自己的设备上管理私人对话与资料，按需连接 Plane。

## 数字员工如何协作

```text
模糊想法／原始需求 → 许愿池澄清 → 确认需求
  → 工作流草稿 → 核对并启动 → 任务／LLM 判断／人工问题 → 结果
简单请求 → 简单任务 → 结果
```

每个 Worker 声明自己的能力并主动领取已就绪的任务。任务之间通过依赖关系衔接；控制平面维护状态和执行权，Worker 在租约约束下完成具体工作。审查、验证和审批关联到明确的代码结果，便于追踪做了什么、验证了什么、批准了哪个版本。

| 组成 | 职责 |
| --- | --- |
| 控制平面（Control Plane） | 管理任务与运行生命周期、依赖、调度、租约、工程门禁和审批 |
| Worker | 按角色与能力领取任务，调用 AI Runtime 和工具，提交结果与证据 |
| Web Console | 创建需求、查看任务和时间线、管理 Worker 与并发、处理审批 |
| 人类负责人 | 确认需求与执行方案，在需要时干预或审批 |

项目全称为 **AI Worker: Digital Employee**，正文简称 **AI Worker**。团队成员身份长期保留，运行进程可以重启或复用；进程停止不等于成员资料被删除。

## 当前能力

- **需求与流程**：专业成员结合 Skills 与系统资料澄清愿望，生成待确认的统一工作流；附件可作为原始需求。
- **执行管理**：能力匹配、Worker Pull、租约与心跳、过期租约恢复、执行尝试历史，以及运行暂停、恢复和取消。
- **并发与隔离**：运行级和 Worker 集群级并发预算，Git Worktree 工作区隔离。
- **人工监督**：工程门禁、人类审批、控制台操作、时间线与审计记录。
- **可替换执行端**：提供 Python、TypeScript、JavaScript、Go、Java Worker 示例，以及 Go、Python、TypeScript 流程 Worker。
- **私人秘书**：独立对话、本地小工作、会话日志与真实执行过程查看；确认选定内容后可送入许愿池或委派任务。
- **安排与费用记录**：单次／每日／每周安排，错过时间等待决定；记录已获知的 Token 与价格，缺少信息时显示未记录。

不同 Runtime 的工具能力以当前配置和各自指南为准。保存需求或工作流草稿不会自动开始业务执行；失败时保留原因与结果，重做或修复由用户决定。

## 开始使用

**部署发行版**可直接使用 [Windows 和 Linux 统一安装入口](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#distribution)。在仓库根目录运行 `python scripts/package-aiwde.py` 生成 ZIP 和 SHA-256。解压后执行 `python aiwde.py install --prefix D:\apps\aiwde`，只部署控制平面时加 `--profile plane`。安装完成后进入安装目录运行 `python aiwde.py start plane`。Linux 使用 `python3` 并替换安装路径。

以下步骤适用于从源码启动。

从本机文字任务开始即可，不要求 Git、工作区或 Codex CLI。Windows、Linux／macOS 及远程连接的步骤见 [快速开始](docs/current-zh/QUICK-START.md) / [Quick Start](docs/current/QUICK-START.md)。

### 1. 启动控制平面

准备 JDK 25、Maven 3.9+ 和 Python 3.11+。按快速开始配置项目根目录 `.env` 中的数据库，然后运行现有启动脚本：

```sh
# Windows: .\scripts\startup.bat
bash scripts/startup.sh
```

启动后打开 `http://127.0.0.1:8080/ui`。默认启用 `sqlite` profile，其内置地址为 `jdbc:sqlite:d:/temp/data/aiwde.db`；请按 Quick Start 用 `AIW_DB_URL` 显式指定当前系统的路径。切换 PostgreSQL 时须同时调整 profile 和连接配置，不能只替换 SQLite profile 下的 URL。

### 2. 启动数字员工

在 Agent 工厂中配置模型连接和执行方式。工厂按任务需要启动本机 Worker；外部 Worker 在自身设备上管理模型连接，使用专属 Worker 凭据接入：

- [TypeScript 流程 Worker](workers/demo-workers/demo-worker-typescript/README.md)：角色、Runtime、单进程与多角色启动说明。
- [Python 流程 Worker](workers/process-python/README.md)。
- [Go 流程 Worker](workers/demo-workers/demo-worker-go/README.md)。
- [Worker 总览](workers/README.md)：其他语言示例与协议入口。

Agent 工厂优先复用在线员工，按需启动本机员工。默认模型、运行环境和外部员工接入方式见 [Agent Factory 与外部 Worker](workers/docs/worker.md#agent-factory)。

Python 依赖与 Runtime 须事先准备好。私人秘书可通过 `personal-secretary/scripts/start.ps1` 或 `start.sh` 独立启动；连接本机 Plane 自动登记，远程连接须配对与确认。

### 3. 提出需求并监督执行

打开控制台的「许愿池」（`/ui/goals`），新建愿望，写下期望结果，也可以粘贴截图。「保存草稿」会把图片保存在当前愿望下。「交给经理」前可核对本次要发送的图片，每次最多 4 张 PNG、JPEG、GIF 或 WebP，原图合计最多 512 KiB。经理需要更多信息时，在同一愿望里回复。经理派工后，点「查看员工任务」跟进结果。详见[许愿池操作指南](docs/current-zh/TASKS-AND-WORKFLOWS.md#goal-workshop)。

如需放弃尚未保存的正文和草稿图片，点「重新拾起已保存的愿望」。愿望详情读取失败时，草稿仍可继续编辑。确认放弃并关闭愿望窗口会清除该窗口中待发送的文字和图片。

有客户委托时，在愿望里点「记录业务事项」，单独保存客户代号、交期、约定版本和下一步。从许愿池的「业务跟进」查看各单的日期，再打开原愿望核对进展。详见[第一单的操作示例](docs/current-zh/TASKS-AND-WORKFLOWS.md#goal-business)。

在 Web Console 可查看任务、员工、时间线和结果，按需暂停、恢复、取消运行或处理人工审批。详见 [Web Console 指南](docs/current-zh/15-WEB-CONSOLE.md)。

## 技术基础与运行边界

| 项目 | 当前基础 |
| --- | --- |
| 控制平面 | Java 25、Spring Boot 4.0.8 |
| 持久化 | JDBC + Flyway；本地 SQLite / 共享 PostgreSQL |
| Worker 协议 | 外部进程、主动领取任务、Worker Protocol v1 |
| 配置 | 环境变量使用 `AIW_` 前缀；具体配置键见配置参考 |
| Java 命名空间 | `me.asu.aidev` |

仅绑定回环地址并从本机直接访问时，控制台可自动建立本机会话。远程访问需要登录，启动前配置用户名和非空密码。

```text
AIW_WEB_CONSOLE_USERNAME=admin
AIW_WEB_CONSOLE_PASSWORD=<strong secret>
```

控制台角色包括 `VIEWER`、`OPERATOR`、`APPROVER`、`ADMIN`。浏览器认证仅保护控制台；管理 REST API 仍有独立的信任边界。部署时应限制控制平面只能从本机或受保护的内网访问，或为管理 API 单独提供保护。

工程门禁与人类审批分别管理。当前平台不承诺自动完成 PR 合并、发布或生产部署；生产使用前需单独确认认证、权限、运行时准入和部署要求。更多内容见 [安全与信任边界](docs/ACTION-PERMISSIONS.md)及 [当前限制](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#上线核验)。

项目名称更新不改变现有包名、配置键、API 路径或 Maven 产物名。文档中的历史路径、发布记录和来源文件名按原始事实保留。

## 文档导航

| 需要了解 | 文档 |
| --- | --- |
| 向团队介绍项目 | [3～5 分钟介绍](docs/SYSTEM-OVERVIEW.md) |
| 浏览文档 | [文档导航](docs/index.md) · [English Quick Start](docs/current/QUICK-START.md) |
| 用 AIW-DE 经营一人公司 | [产品路线图、首 90 天与当前进度](docs/current-zh/ROADMAP.md) · [经理复盘计划](docs/current-zh/MANAGER-IMPROVEMENTS.md) |
| 理解系统结构 | [系统概览](docs/SYSTEM-OVERVIEW.md) |
| 接入 Worker | [Worker 协议与参考实现](docs/current-zh/16-CONTROL-PLANE-API.md#worker-protocol-v1) |
| 使用 API | [Control Plane API](docs/current-zh/16-CONTROL-PLANE-API.md) |
| 完整部署 | [Windows 单机](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#windows-deployment) · [整套 ZIP 和桌面秘书打包](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#distribution) · [Linux 主机](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#linux-deployment) |
| 常驻与跨机运行 | [开机启动](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#startup) · [远程员工和秘书](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#remote-deployment) · [知识库](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#knowledge-service) · [升级回退](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#upgrade) |
| 部署与运维 | [运维手册](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md) · [配置参考](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#configuration) |
| 使用容器环境 | [Java 25、Node.js 24 与 Codex 容器](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#docker) |
| 设计委派方案 | [Flexible Workflow 方案](docs/current-zh/TASKS-AND-WORKFLOWS.md#flexible-plan) |
| 排查启动与执行问题 | [故障排查与恢复](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#diagnostics) |


## 私人秘书

秘书在用户自己的设备上运行，使用独立的 SQLite 私库。按[私人秘书使用指南](personal-secretary/README.md)启动服务并配置模型后，即可在浏览器里开始私人对话。

聊天支持纯文字、纯图片或图文一起发送。每条消息最多 4 张 PNG、JPEG、GIF 或 WebP，原图合计最多 512 KiB。秘书直接委派任务时，只转交发送时勾选了「允许把这张图片交给员工」的图片。等回复时可以切换会话或添加下一条消息的图片，草稿按会话保留。

如果秘书提示正忙，等一项工作结束后可再次发送。愿望已提交但结果尚未确认时，打开愿望回执，点「核对原请求」。秘书会向原平台查询该请求并核对愿望编号。

平台身份、授权和回执可在控制台的 `/ui/authority` 查看。保存文件范围后，以保存按钮旁的结果为准。旧版秘书数据迁移与切换仍处于停用状态，详见[离线迁移说明](scripts/secretary_migration/README.md)。
