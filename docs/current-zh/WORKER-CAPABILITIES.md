# 员工能力、分配与组合角色

控制平面根据任务所需角色、技术能力和执行容量匹配员工。角色规定职责，Skill 提供工作方法，运行配置固定模型与运行时，文件和工具权限由任务独立约定。

## 四种不同信息

| 信息 | 用途 | 例子 |
|---|---|---|
| 角色能力 | 决定这一步由哪种角色执行；由 profile 自动注册 | `requirement-analysis`、`coding`、`workflow-review` |
| 技术专长 | 声明该进程实际能处理的技术任务；由管理员按角色配置 | `typescript`、`go`、`python`、`sql` |
| 工具链与产品 | 声明实际可用的执行环境或特定产品知识 | `node`、`postgresql`、`spring` |
| 仓库范围 | 限定可领取的仓库任务；由已配置的仓库生成 | `repo:core` |

`skillRef` 是该角色执行时加载的精确 Skill 引用，不是技术专长标签。TypeScript、Python、Go 只是 Worker 实现语言时，不自动产生同名任务能力。环境变量不得声明 `*`、`repo:`、角色能力或 `flexible-work-v1`；角色和仓库标签由 Worker 自动生成。能力是声明，不证明工具已安装，也不扩大文件、网络、数据库或审批权限。

Worker 不允许执行 `git push`。流程 Worker 只在隔离工作区生成本地提交并报告 `resultRevision`；`AIW_GIT_PUBLISH_REMOTE`、可写 Codex 网络访问和 API 运行时的主机 Shell 配置会被拒绝。跨机器代码交接不能依赖 Worker 推送分支，需另行设计由人或受控发布服务执行的交接。

## 首批技术专长目录

| 标签 | 含义与使用边界 |
|---|---|
| `typescript` | 能处理 TypeScript 源码；需要 Node 工具链时另声明 `node` |
| `node` | 能使用当前环境中的 Node 工具链 |
| `go` | 能处理 Go 源码及相应工具链；统一使用 `go`，不另造 `golang` |
| `python` | 能处理 Python 源码及相应工具链 |
| `java`、`spring` | 能处理 Java、Spring 项目；需要 Maven 时可另声明 `maven` |
| `sql` | 能编写、检查 SQL；不自动代表数据库方案设计能力 |
| `database-design` | 能设计表结构、约束、索引与迁移方案 |
| `postgresql` | 能处理 PostgreSQL 专有语法或工具；不自动代表已获数据库访问权限 |

目录是推荐用名，不是服务器对工具或知识的自动认证。新增标签应先写明含义，并避免同义词。不要把“IT”或通用工程能力作为替代所有专长的通配资格。

## 按步骤和角色分配

- `requirements` 通常只需 `requirement-analysis`。目标实现语言可写在需求里，不因后续写 TypeScript、Go 或 Python 就要求分析 Worker 拥有这些标签。
- `architect` 做普通架构时不要求实现语言；复杂数据库方案可要求 `database-design`，需要特定 PostgreSQL 设计时再加 `postgresql`。
- `planner` 一般保持通用；语言或数据库背景可作为偏好。
- `coder`、`integrator`、`repairer` 只声明自己实际能处理的语言、SQL 与工具链。同一 coder 确实具备多种能力时可以同时声明，不必按语言另造角色。
- `reviewer`、`verifier` 只声明自己能独立评审或验证的相应技术。执行能力不自动授予评审资格。
- `stage-reviewer` 使用专属 `workflow-stage-reviewer` Skill 负责灵活流程每步的独立验收。代码阶段的评审任务还要求执行步骤中的技术必需能力；评审 Worker 需独立具备这些专长。

示例：需求分析步骤只要求 `requirement-analysis`；TypeScript 编码步骤要求 `coding`，若必须运行 Node 工具则另要求 `node,typescript`；普通 SQL 修改可要求 `coding` 并偏好 `sql`，高风险 PostgreSQL 迁移才把 `sql,postgresql` 设为必需。数据库方案未确定时，先由具备 `database-design` 的架构步骤形成产出，再交给 coder 实现。

每一步的**全部必需能力必须由同一个 Worker 满足**。偏好能力不阻止领取。READY 阶段任务的前 30 秒内，若有最近 90 秒心跳且有空闲容量、满足全部必需能力并具备更多偏好能力的 Worker，通用 Worker 暂不领取该任务；窗口结束后通用 Worker 可以兜底。必需能力不可兜底；`*` 不再授予任意能力。该窗口只衡量已注册 Worker 的声明，不能证明它一定会领取。流程编辑页显示最多 100 个 Worker 的快照，实际在线声明和 READY 任务诊断以 `/ui/workers` 为准。

每个阶段产出后由独立评审给出 `PASS` 或 `REPAIR_REQUIRED`。返工任务包含上一轮评审意见，最多执行 3 轮。超过上限由人处理：可以跳到后续步骤、直接完成、停止或取消。取消仅清理已确认属于本流程且未发布、未并入共享分支的本地隔离 Git 分支；直接共享工作区和已发布结果必须人工还原。活跃 Worker 要先停止并确认释放，才能取消。

## 配置示例

每个可执行角色 profile 自动提供自己的角色能力。技术能力由运行该角色的进程设置，例如：

```text
AIW_PROCESS_ROLE=coder
AIW_WORKER_CAPABILITIES=typescript,node,sql
```

这同样适用于由 Go、Python 或 TypeScript 实现的进程 Worker；声明前应确认该进程的 Skill、工具与工作区确实能完成对应任务。TypeScript `start-all.mjs` 使用 `AIW_WORKER_CAPABILITIES_CODER=typescript,node,sql` 等逐角色变量；未配置的角色不继承共享技术能力。单角色启动时仍使用 `AIW_WORKER_CAPABILITIES`。不要给所有角色复制同一组技术标签。

小规模团队可以用几个同角色、不同 Worker ID 的进程分别声明专长，例如 TypeScript coder 使用 `typescript,node`，Go coder 使用 `go`，Python coder 使用 `python`；确实会写 SQL 的 coder 再加 `sql`。数据库架构 Worker 可使用 `database-design,postgresql`，对应评审 Worker 只在能独立检查该技术时声明相同专长。通用分析和规划 Worker 可以不声明技术专长。一个进程也可以同时声明多项真实能力，无须按语言创建新角色。

`profiles/` 根目录只保留可执行角色；`profiles/advisory/` 和 `skills/advisory/` 存放尚未接入执行链的参考定义。

## 协议能力与在线判断

`recovery-decider` 是独立的恢复决策角色，自动声明 `workflow-recovery-decision` 和
`task-outputs-v1`，使用 `workflow-recovery-decider` Skill。TypeScript 启动器提供该角色；
它只能处理管理者指定给自己的单次授权，不是计划中的编码或评审步骤，也不拥有新的授权签发权。
角色使用只读 profile；PASS 仅表示使用现有人类授权，不代表代码验收通过。

Fleet、Worker 页面和计划编辑器使用 90 秒心跳窗口，与调度的候选 Worker 新鲜度窗口一致。
超过 90 秒无心跳的 ACTIVE 或 DRAINING Worker 在快照中显示 OFFLINE，不计入可领取容量或
能力匹配；刷新快照后生效。历史注册信息及已有任务租约保留，租约仍由原恢复机制处理。
超时判定不修改管理员设置的状态：新心跳到达后恢复原 ACTIVE/DRAINING 显示，手动设为
OFFLINE 的 Worker 不会仅因心跳而恢复 ACTIVE，需重新注册。

TypeScript Worker 自动声明 `task-outputs-v1`，表示实现附件登记、带租约的固定版本读取和
正式文档入库校验。正式文档入库计划要求此能力，其 stage-reviewer 也必须具备它。
这不是语言专长；未实现协议的 Worker 不应声明它。已有任务的技术必需能力匹配保持不变。

<a id="composable-roles"></a>

## 组合角色与共享技能

角色由职责目标、技能组合、工作流程和整体交付要求构成。默认角色是可复制的模板；新业务角色不需要增加角色枚举、启动 Profile 或 Worker 进程。共享能力引用同一技能版本，不为每个角色复制正文。

### 使用方式

1. 打开 `/ui/configurations`，在“自定义工作方法”中点击“组合新的角色”，进入 `/ui/configurations?view=roles`。
2. 从空白开始，或导入默认模板。填写人类可读的角色名称、使用仓库、工作分类、职责和最终产出，再填写独立的整体交付要求。系统维护内部标识和版本。
3. 按顺序添加技能步骤。每步选择技能，写清做什么、何时执行和怎样算完成；条件留空表示始终执行。用上移、下移调整顺序。最多八步、六种技能和八份知识；同一技能可在多步复用，版本必须一致。
4. 预览角色，核对目标、资料、工具需求、步骤和整体交付，再明确保存。保存不会调用模型、运行命令或创建任务。
5. 点击“用于准备任务”，在原任务页面核对匹配的计划、仓库、具体任务、起始代码和已批准模型，再准备。页面选用服务器返回的精确保存引用，不从链接接受角色正文或自动执行任务。

例如，“方案研究与说明”可以先用 `research` 收集许可资料，再用 `domain-modeling` 澄清概念、用 `codebase-design` 比较接口，最后用 `teach` 或 `handoff` 形成讲解与交接。“文档修订”也可以引用同一 `research` 和 `handoff`，中间使用 `edit-article`。角色的顺序、条件和交付不同，共享方法和版本可以相同。

默认专业模板会导入原专业 Skill 和工作说明。它们保留任务、输入、来源和产出限制；例如要求 WORKSPACE 的编码技能不能直接组合成只读 REPORT。明确的产出冲突在预览/保存时拒绝。自然语言职责或材料冲突无法完全自动检测，Worker 必须报告缺口并停止依赖工作。空白角色可只选共享技能，不继承某个默认业务角色。

### 已保存角色与异常处理

可将步骤中的固定技能和工作做法保存为共享能力包，再导入同仓库其他角色的新步骤；条件与完成要求仍按当前角色设置。包内工具需求不授予权限，原编译检查保持。运行过程可从“Worker 工作台”查看阶段、补充输入与保留探索方案，实际后端支持和用法见[工作台指南](../../../employ/docs/WORKER-GUIDE.md#workbench)。

列表显示角色名称、仓库、产出和版本。可直接选用原固定版本，或“复制并编辑”为一个新角色草稿；原角色和已有任务不被覆盖。复制是用户明确动作，普通刷新不会换标识或清空草稿。

保存响应未知时，页面保留原定义并锁定编辑。先“刷新并核对记录”：若相同原版本已经保存且定义一致，恢复实际保存结果；尚未发现时，允许明确重试同一原定义；内容不一致时停止覆盖。不会因连接失败自动创建另一个角色。新引用保存成功后，即使列表刷新失败也保留成功结果和精确引用。

角色更新、模板和技能更新不会追写已有任务。已准备任务、同任务重试和正式续行继续使用原配置及完整 Skill 文件字节。更换角色需按现有正式流程另行准备，不在执行中切换。

### 单 Worker 流程的含义

角色内步骤由同一个 Worker 在同一正式 Task/Attempt 中按方法遵循。顺序、条件和每步完成要求写进固定角色入口；条件是自然语言说明，不是脚本。Worker 在原结果描述字段记录已完成、不适用或阻塞，以及真实产物和检查。

这些描述不是平台逐步骤状态、强制技能调用、独立恢复或独立审阅证据。跨 Worker 的任务依赖、分支、问题和恢复仍由现有平台图编排处理。角色和 Skill 不创建任务、不接管平台状态；自己产出的结果不能因此被宣称为独立审阅通过。

模型、工具需求与执行授权分别管理。选择技能不会获得网络、命令、写入或 Git 权限。当前仅支持原有 Python 动态配置后端；没有增加 Go/TypeScript 动态配置能力。

需要判断工作是否适合隔离或并行时，可把 `delegation-planning`（委派判断）放入角色步骤；它输出有依据的建议，跨 Worker 的真实派发仍属于平台。在组合角色页点击“查看执行记录”进入 `/ui/configurations?view=observations`，按已有账本关联方法、模型、实际消耗与交付引用。上报结论不是独立验收，未采集数据不填零，记录也不增加预算限制。详见[委派方法与记录](../../../employ/docs/WORKER-GUIDE.md#delegation-methods)。

### 实现与兼容

`ComposedRoles.Definition` 使用 `aiw.role.composition.v1`，包含自动生成的 id/revision、自动带入的固定工程协议引用、仓库/分类、name、goal、delivery、resultKind、steps、knowledge 和 toolRequirements。每步有固定 Skill 引用及工作/条件/完成说明。

编译器生成 Owner/仓库范围的私有 Skill 资产：标准 `aiw.skill.files.v1` 包中含 `SKILL.md` 和 `role.json`。现有 Candidate 的 primarySkill 指向角色包，protocolSkills 包含工程协议及去重的步骤技能，业务名称留在 role.json。Method.name 仍为机器标识；`state.roles` 只为当前 Owner 返回友好名称、机器方法名、仓库和固定配置引用。机器标记 `composed-role-v1` 是通用执行合同，不是业务角色白名单。

新接口沿用原授权/CSRF和32KiB请求边界：

| 操作 | 输入与结果 |
| --- | --- |
| `POST .../execution-configurations/propose?kind=role` | 闭合角色定义；纯预览，返回定义摘要、候选或精确复用引用，不登记资产 |
| `POST .../execution-configurations/candidates?kind=role` | 相同角色定义；原锁和事务内登记私有文件包及不可变配置，返回 PreparedConfigRef |
| `POST .../execution-configurations/state?kind=role` | 当前 Owner 的完整 PreparedConfigRef；核对配置和角色包后返回原角色定义供复制 |
| 原 `state` | 保留既有返回键，追加 `roles` 名称/引用摘要；不返回角色私有正文 |

缺省 `kind=method` 保留原闭合 DTO 和行为。角色技术标记只能用于与 role.json 和私有资产再编译完全匹配的候选；实际引用、版本/摘要、Owner/仓库、结果和工具校验全部保留。不嵌套已生成的组合角色包。

没有新增数据库表、迁移或 Worker 传输字段，原十一份默认方法和十九个公共技能资产保持。工厂、SkillFiles 及已有 Python config-v1 消费继续固定同形 v1 配置。Control Plane 回退不再提供组合角色的创建/编辑入口；机器字段保持可解码，原冻结内容仍是唯一依据，但实际回退和运行需部署证据，不自动重建、换默认角色或删除任务。
