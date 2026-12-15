# Android 行为学习可靠性补强

用户已确认范围：仅完善 Android 单机版，保留现有学习公式和默认门槛。

- [x] 核查旧缓存；先以 v13 文件数据库迁移复现，再仅清除不可信的 PREP/COMMUTE 派生结果，保留 WAKE 和原始记录。
- [x] 用真实 Room/SQLite 验证迁移、首次来源与快照映射、Wiring 提交顺序、失败隔离、事件去重与事务回滚。
- [x] 验证三类先验在 0/4/5 条、版本不符、不同闹钟下的实际参数及 modelVersion。
- [x] 运行 Android 单测和 assembleDebug，独立复核改动，同步 README、路演状态表、TODO。

约束：使用现成目标分支 worktree；不改原工作区、不提交、不推送、不安装或操作用户手机。

验证记录：全量 testDebugUnitTest 365/365 通过，assembleDebug 通过。事务边界测试经临时恢复错误事务范围确认会失败，再恢复生产代码后全量通过。新增集成测试运行于 Robolectric 的真实 Room/SQLite，不安装、不操作用户手机。独立复核完成：本次 Android 完善未发现需要修复的问题；复核为只读，测试和构建由主会话执行。
