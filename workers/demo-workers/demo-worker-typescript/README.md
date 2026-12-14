# TypeScript 流程员工示例

这个项目展示如何让 TypeScript 员工从 AIW 控制平面领取任务，调用 Codex 或 OpenAI，再提交报告、判定或本地 Git 修订。同一个进程可以处理不同场景，启动时只需选择运行方式。

## 一、开发指南

准备 Node.js 22 或更新版本、npm 和 Git。依赖版本由 [`package-lock.json`](package-lock.json) 锁定。从仓库根目录执行：

```sh
cd workers/demo-workers/demo-worker-typescript
npm ci --omit=optional
npm run build
```

| 命令 | 用途 |
| --- | --- |
| `npm run compile` | 在内存中检查 TypeScript 语法，不生成 `dist/`。 |
| `npm run build` | 编译源码并生成 `dist/`，修改源码后需要重新执行。 |
| `npm test` | 编译并执行 `dist/process.test.js` 中的现有测试。 |
| `npm start` | 启动已编译的 `dist/index.js`。 |

建议先沿[进程入口](src/index.ts)阅读配置、注册和任务执行槽，再按问题查找对应模块。

| 要改什么 | 从这里开始 |
| --- | --- |
| 场景配置和任务指令 | [场景配置读取](src/profiles.ts)、[任务指令](src/instructions.ts)、[`profiles/`](profiles/) 和 [`skills/`](skills/) |
| 模型执行 | [运行时接口](src/agent-runtime.ts)、[应用服务器适配](src/app-server-adapter.ts)、[接口适配](src/api-adapter.ts) |
| 工作区、执行证据和产出 | [运行核心公开契约](runtime-core/PUBLIC_CONTRACT.md)、[工作区实现](runtime-core/workspace.mjs) 和 [产出实现](runtime-core/outputs.mjs) |

## 二、设计

1. 控制平面负责调度、租约、审批和任务状态。员工加载 `profiles/` 并注册可执行的场景能力，由各执行槽独立领取任务、发送心跳并回报结果。
2. 员工领取任务后，根据 `skillRef` 和 `requiredCapabilities` 选择唯一匹配的配置，再准备任务输入、技能和工作区。仓库交付任务使用指定基准修订的 Git 工作树；目标讨论使用独立空目录，并拒绝工作区分配。
3. `codex-app-server` 管理通过标准输入输出通信的服务，为执行尝试创建临时会话。`openai-agents` 使用 OpenAI 接口和受限工具，不提供宿主机命令工具。
4. 可执行配置接受 `EXTERNAL_WORK`，任务的 `skillRef` 须匹配配置名称或主要技能。`REPORT` 返回报告，`VERDICT` 返回判定，`WORKSPACE` 返回本地结果修订和变更文件。员工不能向远端推送 Git 提交。

例如架构任务匹配 `profiles/architect.toml`，其主要技能是 `solution-architect`。`profiles/advisory/` 中的配置仅供咨询。技能来源版本见[版本记录](skills/VERSION)。

Codex 默认采用 `danger-full-access`，只读任务依靠任务指令约束。设置 `AIW_CODEX_SANDBOX=workspace-write` 后，只读任务使用 `read-only`，可写任务使用 `workspace-write`。显式设置 `read-only` 时，Codex 员工只注册只读任务对应的场景能力。应用服务器会校验返回的会话权限是否符合请求。共享约束见[员工公共执行契约](../../../../employ/docs/WORKER-GUIDE.md#runtime-contract)。

### 工作区交付物与正式文档

新版 控制平面 领取响应包含 `outputStore` 时，Worker 自动在完成回报和临时工作区清理前
登记报告和附件。文件保存在 控制平面 所在机器的持久工作区 `.aiw/plans/.../tasks/.../`，
跨机器输入通过带当前租约校验的接口读取，验证来源 ID、SHA-256 和字节数后加入上下文。
同机可以直接查看共享目录；任务执行使用固定的 控制平面 输入版本，不扫描最新文件。

最终响应可附一个 `aiw-output-files` JSON 代码块：

````text
完成报告正文。
```aiw-output-files
[{"path":"requirements.md","kind":"DOCUMENT","content":"# Requirements\n..."}]
```
````

或者用 `sourcePath` 声明当前工作区中的已有文件；`content` 与 `sourcePath` 二选一。
每次最多 16 个声明文件，单文件最多 4 MiB，包含自动报告和计划快照的归档总量最多 8 MiB。
只读任务返回内联文档；程序归档不会授予模型写仓库的权限。

TypeScript 员工 自动注册 `task-outputs-v1` 能力，文档入库任务及其独立评审要求此能力。
其他语言的旧 Worker 仍按现有 complete 提交报告，控制平面 会为有工作区的报告归档；
附件、固定输入下载和入库校验需要实现新协议，不能手动声明此能力来代替实现。
任务详情页提供下载和创建文档入库草稿；草稿仍须通过现有计划确认入口执行。
详见 [任务产出机制](../../../docs/current-zh/TASKS-AND-WORKFLOWS.md#task-outputs)。

## 三、使用

先完成开发指南中的编译步骤，并留在 `workers/demo-workers/demo-worker-typescript`。准备可访问的开发控制平面和匹配的仓库配置。如果平台要求员工认证，在启动环境中提供 `AIW_WORKER_TOKEN`。

| 运行方式 | 前提 |
| --- | --- |
| `codex-app-server` | 在 Linux、macOS 或 WSL 安装并认证 Codex。原生 Windows 会因无法确认子进程树可安全终止而拒绝启动。 |
| `openai-agents` | 在启动终端设置 `OPENAI_API_KEY`，可在原生 Windows 上运行。 |

### 启动员工

PowerShell 示例使用 `openai-agents`，请先配置接口密钥。

```powershell
$env:AIW_AGENT_RUNTIME = 'openai-agents'
$env:AIW_CONTROL_PLANE_URL = 'http://127.0.0.1:8080'
npm start
```

Linux、macOS 或 WSL 可使用已认证的 Codex。

```sh
export AIW_AGENT_RUNTIME=codex-app-server
export AIW_CONTROL_PLANE_URL=http://127.0.0.1:8080
npm start
```

需要处理仓库任务时，同时设置 `AIW_REPOSITORY_REF` 和 `AIW_REPOSITORY_ROOT`。场景和仓库能力会自动注册，额外技术能力通过 `AIW_WORKER_CAPABILITIES` 设置，例如 `node,typescript`。可用 `AIW_PROCESS_PROFILES_ROOT` 覆盖配置目录。已有自定义 TOML 配置请将 `roleCapability` 改为 `capability`，并删除 `workerIdPrefix`。每个实例应使用唯一的 `AIW_WORKER_ID`。更多配置见[环境变量示例](worker.env.example)和[员工环境变量](../../../../employ/docs/WORKER-GUIDE.md#environment)。

## 四、维护

### 排查常见问题

| 现象 | 检查顺序 |
| --- | --- |
| 修改源码后行为仍旧 | 先停止员工，再执行 `npm run build` 并重新启动。 |
| 启动失败或一直领不到任务 | 核对平台地址、员工令牌、运行方式、场景技能、技术能力和仓库引用。 |
| `CODEX_WINDOWS_PROCESS_TREE_UNVERIFIED` | 在 WSL 启动 Codex 方式，或在原生 Windows 选择 `openai-agents`。 |
| 执行耗时告警 | `AIW_WORKER_ATTEMPT_TIMEOUT_MS` 只控制告警。要设置硬期限，使用 `AIW_WORKER_ATTEMPT_HARD_TIMEOUT_MS`，默认 `0` 表示关闭。 |
| 终止状态不明或任务失去租约 | 查看执行证据和平台记录。终止不明时员工保留工作区并停止领取任务，租约失效后不提交过期结果。 |

### 查看失败诊断

前台运行时在启动终端查看日志。通过 systemd 启动时，使用 `journalctl -u ai-workers.service -f` 查看日志。

后续轮询与心跳错误会记录时间、控制平面 地址（不含 URL 凭据）和
`HTTP_401`、`HTTP_403`、`ECONNREFUSED` 等结构化状态码。
Codex 的失败工具事件会记录工具类型、调用 ID、退出码、诊断码及证据目录；
执行证据中的 `sdk-tool-failed` 包含相同字段，可通过 `owner.json` 的执行 ID 关联任务。
默认不会记录完整命令、原始 SDK 错误、命令输出、任务正文或凭据。
只在内存中根据有限输出识别沙箱 namespace、命令不存在、权限、路径及连接错误；
未匹配的失败仍记为 `UNRESOLVED_TOOL_FAILURE`，不推断具体原因。

`SANDBOX_NAMESPACE_UNAVAILABLE` 表示输出中检测到沙箱创建 namespace 被拒绝；
应检查实际宿主机或容器的 Linux sandbox 支持。
`COMMAND_NOT_FOUND`、`COMMAND_PERMISSION_DENIED`、`COMMAND_PATH_NOT_FOUND`、
`COMMAND_CONNECTION_FAILED` 分别指向工具、权限、路径或网络配置排查。
这些诊断是输出模式识别结果，不代表执行环境已经修复。
历史执行没有保留的错误输出无法补回。

无 Git 基线的 DIRECT 工作区允许是空的普通目录。Worker 提示会要求模型先检查
Git 条件，不默认执行 `git status` / `git rev-parse`，也不为报告初始化仓库或编造版本。
搜索探测应在同一命令中处理 `rg` / `grep` 的退出码 1，保留其他错误。
诊断解析支持 `bash`、`sh` 和 `zsh` 的 `-c` / `-lc` 包装；SDK 未提供输出时
仍按未知失败处理，不把缺失输出等同于空输出。实际 Git 非仓库错误会显示
`GIT_REPOSITORY_UNAVAILABLE`。这些提示减少无效探测，但不保证模型一定遵循；
工具失败作为诊断保留，不要求完全相同命令重跑，不单独阻止成功回报。
完成 Gate 检查模型终态、资源终止、证据健康、报告格式、只读/发布约束、产出登记和租约；
普通编码任务不会由 Worker 自动运行统一的构建或测试，业务验收仍由独立评审决定。
模型结束或完成 Gate 通过不等于项目已通过构建/测试。致命工具故障、取消、超时及证据保存失败仍阻止完成。

#### Codex 命令使用 Bash

Codex 应用服务器要求模型在每次 `exec_command` 中设置 `shell="/bin/bash"`、
`login=false`，并通过开发者指令及任务提示传递此规则。启动时检查 `/bin/bash`
是带执行位的普通文件，否则报 `WORKER_BASH_UNAVAILABLE`。
同时设置 `allow_login_shell=false`、`features.unified_exec=true`、
`features.unified_exec_zsh_fork=false`、`features.shell_snapshot=false` 和
`shell_environment_policy.experimental_use_profile=false`，覆盖对应个人/项目配置；
模型应从 Worker 继承的 PATH 查找工具，不依赖个人 shell 启动文件。
Worker 不修改系统账户的登录 shell，也不以 `SHELL` 变量冒充默认 shell 覆盖。
Codex 0.162.1 的默认 shell 来自系统账户，Bash 选择依赖工具调用显式传参；
这些指令不是阻止模型使用其他 shell 的操作系统安全边界。
实现依据为 [固定版本的 shell 选择逻辑](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/shell-command/src/shell_detect.rs)
及 [exec_command 的 shell/login 参数处理](https://github.com/openai/codex/blob/rust-v0.162.1/codex-rs/core/src/tools/handlers/unified_exec.rs)。

#### 工具缓存与临时目录

Worker 启动时创建 `/mnt/temp/cache/workers/<Worker-ID及摘要>/`，可用
`AIW_WORKER_CACHE_ROOT` 指定其他绝对根目录。缓存按实例持久保存，临时目录为
`tmp/<PID>-<随机后缀>/`，不同进程互不复用临时目录；同一进程内工具自行创建临时文件。
启动日志会显示实际缓存和临时目录。创建失败会在注册、领取任务前终止启动。

| 工具 | 配置 | 实例目录下的位置 |
| --- | --- | --- |
| 通用临时文件 | `TMPDIR`、`TMP`、`TEMP` | `tmp/<PID>-<随机后缀>/` |
| npm | `npm_config_cache`、`NPM_CONFIG_CACHE` | `npm/` |
| Go | `GOMODCACHE`、`GOCACHE`、`GOTMPDIR` | `go/modules/`、`go/build/`、进程临时目录 |
| Python / pip | `PIP_CACHE_DIR` | `python/pip/` |
| Java / Maven | `JAVA_TOOL_OPTIONS` 中的 `java.io.tmpdir`、`maven.repo.local` | 进程临时目录、`maven/repository/` |
| 其他遵循 XDG 的工具 | `XDG_CACHE_HOME` | `xdg/` |

这些变量在 Worker 内设置，并传递给受管子进程及 Codex shell 配置，无需修改 `.bashrc`。
保留已有 `JAVA_TOOL_OPTIONS`，追加本次目录配置。任务提示要求使用这些目录，不得用显式
`--cache` 或类似参数改回项目缓存；直接主机访问模式不能阻止模型主动覆盖环境或参数。
项目依赖安装目录（如 `node_modules`、虚拟环境）和编译产物仍留在项目工作区。
不迁移旧缓存、不自动清理目录，也不改变项目依赖版本、源地址或下载验证设置。
本机制适用于此 TypeScript 员工 启动的工具，不设置全局交互 shell，也不修改 Go/Python Worker 程序。

配置依据：[npm 环境变量](https://docs.npmjs.com/cli/v11/using-npm/config/#environment-variables)、
[Go 环境变量](https://pkg.go.dev/cmd/go#hdr-Environment_variables)、
[pip 缓存](https://pip.pypa.io/en/stable/topics/caching/)、
[Java 工具选项](https://docs.oracle.com/javase/8/docs/technotes/guides/troubleshoot/envvars002.html)。

#### 应用服务器的临时调试模式

启动前设置 `export AIW_WORKER_DEBUG=true`（也接受 `1` 或 `yes`），然后启动所需角色。
已运行的 Worker 必须先排空、停止，再用此变量重新启动；变量不会动态更新现有进程。
失败工具额外输出一行 `[AIW DEBUG]` JSON，包含调用 ID、退出码、证据目录、命令、
工作目录、工具输出和错误消息。后台管理器会把这些行保存到对应角色日志中。
每次 attempt 最多记录 8 条工具详情；命令、目录、输出和错误消息分别限制为
4096、1024、8192 和 2048 字符，过长内容保留头尾并标记 `truncated`；
`text: null` 表示该字段未提供，空字符串表示实际输出为空。

DEBUG 尝试遮蔽敏感环境变量值、Bearer 凭据、URL 用户密码及常见凭据字段，
但不能保证识别所有秘密，日志仍可能包含项目正文。只在诊断期间启用，
分享日志前检查内容。该模式不向 `events.jsonl` 写入正文、不改变任务结果判断，
也不打开原始协议、模型提示词或 SDK tracing。
排查结束后执行 `unset AIW_WORKER_DEBUG` 并重新启动 Worker，按本地策略清理诊断日志。

Worker 源码更新后，先停止相关角色并确认排空结束，再执行 `npm run build`，
然后用原运行时重新启动。`npm run compile` 不生成运行文件，不能替代 build。

### 分发给其他机器

开发机器上的打包命令是：

```sh
npm run release
```

预期输出目录是 `out/process-typescript-<version>/`，当前版本为 `0.1.0`。
分发整个目录，不要只复制 `dist/`。发布脚本拒绝覆盖同版本的已有目录，
重新打包前需要移走或重命名旧输出。

分发包会保留 `package.json` 和 `package-lock.json`：前者声明 JavaScript 模块类型
与运行依赖，后者锁定依赖版本。它们并不是只在开发时才需要的文件。
当前包不包含 `node_modules/`，目标机器安装 Node.js 22+ 和 Git 后，
进入收到的包目录，安装运行依赖：

```sh
npm ci --omit=dev --omit=optional
```

目标机器不需要 TypeScript 编译器，也不需要再次 build。若目标机器离线，
应先在与其系统和架构兼容的环境安装运行依赖，再随包交付。
按上面的示例配置环境变量；控制平面 在其他机器时，修改其 URL。
然后启动单个 worker：

```sh
npm start
# 等价的直接启动方式：
node dist/index.js
```

### 用 systemd 管理分发后的 Worker（Linux / 启用 systemd 的 WSL）

发布包中的 `scripts/ai-workers.service` 启动一个员工进程，默认使用 `codex-app-server`。将服务文件复制到 `/etc/systemd/system/`，把 `WorkingDirectory` 和 `ExecStart` 指向实际发布目录和 Node 路径。运行用户 `aiw` 需要访问仓库、控制平面和对应的运行时认证。

在 `/etc/aiw/process-worker.env` 设置控制平面地址、`AIW_WORKER_ID` 和所需的仓库配置，可参照[环境变量示例](worker.env.example)。

```sh
sudo systemctl daemon-reload
sudo systemctl enable --now ai-workers.service
sudo systemctl status ai-workers.service
journalctl -u ai-workers.service -f
sudo systemctl stop ai-workers.service
```

服务意外退出时自动重启。手动停止时，员工先排空正在执行的任务，systemd 等待进程退出。
