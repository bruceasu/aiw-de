# FD-156: 秘书待办收件箱与会话记忆范围

**Status:** Complete
**Revision:** 7
**Priority:** Medium
**Evidence policy:** Markdown
**Review policy:** Independent

## Problem

私人工作、确认和愿望状态分散在各页。长期记忆已有来源和修正操作，需要可选的使用范围。

## Options and decision

收件箱复用现有本地状态和原愿望回执。前台仅刷新当前页的愿望，沿用详情和授权。记忆默认沿用全局相关性筛选，用户可以限制该条记忆只参与来源会话。

## Solution

宽列表、状态和关键词过滤、分页，与现有愿望和工作详情联动。平台状态未读取或失联时明确提示；状态变化仅在收件箱内提示。记忆范围使用现有版本校验和本地备份，筛选发生在模型调用前。

## Scope

待办收件箱、站内状态提醒及会话级记忆范围。

## Work items

- [x] 1.1 实现收件箱、检索和对应的详情入口。
- [x] 1.2 实现前台愿望状态跟进和状态更新提示。
- [x] 1.3 实现记忆范围切换与本地回归检查。

## Acceptance

- 从同一列表找出待确认、执行中、待核对和已结束的记录，并打开原愿望或私人工作详情。
- 平台刷新失败时保留上次可核对状态并明确标注；自动刷新仅在收件箱可见时发生。
- 设为来源会话的记忆不出现在其他会话输入，恢复全局或备份恢复时范围一致。

## Verification

- Python `compile()` 检查 `conversations.py` 和 `store.py` 通过。两份 JS 的 `node --check` 和 `git diff --check` 通过。
- 定向运行 `python -B -m unittest test_fd084_review.ReviewCase.test_source_only_memory_is_filtered_and_remains_scoped_after_restore`。首次失败是测试夹具未初始化互斥锁。修复夹具后通过，覆盖跨会话筛选、旧版本拒绝、恢复全局、备份范围和来源重绑定。
- 独立复审原因包括私人记忆范围持久化、模型调用前筛选、愿望状态缓存与会话隔离。
- 浏览器及真实 Plane 未运行。通知首版仅显示在收件箱。原确认项仍使用已存在的操作入口。
- 首轮复审后，轮询按检查时间由旧到新选择记录，避免页面后段被反复跳过。两个状态读取入口移到服务全局锁之外，并沿用当前会话与 CSRF 校验。需用户重新请经理评估的愿望归入「待我处理」。修复后 Python 编译、JS 语法及 diff 静态检查通过。

**Completed:** 2026-11-29
**Disposition reason:** Inbox and memory changes verified; isolated memory regression passed
