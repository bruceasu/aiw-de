# FD-157: 秘书愿望附件与命令审批

**Status:** Complete
**Revision:** 7
**Priority:** Medium
**Evidence policy:** Markdown
**Review policy:** Independent

## Problem

用户从秘书提交愿望时需要一并提交截图、日志等证据。Windows 检查命令仍需要正式审批。

## Solution

附件由用户在原对话手动选择。预览列出文件名、大小及 SHA-256；确认绑定愿望文字和文件清单。最多五个，合计 2 MiB。确认后由当前 Agent 按原请求和摘要分块暂存，保留 Authority 的 32 KiB 请求上限。暂存限额和过期由 Plane 控制。业务提交重验完整附件并事务保存愿望、附件与回执。未知业务结果只能查原回执，本机私人数据库只保留清单及回执。经理评估沿用原有文字输入。用户选定复用 Plane 的真人登录会话，从秘书打开指定计划的命令审批窗口，每一次命令仍核对固定参数、版本及审批内容摘要。

## Scope

愿望附件和 Windows 命令审批入口。背景提醒、项目记忆和 corps 真实项目验收按用户指定次序随后推进。

## Work items

- [x] 1.1 提供本地选择、清单预览和有界提交。
- [x] 1.2 Plane 原子保存附件与愿望，沿用原始回执核对。
- [x] 1.3 以正式审批准入的身份方式完成 Windows 审批入口。

## Acceptance

- 选择与确认之间变动的文件字节会被拒绝；不选择文件的既有客户端继续工作。
- 未发送的附件字节不会存进私人记录；提交后愿望详情能看到已登记的附件，超限或失败不会留下半份愿望。
- Windows 审批保留真人权限及精确操作确认。

## Verification

- Maven 离线 compile 和定向 `-Dtest=SecretaryWishIntakeTest test` 通过。覆盖传统入口、附件换字节拒绝、内容回读、对账和无重复附件。
- Python `compile()`、三个 JS 的 `node --check` 与 `git diff --check` 通过。
- 浏览器、账号登录转跳、真实 Worker 命令审批及续接未运行。涉及新的数据传输与现有真人审批的可达性，完成后独立复审。
- [首轮复审](reviews/2026-11-30-attachment-and-approval-review.md)指出原方案超出 Authority 动作上限。修复改为每块 20 KiB，正式愿望请求只带原清单。已核对暂存仅允许当前有权 Agent，无法跨 Agent 提交；相同块可确认接收，业务结果仍以原回执为准。修复后离线定向测试再次通过，并覆盖缺块和跨 Agent 拒绝。

**Completed:** 2026-11-29
**Disposition reason:** Verified attachment boundary and existing authenticated command approval
