# 首期计划 · 从需求和 Bug 到 Jenkins 测试环境发布

首期用一个项目、一个真实需求和一个可稳定重现的 Bug，验证从输入、分析和修改到 Jenkins 构建与测试环境发布的完整链路。经理确认目标和验收条件，员工作业并交付，操作员确认外部变更，Plane 保存每次操作的结果。

当前可以先完成设计、执行通路和 Jenkins 模拟验收。真实 Jenkins、Job 参数和测试环境接口尚未提供。总体目标及后续阶段见[总体推进计划](PRODUCT-ROADMAP.md)。

## 工作项与验收

| 顺序 | 工作项 | 交付与验收 |
| --- | --- | --- |
| 1 | 固定试点项目的输入 | 可记录仓库、工作目录、基础版本、员工、运行 Profile 及允许执行的验证命令。需求包含目标、范围、验收条件。Bug 包含实际与预期、错误信息、复现步骤或失败用例。信息不足时记录待确认事项，收到答复后继续。 |
| 2 | 验证员工完成实际修改 | 复用任务、授权和工作区执行。需求对应通过的验收检查。Bug 对应修复前失败、修复后通过及相关回归检查。报告展示变更文件、工作目录、检查结果和待处理事项。 |
| 3 | 登记 Jenkins 连接与发布目标 | 操作员可以选用已登记的 Jenkins 连接和指定测试环境 Job。Plane 保存目标、允许参数及凭据引用，校验 Jenkins 能访问的 Git 或制品版本。任务详情可追踪该版本。 |
| 4 | 建立 Pipeline Job | 需要时由用户选择目标资料夹和 Job 名称，填写 Git 仓库、分支、Jenkinsfile 路径及已有的 Git 凭据 ID。Plane 预览配置，确认后通过 Jenkins API 建立，再读回 Job 核对。遇到同名项时停在待处理状态。Jenkinsfile 缺失时，员工可在项目仓库起草，评审后再接入。 |
| 5 | 触发构建并核对发布 | 操作员确认目标和版本，Plane 触发指定 Job 并保存排队回执。追踪该次 Build 的状态和结果，再从部署回执或测试环境读取实际版本和健康检查结果。任务详情可以回查批准人、Queue ID、Build 编号、发布版本及核验结果。 |
| 6 | 验收与试点复盘 | 先验收本地执行和模拟 Jenkins，再完成真实项目联调。记录每次人工介入、阻塞、修复及验证证据。上线范围限定为明确配置的测试环境。 |

第 1、2 项可以先做。第 3 至 5 项可以依据[官方 API 调研](research/jenkins-test-environment-api-2026-11-30.md)并行准备接口和模拟响应。第 4 项是没有可用 Job 时的接入路径。它与已有 Job 的发布路径都要有各自的验收证据。

## Jenkins 操作契约

| 动作 | 输入和结果 |
| --- | --- |
| 登记已有 Job | 选择连接、完整 Job 路径、测试环境、允许参数、版本与健康检查来源。读回目标 Job 后保存绑定。 |
| 建立 Job | 用受控的 Pipeline 配置模板，只允许配置约定字段。调用指定资料夹的 `createItem`。建立成功后保存 Job URL 和对应项目，首次构建由独立操作发起。 [Jenkins 建立 Job 原始码](https://github.com/jenkinsci/jenkins/blob/master/core/src/main/java/hudson/model/ItemGroupMixIn.java#L140-L195) · [Pipeline as Code](https://www.jenkins.io/doc/book/pipeline-as-code/) |
| 触发 Job | 确认请求绑定目标、参数与已评审版本。使用 `build` 或 `buildWithParameters`。保存原始回执及 Queue ID，持续追踪指定 Build。 [Jenkins Remote Access API](https://www.jenkins.io/doc/book/using/remote-access-api/) |
| 核验测试环境 | 保存构建结果、环境回传的版本及检查时间。构建成功而版本或健康待确认时，显示「构建成功，发布待核对」。 |

建立权限限指定资料夹的 `Job/Create`，触发权限限指定 Job 的 `Job/Build`，并配置所需读取权限。API Token 保存在 Plane 的凭据配置中，Git 与部署凭据由 Jenkins 管理。建立 Job 和触发发布各自确认并留下审计记录。 [Jenkins 权限](https://www.jenkins.io/doc/book/security/access-control/permissions/#job-permissions) · [Jenkins 凭据](https://www.jenkins.io/doc/book/using/using-credentials/)

请求超时、响应缺少有效回执或 Plane 在请求期间重启时，保留原请求并进入「待核对」。建立请求用完整 Job 路径和已有记录对账，触发请求用原队列项或该 Job 的 Build 记录对账。确认原请求未生效后才允许再触发。重复提交同一个已确认请求返回已有操作记录。

## 验收分两次

### 本地与模拟验收

- 用临时项目分别验证需求修改和可重现 Bug。检查文件变更、实际执行的测试结果、缺少信息后能否继续，以及交付回查。
- 用本地 HTTP 模拟 Jenkins。覆盖已有 Job、指定资料夹建立、同名冲突、权限不足、`201` 与 `303` 排队回执、队列取消、构建失败、重复提交、触发结果未知后的对账，以及构建成功但发布证据不足。
- 核对请求中的 Job、版本和参数，确认任务详情与审计能追到同一次操作。本地通过后，可记录「模拟验收通过，待真实环境联调」。

### 真实项目验收

- 准备一个真实项目和两张代表性工单。由项目负责人提供验证命令、目标仓库和反馈人。
- 由 Jenkins 管理员提供连接地址、版本、专用服务凭据引用、已有 Job 路径或允许创建的资料夹，以及参数约定。提供测试环境的版本和健康检查来源。
- 用两张工单跑到测试环境，核对 Jenkins Build 编号、交付版本和实际环境版本一致。若该实例也授权创建，建立一个试点 Pipeline Job 并确认首次构建须另行触发。

首期结束时分别报告「平台实现」「模拟验收」「真实项目验收」三项状态。真实环境仍缺失时，保留明确的联调待办与所需信息。
