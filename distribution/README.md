# AIWDE 安装指南

解压后在本文件所在目录执行安装。目标机需要 Python 3.11 或更高版本，安装控制平面时还要有 Java 25。安装器优先使用 uv，也可以用 Python 自带的 venv 和 pip。使用 Codex 的账户需自行安装和登录 Codex。

## Windows

在 PowerShell 里运行以下命令。路径可自行修改。安装器要求使用解压目录以外的新目录或空目录。

```powershell
python .\aiwde.py install --prefix D:\apps\aiwde
Set-Location D:\apps\aiwde
python .\aiwde.py status
python .\aiwde.py start plane
```

也可以用 `.\install.ps1 --prefix D:\apps\aiwde` 安装。若 Java 版本不符，先将 `JAVA_HOME` 设为 JDK 25 的目录。

## Linux

```sh
sh install.sh --prefix "$HOME/aiwde"
cd "$HOME/aiwde"
python3 aiwde.py status
python3 aiwde.py start plane
```

## 选择安装内容

| 安装参数 | 安装内容 |
| --- | --- |
| `--profile full`（默认） | 控制平面、本机员工和浏览器版秘书 |
| `--profile server` | 控制平面和本机员工 |
| `--profile plane` | 控制平面和模型组件，含 Web Console、经理、模型目录、OAuth、价格采集和系统任务适配器。员工部署在别处 |
| `--profile worker` | 独立员工，无需 Java |
| `--profile secretary` | 独立秘书，无需 Java |

完整安装或单装秘书时可加 `--desktop` 安装 Qt。默认从依赖源安装 Python 包。无网络时可选择以下一种方式。

- `--wheelhouse <本机依赖目录>` 只从指定目录安装与目标系统和 Python 版本匹配的依赖。
- `--offline` 复用已有 uv 缓存。
- `--system-site-packages` 允许各组件访问当前基础 Python 的已安装包并检查导入，适合已准备好相应依赖的可信环境。
- `--no-deps` 只准备程序和虚拟环境。后续在安装目录运行 `python aiwde.py configure` 补齐依赖。安装中断也可用此命令恢复，可带相同的离线参数，保留已有配置。

## 首次启动

1. 控制平面默认使用本机 SQLite。`python aiwde.py start plane` 在控制平面就绪后全屏打开桌面。只启动服务时使用 `python aiwde.py start plane --no-browser`。无图形环境或没有支持的浏览器时，可手动访问 [Web Console](http://127.0.0.1:8080/ui)。在「Agent 工厂」配置模型、任务默认和经理默认。用环境密钥时在启动前设置 `OPENAI_API_KEY` 或 `DEEPSEEK_API_KEY`。经理默认配置使用本机 Codex 或环境 API Key。任务使用托管 OAuth 时需另设经理默认配置。使用远程员工时关闭自动启动本机员工。使用本机员工时，工厂的 Python 程序可填 `status` 列出的员工解释器路径。
2. 在另一终端进入安装目录，运行 `python aiwde.py start secretary`，打开[秘书工作台](http://127.0.0.1:8766)。已安装桌面版时也可运行 `python aiwde.py start desktop`。秘书独立配置模型和平台连接。Linux 用 `python3`。
3. 本机员工由工厂按需启动。独立员工先在工厂登记并配置 `AIW_CONTROL_PLANE_URL`、`AIW_WORKER_ID`、`AIW_WORKER_TOKEN` 和模型，再运行 `python aiwde.py start worker`。
4. `python aiwde.py open` 可以独立打开 Plane 桌面。它会连接已经运行的服务，必要时启动本机服务。可加 `--windowed` 以普通窗口打开。设置 `AIW_DESKTOP_URL` 连接远程 Plane，或设置 `AIW_DESKTOP_REMOTE=true` 禁止自动启动本机服务。配置优先级为进程环境、安装目录 `.env`、`~/.config/aid-de/.env`。控制平面优先尝试已安装的 Chromium 系浏览器，然后是 Windows WebView2，最后是系统默认浏览器。
5. `start` 以前台方式运行，用 Ctrl+C 停止。`open` 自动启动的本机服务在后台运行，日志位于 `logs/desktop-start.log`。关闭 App 窗口后服务继续运行。安装器不注册常驻系统服务。`status` 检查发行文件和解释器，不代表模型或服务已连通。

控制平面配置保存在 `application.properties`，SQLite 地址在 `application-sqlite.properties`。启用系统任务前限制 `jobs/` 写入权限，再取消 `aiwde.os-schedule.script-directory` 一行开头的注释并重启。升级时请先停机备份，安装到新目录，核对数据库版本和配置后再切换。完整操作说明见[部署与运维](docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md)。独立知识库、模型服务、系统调度器和业务凭据由各自管理员提供。
