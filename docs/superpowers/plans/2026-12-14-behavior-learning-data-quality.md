# 行为学习数据质量优化实施计划

> **执行提示：** 按任务逐项实现，每项以复选框跟踪。遵循项目现有 Android/Room 写法，先补失败测试，再实现并验证。

**目标：** 行为学习样本使用对应计划创建时保存的设置；记录出门/到达事件来源；准确标明个性化参数是否生效；设备事件提交后再执行校准重算。

**实现思路：** 保留现有确定性分位数估计器和默认参数。为本地计划、历史、事件增加可空字段并通过 Room 非破坏迁移升级；在事件上报链路传递来源；在 `Wiring` 边界把事件持久化与校准重算拆开；仅当每项估计器达到样本门槛后才注入并标注个性化先验。

**技术栈：** Android Java、Room v14、JUnit4/AssertJ、现有 Gradle 单元测试。

**设计说明：** `docs/superpowers/specs/2026-12-14-behavior-learning-data-quality-design.md`

## 全局约束

- 保留 `SHRINK_V1`、`PREP_SHRINK_V1`、`COMMUTE_SHRINK_V1`，以及 minSamples=5、maxSamples=30 和现有收缩参数。
- 不改变闹钟排程和响铃行为；学习失败不能影响闹钟事件主链路。
- Room 使用非破坏性迁移，保留已有闹钟和历史记录。
- 迁移前事件来源统一标记为 `UNKNOWN`；不得推测历史事件来自手动操作还是 WiFi。
- 本次不按事件来源对样本加权。

## 审查重点

- 创建计划后修改闹钟规则：样本仍使用计划保存的准备/通勤设置作为分母（任务 1 测试）。
- 旧计划/历史记录没有设置快照：记录保留，但不参与 PREP/COMMUTE 比率计算（任务 1 测试）。
- 重复事件以不同来源再次上报：首次记录的时间戳和来源必须保持一致（任务 2 测试）。
- 校准样本少于 5 条：引擎保留当前先验，modelVersion 不追加已校准标记（任务 3 测试）。
- 事件提交后的校准查询或写入失败：事件事务仍已提交，重复 eventId 不再次触发校准（任务 4 测试）。

---

### Task 1：在计划和历史记录中保存设置快照

**文件：**
- 修改：`android/app/src/main/java/com/wjh/wakewise/data/local/DecisionHistoryEntity.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/data/local/WakeHistoryEntity.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/data/local/CoreMappers.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/data/LocalAlarmStore.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/data/local/DecisionHistoryDao.java`（或实际负责决策历史持久化的 DAO）
- 修改：`android/app/src/main/java/com/wjh/wakewise/data/local/WakeHistoryDao.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/domain/OfflineDecisionOrchestrator.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/domain/RoomStore.java`
- 测试：对应 Room 迁移/映射测试及 `OfflineDecisionOrchestrator` 单元测试

**接口约定：**
- 计划保存可空的 `prepConfiguredMin` 和 `commuteConfiguredMin` 快照。
- 首次创建历史记录时，从计划复制相同的设置快照到 `WakeHistoryEntity`。
- Store 样本查询只返回对应快照非空且大于零的记录；重算时以每条历史记录自己的快照作为分母。

- [ ] **步骤 1：补失败测试。** 验证计划/历史保留准备和通勤设置快照；之后修改当前规则不改变旧样本分母；旧记录中快照为空的样本不计入 PREP/COMMUTE。
- [ ] **步骤 2：运行相关测试，确认快照断言在实现前失败。**
- [ ] **步骤 3：新增可空快照列和 v13→v14 非破坏迁移；创建新计划时写入规则设置，首次创建历史时复制快照。**
- [ ] **步骤 4：更新 Room 样本查询、映射和校准逻辑，以每条历史的快照作为分母；保留旧的空快照行，但排除在比率样本外。**
- [ ] **步骤 5：运行相关测试，确认迁移、快照稳定性和旧样本排除均通过。**

### Task 2：记录设备事件来源

**文件：**
- 修改：`android/app/src/main/java/com/wjh/wakewise/data/local/DeviceEventEntity.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/data/local/WakeHistoryEntity.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/data/LocalAlarmStore.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/alarm/LocalEventReporter.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/alarm/LeftHomeReceiver.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/alarm/DepartureTrackerService.java`
- 修改：`OfflineDecisionOrchestrator.java` / `RoomStore.java` 中的事件持久化与历史映射
- 测试：上报器来源映射和事件状态迁移测试

**接口约定：**
- 来源值：`MANUAL`、`WIFI_AUTO`、`UNKNOWN`。
- 新增可传来源的事件上报重载；现有调用默认使用 `UNKNOWN`。
- 手动出门打卡上报 `MANUAL`；WiFi 自动出门和到达上报 `WIFI_AUTO`。
- 事件表记录来源；历史记录中的来源与出门/到达时间戳一同遵循首次写入优先。

- [ ] **步骤 1：补失败测试。** 验证旧事件迁移为 `UNKNOWN`、未传来源时的默认行为、手动/WiFi 来源路由，以及首次时间戳和来源成对保留。
- [ ] **步骤 2：运行相关测试，确认当前代码因缺少来源处理而失败。**
- [ ] **步骤 3：新增来源列与迁移；将旧事件回填为 `UNKNOWN`；事件和历史记录都持久化规范化后的来源。**
- [ ] **步骤 4：让手动和 WiFi 事件发起方明确传入各自来源。**
- [ ] **步骤 5：运行相关测试，确认来源路由、迁移和幂等性通过。**

### Task 3：仅在个性化先验生效时标记校准

**文件：**
- 修改：`android/app/src/main/java/com/wjh/wakewise/domain/OfflineDecisionOrchestrator.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/core/decision/DecisionEngine.java`
- 测试：编排器先验注入与 modelVersion 测试

**接口约定：**
- 每个分量沿用当前最小样本数门槛及算法版本校验。
- `BehavioralPriors` 中的样本数只表示当前实际生效的个性化校准；未达门槛时先验保持不变，供 modelVersion 标记使用的样本数为 0。

- [ ] **步骤 1：补失败测试。** 对 WAKE、PREP、各闹钟的 COMMUTE 分别用 0、4、5 条有效样本验证参数值和 modelVersion 后缀。
- [ ] **步骤 2：运行相关测试，确认未达门槛时当前 modelVersion 会误标校准已生效。**
- [ ] **步骤 3：创建生效中的 `BehavioralPriors` 前应用样本数和算法版本门槛；保持估计公式和先验值不变。**
- [ ] **步骤 4：运行决策引擎和编排器相关测试，确认只有实际生效的分量带校准标记。**

### Task 4：事件事务提交后再做校准

**文件：**
- 修改：`android/app/src/main/java/com/wjh/wakewise/domain/Wiring.java`
- 修改：`android/app/src/main/java/com/wjh/wakewise/domain/OfflineDecisionOrchestrator.java`
- 测试：`android/app/src/test/java/com/wjh/wakewise/domain/OfflineDecisionOrchestratorTest.java`，以及现有 Wiring/Room 事务测试

**接口约定：**
- 把事务内的事件记录与事务后的校准调度分离。
- `recordDeviceEvent` 记录事件，并返回是否新提交了需要校准的事件；`Wiring` 仅在 `store.inTx` 成功返回后触发对应校准。
- 重复事件 ID 不触发校准；校准异常在事件提交之后隔离处理。

- [ ] **步骤 1：补失败测试。** 验证重复事件不触发校准、事件事务先提交再校准、校准失败不会回滚事件。
- [ ] **步骤 2：运行相关测试，确认它们能暴露当前在事务调用范围内执行校准的问题。**
- [ ] **步骤 3：将校准调度移到 `Wiring` 的事务返回之后；事件插入与历史状态迁移仍保持原子性。**
- [ ] **步骤 4：运行事务和事件相关测试，确认提交顺序及异常隔离符合预期。**

### Task 5：整体验证并同步文档

**文件：**
- 仅在当前行为或迁移状态需要更新时，修改 `README.md` 和 `TODO.md`。

- [ ] **步骤 1：运行变更涉及的数据、领域和行为相关 Android 单元测试。**
- [ ] **步骤 2：运行 `./gradlew assembleDebug`，确认 Room schema 生成与 Android 编译通过。**
- [ ] **步骤 3：检查 `git diff`，确认迁移安全、来源字段不泄露隐私、闹钟排程语义未变；如实更新状态文档。**
