# Python 模型接口兼容性示例

这个示例用 OpenAI Agents SDK 检查一个服务能否处理 Responses API 请求，以及能否完成函数调用和结果回传。两个脚本都在一次检查结束后退出，无需启动 AIW 控制平面或准备任务工作区。

## 一、开发指南

| 文件 | 用途 |
| --- | --- |
| [基础检查](agent_worker.py) | 发送一条请求，验证模型是否返回固定标记。 |
| [工具调用验收](test_tool_call.py) | 记录本地函数的调用次数和参数，并验证模型最终回复。 |
| [依赖清单](requirements.txt) | 声明 `openai-agents` 依赖，目前未锁定版本。 |

先读 `agent_worker.py` 的 `main()`，了解客户端配置、模型选择和基础验收条件。再读 `test_tool_call.py`，对照工具定义、实际调用记录和最终文本检查。两个脚本都会连接指定的模型服务。

## 二、设计

1. 从环境变量读取接口密钥、基址和模型名。脚本关闭 SDK 追踪和客户端自动重试，处理结束后关闭客户端连接。
2. `OpenAIProvider(use_responses=True)` 使用 Responses API。目标服务必须支持 `POST /responses`，并返回 SDK 可读取的已完成响应。
3. 基础检查只允许运行一轮。去掉首尾空白后，输出必须等于 `AGENTS_SDK_OK`。
4. 工具验收允许最多三轮。模型必须调用一次本地 `add_numbers`，参数为 `a=19` 和 `b=23`，再根据函数结果回复 `TOOL_CALL_OK:42`。脚本同时检查实际调用记录和最终文本。

脚本输出模型名、最终回复和检查状态。捕获到 SDK 异常时只输出异常类型，避免把请求详情写入诊断输出。

## 三、使用

从仓库根目录执行下列命令。把地址、密钥和模型换成待验证服务的实际配置。示例地址 `http://127.0.0.1:43127/v1` 需要已有服务监听。

### Windows PowerShell

```powershell
cd demo-workers/demo-python-with-openai-agents
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
$env:OPENAI_BASE_URL = 'http://127.0.0.1:43127/v1'
$env:OPENAI_API_KEY = '<接口密钥>'
$env:AIW_OPENAI_MODEL = 'gpt-6-luna'
.\.venv\Scripts\python.exe agent_worker.py
```

### Linux、macOS 或 WSL

```sh
cd demo-workers/demo-python-with-openai-agents
python3 -m venv .venv
./.venv/bin/python -m pip install -r requirements.txt
export OPENAI_BASE_URL='http://127.0.0.1:43127/v1'
export OPENAI_API_KEY='<接口密钥>'
export AIW_OPENAI_MODEL='gpt-6-luna'
./.venv/bin/python agent_worker.py
```

`OPENAI_BASE_URL` 填写接口基址，SDK 会在基址后请求 `/responses`。未设置时使用客户端默认地址。`AIW_OPENAI_MODEL` 未设置时使用 `gpt-6-luna`。

基础检查输出 `status=ok` 后，保留当前终端的配置，把最后一条命令中的 `agent_worker.py` 换成 `test_tool_call.py`。工具验收成功时会同时输出 `tool_calls=1`、`output=TOOL_CALL_OK:42` 和 `status=ok`。

## 四、维护

| 现象 | 排查方向 |
| --- | --- |
| 提示缺少 `OPENAI_API_KEY`，退出码为 `2` | 确认密钥已设置在启动脚本的同一终端。 |
| 输出 `status=error` | 根据 `error_type` 检查连接地址、认证、模型和响应格式，确认服务实现了 `/responses`。 |
| 基础请求已完成，脚本仍以 `1` 退出 | 查看 `output` 是否与 `AGENTS_SDK_OK` 一致。 |
| 基础检查通过，工具验收显示 `status=failed` | 检查 `tool_calls` 和 `output`，再核对服务能否按预期传递函数参数和结果。 |

升级 SDK、切换模型或更换接口服务后，先运行基础检查，再运行工具调用验收。记录实际安装的 SDK 版本、所用模型和两次检查结果，便于定位差异。流式响应、多个工具、取消和 AIW 注册需要各自验证。
