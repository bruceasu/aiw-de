# Jenkins 测试环境发布 API 调研

2026-11-30。依据 Jenkins 官方文档和核心源码，并静态查看 Plane 当前工具实现。实际 Jenkins 版本、Job 配置、反向代理及测试环境尚未联调。

## Jenkins 接口

| 步骤 | 接口与结果 |
| --- | --- |
| 触发指定 Job | 无参数用 `POST <jobUrl>/build`，参数化 Job 用 `POST <jobUrl>/buildWithParameters`，以表单传入 Job 已定义的参数。`jobUrl` 指实际构建 Job。Multibranch 容器的 `build` 会触发扫描，构建须指向实际分支 Job。 [Remote Access API](https://www.jenkins.io/doc/book/using/remote-access-api/) |
| 获取排队回执 | 当前核心源码中，参数化触发创建新队列项会返回 `201` 和队列项 `Location`，复用已有项会返回 `303` 和已有项 `Location`。无参数触发的当前代码也会用 `201` 返回队列位置。客户端应保存原始 HTTP 状态及经同源校验的队列位置。 [参数化触发源码](https://github.com/jenkinsci/jenkins/blob/master/core/src/main/java/hudson/model/ParametersDefinitionProperty.java#L186-L210) · [无参数触发源码](https://github.com/jenkinsci/jenkins/blob/master/core/src/main/java/jenkins/model/ParameterizedJobMixIn.java) |
| 追踪排队和构建 | 读取队列项的 `api/json`。队列项离开队列后可通过 `executable` 取得构建，或通过 `cancelled` 得知已取消。随后查询该次 Build 的 `api/json`，待 `building=false` 后取得 `result`。队列项查不到时，可尝试在该 Job 的近期构建中用 `queueId` 对账。 [Remote Access API](https://www.jenkins.io/doc/book/using/remote-access-api/) · [队列项 API](https://javadoc.jenkins.io/hudson/model/Queue.LeftItem.html) · [Build API](https://javadoc.jenkins.io/hudson/model/Run.html#getQueueId()) · [Job API](https://javadoc.jenkins.io/hudson/model/Job.html#getNewBuilds()) |

脚本客户端使用用户名与 API Token 进行 HTTP Basic 认证。API Token 请求免 crumb。专用账号可按授权策略授予全局 `Overall/Read`、指定 Job 的 `Job/Read` 和 `Job/Build`，以及访问所在文件夹所需的读取权限。 [认证](https://www.jenkins.io/doc/book/system-administration/authenticating-scripted-clients/) · [CSRF](https://www.jenkins.io/doc/book/security/csrf-protection/) · [权限](https://www.jenkins.io/doc/book/security/access-control/permissions/)

## 对 Plane 的设计建议

- 当前共享 HTTPS 工具只执行 `GET`。新增一个 Plane 管理的专用发布动作，由管理员固定 Jenkins 地址、测试环境 Job 和允许的参数，由操作员确认后触发。凭据留在 Plane 侧。提交引用或制品版本须能被 Jenkins 实际取得。 [当前工具实现](../../src/main/java/me/asu/aidev/execution/tools/SharedToolAccess.java)
- 保存发布请求、目标 Job、提交或制品版本、队列 ID 与 Build 编号。提交后连接超时且拿不到回执时标为待核对。找回队列或构建证据后再推进；重试前先确认原请求是否入队。读端点可按退避策略轮询。
- 将 Jenkins 构建结果与测试环境发布结果分别记录。发布验收应有该环境实际版本与健康检查证据。部署步骤及其成功条件由目标 Pipeline 与测试环境契约定义。 [Jenkins Pipeline 部署](https://www.jenkins.io/doc/pipeline/tour/deployment/)

## 待验证

可以先以本地模拟响应验证 `201`、`303`、排队到构建、已取消、构建失败，以及 POST 结果未知后的对账。真实联调需确认 Jenkins 版本、Job 路径与参数、服务账号权限、代理回执和测试环境版本与健康检查接口。本次仅完成文档与源码核对。
