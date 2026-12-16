# 快速开始：本机 Plane 与 Worker

已有 ZIP 时请按[统一安装入口](DEPLOYMENT-AND-OPERATIONS.md#distribution)部署。以下是源码启动方式，需要 JDK 25、Maven 3.9+、Python 3.11+。为经理、模型目录和 OAuth 准备[控制平面依赖](../../src/main/python/requirements.txt)。可在启动目录的 `application.properties` 中设置 `aiwde.plane-runtime.python`，默认使用 Windows 的 `python` 或 Linux 的 `python3`。仅使用远程员工时，控制平面无需本机员工目录。Worker 的环境和依赖由独立项目管理，见[Worker 部署指南](../../../employ/README.md#install)。先用文字任务体验即可，无须 Git 仓库、工作区或 Codex CLI。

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

两种启动脚本都读取项目根目录 `.env`。若直接用 `mvn spring-boot:run`，须自行在该进程环境中设置同样的变量；Maven 不负责读取此文件。启动后打开 `http://127.0.0.1:8080/ui`。首次试用请指向空数据库，Flyway 会执行 V1。切换旧版环境时使用新的数据库路径，并保留旧库及匹配的应用版本。详见[数据库初始化与备份](DEPLOYMENT-AND-OPERATIONS.md#database-upgrade)。

## 2. 配置模型并开始工作

打开“Agent 工厂”，选择模型连接、实际模型和执行方式。API Key 可从对应 Python 进程的 `OPENAI_API_KEY` 或 `DEEPSEEK_API_KEY` 环境变量读取，无须填到网页；兼容服务按设置页选择变量名。模型可从目录选择，也可手动输入。ChatGPT 连接使用现有登录入口；Codex app-server 是备选 Runtime。

工厂按任务需要启动本机 Worker。任务失败时先查看原因和已有结果，再决定重做或修复。远程 Worker 自行管理其设备上的模型连接，不能假定能读取 Plane 本机的凭据文件。

- 简单请求：进入“任务”，填写目标并明确开始。
- 在「许愿池」写下想要的结果，点击「交给经理」。经理在对话里追问，把谈妥的内容整理到目标中，资料齐全后自动派给员工。点击「查看员工任务」跟进进度。需要分析附件时可用「资料与讨论」。
- 在消息框中粘贴截图或选择图片文件，核对缩略图后发送。许愿池交给经理的选图也会交给经办员工。
- 多步骤工作：进入“工作流”，核对任务、LLM 判断和人工问题节点后再开始。保存草稿不会开始业务工作。
- “Workers”查看实际任务与过程；“待处理”处理正式问题和授权。停止领取新任务会保留当前执行，标记离线不等于结束远程进程。

## 3. 连接独立的秘书项目

秘书有独立的项目、运行环境、模型配置和私库。启动及连接控制平面的步骤见[秘书项目指南](../../../personal-secretary/README.md)。
## 4. 不同设备与远程访问

本机模式保持绑定 `127.0.0.1`。需要远程访问控制平面时，先按[远程 Agent mTLS 部署指南](AGENT-MTLS-DEPLOYMENT.md)配置 HTTPS、服务端信任和客户端证书。

远程 Worker 的安装、凭据和启动方式见[Worker 部署指南](../../../employ/README.md#install)。秘书的独立部署、LOCAL/REMOTE 配对及客户端证书配置见[秘书项目指南](../../../personal-secretary/README.md)。