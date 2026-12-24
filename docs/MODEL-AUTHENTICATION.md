# 经理模型配置

在「Agent 工厂 → 经理运行配置」点「编辑运行配置」，选择下表的一种方式，再选择模型和推理强度。模型可从目录选择，也可手动填写 ID。

| 执行方式 | 凭证设置 |
| --- | --- |
| Codex App Server | 在运行 Plane 的操作系统账户中完成 Codex 登录。程序路径默认从 PATH 查找。 |
| OpenAI 兼容 API | 在 Plane 的运行环境设置 OPENAI_API_KEY。兼容服务可设置 OPENAI_BASE_URL。 |
| DeepSeek | 选择 OpenAI 兼容 API 和 DeepSeek，再选择 Responses 或 Chat Completions。在 Plane 的运行环境设置 DEEPSEEK_API_KEY。使用 https://api.deepseek.com。 |

环境变量变更后重启 Plane。浏览器只读取配置状态和模型目录。目录查询有 60 秒缓存，账户权限、额度和模型推理以实际调用为准。Codex 模型目录会读取本机账号和模型清单，程序路径及目录探针的 Codex 登录目录以保存值为准。

Plane 在 app_config 保存一份经理运行配置及修订号。员工模型和登录由各自的执行环境提供，目标讨论从允许的 AI 模型取候选。已有任务的执行记录可继续查询。

### 图片与临时 Files

上传图片后仍保存在 Goal 本地附件表中。只有勾选的图片进入该次讨论的冻结输入；最多 4 张、原始字节合计 512 KiB，超限需先缩小。PNG/JPEG/GIF/WebP 按内容签名识别，不据扩展名猜测。格式识别不等于证明图片可解码或模型具备视觉能力。后续消息需要重新勾选图片，未选择的图片不会自动续传。

图片讨论要求已批准的 `openai-agents` Profile 和 `model-images-v1` Worker 能力；当前 Codex/OAuth 通道不接入图片。已知无视觉能力的 DeepSeek V4 Pro 不参与图片请求选择；其他模型仍以实际支持为准。Worker 再次验证图片哈希、格式声明和大小；观察记录只保留哈希、MIME 和字节数，不复制 base64。消息压缩保留图片消息，并且不能截断模型响应组、推理与未完成工具组。

执行设备默认 `AIW_MODEL_IMAGE_TRANSPORT=inline`。可显式配置为 `files`：适配器只上传本次请求明确选择的图片，使用同一 API 连接、`purpose=user_data`、1 小时有效期，并要求服务端确认到期时间。仅在本次请求中复用返回的 ID；结束后只删除本次创建的文件，不列出或删除账户其他文件。上传/删除结果未知单独记录，不自动重试；已确认的到期时间是进程中断或清理失败的保底。清理不确定不会伪称已删除，也不重放模型/工具操作。OpenAI Chat Completions 的 Files 引用未接入；该组合明确拒绝 `files`，可以选择 `inline`。

文件准备发生在模型调用范围内，原业务工具权限不变。不会上传代码交付物或扫描工作目录；`.ai/` 交接保持原规则。Files 的存储费用未估算，模型 Token 用量不是全账户账单。

### 上下文、恢复与成本观测

沿用 FD-079 的 Worker 暂停/控制/有限纠错和 FD-084 的秘书持久运行日志与 UNKNOWN 对账机制；没有新增无条件跨进程重放，也不将私人会话交给 Plane。新增响应组边界和图片保留规则，压缩结果继续复用原摘要，避免每轮重新生成前缀。模型请求记录固定前缀摘要；终端记录回合耗时和实际提供的输入、输出、缓存命中字段。部分缺失数据保留为未知，不把 SDK 零占位数当作测量值，不自动估算费率或承诺降低成本。DeepSeek 自动前缀缓存与 OpenAI 的缓存控制分别处理；本轮不发送供应商不支持的缓存参数，也不默认开启 Beta/服务端会话。

目标讨论工作台选择 **DeepSeek（Agents SDK）**，模型范围由已批准的 DeepSeek AI Profile 决定，协议由执行员工的环境配置。请求冻结实际服务商 Profile 与协议；OpenAI Worker 不领取 DeepSeek 讨论，资源不足时明确提示，不静默回退。已发出的讨论使用提交时保存的模型范围。

外部 Python Worker 在自己的执行设备配置 `AIW_AGENT_RUNTIME=openai-agents`、`AIW_API_PROVIDER=deepseek`、`AIW_API_PROTOCOL=responses`（或 `chat-completions`）、`DEEPSEEK_API_KEY`、`AIW_OPENAI_MODEL` 和匹配的 `AIW_OPENAI_REASONING_EFFORT`。仍使用原有 Worker 身份与连接设置。需要配置明确的 `provider=deepseek, runtime=openai-agents` AI Profile，并接入匹配的外部讨论 Worker。

接口说明见 [DeepSeek Responses](https://api-docs.deepseek.com/guides/responses_api/)和 [Chat Completions](https://api-docs.deepseek.com/api/create-chat-completion/)。
