# Control Plane 当前功能清单

按当前工作树的页面、接口和数据库核对。清单覆盖 Plane 本身，以及员工和秘书接入 Plane 时使用的接口。入口和条件取自源码，实际使用频率和现场可用性尚未核对。

## 任务与执行

| # | 功能 | 用户可以做什么 | 入口或条件 |
| --- | --- | --- | --- |
| 1 | 普通任务 | 建立文字任务、填写验收条件、指定前置任务、选择员工角色和 Skill。查看状态并按条件取消、重试或创建补正任务。 | 「任务」`/ui/tasks`。普通任务提交和查询也提供 `/api/tasks`。[任务控制平面](TASK-CONTROL-PLANE.md) |
| 2 | 有文件交付的任务 | 选择本机已有目录或使用自动分配的独立目录。检查变更文件、报告、命令检查结果和上游交接。 | 「任务」→ 新建或任务详情。需要管理员和支持受控执行的员工。已有目录直接填绝对路径。[工作目录与交付](TASK-CONTROL-PLANE.md) |
| 3 | 图片附件 | 在普通任务附图。支持选择图片文件或从剪贴板粘贴，任务详情可查看原附件。 | 「任务」→ 新建。员工是否能读取图片取决于其能力和运行时。[任务表单实现](../../src/main/resources/static/ui/modules/tasks/tasks.js) |
| 4 | 执行详情与工作台 | 查看实际员工、执行尝试、进度、清单、事件、模型与用量。运行会话支持补充指示、发送图片和查看处理回执。 | 「任务」详情、「员工」的当前工作、`/ui/configurations?view=workbench`。工作台需要支持相应协议的执行尝试。[运行工作台](../../src/main/java/me/asu/aidev/execution/run/ExecutionRuns.java) |
| 5 | 待处理事项 | 回答员工在执行中提出的问题，查看接续状态，或打开命令审批页面。 | 「待处理事项」`/ui/questions`。能做的操作取决于问题类型和账号权限。[问题与审批接口](CONTROL-PLANE-API.md) |
| 6 | 工作区权限与执行限制 | 按任务限定文件、固定命令和工具权限，查看政策状态并暂停或撤销。用量和费用另作记录。 | 新建文件任务及「操作记录」。[任务控制平面](TASK-CONTROL-PLANE.md) |
| 7 | 中断恢复 | 核对失联尝试是否真正停止，记录外部操作的实际结果，再决定是否重试。能从受支持的证据文件取得校验值。 | 任务详情或「操作记录」的中断处理。对有未知结果的操作先核对再继续。[失败、中断与重试](TASKS-AND-WORKFLOWS.md#execution-recovery) |

## 员工、角色与秘书

| # | 功能 | 用户可以做什么 | 入口或条件 |
| --- | --- | --- | --- |
| 8 | 员工接入和领取 | 由员工程序注册能力、报告心跳、领取合适的任务并上报结果。控制台查看在线状态、容量、阻塞原因，停发新任务或让员工下线。 | 「员工」`/ui/workers`、Worker Protocol。独立员工进程负责实际执行。[员工接口](CONTROL-PLANE-API.md#worker-protocol-v1) |
| 9 | 员工凭据与全局并发 | 登记及撤销员工接入凭据，设置全局执行并发上限，查看容量变更和排队情况。 | 「员工」→ 接入凭据、「系统」`/ui/system`。[Web Console](WEB-CONSOLE.md) |
| 10 | 员工角色 | 设置角色职责、Skills、验收条件和执行能力，暂停或恢复接单。创建普通任务时可以冻结该角色的当前版本。 | 「员工」`/ui/workers` → 团队成员。[员工能力与角色](WORKER-CAPABILITIES.md) |
| 11 | 平台 Skills | 查看内置 Skills、编辑 Markdown、保存版本、启用版本。可让经理评审并提出修改稿。 | 「Skills」`/ui/skills`。模型评审需要已配置的经理运行环境。[Web Console](WEB-CONSOLE.md) |
| 12 | 员工复盘与经理巡察 | 人工记录通过、返工或失败原因，整理可复用经验，查看重复问题及改进建议。核对和编辑建议后可采纳为新 Skill 版本。 | 「员工」→ 团队成员、复盘和查看重复问题。[经理复盘与改进](MANAGER-IMPROVEMENTS.md) |
| 13 | 经理运行配置 | 设置经理使用的模型、推理强度及本机 Codex 或环境 API Key。 | 「Agent 工厂」→ 经理运行配置。本项配置供经理使用，员工各自管理登录和模型。[模型连接与认证](../MODEL-AUTHENTICATION.md) |
| 14 | 秘书配对与授权 | 一次确认秘书代表当前账号。可启用、停用和撤销配对，远程接入提供证书轮换。 | 「Agent 管理」`/ui/agents`、「操作记录」`/ui/authority`。[配对与账号权限](CONTROL-PLANE-API.md#agent-配对与授权) |
| 15 | 秘书创建和跟踪任务 | 已配对的秘书可用账号权限调用普通任务 API，也可用简洁任务接口按任务 ID 或原请求 ID 查状态。同一请求重放沿用原任务。 | `/api/r1/authority/tasks`。完整任务参数经 `/api/tasks` 提交。[秘书任务接口](TASK-CONTROL-PLANE.md) |
| 16 | 组合角色与执行配置 | 组合工作方法和附带资料，保存版本，查看候选配置与能力包。 | `/ui/configurations?view=roles`。属于高级执行配置，普通任务已有直接选员工角色的入口。[组合角色实现](../../src/main/java/me/asu/aidev/execution/config/ComposedRoles.java) |

## 周边功能与部署

| # | 功能 | 用户可以做什么 | 入口或条件 |
| --- | --- | --- | --- |
| 17 | 客户业务 | 登记委托、记录条款版本及确认依据、安排跟进、关联实际任务，记录交付、应收和已核实款项。 | 「客户业务」`/ui/client-work`。秘书项目也有自己的客户业务入口，各自保存数据。[客户业务接口](../../src/main/java/me/asu/aidev/clientwork/ClientWorkController.java) |
| 18 | 普通任务排程 | 用 Prompt 和可选 Skill，在指定时区一次、每天、每周或每月创建文字任务。可取消未来触发并查看最近生成的任务。 | 「定时任务」`/ui/schedules`。排程在 Plane 存储，员工领取后才开始执行。[任务排程实现](../../src/main/java/me/asu/aidev/work/application/TaskSchedules.java) |
| 19 | 服务器脚本排程 | 从服务器允许的脚本目录选脚本，交给操作系统调度，并查看或删除已登记项目。 | 「定时任务」→ 服务器脚本。依赖服务器上的 Windows 任务计划程序或 Linux 调度工具。[服务器脚本排程实现](../../src/main/java/me/asu/aidev/execution/tools/OsScheduleConsole.java) |
| 20 | 模型用量与费用估算 | 按任务或执行尝试查看模型请求、已知用量、估算费用和价格采集状态。模型价格保存在进程内，管理员可手动重试采集。 | `/ui/configurations?view=observations`。估算依赖实际回报的用量和可用价格来源。[用量查询实现](../../src/main/java/me/asu/aidev/execution/pricing/ModelUsageView.java) |
| 21 | Dashboard 和桌面窗口 | 查看任务队列、员工容量和待办。用应用菜单、Dock 和顶部任务栏切换页面和窗口，调整外观及全屏。 | `/ui`。共用窗口使用 WinBox。[Web Console](WEB-CONSOLE.md) |
| 22 | 桌面启动与登录 | 启动桌面、连接现有 Plane，按配置启动缺失的本机服务。可只启动服务。本机回环可自动建立会话，远程需要配置账号密码。 | `scripts/desktop.py`、`scripts/startup.bat` 或 `scripts/startup.sh`。当前控制台登录账号为配置中的管理员。[部署与运维](DEPLOYMENT-AND-OPERATIONS.md) |
| 23 | 数据保存与审计 | 通过 SQLite 或 PostgreSQL 保存任务、授权、尝试和回执。经理运行配置使用通用配置表。 | 部署功能。当前 V1 面向空库，共 64 张表。[初始数据库结构](../../src/main/resources/db/migration/V1__initial_schema.sql) |

## 已退役和残留入口

- Plane 已移除工作区登记、内置知识库、Jenkins、许愿池、讨论和 Telegram 接入。任务交付在任务详情核对，知识库在本系统之外。
- Issues、独立文件管理器、独立文本编辑器和终端属于秘书项目。Plane 保留填写任务用的 Markdown 编辑器。
- V1 已移除旧工作流运行表、运行配置和角色映射。普通任务的角色、复盘及经理巡察从任务指派和执行尝试读取。
