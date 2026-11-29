# FD-154 隔离联调

运行 `python -B .ai/fd/FD-154/isolated-wish-smoke.py`。测试使用隔离 SQLite、回环 Plane、两个真实本地秘书身份与固定输出的经理 Python 辅助程序。首次运行未配置经理 Profile，评估返回 409。加入隔离 Profile 后重新运行通过。

覆盖原始回执、另一秘书无法访问同一提案、经理澄清、相同问题的重复答复返回原结果，以及收到澄清后经理给出任务建议。Flyway 在隔离数据库应用了当前工作区迁移。未调用外部模型，未运行浏览器和员工执行。脚本为本地隔离验证工具，日志与数据库位于 `target/fd154-wish-kbztrbw0`，临时 Plane 已关闭。
