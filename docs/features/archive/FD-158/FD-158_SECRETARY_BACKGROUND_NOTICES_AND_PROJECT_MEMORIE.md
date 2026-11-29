# FD-158: 秘书后台提醒与项目记忆

**Status:** Complete
**Revision:** 7
**Priority:** Medium
**Evidence policy:** Markdown
**Review policy:** Independent

## Problem

用户离开收件箱后容易错过愿望补件、审批或交付。来源会话范围无法覆盖同一项目的多个会话。

## Solution

个人服务启用平台后独立检查已提交愿望，保存有限的本地状态提醒。页面恢复后可读取未读条目。离线不推测平台状态，也不自动提交、批准或重放。用户可以给会话设置本地项目名称，并把一条记忆限定到来源会话当前的项目。恢复备份时统一重映射项目标识，保持已恢复会话彼此的范围，和现有活动项目隔离。

## Scope

应用内可跨页面、跨重启查看的本地通知；不配置外部推送通道。私人项目分组和记忆筛选。corps 后续用作实际验收。

## Work items

- [x] 1.1 持久化项目范围并在模型输入前筛选。
- [x] 1.2 用户界面可设项目、切换和核对记忆范围。
- [x] 1.3 后台跟进和未读提醒。

## Acceptance

- 三种范围独立生效，调整会话项目后现有项目记忆保持原范围，备份恢复不串到活动项目。
- 平台只有真实状态变化才生成新提醒；后台中断和断线不被标为已交付。
- 所有平台操作及权限仍由原有已授权通道执行。

## Verification

- Python `compile()`、JS `node --check`、`git diff --check` 通过。定向 `python -B -m unittest test_secretary_projects_notices` 两项通过，覆盖项目筛选、来源项目移动、导入项目独立范围、通知去重和失联状态。
- 独立复审重点为项目记忆边界、后台轮询、未读状态和备份恢复。未运行浏览器和真实 Plane。
- 首轮复审后，项目范围绑定用户看到并确认的固定项目，来源会话中途换项目会拒绝旧确认。读取并显示有效平台状态后才清未读，失败保留原提醒。每次命令审批按其正式 ID 去重并定位。Java 离线编译、Python/JS 静态检查、两项定向用例重跑均通过。

**Completed:** 2026-11-29
**Disposition reason:** Project-scope and persistent notice review passed
