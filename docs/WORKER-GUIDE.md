# AI Worker 系统概览

AI Worker 让用户把目标交给员工执行，按需加入条件、人工决定和评审，并保留从任务领取到交付的记录。启动、配置模型和提交首个任务见[快速开始](current-zh/QUICK-START.md)。

## 组件与角色

| 名称 | 职责 |
| --- | --- |
| 控制平面（Control Plane） | Java 服务保存任务、工作流、依赖、租约、审批和执行记录，协调推进。 |
| 经理 | 控制平面内置角色，整理许愿池目标、按条件派工，也可诊断执行故障并提出恢复建议。 |
| 秘书 | 用户的个人代表，有独立运行环境和私有数据。可单独对话，连接平台后在授权范围内办理任务与计划。 |
| 员工（Worker） | 注册能力、发送心跳、领取匹配任务、调用模型与工具，并按租约提交执行证据和结果。 |
| Agent 工厂 | 维护模型连接和运行配置，按需要准备或启动本机员工。远端员工有独立部署和认证。 |

权限归属、平台状态与员工的执行报告各自可追溯。 [术语表](current-zh/GLOSSARY.md) · [平台实现](current-zh/PLATFORM-IMPLEMENTATION.md)

## 从需求到结果

1. 在「任务」提交清楚的目标，或先在「许愿池」和经理澄清。需要重复执行或跨步骤传递产物时，在「工作流」组织员工、条件和人工确认。 [任务与工作流](current-zh/TASKS-AND-WORKFLOWS.md)
2. 确认输入、目录、验收条件及操作权限。控制平面按任务需求、员工能力和当前容量分配就绪工作。 [员工分配](current-zh/WORKER-CAPABILITIES.md) · [权限](ACTION-PERMISSIONS.md)
3. 员工在当前 Attempt 中执行，记录操作、用量和实际产物。平台在满足当前业务流程和评审条件后推进。需要人工决定时，从「待处理」打开原问题或审批；执行与恢复可在原任务详情跟踪。 [控制台](current-zh/WEB-CONSOLE.md) · [员工工作台](../../employ/docs/WORKER-GUIDE.md#workbench)
4. 核对交付报告、来源尝试和文件引用。已知失败、未知结果和重试分别留痕。 [交付与清理](current-zh/TASKS-AND-WORKFLOWS.md#task-outputs)

## 选运行方式和工作目录

运行方式、服务商、模型、认证来源和工作权限分别配置。ChatGPT 登录或 API Key 提供模型认证，Codex app-server 是执行运行时的一种选择。配置可见、员工已注册、任务已领取、模型已响应分别有各自的记录。工厂、远端员工和独立秘书可运行在不同设备，每台设备需具备其执行依赖与凭据。 [模型连接](MODEL-AUTHENTICATION.md) · [工厂配置](../../employ/docs/WORKER-GUIDE.md#agent-factory)

Plan 可以声明执行位置，省略时由平台分配专用临时目录。多员工合作需先确认都能访问约定位置。单仓库在满足隔离条件时可以使用 Git worktree，多仓库按直接目录规则处理。结果可用 Git revision 或共享目录里的正式 manifest 交接，视任务的工作区与交付契约而定。 [目录与交接契约](../../employ/docs/WORKER-GUIDE.md#plan-locations)

[返回文档导航](../README.md)
