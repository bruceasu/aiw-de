# AI Worker 文档

首次使用从[本机快速开始](current-zh/QUICK-START.md)启动 Plane、连接模型并提交任务。了解经理、员工和秘书如何配合，可阅读[系统概览](SYSTEM-OVERVIEW.md)。

## 使用

| 要做什么 | 指南 |
| --- | --- |
| 用许愿池澄清需求、授权目录并派工 | [许愿池](current-zh/TASKS-AND-WORKFLOWS.md#goal-workshop) |
| 提交任务、运行工作流、检查执行与交付 | [任务与工作流](current-zh/TASKS-AND-WORKFLOWS.md) |
| 准备员工、匹配技能与组合角色 | [员工能力与角色](current-zh/WORKER-CAPABILITIES.md) |
| 编写任务说明和图表 | [Cherry Markdown](current-zh/CHERRY-MARKDOWN-SYNTAX.md) · [Archyne／Mermaid](current-zh/ARCHYNE-MERMAID-SYNTAX.md) · [可导入示例](templates/MARKDOWN-MERMAID-DEMO.md) |
| 查找控制台页面、待办与个人偏好 | [Web Console](current-zh/WEB-CONSOLE.md) |
| 使用独立秘书或配置桌面人物 | [个人秘书](../../personal-secretary/README.md) · [桌面启动与外观](../../personal-secretary/docs/APPEARANCE.md) |

## 部署与排障

| 要做什么 | 指南 |
| --- | --- |
| 配置环境、数据库、容器和员工，排查运行问题 | [部署与运维](current-zh/DEPLOYMENT-AND-OPERATIONS.md) |
| 连接 ChatGPT、API Key、DeepSeek 或管理凭据 | [模型连接与认证](MODEL-AUTHENTICATION.md) |
| 配置远程秘书证书、配对与续期 | [远程 mTLS 部署](current-zh/AGENT-MTLS-DEPLOYMENT.md) |
| 查会话、租约、工具与秘书动作的权限边界 | [身份与权限](ACTION-PERMISSIONS.md) |
| 核对失败和中断结果 | [任务恢复](current-zh/TASKS-AND-WORKFLOWS.md#execution-recovery) · [员工中断与恢复](../../employ/docs/WORKER-GUIDE.md#operations-中断与恢复) |

## 开发与集成

| 要做什么 | 参考 |
| --- | --- |
| 接续 AIW-DE 改进工作 | [一人公司路线图、验证记录与下一步](current-zh/ROADMAP.md) · [经理复盘与员工 Skill 改进](current-zh/MANAGER-IMPROVEMENTS.md) |
| 了解模块、数据库迁移和扩展方法 | [平台实现与扩展](current-zh/PLATFORM-IMPLEMENTATION.md) |
| 查询接口、鉴权、请求和响应 | [Control Plane API](current-zh/CONTROL-PLANE-API.md) |
| 接入 Worker 或查看参考 Demo | [Worker 接入与示例](../workers/README.md) · [Worker Protocol v1](current-zh/CONTROL-PLANE-API.md#worker-protocol-v1) |
| 创建独立任务、核对依赖和交付 | [任务控制平面](current-zh/TASK-CONTROL-PLANE.md) |
| 实现员工、技能、运行时或本地交接 | [员工手册](../../employ/docs/WORKER-GUIDE.md) · [Python 员工实现](../../employ/docs/IMPLEMENTATION.md) |
| 对照知识载体设计与秘书接入接口 | [知识载体需求](aiw-knowledge-carrier-requirements.md) · [秘书知识交接](../../personal-secretary/docs/personal-secretary-knowledge-handoff.md) |

[术语表](current-zh/GLOSSARY.md) · [English Quick Start](current/QUICK-START.md)
