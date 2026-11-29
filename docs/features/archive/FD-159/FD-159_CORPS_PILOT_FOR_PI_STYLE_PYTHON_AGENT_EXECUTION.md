# FD-159: corps 的 pi 风格 Python Agent 首个真实项目试点

**Status:** Complete
**Revision:** 7
**Priority:** Medium
**Evidence policy:** Markdown
**Review policy:** Independent

## Problem

corps 将日常任务先转为 Checklist，再解析文字动作。首轮实现以本地 pi 的 Agent Loop 为参照，改善单轮回答、连续工具执行及会话恢复边界。

## Solution

在 `corps` 的现有 CLI 入口使用原生工具消息。模型按需调用现有受控工具并收到同 ID 回执，纯对话直接结束。历史会话和其他模型继续按原协议运行。秘书试点验收附件、确认派工、命令审批与交付回执，项目记忆使用 FD-158 的定向验证。

## Work items

- [x] 1.1 在 corps 上实现并验证结构化 Python Agent 循环。
- [x] 1.2 使用配置好的模型和项目完成秘书验收，记录浏览器、审批及任务证据。

## Acceptance

- 普通回答不额外生成 Checklist。工具调用保留真实来源、结果及现有授权。
- 重复或不完整的返回不能重复执行操作或显示假成功。
- 浏览器中的秘书可查看该试点的真实状态、确认与交付。

## Scope

本地 pi 原码 `D:/03_projects/AI-tools/pi`，目标仓库 `D:/03_projects/AI-tools/corps`。首轮聚焦核心循环，会话树、完整上下文压缩和终端扩展 API 后续实现。

## Verification

- 参考本地 pi 的 `packages/agent/src/agent-loop.ts` 和 `packages/coding-agent/docs/compaction.md`。`corps` 的 `python -B -m unittest discover -s src/tests -p test_native_agent_loop.py` 通过七项。真实 DeepSeek 验证一轮原生工具调用，结果按模型分配的 ID 回传。
- Chrome、真实 DeepSeek 经理和受控 Python Worker 在隔离 `corps` 副本完成多分块附件提交、确认派工、创建 `pilot_result.txt` 以及秘书回显交付文件。原项目源文件未被试点修改。
- 命令审批初次浏览器验收确认了限定执行计划的窗口和逐次确认，进一步发现 Worker 审批证据字段错配、续跑未继承冻结 Profile、续跑的指令版本与数据库不一致。随后修复 Windows 命令进程暂存目录的退出回执覆盖，以及续跑交付遗漏已验证检查点文件。Maven 离线编译通过，Python 两项定向回归覆盖停等和续跑文件回执。
- 修复复审发现后，Chrome 试点以 `python -B .ai/fd/FD-159/browser-corps-pilot.py --command` 退出 0。任务在原 Worker 完成停等后领取续跑任务，沿用 `deepseek-pilot`，一次批准仅产生一次成功的 `COMMAND`，秘书显示 `pilot_result.txt`、具名检查和退出码 0，本地后台写入未读交付提醒。证据位于本地 `target/fd159-corps-dnclousc/`，包括 Plane SQLite、Worker 回执和浏览器交付片段。
- 独立复审覆盖外部项目的会话记录、工具授权边界和 Plane 续跑。试点使用回环地址的 Plane 认证，远程首次登录和生产发布未验收。
- 首轮独立复审提出三项修复。同一用户回合按规范化工具参数拒绝重复执行，只有 `stop` 可交付普通答复，续跑的本任务文件范围独立记录在已验证检查点。通过七项 `corps` 回归和两项 Python Worker 定向回归，覆盖换 ID 重发、未知终止和上游文件排除。
- 复审请求修复原生循环的操作去重和结束状态判定，以及续跑交付的产物归属。见 [独立复审](reviews/FD-159-000004-review.md)。
- 三项修复通过聚焦独立复审。复核从隔离 SQLite 核实每次确认只消费一次、记录一个成功命令，浏览器显示退出码 0 和交付文件，后台保留未读提醒。见 [复审结论](reviews/FD-159-000006-review.md)。

**Completed:** 2026-11-29
**Disposition reason:** Independent recheck passed and the isolated browser, DeepSeek, and Windows command pilot succeeded
