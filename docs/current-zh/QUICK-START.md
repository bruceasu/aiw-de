# 快速开始：本机 Plane、Worker 与私人秘书

已有 ZIP 时请按[统一安装入口](DEPLOYMENT-AND-OPERATIONS.md#distribution)部署。以下是源码启动方式，需要 JDK 25、Maven 3.9+、Python 3.11+。为经理、模型目录和 OAuth 准备[控制平面依赖](../../src/main/python/requirements.txt)。可在启动目录的 `application.properties` 中设置 `aiwde.plane-runtime.python`，默认使用 Windows 的 `python` 或 Linux 的 `python3`。仅使用远程员工时，控制平面无需本机员工目录。本机员工和秘书各自安装[员工依赖](../../workers/process-python/requirements.txt)和[秘书依赖](../../personal-secretary/requirements.txt)。先用文字任务体验即可，无须 Git 仓库、工作区或 Codex CLI。

## 1. 启动本机 Plane

在项目根目录创建 `data` 目录，并编辑根目录 `.env`：

```dotenv
AIW_DB_URL=jdbc:sqlite:./data/aiw.db
AIW_BIND_ADDRESS=127.0.0.1
AIW_WEB_CONSOLE_USERNAME=admin
AIW_WEB_CONSOLE_PASSWORD=替换为你自己的管理员密码
```

数据库目录须先存在。默认启用 `sqlite` profile，其内置 URL 是 `jdbc:sqlite:d:/temp/data/aiwde.db`；请像上例一样显式设置 `AIW_DB_URL`，避免 Windows 默认路径不适用于当前设备。切换 PostgreSQL 还需同时调整 profile、驱动和数据库模式，不能只改 URL。管理员密码用于 Plane 登录和本机秘书关联的管理员 Owner，秘书不会再次要求输入该密码。

Windows PowerShell（项目根目录）：

```powershell
New-Item -ItemType Directory -Force data | Out-Null
.\scripts\startup.bat
```

Linux / macOS Bash（项目根目录）：

```bash
mkdir -p data
bash scripts/startup.sh
```

两种启动脚本都读取项目根目录 `.env`。若直接用 `mvn spring-boot:run`，须自行在该进程环境中设置同样的变量；Maven 不负责读取此文件。启动后打开 `http://127.0.0.1:8080/ui`。首次试用请指向新建的空数据库。已有库按[部署与运维](DEPLOYMENT-AND-OPERATIONS.md)核对备份与迁移版本。

## 2. 配置模型并开始工作

打开“Agent 工厂”，选择模型连接、实际模型和执行方式。API Key 可从对应 Python 进程的 `OPENAI_API_KEY` 或 `DEEPSEEK_API_KEY` 环境变量读取，无须填到网页；兼容服务按设置页选择变量名。模型可从目录选择，也可手动输入。ChatGPT 连接使用现有登录入口；Codex app-server 是备选 Runtime。

工厂按任务需要启动本机 Worker。任务失败时先查看原因和已有结果，再决定重做或修复。远程 Worker 自行管理其设备上的模型连接，不能假定能读取 Plane 本机的凭据文件。

- 简单请求：进入“任务”，填写目标并明确开始。
- 在「许愿池」写下想要的结果，点击「交给经理」。经理在对话里追问，把谈妥的内容整理到目标中，资料齐全后自动派给员工。点击「查看员工任务」跟进进度。需要分析附件时可用「资料与讨论」。
- 在消息框中粘贴截图或选择图片文件，核对缩略图后发送。许愿池交给经理的选图也会交给经办员工。秘书私人对话里的图片可在转交时逐张选择。
- 多步骤工作：进入“工作流”，核对任务、LLM 判断和人工问题节点后再开始。保存草稿不会开始业务工作。
- “Workers”查看实际任务与过程；“待处理”处理正式问题和授权。停止领取新任务会保留当前执行，标记离线不等于结束远程进程。

## 3. 私人秘书可以独立运行

在另一个终端使用已准备好秘书依赖的 Python：

```sh
python personal-secretary/main.py
```

默认打开 `http://127.0.0.1:8766`，私库位于用户目录 `.aiw-personal`。在设置中选择模型后即可独立对话，不需要先连接 Plane。秘书读取的是 `personal-secretary/.env`，不是 Plane 根目录 `.env`；直接运行和现有 `start.ps1` / `start.sh` 都遵循这一点。

选择连接本地 Plane 时，使用其 loopback 地址，秘书自动登记到本机配置的管理员 Owner，不做单独 Owner 登录。只发送明确选择并确认的需求或任务，不会上传整段私人历史。

暂停自动处理仍可对话和查看原任务状态；暂停本次执行、取消后续操作是另一组控制。快捷操作只填输入框，由你决定发送。会话日志支持标题／摘要筛选，回复旁可以查看真实运行；切换会话保留输入，刷新网页不会保留未发送草稿。

## 4. 不同设备与远程访问

本机模式保持绑定 `127.0.0.1`。需要远程访问时，先按 [远程 Agent mTLS 部署指南](AGENT-MTLS-DEPLOYMENT.md) 配置 HTTPS、服务端信任和客户端证书；其中有 Windows PowerShell、Linux / macOS 的 CA、签发、文件权限和启动指引。

远程秘书在 Plane 的“Agent 管理”中取得专属配对邀请，由管理员确认身份并启用新进程；选择 REMOTE，不把远程地址当成本机自动信任连接。远程普通 Worker 使用管理员创建的专属 Worker 凭据，配置见 [Python Worker](../../workers/process-python/README.md)。每台设备自行配置模型，凭据路径不是跨设备共享凭据。
