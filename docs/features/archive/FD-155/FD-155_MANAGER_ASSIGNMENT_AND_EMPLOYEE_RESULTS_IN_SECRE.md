# FD-155: 经理派工与秘书回传员工交付

**Status:** Complete
**Revision:** 7
**Priority:** Medium
**Evidence policy:** Markdown
**Review policy:** Independent

## Problem

FD-154 可从秘书提交愿望、查看评估及补件。经理给出任务建议后，现有秘书派工的权限只覆盖文字任务。需求交付与 Bug 修复需要明确的可写工作区和执行证据。

## Options and decision

已选隔离样例作为首轮验收目标。管理人员预先授权固定项目，用户在秘书逐次确认任务。现有 A05 仍约束计划确认，工作区写入按独立授权校验。首版由 Plane 配置一组账号与项目目录，默认关闭。验收命令由管理人员配置，任务内容不会扩大权限。

## Solution

经理将愿望评估为任务时，用户可在原对话看到待办理任务。待授权规则确定，Plane 从固定的项目授权解析实际工作区，冻结愿望版本、任务指令和验收条件并创建现有任务。模型输出和用户聊天不提供文件系统授权。每个已确认请求只创建一个正式执行记录。秘书读取与原愿望绑定的执行状态、澄清和交付证据。员工完成后，秘书给用户查看报告及验收入口。

## Scope

首轮把 `tests/fd153/order_totals.py` 复制到临时项目。用「优惠金额高于小计时订单总额变成负数」作为可复现 Bug。实测文件修改、复现检查和交付回传，检查 `apply_discount(500,800)` 返回 0、`apply_discount(500,100)` 仍返回 400。Jenkins 与发布沿用 FD-153。

## Work items

- [x] 1.1 定义工作区授权与经理派工边界。
- [x] 1.2 持久关联愿望、任务与员工交付并接入原对话。
- [x] 1.3 在隔离项目中跑通 Bug 首尾流程。

## Acceptance

- 用户从秘书提交，经理确定任务、取得适当授权并交给员工。员工只在选定隔离项目修改文件。
- 秘书显示正式待办理、执行中和已完成状态，已完成任务提供实际文件变更、报告和已有的检查回执。隔离验收独立运行回归检查。未知响应可用原请求核对。
- 其他账号及未经授权的项目不能写入。远程模型和真实项目验证另行安排。

## Verification

- 以 [FD-154 的隔离愿望联调](../FD-154/isolated-wish-acceptance.md) 作为前置证据。
- Java Maven 离线 `-DskipTests compile`、Python AST、前端 `node --check` 和 `git diff --check` 通过。
- 执行 `python -B .ai/fd/FD-155/isolated-employee-smoke.py`。使用临时 SQLite、回环 Plane、真实秘书协议和 Python Worker，经理与生成模型由固定输出的本机样例提供。以 FD-153 的折扣样例复现 `-300 != 0`，确认后只创建一个执行，获得员工报告和 `order_totals.py` 文件证据，隔离验收脚本独立重跑 `PilotAcceptance.test_discount_bug` 并通过。
- 拒绝缺少逐次确认、无授权的项目和其他秘书读取原愿望；同一请求重试返回原执行。证据在 `target/fd155-wish-x8hmqif5/delivery.json` 和 `regression.txt`。
- 联调修复既有 A05 工厂授权缺少业务原因、完成后活动任务 ID 被清空、交付 SQL 参数缺失。修复后重新编译并完成联调。
- 本次样例没有配置 Worker 宿主机命令。Windows 检查命令仍用现有审批，未测试该适配器。浏览器、真实模型和用户项目未联调。
- 独立复审覆盖新增只限指定账号的项目授权、内部执行策略签发、机器接口、任务追踪及交付数据。
- 首轮独立复审后，工作流请求使用保留前缀并和 A05 的 36 字符请求分离。普通任务入口拒绝占用该前缀。审计事件使用通用 Agent 项目命名。超出任务指令长度的愿望完整保存在冻结材料，Worker 可检索全文。
- 复验 `target/fd155-wish-pzndaefn` 通过。隔离普通任务接口收到保留请求返回 422；长愿望的末尾标识由实际 Worker 从材料检索后完成修改，秘书读到变更及未运行检查的回执，独立折扣回归再次通过。

**Completed:** 2026-11-29
**Disposition reason:** Independent verification passed and isolated Python Worker delivered the checkout regression fix
