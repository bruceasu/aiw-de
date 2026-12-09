# 部署与运维

## 选择环境和启动服务

| 环境 | 启动与存储 |
| --- | --- |
| 本机开发和试用 | 按快速开始用 SQLite 启动单个 Plane，默认监听 `127.0.0.1:8080`。为数据库设置明确的本机路径并提前创建父目录。 |
| 共享服务 | 配置 PostgreSQL 和账号，保留数据库、服务凭据与员工之间可访问的交付存储。部署远程访问前先配置相应 TLS、客户端身份和网络限制。 |
| 容器 | 先构建工具镜像和 Spring Boot JAR，再挂载 JAR 和数据卷。[Docker 部署](#docker) |

[本机快速开始](QUICK-START.md) · [远程秘书 mTLS](AGENT-MTLS-DEPLOYMENT.md) · [访问边界](../ACTION-PERMISSIONS.md)

Plane 启动脚本读取仓库根目录 `.env`。直接执行 Maven 或 JAR 时，从进程环境或 Spring 配置文件提供同样的配置。基础配置在 `src/main/resources/application.yaml`，SQLite 覆盖在 `application-sqlite.yaml`。Spring 自定义项使用 `aiwde` 根键，显式定义的 `AIW_*` 环境变量继续按各自名字读取。秘书与员工的进程配置分别按组件文档设置。 [基础配置](../../src/main/resources/application.yaml) · [SQLite 配置](../../src/main/resources/application-sqlite.yaml)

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

### 数据库初始化、备份和升级

Flyway 启动时使用 `V1__initial_schema.sql` 初始化空数据库。已有旧迁移记录的数据库应继续使用与其对应的发布版本。本次合并改变了 V1 的校验和，旧库直接切换会遇到 Flyway 校验冲突；全新开始时将 `AIW_DB_URL` 指向另一份空 SQLite 文件或 PostgreSQL 数据库。 [初始 SQL](../../src/main/resources/db/migration/V1__initial_schema.sql)

复用以前的源码目录时，首次启动前执行 `mvn clean`，清理旧构建输出中复制过的迁移文件。

SQLite 整库备份可在停止 Plane 后复制数据库文件。PostgreSQL 用受控的 dump 或快照按计划备份，定期验证恢复。滚动升级先停止新领取并等待活动租约结算，再停服务备份。回退按实际兼容性恢复匹配的应用和数据库，保留原执行及审计记录。 [迁移源文件](../../src/main/resources/db/migration) · [数据与并发边界](PLATFORM-IMPLEMENTATION.md#persistence)

<a id="configuration"></a>

## 配置参考

| 配置 | 用途及默认值 |
| --- | --- |
| `AIW_BIND_ADDRESS`、`AIW_PORT` | 监听地址和端口，默认 `127.0.0.1` 与 `8080`。 |
| `AIW_DB_URL`、`AIW_DB_USER`、`AIW_DB_PASSWORD` | 数据库连接。SQLite 内置 URL 为 `jdbc:sqlite:d:/temp/data/aiwde.db`，跨设备运行时显式指定路径。 |
| `AIW_WEB_CONSOLE_USERNAME`、`AIW_WEB_CONSOLE_PASSWORD` | 控制台登录。默认用户名 `admin`，密码需设置非空值。 |
| `AIW_WEB_CONSOLE_SESSION_TIMEOUT`、`AIW_WEB_CONSOLE_COOKIE_SECURE` | 会话超时默认 `8h`，Cookie Secure 默认 `false`。按 HTTPS 部署配置。 |
| `AIW_LEASE_RECOVERY_ENABLED`、`AIW_LEASE_RECOVERY_INTERVAL_MS`、`AIW_LEASE_RECOVERY_BATCH_SIZE` | 租约恢复开关、扫描周期与批量大小，默认 `true`、`5000`、`100`。 |
| `AIW_FLEET_MAX_PARALLELISM` | 新数据库的 Fleet 并发初值，默认 `0`。运行中设置保存在数据库，重启继续使用已保存值。 |
| `AIW_RUN_DEFAULT_MAX_PARALLELISM` | 旧式 Run 的新纪录默认并发，`0` 为不限制。 |
| `AIW_EXECUTION_ACCOUNTING_MODE` | 执行计量模式，默认 `record-only`。 |
| `AIW_MANAGER_AUTOMATIC_DIAGNOSIS` | 经理自动诊断，默认 `true`。将值改为 `false` 并重启后，符合条件的任务仍可手动请求诊断。 |
| `AIW_MANAGER_AUTOMATIC_RATE_LIMIT_RETRY` | 默认 `false`。启用后，在确认纯文本任务首次遇到限流且原租约结束时，经理可等待一分钟再重试一次。 |
| `AIW_HANDOFF_STORE_ID` | 执行存储标识。需共享交付位置的外部员工应使用一致标识，并实际验证挂载。 |
| `aiwde.agent-factory.worker-root` | 员工源码目录，可用 `AIWDE_AGENTFACTORY_WORKERROOT` 设置。 |
| `aiwde.agent-factory.max-workers`、`aiwde.agent-factory.max-workers-per-configuration` | 本机工厂总容量及单一运行配置的进程上限。 |

模型凭据、运行配置及任务和经理默认项在工厂和模型设置中管理。改名更新显示名称，引用仍使用原配置 ID。删除前先解除员工、工作流和未结束调度的引用，并按页面要求改选默认项。已派发任务保留固定版本。 [工厂配置](../../workers/docs/worker.md#agent-factory) · [模型认证与存储](../MODEL-AUTHENTICATION.md)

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
| READY 却无人领取 | 检查 `unmatchedReady` 能力匹配、`capacityBlockedReady` 员工容量、`admissionBlockedReady` 作业并发、`fleetAdmissionBlockedReady` 全局容量及 `policyBlockedReady` 策略。 |
| 员工消失或很久无结果 | 检查原进程、心跳、日志和租约。长耗时提示属于诊断信息。按中断核对结果后决定恢复或重试。 |
| `overcommittedSlots` 大于 0 | 近期降并发上限时，留意健康在途租约是否逐步排空。 |
| `accountingDelta` 非零 | 核对实际任务及租约账本，保留一致性错误和原证据。 |
| SQLite 约 30 秒后报 500 | 检查持有唯一连接时是否在 JDBC 回调里又发起查询。优先通过 JOIN 或结束原查询后再读取。 |
| Telegram 无法启动或收不到审批 | 核对 Bot Token、允许用户及该审批渠道能否解析到实际 chat ID。 |

员工运行耗时提醒可配 `aiwde.worker.attempt-warning-ms`，默认读取 `AIW_WORKER_ATTEMPT_TIMEOUT_MS`、`AIW_AGENT_TASK_TIMEOUT_MS`，再回落到 900,000 毫秒。员工侧整体硬期限默认关闭，需启用时在该进程配置 `AIW_WORKER_ATTEMPT_HARD_TIMEOUT_MS`。TypeScript 样例运行器的 `manage-workers.mjs logs <role>` 返回日志路径，前台启动则查看原终端。原证据可按 `AIW_WORKER_EVIDENCE_ROOT` 和 `owner.json` 中的 Attempt ID 查找。 [任务恢复](TASKS-AND-WORKFLOWS.md#execution-recovery) · [员工运维](../../workers/docs/worker.md#operations)

<a id="docker"></a>

## Docker 部署

根目录 Dockerfile 只提供运行与工具环境：Java 25 JDK、Maven、Node.js 24、npm、系统 Codex CLI、Git、ripgrep 与 tini。镜像不复制项目源码、不编译 Java 或 Worker、不包含应用产物；外部编译完成后在运行时挂载。默认命令启动挂载的 Java 控制平面，Worker 可在另一个容器中单独运行。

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
