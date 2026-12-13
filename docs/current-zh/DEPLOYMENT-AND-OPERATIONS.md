# 部署与运维

已有发行包请从 [Windows 单机安装](#windows-deployment)或 [Linux 主机](#linux-deployment)开始。需要从源码生成 ZIP 请看[打包分发](#distribution)。另见[登录与开机启动](#startup)、[跨机器部署](#remote-deployment)、[秘书知识库](#knowledge-service)、[升级回退](#upgrade)和[故障定位](#diagnostics)。

## 组件如何连接

```mermaid
flowchart LR
    User[用户] --> Web[Web Console]
    User --> Secretary[私人秘书]
    Secretary --> Private[(用户私库)]
    Secretary -->|确认后委派| Plane[控制平面]
    Secretary -.->|可选 HTTPS| Knowledge[独立知识库]
    Web --> Plane
    Plane --> Data[(SQLite 或 PostgreSQL)]
    Plane --> Manager[经理]
    Plane --> Factory[Agent 工厂]
    Factory -->|按需启动| Local[本机员工]
    Local -->|领取与回报| Plane
    Remote[远程员工] -->|HTTPS 领取与回报| Plane
    Manager --> Model[模型服务]
    Local --> Model
    Remote --> Model
    Secretary --> Model
    Plane -->|到点启动| Workflows[文本工作流]
    Plane -->|登记脚本| OS[操作系统调度器]
    OS -->|到点运行| Jobs[服务器脚本]
```
控制平面负责保存任务、工作流和平台记录。经理使用工厂中的经理默认配置。员工进程主动领取任务，工厂只管理本机进程。秘书可以独立对话，用户确认委派后才将选定内容交给平台。知识库、远程员工、HTTP/MCP 工具和系统脚本都可按需接入。

### 各组件的部署方式

| 组件 | 技术 | 部署方式 | 必需 |
| --- | --- | --- | --- |
| Control Plane | Java 25 | Spring Boot JAR | 是 |
| Web Console | HTML / JS | 随 JAR 部署 | 是 |
| 经理 | Java + Python | 经理、模型目录和 OAuth 代码内置于 JAR，使用控制平面专属的 Python 环境 | 是 |
| Agent 工厂 | Java | 随 JAR 部署 | 是 |
| 数字员工 | Python | 工厂按需启动本机员工，也可接入远程员工 | 执行任务时需要 |
| 数据库 | SQLite / PostgreSQL | 本地文件或独立服务 | 是 |
| 模型服务 | API / Codex | 配置模型连接 | 是 |
| 私人秘书 | Python | 独立进程 | 可选 |
| 秘书桌面版 | PySide6 | 独立桌面程序 | 可选 |
| 系统定时任务 | Python + OS | 随控制平面部署脚本 | 可选 |
| 模型价格采集 | Python | 插件目录 | 可选 |
| 知识库 | 独立服务 | HTTPS 接入 | 可选 |
| 远程员工 | Python 等 | 独立主机 | 可选 |

## 安装前的环境检查

下表记录编写示例时的 Windows 开发机环境。换机后，在实际运行账户下重新核对工具和路径。

| 软件 | 要求 | 当前情况 |
| --- | --- | --- |
| JDK | 25 | 已安装 |
| Maven | 3.9+ | 已安装 3.9.4 |
| Python | 3.11+ | 已找到 Python 3.12 |
| uv | 可选，未安装时使用 venv 和 pip | 已安装 |
| Git | 工程任务 | 已安装 |
| PowerShell 7 | 可选 | 当前终端未找到 |
| SQLite | JDBC | Maven 已配置依赖 |
| Codex CLI | 使用 Codex 时需要 | 尚未核实 |

示例机器的默认 Java 是 8。可以在打包窗口临时指定 JDK 25 和 Maven，再用 `mvn -version` 核对实际使用的 Java。

```powershell
$env:JAVA_HOME = 'C:\green\jdk-25.0.1+8'
$env:MAVEN_HOME = 'C:\green\apache-maven-3.9.4'
$env:Path = "$env:JAVA_HOME\bin;$env:MAVEN_HOME\bin;$env:Path"

```
PowerShell 5.1 也可以执行下文的部署命令。

## 选择环境和启动服务
| 环境 | 启动与存储 |
| --- | --- |
| 本机开发和试用 | 按快速开始用 SQLite 启动单个 Plane，默认监听 127.0.0.1:8080。为数据库设置明确的本机路径并提前创建父目录。 |
| Windows 单机完整部署 | [用 JAR 运行控制平面，配置经理、员工、私人秘书和系统任务](#windows-deployment)。 |
| 共享服务 | 配置 PostgreSQL 和账号，保留数据库、服务凭据与员工之间可访问的交付存储。部署远程访问前先配置相应 TLS、客户端身份和网络限制。 |
| 容器 | 先构建工具镜像和 Spring Boot JAR，再挂载 JAR 和数据卷。[Docker 部署](#docker) |

[本机快速开始](QUICK-START.md) · [远程秘书 mTLS](AGENT-MTLS-DEPLOYMENT.md) · [访问边界](../ACTION-PERMISSIONS.md)

源码启动脚本读取仓库根目录 `.env`。发行版的 `aiwde.py` 使用启动进程环境和安装目录中的 Spring 配置，不复制仓库 `.env`。直接执行 Maven 或 JAR 时，从进程环境或 Spring 配置文件提供同样的配置。基础配置在 `src/main/resources/application.yaml`，SQLite 覆盖在 `application-sqlite.yaml`。Spring 自定义项使用 `aiwde` 根键，显式定义的 `AIW_*` 环境变量继续按各自名字读取。秘书与员工的进程配置分别按组件文档设置。 [基础配置](../../src/main/resources/application.yaml) · [SQLite 配置](../../src/main/resources/application-sqlite.yaml)

在仓库根目录生成 Plane 可执行包时使用 JDK 25 和 Maven：

```sh
mvn clean package

```
共享环境使用 PostgreSQL 时，在运行 JAR 的进程中设置以下配置，并提供数据库密码和控制台密码。非 SQLite profile 读取基础 PostgreSQL 配置；启动后核对实际连接和 Flyway 记录。

```dotenv
SPRING_PROFILES_ACTIVE=postgresql
AIW_DB_URL=jdbc:postgresql://db-host:5432/aiw
AIW_DB_USER=aiw

```

<a id="database-upgrade"></a>

### 数据库初始化、备份和升级

使用本仓库当前 V1 基线的实例，升级前备份数据库。新版控制平面启动时，Flyway 按顺序应用包括 `V2__worker_team_review.sql` 在内的未应用迁移。V2 只新增员工复盘表及索引，不回填历史结论。采用复盘经验后，新成员资料可能含 `experience[].review`，旧版严格反序列化器无法识别。回退时须使用匹配的应用版本和升级前备份，并先保全升级后的新增记录。

后续的 `V3__member_skill_improvements.sql` 新增经理建议表和索引。已存草稿含任务材料节选和 Skill 内容，备份按相应敏感程度处理。默认启动 60 秒后开始本地巡察，每次完成后等待 15 分钟。可通过 `aiwde.manager.patrol-initial-ms` 与 `aiwde.manager.patrol-interval-ms` 设定毫秒数。巡察不调用模型。超过 6 分钟仍在比较的记录在下一次定时巡察时标记失败，需由人决定是否重新发起。详见[经理巡察](15-WEB-CONSOLE.md#manager-improvements)。

`V4__goal_business_revision.sql` 只新增业务记录表和跟进索引，不回填已有愿望。使用当前基线的实例请先停服备份，再随新版启动迁移。确认数据库历史中 V4 已成功，打开原愿望核对任务入口及业务跟进清单。历史包含客户代号、约定文本和确认依据，删除愿望后仍保留。应限制数据库和备份的访问范围。关闭登录时本机控制台共用一个身份。详见[业务记录](TASKS-AND-WORKFLOWS.md#goal-business)。

Flyway 启动时使用 `V1__initial_schema.sql` 初始化空数据库。已有旧迁移记录的数据库应继续使用与其对应的发布版本。本次合并改变了 V1 的校验和，旧库直接切换会遇到 Flyway 校验冲突；全新开始时将 `AIW_DB_URL` 指向另一份空 SQLite 文件或 PostgreSQL 数据库。 [初始 SQL](../../src/main/resources/db/migration/V1__initial_schema.sql)

`V5__goal_delivery.sql` 新增 `goal_delivery`，引用 V4 业务版本，不修改已有约定。升级前停服备份，启动后核对迁移历史和原有业务。核验时的报告节选、登记依据、金额及售后记录随业务历史一起保留。限制数据库与备份访问，勿录入客户原件和银行账号。

[V6](../../src/main/resources/db/migration/V6__external_workflow_receipt.sql) 新增外部工作流回执表，保存工作流、入口、运行编号、时间及事件和内容的摘要。没有历史事件编号的任务不回填。停服备份后升级所有 Plane，确认 Flyway 已到 V6 再启用[按事件去重](16-CONTROL-PLANE-API.md#external-workflow)。回执须与任务一起备份和恢复。旧版不识别该请求头，回退或恢复旧备份前先暂停上游重送，核对备份时间之后已经接收或交付的工作。

复用以前的源码目录时，首次启动前执行 `mvn clean`，清理旧构建输出中复制过的迁移文件。

SQLite 停止所有 Plane 写入后再备份。使用 SQLite 一致快照，或确认 WAL 已完整合入后复制数据库。若保留未合入的 WAL，按同一停机时点保全数据库和对应 WAL。PostgreSQL 使用受控导出或快照，定期恢复到隔离库核验。滚动升级先停止新领取并等待活动租约结算，再停服务备份。回退按实际兼容性恢复匹配的应用和数据库，保留原执行及审计记录。 [迁移源文件](../../src/main/resources/db/migration) · [数据与并发边界](PLATFORM-IMPLEMENTATION.md#persistence)

<a id="business-release-readiness"></a>

### 一人公司试单的上线核验

先在独立环境重演两个模拟客户的订单。使用与目标部署相同的应用版本、数据库类型和费用模式，将实际结果、备份标识和回退版本记在本次发布记录中。

| 项目 | 放行前要核对的结果 |
| --- | --- |
| 业务资料与身份 | 按实际需要验证两个身份的业务列表、详情、写入与交付附件。当前控制台配置一个登录管理员，模拟会话的所有者验证不能代替真实的多租户登录验证。要给彼此不信任的客户使用时，需先验证独立实例、数据库、凭证和交付存储。外部工作流令牌按 Plane 配置，避免跨客户共用。 |
| 迁移与回退 | 把备份还原到隔离路径，验证迁移历史、原订单、金额及任务。用升级前应用和匹配的库副本验证回退，先保留升级后产生的记录。校验和不符时暂停，核对原发布版本和迁移路径。 |
| 恢复与重送 | 备份保留任务和外部工作流回执。恢复后，用同一工作流版本、入口、编号和请求内容重送，得到原运行编号。核对备份时间之后的已接收和已交付事项，再恢复上游发送。项目文件、交付存储和密钥按各自备份核对。 |
| 并发与费用 | 并发重送同一编号，只保留一组任务。若要求费用上限参与准入，部署设置 `AIW_EXECUTION_ACCOUNTING_MODE=enforce`，核对余额含未结算预留、超额拒绝以及未知费用阻塞。默认 `record-only` 记录费用。供应商对账、单次运行约束和多实例争用另行按目标环境验证。 |

**交付文件恢复**　把任务数据库、工作区归档和交接目录保存在同一停机点。恢复到隔离环境时，核对数据库记录的存储路径与测试挂载对应，保护原存储副本。分别核对控制台下载的 SHA-256、归档文件的 SHA-256 和任务尝试对应的交接清单。控制台可从数据库读取已登记的输出，因此下载成功之后还要核对归档与交接文件。远程部署按实际挂载和员工身份复核读取。

**独立实例的验收**　每个实例分别配置数据库、交付及交接目录、管理员、员工凭证和外部工作流令牌。用两套登录会话各自读取一条订单和一个输出文件，再交叉核对订单读写、下载及凭证。相同业务事件编号可以在各自实例内分别使用。实际远程部署还要在目标主机验证证书、挂载路径及服务账号权限。

[本机演练](../../src/test/java/me/asu/aidev/execution/guard/BusinessReleaseReadinessTest.java)使用临时 SQLite 文件、模拟会话、任务写入替身及合成费用数据。它可重复执行，不读取正式数据库、真实客户资料或模型。

<a id="windows-deployment"></a>

## Windows 单机完整部署
以下步骤适用于首次安装。示例把程序放在 `D:\apps\aiwde`，使用本机 SQLite，在当前 Windows 账户下前台运行。控制平面和秘书各有一个入口，员工由工厂按需启动。换安装盘时，请同时修改命令、配置文件和工厂里的绝对路径。

| 运行位置 | 内容 | 如何启动 |
| --- | --- | --- |
| 控制平面主机 | app.jar，包含 Web Console、工作流调度和 Agent 工厂 | Java 25，默认访问 http://127.0.0.1:8080/ui |
| 控制平面主机 | plane-runtime/，安装 `openai` 和 `PyJWT[crypto]` | 经理、模型目录和 OAuth 入口由 JAR 提供，按需启动独立进程 |
| 本机或远程员工主机 | workers/process-python/，包含员工运行环境、配置和技能 | 本机由工厂按需启动，远程由员工主机运行 |
| 用户桌面 | personal-secretary/，含独立私库、浏览器界面和可选 Qt 桌面 | 在用户会话启动，默认访问 http://127.0.0.1:8766 |
| 控制平面主机 | plugins/price-collectors/ 及 scripts/os-schedule/ | 平台按需调用。登记成功的系统任务由 Windows 负责触发 |

安装完成后，单机目录应包含以下内容。数据库和日志在首次启动后生成。

```text
D:\apps\aiwde\
│
├── app.jar
├── aiwde.py
├── application.properties
├── application-sqlite.properties
├── plane-runtime\
│   ├── requirements.txt
│   └── .venv\
│
├── data\
│   └── aiwde.db
│
├── workers\
│   └── process-python\
│       ├── .venv\
│       ├── aiw_worker\
│       ├── aiw_model\
│       ├── profiles\
│       ├── skills\
│       ├── managed_worker.py
│       └── process_worker.py
│
├── personal-secretary\
│   ├── .venv\
│   ├── secretary\
│   ├── skills\
│   ├── knowledge\
│   ├── pet\
│   ├── ui\
│   └── main.py
│
├── plugins\
│   └── price-collectors\
│
├── scripts\
│   └── os-schedule\
│
├── jobs\
├── workspace\
├── logs\
└── .aiwde-install.json

```
安装目录外还有三处需要保留的状态。秘书默认使用当前用户的 `%USERPROFILE%\.aiw-personal`，控制平面默认将模型凭据放在启动账户的 `%USERPROFILE%\.aiw\model-credentials`，Windows 本机模型密钥保存在该账户的 `%LOCALAPPDATA%\AIW-DE\model-keys`。独立备份应放在安装目录以外。

### 1. 核对并解压发行包

从[打包分发](#distribution)取得 ZIP 和经可信渠道核对过的 SHA-256。目标机使用 Java 25 和 Python 3.11+，不需要 Maven。涉及 Git 的任务还要为员工准备 Git。下面的 PowerShell 示例可用于 Windows PowerShell 5.1 和 PowerShell 7。

```powershell
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = 'C:\green\jdk-25.0.1+8'
$python = 'C:\green\python312\python.exe'
$archive = 'D:\apps\AIWDE-1.0.0-SNAPSHOT.zip'
$dest = 'D:\apps\aiwde'
$expected = Read-Host '请输入构建机记录的 SHA-256'
if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $expected.Trim()) {
    throw '校验值不一致，请核对压缩包'
}
Expand-Archive -LiteralPath $archive -DestinationPath 'D:\apps\staging' -ErrorAction Stop
Set-Location 'D:\apps\staging\AIWDE-1.0.0-SNAPSHOT'
```

### 2. 统一安装

在解压目录内执行。目标须为解压目录之外的新目录或空目录。默认安装控制平面、本机员工和浏览器版秘书，需要 Qt 桌面时在安装命令末尾加 `--desktop`。使用 PATH 中的 Python 时也可运行 `.\install.ps1 --prefix $dest`。

```powershell
& $python .\aiwde.py install --prefix $dest
if ($LASTEXITCODE -ne 0) { throw '安装未完成，请核对上方提示' }
Set-Location -LiteralPath $dest
& $python .\aiwde.py status
```

可选组件与离线方式见[发行包选项](#distribution)。`status` 核对发行文件的 SHA-256 和各组件的解释器路径，检查结果不代表模型已连通。依赖下载中断时进入已复制的安装目录，执行 `python aiwde.py configure` 继续。它只补齐缺少的配置文件。安装器不注册开机任务，数据库和日志在首次启动时生成。

### 3. 配置和启动控制平面

安装器生成 `application.properties` 和 `application-sqlite.properties`。默认仅监听回环地址，使用安装目录下的 SQLite。若使用 PostgreSQL，设置 `SPRING_PROFILES_ACTIVE=postgresql` 和数据库连接环境变量。加入远程访问前先配置 HTTPS 与身份校验。以下为关键路径示例，保留安装器生成的实际绝对路径。

```properties
# application.properties
aiwde.plane-runtime.python=D:/apps/aiwde/plane-runtime/.venv/Scripts/python.exe
aiwde.agent-factory.worker-root=D:/apps/aiwde/workers/process-python
aiwde.model-pricing.collector-root=D:/apps/aiwde/plugins/price-collectors
aiwde.model-pricing.python=D:/apps/aiwde/plane-runtime/.venv/Scripts/python.exe
aiwde.os-schedule.adapter=D:/apps/aiwde/scripts/os-schedule/manage.py
aiwde.os-schedule.python=D:/apps/aiwde/plane-runtime/.venv/Scripts/python.exe
#aiwde.os-schedule.script-directory=D:/apps/aiwde/jobs
```

系统任务默认关闭。由管理员限制 `jobs/` 写权限、放入审核过的业务脚本，再取消上面最后一行的注释并重启。任务会以控制平面所在服务器的操作系统账户登记。价格采集器与系统调度脚本默认共用控制平面的解释器。
从安装目录启动，让 Spring 加载同目录的配置。管理员密码在当前窗口交互输入。仅绑定回环地址并直接从本机访问时，控制台可能自动建立本机会话。远程访问需要配置非空密码。重新打开终端后也可直接执行此段。

如果在工厂中选择「使用 API Key（运行环境）」，请先在启动 Java 的进程环境中提供 `OPENAI_API_KEY` 或 `DEEPSEEK_API_KEY`。OpenAI 兼容服务可按需设置 `OPENAI_BASE_URL`。更改环境变量后重启控制平面，让新启动的本机员工继承配置。使用工厂中的登录连接时，可先启动控制平面，再在网页中登录。秘书在自己的进程中单独配置模型。

```powershell
Set-Location 'D:\apps\aiwde'
$password = Read-Host 'AIWDE 管理员密码' -AsSecureString
if ($password.Length -eq 0) { throw '管理员密码不能为空' }
$env:AIW_WEB_CONSOLE_PASSWORD = [System.Net.NetworkCredential]::new('', $password).Password
try {
    & $python .\aiwde.py start plane
} finally {
    Remove-Item Env:AIW_WEB_CONSOLE_PASSWORD -ErrorAction SilentlyContinue
}

```
保持窗口运行，打开 [Web Console](http://127.0.0.1:8080/ui)。确认 `data\aiwde.db` 已在预期位置生成。若启动失败，先看终端和 `logs\aiwde.log`，核对 Java 版本、端口、工作目录和数据库迁移记录。

### 4. 让经理和员工接手任务
1. 进入 [Agent 工厂](http://127.0.0.1:8080/ui/agent-factory)，新建运行配置。选择 OpenAI 兼容 API（`openai-agents`）或 Codex App Server（`codex-app-server`）。选择本机 Codex 登录时，在运行控制平面的 Windows 账户下安装并登录 Codex，按需填写可执行文件路径。
2. 本机员工在「本机运行环境 → 程序路径（高级）」中将「Python 程序」设为 `D:\apps\aiwde\workers\process-python\.venv\Scripts\python.exe` 并开启自动启动。仅用远程员工则关闭本机自动启动。此处的 Python 路径只供员工执行。经理、目录和 OAuth 使用 `aiwde.plane-runtime.python`，所选模型和 Codex 可执行文件仍取自工厂配置。升级时若曾把员工解释器作为登录环境，请单独指定控制平面解释器，或使用安装器新建的环境。
3. 启用并保存配置，确认「任务默认」和「经理默认」都有可用配置。经理目前使用控制平面账户的本机 Codex 或环境 API Key。任务使用托管 OAuth 登录时，为经理另选上述本机配置。
4. 在「任务」提交一条纯文本请求，例如「用三句话说明每日备份的用途」。到[员工页](http://127.0.0.1:8080/ui/workers)查看接单情况，并打开任务核对实际报告。再从[许愿池](http://127.0.0.1:8080/ui/goals)提交一个愿望，点「交给经理」，核对经理的回复和派工记录。
要处理项目文件，在控制台登记实际项目目录并核对工作范围。普通 Codex 任务可继承宿主账户的文件和网络权限，部署时应为执行账户分配符合任务范围的权限。详见[员工部署与工作区权限](../../workers/process-python/README.md#install)。

### 5. 启动并连接私人秘书
在另一个 PowerShell 窗口进入 `D:\apps\aiwde`。浏览器版运行 `python aiwde.py start secretary`，已安装 Qt 依赖时可运行 `python aiwde.py start desktop`。桌面版会复用或启动本机秘书服务。秘书读取 `personal-secretary/.env`，私人记录默认保存在用户目录的 `.aiw-personal`。

打开[秘书工作台](http://127.0.0.1:8766)，先配置秘书自己的模型并发送一条消息。再到「设置 → Control Plane Agent 连接」选择本机平台，填写 `http://127.0.0.1:8080`，按界面提示确认本机连接。本机连接会自动登记到配置的管理员身份。选取一条测试内容，确认后提交给经理，核对秘书回执与控制台里的愿望编号是否一致。需要搜索私人资料时可[接入独立知识库](#knowledge-service)。[私人秘书使用指南](../../personal-secretary/README.md)

### 6. 验收定时任务与重启恢复
| 验收项 | 操作与预期结果 |
| --- | --- |
| 完整工作流 | 在「工作流」建立包含文本任务、人工确认和结束节点的流程。启动后在「待处理」答复问题，回到原执行检查节点顺序和最终报告。 |
| 工作流计划 | 为文本工作流安排几分钟后执行一次，保持控制平面在线。到点后打开关联执行，核对实际结果。错过触发分钟后，计划会等待人工确认。 |
| Windows 系统任务 | 在 jobs\ 放入管理员准备的测试脚本，例如只向指定日志追加时间的 check.cmd。在[工具目录](http://127.0.0.1:8080/ui/tools)的「服务器计划任务」中按服务器当地时间登记一次性任务，名称填 check-once。在 Windows 任务计划程序中查找 aiwde-tools-check-once，核对运行账户、下次运行时间和登录条件。 |
| 独立触发 | 在测试环境等待员工结束工作，停止控制平面并保持主机运行。到点后核对脚本日志和 Windows 任务历史。重启控制平面后清理测试任务。 |
| 持久化 | 从原工作目录按第 3 步重启，确认历史任务、运行配置和模型连接可用。重新打开秘书，核对私人会话和平台连接。 |

系统任务登记、查询和取消都使用控制平面进程的操作系统账户。测试时可在 `jobs\check.cmd` 中写入下面两行，确保该账户可以向日志目录写入。登记结果只能确认调度器收到任务，实际执行时间以日志为准。

```bat
@echo off
>>"D:\apps\aiwde\logs\schedule-check.log" echo %DATE% %TIME%

```

<a id="distribution"></a>

## 打包分发

### 整套程序的 ZIP

构建机需要 Git 工作树、JDK 25、Maven 3.9+ 和 Python 3.11+。从仓库根目录运行[发行脚本](../../scripts/package-aiwde.py)。脚本在独立临时目录构建 Spring Boot JAR，跳过测试编译和执行，核对模型程序、受控工作流配置和迁移清单，再收集各组件的发行文件。

```powershell
python scripts/package-aiwde.py
```

Maven 依赖已缓存可加 `--offline`。已有同一源码版本的 Spring Boot 可执行 JAR 可加 `--jar target/aiw-de-r10-1.0.0-SNAPSHOT.jar`。Linux 使用 `python3`。当前产物为 `dist/AIWDE-1.0.0-SNAPSHOT.zip` 和 `.zip.sha256`，同一个 ZIP 供 Windows 和 Linux 使用。构建时使用 Git 工作树的当前内容。指定源码目录下尚未暂存的 Java、Python 和秘书界面文件也会进入包。正式发布前请核对工作区差异和包内 `manifest.json`。

ZIP 内含安装入口、逐文件校验清单、控制平面 JAR、Web Console、模型组件依赖清单、员工、秘书、Qt 源程序、价格插件、Windows 与 Linux 调度适配器和操作说明。虚拟环境在目标机创建。Java、Python、第三方依赖、Codex 可执行文件、独立知识库和系统调度服务另行准备。`.env`、数据库、密钥、用户脚本、日志和业务目录不随包分发。

| `install` 选项 | 部署方式 |
| --- | --- |
| `--profile full` | 默认。控制平面、本机员工、浏览器版秘书。 |
| `--profile server` | 控制平面与本机员工。秘书在用户设备上运行。 |
| `--profile plane` | 控制平面、经理、模型目录、OAuth、价格采集和系统调度适配器。没有本机员工目录。 |
| `--profile worker` | 仅员工。无需 Java。 |
| `--profile secretary` | 仅秘书。无需 Java。 |
| `--desktop` | 随 `full` 或 `secretary` 安装 Qt。 |

默认从依赖源安装各组件依赖。安装或运行 `configure` 时可以在以下选项中选择一个。

- `--wheelhouse D:\packages` 只使用准备好的同平台、同 Python 版本的 wheel 和全部传递依赖。
- `--offline` 使用已有 uv 缓存。缓存不全会停止，不会切回网络。
- `--system-site-packages` 复用启动安装器的基础 Python 已有的包，并检查必要模块能否导入。仅适用于可信、已准备好依赖的环境，后续更新基础包也会影响组件。
- `--no-deps` 跳过依赖安装。适用于先准备目录，使用 SDK、OAuth 或 Qt 前仍需补齐相应依赖。

在安装目录运行 `python aiwde.py start plane`、`start secretary`、`start desktop` 或 `start worker` 前台启动对应组件。停止用 Ctrl+C 或交给服务管理器。卸载时先按[停机与备份](#upgrade)处理，另行取消已登记的系统任务和开机入口，迁出数据、凭据、工作区与脚本后再移除程序。安装器不会自动删除这些文件。

### 单独分发桌面秘书
在已安装桌面依赖的 Windows 构建机上执行。PyInstaller 会把秘书服务、Qt 桌面和界面资源放进同一个目录。

```powershell
Set-Location 'D:\apps\aiwde\personal-secretary'
uv pip install --python .\.venv\Scripts\python.exe PyInstaller
if ($LASTEXITCODE -ne 0) { throw '安装 PyInstaller 失败' }
.\scripts\package-windows.ps1

```
将整个 `dist\AIWPersonalSecretary\` 目录交给用户，运行其中的 `AIWPersonalSecretary.exe`。在目标用户账户下配置模型和平台连接。Linux 构建机使用 `bash scripts/package-linux.sh`，同样先在秘书虚拟环境安装桌面依赖和 PyInstaller。[Windows 打包入口](../../personal-secretary/scripts/package-windows.ps1) · [Linux 打包入口](../../personal-secretary/scripts/package-linux.sh)

<a id="startup"></a>

## 登录与开机启动
先以前台方式完成验收，再选择常驻方式。Windows 可用「任务计划程序 → 创建任务」托管控制平面。使用现有 Windows 服务包装器的环境，也可将下表的程序、参数、工作目录和运行账户交给包装器。两种方式选一种，避免重复启动同一实例。

| 设置 | Windows 控制平面示例 |
| --- | --- |
| 名称与触发器 | AIWDE-Control，触发器选「启动时」 |
| 运行账户 | 选择已配置模型并能访问数据、员工目录和项目的账户。需要无人登录运行时，选择「不管用户是否登录都要运行」，按系统提示配置账户并实测 |
| 程序 | C:\green\jdk-25.0.1+8\bin\java.exe |
| 添加参数 | --enable-native-access=ALL-UNNAMED -jar D:\apps\aiwde\app.jar |
| 起始于 | D:\apps\aiwde |
| 持续运行 | 取消固定运行时长上限，已有实例运行时选择「不启动新实例」。首次启用前先结束前台实例 |

第 3 步中交互输入的密码只在当次进程有效。无人值守启动前，用运行账户可读的受保护配置提供 `aiwde.web-console.auth.password`，或由服务管理器注入 `AIW_WEB_CONSOLE_PASSWORD`。选择运行环境 API Key 时也要为实际进程提供对应变量。密码和密钥应留在分发包、启动参数和日志之外。使用本机模型加密存储时，首次配置和后续启动应使用同一 Windows 账户。

秘书桌面版适合随用户登录启动。在 `personal-secretary` 下运行 `.\scripts\create-desktop-shortcut.ps1`，将桌面生成的 `AIW Secretary.lnk` 复制到运行 `shell:startup` 打开的当前用户启动目录。使用打包版时可把指向 `AIWPersonalSecretary.exe` 的快捷方式放到同一位置。选择其中一个入口。[快捷方式脚本](../../personal-secretary/scripts/create-desktop-shortcut.ps1)

重启后分别核对控制平面日志、8080 控制台、秘书托盘和 8766 工作台。再提交一条文本任务，检查经理能否读取模型、员工能否启动并交付。仅看到端口监听时，仍需完成这一步。

<a id="remote-deployment"></a>

## 跨机器部署
控制平面主机可用 `--profile plane`，只保留 JAR、控制平面 Python 环境、插件和数据库连接。工厂关闭自动启动本机员工。受控工作流优先使用本机定制的 `general-work.toml`、`workspace-work.toml`。未安装本机员工时使用 JAR 内同版本的配置，远程员工须使用匹配的配置内容。秘书可用 `--profile secretary` 部署到用户设备上，保留本机私库。远程地址必须是目标设备可访问且证书匹配的 HTTPS 地址。

### 远程员工
1. 在控制平面的「Agent 工厂 → 外部员工接入」中创建唯一员工 ID 和专属凭据。将凭据通过员工主机的私密配置传给 `AIW_WORKER_TOKEN`，重连时沿用同一个员工 ID。
2. 在员工主机的解压目录执行 `python aiwde.py install --profile worker --prefix D:\apps\aiwde`。下例选用 API 后端，启动前为该进程设置模型凭据。若采用本机 Codex 登录，改用 `codex-app-server` 并在员工账户下完成登录。
3. 在员工主机上运行以下命令，按实际部署替换域名、端口和员工 ID。使用受信任的 HTTPS 入口，确保员工主机能验证服务端证书。

```powershell
Set-Location 'D:\apps\aiwde\workers\process-python'
$env:AIW_CONTROL_PLANE_URL = 'https://plane.example.com:8443'
$env:AIW_WORKER_ID = 'office-worker-01'
$env:AIW_AGENT_RUNTIME = 'openai-agents'
if (-not $env:AIW_WORKER_TOKEN) { throw '请先配置员工专属凭据' }
.\.venv\Scripts\python.exe .\process_worker.py

```
看到 `registered worker=` 后，到控制台核对同一 ID 的心跳和任务报告。涉及文件交付时，双方要能访问约定的工作目录和交付存储，核对实际挂载及 `AIW_HANDOFF_STORE_ID`。使用 AIW Issue 或 Skill 命令时，在执行该任务的员工账户下安装 `aiw` 和对应插件，确认其 PATH 可找到命令。[员工接入](../../workers/process-python/README.md#install) · [额外命令配置](15-WEB-CONSOLE.md)

### 远程秘书
按[远程 mTLS 手册](AGENT-MTLS-DEPLOYMENT.md)配置服务端证书、信任库和秘书客户端证书。示例监听端口为 8443。启用 `agent-mtls` 时显式保留所需数据库 profile，例如 SQLite 使用 `SPRING_PROFILES_ACTIVE=sqlite,agent-mtls`。同步核对原先的 `server.address`、`server.port` 和外部配置，确认最终监听地址、协议与数据库。工厂启动的本机员工默认连接回环地址，若证书只包含域名，将 `aiwde.agent-factory.control-plane-url` 设为本机也能访问且与证书匹配的 HTTPS 地址。

管理员在「Agent 管理」创建专属配对邀请。秘书设备配置 `AIW_AGENT_CLIENT_CERT`、`AIW_AGENT_CLIENT_KEY` 和需要时的 `AIW_AGENT_SERVER_CA`，在设置中选择 REMOTE 并完成配对。管理员核对指纹、批准身份并启用当前进程。最后从秘书提交一条已确认的测试愿望，在控制台核对原请求和回执。

<a id="knowledge-service"></a>

## 秘书知识库
知识库是独立的可选服务。使用配套的 `knowledge-base` 项目时，在该项目中按 `README.zh.md` 构建 JAR，按 `deploy/personal/README.md` 准备个人模式、HTTPS 代理及凭据。若与控制平面同机，建议将知识库后端端口改为 `8081`，避免占用控制平面的 `8080`，并同步修改代理上游。示例配置如下，域名、文件和工作区按实际环境填写。

```toml
workspace_root = "D:/apps/knowledge/data"
http_bind_host = "127.0.0.1"
port = 8081
personal_knowledge_enabled = true
public_base_url = "https://knowledge.example.com"
secretary_credentials_file = "D:/private/knowledge/secretary.json"
trusted_proxy_secret_file = "D:/private/knowledge/proxy-secret"

```

在独立的 `knowledge-base` 仓库根目录执行 `mvn clean package`，把上面的设置合并到该项目的 `config.toml`。使用 JDK 17 或更高版本并为知识库单独准备可写工作区。

1. 在知识库主机准备独立的代理密钥和秘书令牌。凭据文件保存令牌摘要、授权集合与 `knowledge:read` 范围。需要保存笔记时再授予 `knowledge:note:create`。用 `java -jar target/knowledge-base-1.0.0-SNAPSHOT.jar --config config.toml` 启动后端。按知识库部署说明启动 HTTPS 代理，上游指向 `127.0.0.1:8081`。
2. **核对 API 路径。** [秘书客户端](../../personal-secretary/knowledge/client.py)与知识库的 `PersonalHttpRoutes.java`、`Caddyfile.example` 统一使用 `/api/secretary/`。连接设置只填 HTTPS 站点地址。若曾设置旧前缀转换，请移除对应规则，保留原有身份和权限检查。确认 `GET /api/secretary/capabilities` 返回 HTTP 200 和版本为 `1.0` 的 JSON，再测试搜索、读取、创建笔记和按幂等键查询创建状态。
3. 在秘书「设置 → 私人知识库」填写 HTTPS 主机地址，例如 `https://knowledge.example.com`，以及独立 Bearer 令牌原值，勾选启用。地址只含协议、主机和可选端口，API 路径由客户端添加。
4. 用一份已知资料验证搜索、正文读取和来源链接。若能力检查失败，先看路径、证书、令牌和授权集合，再查看代理是否返回了登录页面。

<a id="workflow-knowledge"></a>

### 工作流知识库只读连接

此项独立于私人秘书，默认关闭。控制平面使用配套 `knowledge-base` 的 HTTPS `/api/secretary/` 接口。为工作资料单独签发仅有 `knowledge:read` 且只允许所需集合的令牌。将令牌原值单独存入控制平面账号可读的私密文件，放在员工工作目录和代码库之外。不要复用私人秘书的令牌。

启动控制平面前设置 `AIW_WORKFLOW_KNOWLEDGE_URL`（如 `https://knowledge.example.com`，只填站点地址）和 `AIW_WORKFLOW_KNOWLEDGE_TOKEN_FILE`（令牌文件的绝对路径）。两项齐备后，配置的控制台管理员可在[本次执行](TASKS-AND-WORKFLOWS.md#workflow-knowledge)中选择资料。本机自动登录模式下，共用控制台的人享有同一账号权限。先用非敏感文档试跑，确认员工支持 `task-materials-v1`。

<a id="linux-deployment"></a>

## Linux 主机部署
以下示例假设已准备 Java 25 和 Python 3.11+，ZIP 和校验文件位于当前目录。先通过可信渠道核对 SHA-256。已有安装按[升级回退](#upgrade)处理。

```bash
set -euo pipefail
sha256sum -c AIWDE-1.0.0-SNAPSHOT.zip.sha256
unzip AIWDE-1.0.0-SNAPSHOT.zip
cd AIWDE-1.0.0-SNAPSHOT
sh install.sh --prefix "$HOME/aiwde" --profile server
cd "$HOME/aiwde"
python3 aiwde.py status
python3 aiwde.py start plane
```

无本机员工时改用 `--profile plane`。需要同机秘书时改用 `--profile full`，再在另一终端运行 `python3 aiwde.py start secretary`。安装器会填写实际的 SQLite 和解释器路径，Linux 虚拟环境使用 `.venv/bin/python`。远程访问时配置 `AIW_WEB_CONSOLE_PASSWORD`、HTTPS 与身份校验。需要加密保存模型连接时按[模型认证说明](../MODEL-AUTHENTICATION.md)配置并妥善保管固定的 `AIW_MODEL_CREDENTIAL_KEY`。

Linux 周期任务需要 `crontab` 和运行中的 cron 服务，一次性任务需要 `at`、`atq`、`atrm` 和运行中的 `atd`。将有执行权限的 `.sh` 文件放入 `jobs/`，以服务账户核对可登记、查询和取消任务。系统任务要在宿主机独立触发时，适配器需要访问宿主机调度器。[系统任务配置](TASKS-AND-WORKFLOWS.md#选择计划任务的执行位置)

<a id="upgrade"></a>

## 停机、升级与回退
1. **记录当前状态。** 保存应用版本、数据库位置、配置、工厂解释器路径和工作目录。列出独立系统任务及其引用的脚本路径。计划切换期间须暂停的系统任务要在操作系统中单独处理。
2. **停止新工作。** 暂停相关工作流计划，停止新派工，将员工设为 Drain 并等待活动租约结束。从托盘停止秘书本地服务并退出桌面，或在秘书目录运行 `.\scripts\stop.ps1 -Python .\.venv\Scripts\python.exe`。前台控制平面用 Ctrl+C 结束，常驻实例先暂停自动启动并按托管方式停止。
3. **备份。** 控制平面停止后备份 SQLite 数据库及同目录的配套文件，PostgreSQL 使用受控快照或导出。分别保存秘书私库、项目、工作成果和业务脚本。模型凭据和密钥按[存储说明](../MODEL-AUTHENTICATION.md)单独保护。
4. **切换版本。** 在新目录准备同版本的 JAR、员工、适配器和插件。先用数据库副本核对 Flyway 兼容性，再切换实际实例。核对工厂与系统任务中的绝对路径，确认只运行一套控制平面。重启秘书服务和桌面，重复文本任务、委派和定时任务验收。
5. **回退。** 验收失败时先停止新实例，保留切换后的数据和日志，再恢复匹配的旧程序、配置与数据库。核对切换期间已发生的脚本执行和任务交付，确认后恢复派工与计划，避免重复执行。

<a id="configuration"></a>

## 配置参考
| 配置 | 用途及默认值 |
| --- | --- |
| AIW_BIND_ADDRESS、AIW_PORT | 监听地址和端口，默认 127.0.0.1 与 8080。 |
| AIW_DB_URL、AIW_DB_USER、AIW_DB_PASSWORD | 数据库连接。SQLite 内置 URL 为 jdbc:sqlite:d:/temp/data/aiwde.db，跨设备运行时显式指定路径。 |
| AIW_WEB_CONSOLE_USERNAME、AIW_WEB_CONSOLE_PASSWORD | 控制台登录。默认用户名 admin，密码需设置非空值。 |
| AIW_WEB_CONSOLE_SESSION_TIMEOUT、AIW_WEB_CONSOLE_COOKIE_SECURE | 会话超时默认 8h，Cookie Secure 默认 false。按 HTTPS 部署配置。 |
| AIW_LEASE_RECOVERY_ENABLED、AIW_LEASE_RECOVERY_INTERVAL_MS、AIW_LEASE_RECOVERY_BATCH_SIZE | 租约恢复开关、扫描周期与批量大小，默认 true、5000、100。 |
| AIW_FLEET_MAX_PARALLELISM | 新数据库的 Fleet 并发初值，默认 0。运行中设置保存在数据库，重启继续使用已保存值。 |
| AIW_RUN_DEFAULT_MAX_PARALLELISM | 旧式 Run 的新纪录默认并发，0 为不限制。 |
| AIW_EXECUTION_ACCOUNTING_MODE | 执行计量模式，默认 record-only。 |
| AIW_MANAGER_AUTOMATIC_DIAGNOSIS | 经理自动诊断，默认 true。将值改为 false 并重启后，符合条件的任务仍可手动请求诊断。 |
| AIW_MANAGER_AUTOMATIC_RATE_LIMIT_RETRY | 默认 false。启用后，在确认纯文本任务首次遇到限流且原租约结束时，经理可等待一分钟再重试一次。 |
| AIW_HANDOFF_STORE_ID | 执行存储标识。需共享交付位置的外部员工应使用一致标识，并实际验证挂载。 |
| `aiwde.plane-runtime.python` | 经理、模型目录和 OAuth 专用解释器。源码启动时 Windows 默认 `python`，Linux 默认 `python3`。安装器指定 `plane-runtime/.venv` 下的绝对路径。 |
| aiwde.agent-factory.worker-root | 本机员工程序与配置目录，可用 AIWDE_AGENTFACTORY_WORKERROOT 设置。 |
| aiwde.agent-factory.max-workers、aiwde.agent-factory.max-workers-per-configuration | 本机工厂总容量及单一运行配置的进程上限。 |
| `aiwde.agent-factory.control-plane-url` | 本机员工回连地址。默认根据控制平面协议、端口和上下文路径生成回环 URL。 |
| `aiwde.workflow.schedule-poll-ms` | 工作流计划轮询间隔，默认 5000 毫秒。 |
| `aiwde.os-schedule.script-directory`、`adapter`、`python` | 同一配置前缀下分别指定业务脚本目录、调度入口和解释器。业务脚本目录为空时，系统调度功能关闭。 |
| `aiwde.model-pricing.enabled`、`collector-root`、`python` | 同一配置前缀下分别控制采集开关、采集器目录和解释器。价格采集默认开启。 |

模型凭据、运行配置及任务和经理默认项在工厂和模型设置中管理。改名更新显示名称，引用仍使用原配置 ID。删除前先解除员工、工作流和未结束调度的引用，并按页面要求改选默认项。已派发任务保留固定版本。 [工厂配置](../../workers/docs/worker.md#agent-factory) · [模型认证与存储](../MODEL-AUTHENTICATION.md)

### 价格采集和离线部署

启用后，控制平面在就绪约 5 秒后首次检查 OpenAI 和 DeepSeek 价格，此后每轮结束约 24 小时再检查。保留 `plugins/price-collectors/runner.py` 和供应商模块，允许采集器访问相应公开价格来源。在模型请求页面查看采集状态和观测时间，采集失败时查看控制平面日志。离线部署可在启动前设置 `aiwde.model-pricing.enabled=false`。价格缺失时，费用仍待核实。[价格插件说明](../../plugins/price-collectors/README.md)

### 人工审批与 Telegram
`AIW_APPROVAL_POLICY` 支持 `MANUAL` 和 `REQUIRED`。通过 `AIW_APPROVAL_REQUESTED_BY` 记录请求者，`AIW_APPROVAL_CHANNEL` 选择 `API`、`TELEGRAM`、`TEAMS`、`WEB` 或 `CLI`，可用 `AIW_APPROVAL_CHANNEL_REF` 提供渠道引用。

`AIW_TELEGRAM_ENABLED` 默认关闭。启用须提供 `AIW_TELEGRAM_BOT_TOKEN`、`AIW_TELEGRAM_ALLOWED_USER_IDS`，并确认审批可解析到 `AIW_TELEGRAM_CHAT_ID` 或该请求的渠道。其余配置为 `AIW_TELEGRAM_API_BASE`、`AIW_TELEGRAM_POLL_TIMEOUT_SECONDS`（30 秒）和 `AIW_TELEGRAM_BACKOFF_MS`（1,000 毫秒）。 [审批接口](16-CONTROL-PLANE-API.md#approval-api)

### 共享工具目录
在 `/ui/tools` 登记远程 MCP 工具或 HTTP 操作。管理员维护入参、启停和目录，已连接员工通过自身 Bearer 凭据查找启用条目。任务或节点授权绑定目录工具版本，实际执行核对租约和授权。指令中列出工具、技能中要求工具和目录中启用工具各有用途，任务的具体工具授权在任务详情管理。

`AIW_SHARED_HTTP_ENDPOINTS` 和 `AIW_SHARED_MCP_ENDPOINTS` 接收用逗号分隔的完整目标地址，默认空。HTTP 操作限 HTTPS GET。共享 MCP 使用 Streamable HTTP JSON 响应，可用 HTTPS 和 `127.0.0.1` 的 HTTP。目录入参支持平面的字符串、整数和布尔值。通过任务详情撤销授权或核对未知操作。

登记后可用任务已获授权的操作核对目录版本和实际响应。 [控制台操作](15-WEB-CONSOLE.md)

## 员工接入和滚动更新
本机由工厂按需启动。外部员工配置 Plane URL、唯一员工 ID、专用凭据、角色、技术能力、并发容量和实际运行时。每个使用仓库的员工都要验证配置的仓库引用和可达目录。不同实现的时间参数和审批变量以对应 README 为准。 [员工部署入口](../../workers/README.md) · [协议](16-CONTROL-PLANE-API.md#worker-protocol-v1) · [能力配置](WORKER-CAPABILITIES.md)

维护前把员工设为 Drain，等待当前租约结束再停止进程并替换。降低 Fleet 上限会阻止新领取，现有活动租约继续结算。管理员独立核对远端进程是否真实结束。标记 Offline 保存管理状态，必要时仍需到远端操作原进程。

<a id="diagnostics"></a>

## 故障定位与恢复
先用与问题匹配的入口定位。Fleet 状态可以从控制台 Workers、系统页，或 `GET /api/r1/fleet/dashboard` 和 `GET /api/r1/fleet/scheduling` 读取。任务失败优先查看实际 Attempt、时间线和员工所在设备的日志。

| 现象 | 核对位置 |
| --- | --- |
| 无法登录控制台 | 确认当前实例地址、启动进程实际加载的用户名和非空密码。修改环境后重启对应 Plane。 |
| 秘书连错 Plane 或绑定管理员不符 | 先核对 Plane 地址和数据库。要继续旧任务，连接使用原数据库的实例；要用当前本机 Plane，在原秘书设置选「重新配对本机 Plane」。该流程保留原目录、端口、私人对话与模型设置，旧平台运行记录进入封存。 [秘书连接说明](../../personal-secretary/README.md) |
| 员工注册或请求返回 401 | 核对目标 Plane、当前专用凭据、身份状态与有效期。 |
| 员工续租、完成或失败上报返回 409 | 核对原租约、尝试、任务当前版本及已接收回执，按租约失效流程停止和报告。 |
| READY 却无人领取 | 检查 unmatchedReady 能力匹配、capacityBlockedReady 员工容量、admissionBlockedReady 作业并发、fleetAdmissionBlockedReady 全局容量及 policyBlockedReady 策略。 |
| 员工消失或很久无结果 | 检查原进程、心跳、日志和租约。长耗时提示属于诊断信息。按中断核对结果后决定恢复或重试。 |
| overcommittedSlots 大于 0 | 近期降并发上限时，留意健康在途租约是否逐步排空。 |
| accountingDelta 非零 | 核对实际任务及租约账本，保留一致性错误和原证据。 |
| SQLite 约 30 秒后报 500 | 检查持有唯一连接时是否在 JDBC 回调里又发起查询。优先通过 JOIN 或结束原查询后再读取。 |
| Telegram 无法启动或收不到审批 | 核对 Bot Token、允许用户及该审批渠道能否解析到实际 chat ID。 |
| 8080 能打开，经理、模型目录或 OAuth 失败 | 核对 `aiwde.plane-runtime.python` 及其 `openai`、`PyJWT[crypto]` 依赖、临时目录写权限和服务账户的模型凭据。使用 Codex 时还要核对可执行文件与登录。 |
| 本机员工启动失败 | 检查工厂保存的员工 Python、`worker-root` 下的 `managed_worker.py`、`aiw_model/` 和员工依赖。远程模式核对员工注册和心跳。 |
| 服务器任务列表显示未配置或没有脚本 | 核对 `aiwde.os-schedule.script-directory`。Windows 支持 .cmd、.bat 和 .exe，Linux 支持可执行 .sh。文件主名使用英文字母、数字、下划线或短横线。 |
| 秘书能对话，但知识库连接检查失败 | 对照[知识库接入](#knowledge-service)核对 HTTPS 地址、API 路径、返回格式及令牌权限。 |

员工运行耗时提醒可配 `aiwde.worker.attempt-warning-ms`，默认读取 `AIW_WORKER_ATTEMPT_TIMEOUT_MS`、`AIW_AGENT_TASK_TIMEOUT_MS`，再回落到 900,000 毫秒。员工侧整体硬期限默认关闭，需启用时在该进程配置 `AIW_WORKER_ATTEMPT_HARD_TIMEOUT_MS`。TypeScript 样例运行器的 `manage-workers.mjs logs <role>` 返回日志路径，前台启动则查看原终端。原证据可按 `AIW_WORKER_EVIDENCE_ROOT` 和 `owner.json` 中的 Attempt ID 查找。 [任务恢复](TASKS-AND-WORKFLOWS.md#execution-recovery) · [员工运维](../../workers/docs/worker.md#operations)

<a id="docker"></a>

## Docker 部署
根目录 Dockerfile 只提供运行与工具环境：Java 25 JDK、Maven、Node.js 24、npm、系统 Codex CLI、Git、ripgrep 与 tini。镜像不复制项目源码、不编译 Java 或 Worker、不包含应用产物；外部编译完成后在运行时挂载。默认命令启动挂载的 Java 控制平面，Worker 可在另一个容器中单独运行。

下方挂载 JAR 的示例只启动控制平面。经理咨询、模型目录和登录程序已内置在 JAR 中。容器内仍需准备 Linux Python 和控制平面依赖，并配置 `aiwde.plane-runtime.python`。如需本机员工或价格采集，另挂载对应程序目录并设置容器内路径。宿主机的 Windows 虚拟环境无法直接供 Linux 容器使用。需要在容器停止后继续触发的系统任务，应在能管理宿主机调度器的环境中登记。

Codex 默认使用 npm 的 `latest` 标签，可通过 `CODEX_VERSION` 构建参数固定版本。部署前按对应员工实现核对 CLI 版本要求。安装方式依据 [OpenAI Codex CLI 官方文档](https://developers.openai.com/codex/cli/)。基础镜像依据 [官方 Maven 镜像列表](https://github.com/docker-library/official-images/blob/master/library/maven)与 [官方 Node 镜像列表](https://github.com/docker-library/official-images/blob/master/library/node)。

镜像使用 Java 25 运行，默认 JVM 命令包含 SQLite JDBC 的 native-access 参数。

### 构建环境镜像
在仓库根目录执行：

```sh
docker build -t ai-worker:java25-node24 .

```
构建仅下载基础镜像、系统包与系统 Codex CLI（包括其平台原生包），不执行 Maven package、npm ci 或 Worker build。镜像保留 Maven/npm 工具供需要时使用，但不会自动编译项目。Codex 全局安装保留 optional 平台包。

构建参数：`JAVA_IMAGE`（默认 `maven:3-eclipse-temurin-25-noble`）、`NODE_IMAGE`（默认 `node:24-bookworm-slim`）与 `CODEX_VERSION`（默认 `latest`）。主版本镜像标签和 latest 随上游更新；需要可重复发行时指定经验证的镜像 digest 和 Codex 版本。Docker 可能复用安装层缓存，重新构建不一定重新解析 latest。

Node 二进制从 Debian bookworm 镜像复制到 Ubuntu noble；替换镜像时保持架构与 glibc 兼容，不使用 Alpine/musl 替换其中单个阶段。

### 挂载外部 JAR 启动
先在容器外生成 Spring Boot JAR，将实际绝对路径保存为 `JAR_PATH`，并准备包含非空控制台密码的独立 env 文件。发布端口仅绑定宿主机的 loopback。

```sh
docker run --rm --name aiw-control \
  -p 127.0.0.1:8080:8080 \
  --env-file /absolute/plane.env \
  --mount "type=bind,source=${JAR_PATH},target=/opt/aiw/app.jar,readonly" \
  -v aiw-data:/opt/aiw/data \
  ai-worker:java25-node24

```
挂载源必须是已经存在的 JAR 文件。`--mount` 在源不存在时直接报错，避免把缺失文件误建为目录。JAR 只读挂载；容器不负责生成或更新它。更换外部产物后停止并重新创建容器，不在运行中覆盖 JAR。镜像无需随每次应用发布重建。

打开 `http://127.0.0.1:8080/ui`。容器监听 0.0.0.0，示例只将端口发布到宿主机 localhost。SQLite 数据独立保存在命名卷中，首次用当前基线启动请挂载空数据卷。

容器用户 UID/GID 为 10001，需要对挂载 JAR 的读权限和数据目录的写权限。仓库可独立挂载，例如 `-v /absolute/repository:/workspace/repository`；在控制台配置容器内路径。

### Codex 与外部 Worker 产物
覆盖默认命令即可使用工具环境，无需挂载 JAR：

```sh
docker run --rm -it -v aiw-codex:/home/aiw/.codex \
  ai-worker:java25-node24 codex

```
凭据仅在运行时提供，不放入镜像。Codex 卷保存可写状态，不代表全通道禁存。

TypeScript Worker 同样在容器外编译和准备依赖。挂载目录须包含 `dist/`、`node_modules/`、`package.json`、`profiles/`、`skills/` 与 `runtime-core/`，依赖须适配容器 Linux/CPU 架构。示例展示产物挂载和启动入口；角色与 Runtime 等配置从单独的 Worker 环境文件提供：

```sh
docker run --rm \
  --env-file /absolute/worker.env \
  --mount type=bind,source=/absolute/worker-release,target=/opt/aiw/worker,readonly \
  ai-worker:java25-node24 node /opt/aiw/worker/dist/index.js

```
按 [TypeScript Worker 指南](../../workers/demo-workers/demo-worker-typescript/README.md)配置角色、Runtime、认证、准入与工作区；需要执行仓库操作时另外挂载可写 Workspace。通过 Docker network 让 `AIW_CONTROL_PLANE_URL` 指向控制平面容器；Worker 内 localhost 不指向其他容器。两端仓库引用和路径映射须一致。

Go 和 Python 员工需各自准备运行环境。

## 上线核验
按部署方式记录实际执行的检查及结果，至少核对登录和会话、远端证书、角色与工具授权、真实模型领取和交付、数据库备份恢复、租约到期和未知副作用。使用 PostgreSQL 多实例时另核对并发与故障恢复。命令、测试、发布权限与环境按实际授权办理。 [Jenkins 测试环境](15-WEB-CONSOLE.md#jenkins-测试环境) · [mTLS 验证](AGENT-MTLS-DEPLOYMENT.md)
