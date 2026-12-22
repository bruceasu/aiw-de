# AI Worker: Digital Employee

让 AI 团队把想法变成明确需求，再通过可观察、可控制的工作流完成工作。

**AI Worker** 由 Control Plane、Worker 和可独立使用的私人秘书组成。秘书可以先协助澄清需求，简单任务把目标交给 Worker 自主执行，工作流保存可重复执行的业务规则、人工确认和显式 Agent 步骤。平台保留真实过程、结果、资源记录与人工决定。

软件开发是应用场景之一，也可以处理文字分析和业务流程。Worker 的名称、职责、工作方法、Skills 和参考资料可不同，执行进程按需启动或复用。人通过 Web Console 观察和干预执行；秘书在自己的设备上管理私人对话与资料，按需连接 Plane。

## 数字员工如何协作

```text
模糊想法／原始需求 → 秘书协助澄清 → 确认需求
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
- **私人秘书**：独立对话、本地小工作、会话日志与真实执行过程查看；确认选定内容后可交给经理或委派任务。
- **费用记录**：记录已获知的 Token 与价格，缺少信息时显示未记录。

不同 Runtime 的工具能力以当前配置和各自指南为准。保存需求或工作流草稿不会自动开始业务执行；失败时保留原因与结果，重做或修复由用户决定。

## 开始使用

**部署发行版**可直接使用 [Windows 和 Linux 统一安装入口](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#distribution)。在仓库根目录运行 `python scripts/package-aiwde.py` 生成 ZIP 和 SHA-256。解压后执行 `python aiwde.py install --prefix D:\apps\aiwde`，只部署控制平面时加 `--profile plane`。安装完成后进入安装目录运行 `python aiwde.py start plane`。Linux 使用 `python3` 并替换安装路径。

以下步骤适用于从源码启动。

独立文字任务可以从「全部功能 → 独立任务」创建，也可以使用 `/api/tasks`。任务直接进入已有调度队列，可按愿望分组并指定已存在的前置任务。查看 [Task API、Worker 接入与数据库说明](docs/current-zh/TASK-CONTROL-PLANE.md)。

从本机文字任务开始即可，不要求 Git、工作区或 Codex CLI。Windows、Linux／macOS 及远程连接的步骤见 [快速开始](docs/current-zh/QUICK-START.md) / [Quick Start](docs/current/QUICK-START.md)。

### 1. 启动控制平面

准备 JDK 25、Maven 3.9+ 和 Python 3.11+。首次启动时，将项目根目录的 [.env.example](.env.example) 复制为 `.env`。示例使用 SQLite，先创建 `data` 目录。已有 `.env` 时，只补充所需的配置，沿用现有数据库地址。

| 配置 | 用途 |
| --- | --- |
| `AIW_DB_URL` | 数据库地址。示例为 `jdbc:sqlite:./data/aiw-v1.db` |
| `AIW_BIND_ADDRESS`、`AIW_PORT` | 本机监听地址和端口，示例为 `127.0.0.1:8080` |
| `AIWDE_OS_SCHEDULE_SCRIPT_DIRECTORY` | 可选，覆盖服务器脚本目录。虚拟根目录下的默认位置为 `/opt/aiw-de/schedules` |

修改好 `.env` 后，从项目根目录运行启动脚本。

```sh
# Windows: .\scripts\startup.bat
bash scripts/startup.sh
```

Windows 的 `.\scripts\startup.bat` 默认开启开发热加载。保存 `src/main/resources` 下的 HTML、CSS 或 JavaScript 后刷新浏览器即可。修改 Java 后在 IDE 编译到 `target/classes`，或另开终端在项目根目录运行 `mvn -DskipTests compile`，DevTools 会自动重启应用上下文。修改 `.env` 后重新运行启动脚本。

控制平面就绪后，启动脚本会尝试用本机 Chrome、Edge 或 Chromium 的 App 窗口打开桌面。找不到可用浏览器时，Windows 会尝试 WebView2。代码仓库的 Windows 开发环境可用 `python -m pip install -r src/main/python/requirements.txt` 安装该宿主，宿主也需要 Windows WebView2 Runtime。宿主不可用时会打开系统默认浏览器，例如 Firefox。无图形环境时可手动访问 `http://127.0.0.1:8080/ui`。

独立入口 `python scripts/desktop.py` 优先连接已运行的 Plane。本机尚未运行时会后台启动服务，启动日志在 `logs/desktop-start.log`。加 `--windowed` 可以普通窗口打开。设置 `AIW_DESKTOP_URL` 指定地址，例如 `https://plane.example.com`。非回环地址自动视为远程，不会启动本机服务。用本机端口转发连接远端时，设 `AIW_DESKTOP_REMOTE=true` 也可禁止自动启动。配置按进程环境、程序目录 `.env`、`~/.config/aid-de/.env` 的顺序读取。默认地址是 `http://127.0.0.1:8080/ui`，可用 `AIW_PORT` 改端口。设置 `AIW_DESKTOP_FULLSCREEN=false` 可默认使用普通窗口。

顶部小屏幕图标和 `Alt+Shift+H` 都可返回桌面。右上角全屏图标和 `Alt+Shift+F` 可切换普通窗口与全屏。右上角电源图标关闭启动器打开的 App 窗口，服务继续运行。系统浏览器若要求手动关闭窗口，可用 `Alt+F4`（Windows / Linux）或 `⌘Q`（macOS）。

只启动服务时，在启动脚本后加 `--no-browser`。Windows 示例为 `.\scripts\startup.bat --no-browser`，若要传 Maven 参数，可接在该参数之后。Linux / macOS 示例为 `bash scripts/startup.sh --no-browser`。

默认启用 `sqlite` profile。切换 PostgreSQL 时须同时调整 profile 和连接配置。新库从 V1 初始化。已有当前 V1 的数据库由 Flyway 继续应用后续迁移。使用更早旧基线的数据库请保留匹配的应用版本。

已配置虚拟根目录时，可把允许排程的脚本放到文件管理器的 `/opt/aiw-de/schedules`，再刷新「定时任务」。已有的 `AIWDE_OS_SCHEDULE_SCRIPT_DIRECTORY` 配置优先，也可在独立部署中用它指定目录。Windows 支持 `.cmd`、`.bat` 和 `.exe`，Linux 支持有执行权限的 `.sh`。触发时间按服务器时区计算。 [部署与排程说明](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md)

### 2. 启动数字员工

在「Agent 工厂 → 模型与连接」中配置 Plane 使用的模型连接和执行方式。员工进程独立启动，在自身设备上管理模型连接。需要专属 Worker 凭据时，在「员工 → 接入凭据」发放：

- [TypeScript 流程 Worker](workers/demo-workers/demo-worker-typescript/README.md)：角色、Runtime、单进程与多角色启动说明。
- [Python 流程 Worker](../employ/README.md)。
- [Go 流程 Worker](workers/demo-workers/demo-worker-go/README.md)。
- [Worker 总览](workers/README.md)：其他语言示例与协议入口。

Agent 工厂管理员工角色、Skills 和运行要求，调度使用已接入的兼容 Worker。默认模型、运行环境和外部员工接入方式见 [Agent Factory 与外部 Worker](../employ/docs/WORKER-GUIDE.md#agent-factory)。

Python 依赖与 Runtime 须事先准备好。私人秘书可通过 `../personal-secretary/scripts/start.ps1` 或 `../personal-secretary/scripts/start.sh` 独立启动；连接本机 Plane 自动登记，远程连接须配对与确认。

### 3. 提出需求并监督执行

明确的工作从「任务」提交。客户委托从「客户业务」新建，关联实际交付任务后核对员工报告，并手动登记发送、客户验收、收款与售后。秘书交给经理的需求可从原会话回执打开讨论。

如需放弃尚未保存的正文和草稿图片，点「重新拾起已保存的愿望」。愿望详情读取失败时，草稿仍可继续编辑。确认放弃并关闭愿望窗口会清除该窗口中待发送的文字和图片。


在 Web Console 可查看任务、员工、时间线和结果，按需暂停、恢复、取消运行或处理人工审批。详见 [Web Console 指南](docs/current-zh/WEB-CONSOLE.md)。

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
| 接入 Worker | [接入说明与 Demo](workers/README.md) · [Worker Protocol v1](docs/current-zh/CONTROL-PLANE-API.md#worker-protocol-v1) |
| 使用 API | [Control Plane API](docs/current-zh/CONTROL-PLANE-API.md) |
| 完整部署 | [Windows 单机](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#windows-deployment) · [整套 ZIP 打包](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#distribution) · [Linux 主机](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#linux-deployment) |
| 常驻与跨机运行 | [开机启动](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#startup) · [远程员工和秘书](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#remote-deployment) · [工作流知识库](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#workflow-knowledge) · [升级回退](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#upgrade) |
| 部署与运维 | [运维手册](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md) · [配置参考](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#configuration) |
| 使用容器环境 | [Java 25、Node.js 24 与 Codex 容器](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#docker) |
| 设计委派方案 | [Flexible Workflow 方案](docs/current-zh/TASKS-AND-WORKFLOWS.md#flexible-plan) |
| 排查启动与执行问题 | [故障排查与恢复](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md#diagnostics) |


## 秘书集成

秘书作为独立项目运行，拥有自己的运行环境、模型配置和 SQLite 私库。安装、启动、桌面外观、远程配对和知识库配置见[秘书项目指南](../personal-secretary/README.md)。控制平面通过 Agent 接口接收秘书明确确认的委派；相关平台契约见[Control Plane API](docs/current-zh/CONTROL-PLANE-API.md)。
