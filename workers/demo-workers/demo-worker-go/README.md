# Go 流程员工示例

这个项目展示如何让 Go 员工从 AIW 控制平面领取任务，调用 Codex 或 OpenAI，再提交报告、判定或本地 Git 修订。同一个进程可以处理不同场景，启动时只需选择运行方式。

## 一、开发指南

- 使用 Go 1.23 或更新版本。[模块定义](go.mod) 声明了用于读取场景配置的 TOML 依赖。
- 先从 [进程入口](main.go) 的 `main()` 读注册和任务轮询，再看 `executeTask()` 如何准备工作区、调用运行时和提交结果。
- 修改模型执行时，先看[运行时接口](agent_runtime.go)，再按所选模式阅读 [Codex 应用服务器适配](app_server_runtime.go)或 [OpenAI 接口适配](openai_runtime.go)。
- 修改场景时，对照 [`profiles/`](profiles/) 的场景配置和 [`skills/`](skills/) 的技能说明。工作区和执行证据分别从 [工作区管理](plan_workspace.go) 和 [员工运行支持](worker_runtime.go) 查起。

从仓库根目录进入项目后，可先跑场景配置测试。完整测试套件还包含使用模拟应用服务器的测试。

```sh
cd workers/demo-workers/demo-worker-go
go test . -run '^TestTomlProfiles$'
```

## 二、设计

控制平面负责调度、租约、审批和任务状态。员工负责领取任务、准备执行环境、调用模型及报告结果。员工加载 `profiles/` 下的任务配置并注册可执行的场景能力。领取任务后，通过 `skillRef` 和 `requiredCapabilities` 选出唯一匹配的配置，再加载技能和执行任务。

1. 员工按运行方式和所支持的能力注册，各执行槽独立领取匹配的任务并维持租约。
2. 按任务分配准备工作区，仓库交付任务使用指定基准修订的 Git 工作树。目标讨论使用新建的空目录。
3. 将工程产物协议、主要技能和任务指令交给所选运行时。技能来源版本见 [版本记录](skills/VERSION)，来源和调整范围见 [来源说明](SOURCE-PROVENANCE.md)。
4. 按 `resultKind` 提交结果。`REPORT` 返回文本报告，`VERDICT` 要求最终回复末行提供 `AIW_VERDICT: PASS` 或 `AIW_VERDICT: REPAIR_REQUIRED`，`WORKSPACE` 返回本地结果修订及变更文件。

可执行配置接受 `EXTERNAL_WORK`，任务的 `skillRef` 须匹配配置名称或主要技能。发布就绪和开发编排配置保存在 [`profiles/advisory/`](profiles/advisory/)，仅用于咨询。Codex 的只读任务使用 `read-only`，可写任务默认使用 `workspace-write`。全局设置 `read-only` 时，Codex 员工只注册只读任务对应的场景能力。员工不能向远端推送 Git 提交，仓库结果通过共享的本地 Git 仓库交接。详细约束参见[员工公共执行契约](../../../../employ/docs/WORKER-GUIDE.md#runtime-contract)。

## 三、使用

准备可访问的开发控制平面。需要处理仓库任务时，准备 Git 和与平台仓库引用对应的本机仓库。平台要求认证时，在启动环境中提供 `AIW_WORKER_TOKEN`。

| `AIW_AGENT_RUNTIME` | 启动条件 |
| --- | --- |
| `codex-app-server` | 安装并认证 Codex 命令行工具，通过标准输入输出连接应用服务器。 |
| `openai-api` | 提供 `OPENAI_API_KEY`，可用 `OPENAI_BASE_URL` 指定兼容接口地址。 |

下例从仓库根目录编译并启动员工。按实际环境替换控制平面地址、仓库引用和路径。

### 在 Linux 或 macOS 上启动

```sh
cd workers/demo-workers/demo-worker-go
go build -o process-worker .
export AIW_AGENT_RUNTIME=codex-app-server
export AIW_CONTROL_PLANE_URL=http://127.0.0.1:8080
export AIW_REPOSITORY_REF=core
export AIW_REPOSITORY_ROOT=/work/core
./process-worker
```

### 在 Windows 上启动

```powershell
cd workers/demo-workers/demo-worker-go
go build -o process-worker.exe .
$env:AIW_AGENT_RUNTIME = 'codex-app-server'
$env:AIW_CONTROL_PLANE_URL = 'http://127.0.0.1:8080'
$env:AIW_REPOSITORY_REF = 'core'
$env:AIW_REPOSITORY_ROOT = 'D:/work/core'
.\process-worker.exe
```

从示例目录启动时默认加载 `profiles/`，可用 `AIW_PROCESS_PROFILES_ROOT` 指定其他配置目录。目标讨论任务使用独立的空目录。已有自定义 TOML 配置请将 `roleCapability` 改为 `capability`，并删除 `workerIdPrefix`。

| 常用配置 | 用途 |
| --- | --- |
| `AIW_CONTROL_PLANE_URL` | 控制平面地址，默认 `http://127.0.0.1:8080`。 |
| `AIW_WORKER_ID` | 员工标识。多个进程同时运行时，各自使用不同标识。 |
| `AIW_WORKER_MAX_CONCURRENCY` | 执行槽数量，默认 `1`。 |
| `AIW_WORKER_CAPABILITIES` | 逗号分隔的实际技术能力，如 `java,maven`。运行时自动注册场景能力以及配置的 `repo:<引用>`。 |
| `AIW_REPOSITORY_REF`、`AIW_REPOSITORY_ROOT` | 平台仓库引用与本机仓库路径，必须成对设置。 |
| `AIW_WORKTREE_ROOT` | 存放任务 Git 工作树的目录。 |
| `AIW_CODEX_PATH` | Codex 可执行文件路径，默认 `codex`。 |
| `AIW_PROCESS_SKILLS_ROOT` | 覆盖技能目录，默认使用与场景配置目录同级的 `skills/`。 |

完整配置见[员工环境变量](../../../../employ/docs/WORKER-GUIDE.md#environment)。Codex 认证默认继承当前的登录环境。显式设置 `AIW_CODEX_AUTH_MODE` 为 `api-key` 或 `chatgpt` 时，应事先完成对应的原生登录，并将 `AIW_CODEX_AUTH_HOME` 指向仓库、工作树和任务目录以外的绝对路径。更换认证目录或运行方式后需要重启员工。

## 四、维护

| 现象 | 检查顺序 |
| --- | --- |
| 注册失败 | 核对平台地址、员工令牌、场景配置有效性，以及所选运行时的认证状态。 |
| 已注册但领不到任务 | 对照任务所需能力、主要技能和仓库引用，检查是否有空闲执行槽。 |
| 工作区准备失败 | 检查本机仓库、任务基准修订、工作树目录和同名分支。 |
| 模型已返回但交付失败 | 检查任务租约、任务配置要求的结果类型。审查任务还要核对末行判定标记和输入修订。 |
| 停止后仍看到残留工作树 | 先确认执行已结束且结果修订仍可读取，再用 `git worktree list` 核对残留工作树。 |

升级命令行工具或控制平面后，先在开发环境用不同场景的任务核对注册、领取、执行和交付。涉及仓库成果时，再核对结果修订、变更文件与工作树清理。更改场景或权限时，对照 [场景配置测试](main_test.go) 和[员工公共执行契约](../../../../employ/docs/WORKER-GUIDE.md#runtime-contract)检查影响。
