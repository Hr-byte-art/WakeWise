# WiFi 判出门/到达 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把行为学习样本采集从手动打卡变成 WiFi 事件驱动——家 WiFi 断连 ≥45 秒自动报 `USER_LEFT_HOME`，API 31+ 连上公司 WiFi 记 `arrivedAt`，新增 `COMMUTE_DURATION` 校准维度。

**Architecture:** 纯逻辑先行（`WakeHistory` 状态迁移 + `CommuteDurationEstimator` 比率收缩 + 编排器接线），再上 Android 壳（`DepartureTrackerService` 前台服务 + NetworkCallback 监听 + SSID prefs + 设置页 UI），最后 Room v10 迁移与真机验证项。每层独立可测。

**Tech Stack:** 原生 Android Java 17（JUnit4 + AssertJ，无 Mockito/Spring 上下文）、Room、`ConnectivityManager.NetworkCallback`（API 31+ `setSsid`）。

**Spec:** `docs/superpowers/specs/2026-12-09-wifi-departure-detection-design.md`

## Global Constraints

- 「AI 可以失败，闹钟不能」：WiFi 判定任何失败（服务启动失败/监听异常/90min 超时/响铃时未连 WiFi/SSID 未配置）一律静默降级，退回手动打卡，绝不影响闹钟主链路、绝不弹错误提示。
- 幂等红线：出门/到达事件走 `WakeHistory.applyDeviceEvent` first-write-wins，自动与手动并存先到先得。
- 断连阈值 **45 秒**（spec 定值）；服务时长上限 **90 分钟**。
- 测试风格：纯 JUnit4 + AssertJ 行为断言，不引入 Mockito、不引 Android 框架类进 core/domain 层。
- 注释与 UI 文案用中文。
- Room 升 version 10 破坏性迁移（`fallbackToDestructiveMigration` 已就位，改 version 号即可）。
- API 26–30 不做到达检测（只做出门）；公司 SSID 匹配仅 API 31+（`setSsid`）。
- `setSsid` 在 ColorOS 的权限/拦截行为是**真机验证项**，不在单测覆盖范围；实现按 AOSP 文档语义写，验证留 TODO 真机项。

## Review Focus

实现者最可能踩、且各任务测试没直接盖住的输入类/失败模式（每条带钉住它的测试，挂在 owning task）：

1. **响铃时压根没连 WiFi**（夜间关 WiFi 人群）→ 服务应识别"未连家网"并当天跳过出门判定，不误报。钉在 Task 6 的 `evaluateDepartureState` 初始状态测试（初始 `NOT_CONNECTED` 不进入计时）。
2. **断连后 45 秒内又连回**（电梯/穿墙信号抖动）→ 计时应撤销、不出门。钉在 Task 6 状态机测试（`LOST→WITHIN_GRACE` 路径）。
3. **手动先点了打卡、WiFi 判定后到**→ 出门时刻保持手动值（first-write-wins）。钉在 Task 2 `WakeHistoryTest`（`USER_LEFT_HOME` 重放保首次，已有模式旁新增到达同构断言）。
4. **样本缺 `arrivedAt` 或 `leftHomeAt`**（只出门未到达 / 根本没出门）→ `COMMUTE_DURATION` 不算样本、不炸 NPE。钉在 Task 4 估计器空/半样本测试。
5. **commuteMinutes=0 的闹钟**（无通勤语义的 ARRIVE_BY）→ 比率分母为零整条剔除（同 PREP 的 configured≤0 剔除法）。钉在 Task 4 估计器 `configuredCommuteMin<=0` 剔除测试。

---

### Task 1: Room v10 + `WakeHistoryEntity.arrivedAt`

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/local/WakeHistoryEntity.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/local/WakeHistoryDao.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/local/CoreMappers.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/LocalAlarmStore.java:29`（version 9 → 10）
- Test: 既有测试全量回归（本任务不加新测试——纯字段透传，CoreMappers 逻辑由 Task 2 的 WakeHistory 测试与既有 domain 测试盖住）

**Interfaces:**
- Produces: `WakeHistoryEntity.arrivedAt`（`public Long arrivedAt;`，epochMillis，null=未到达）；`WakeHistoryDao.recentCommuteSamples(int limit)`（`leftHomeAt`+`arrivedAt` 齐备的最近 N 条）；`CoreMappers` 双向映射含 `arrivedAt`。

- [ ] **Step 1: `WakeHistoryEntity` 加字段（放在 `leftHomeAt` 之后）**

```java
    /** 到达目的地时刻（USER_ARRIVED，WiFi 判到达；null=未到达/未启用）。 */
    public Long arrivedAt;
```

- [ ] **Step 2: `WakeHistoryDao` 加样本查询（镜像 `recentPrepSamples` 写法）**

```java
    /** 行为学习样本（通勤时长）：最近 N 条 leftHome/arrived 齐备的记录。 */
    @Query("SELECT * FROM wake_history WHERE leftHomeAt IS NOT NULL AND arrivedAt IS NOT NULL " +
            "ORDER BY scheduledAt DESC LIMIT :limit")
    List<WakeHistoryEntity> recentCommuteSamples(int limit);
```

- [ ] **Step 3: `CoreMappers` 双向映射补 `arrivedAt` 透传（toEntity/fromEntity 各一行）**

- [ ] **Step 4: `LocalAlarmStore` version 9 → 10**

- [ ] **Step 5: 编译 + 全量测试回归**

Run: `cd /Users/jefferywang/Public/github/WakeWise/android && ./gradlew test assembleDebug`
Expected: BUILD SUCCESSFUL，测试数与基线一致（core 的 WakeHistory 字段在 Task 2 才加，此时 mapper 编译需同步——见 Step 3 注：若 `WakeHistory` 纯模型无 `arrivedAt` getter 导致编译不过，本任务先加纯模型字段与 getter/setter（空实现不动状态机），Task 2 再做事件迁移）

- [ ] **Step 6: Commit**

```bash
git add -A android/app/src/main/java/com/wjh/wakewise/data/
git commit -m "feat(room): wake_history 加 arrivedAt 列（v10 破坏性迁移）"
```

---

### Task 2: `WakeHistory` 纯模型加 `USER_ARRIVED` 事件 + Room Mapper 收口

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/core/history/WakeHistory.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/core/history/WakeHistoryTest.java`

**Interfaces:**
- Consumes: Task 1 的 entity/mapper `arrivedAt` 字段。
- Produces: `WakeHistory.getArrivedAt()/setArrivedAt(Instant)`；`applyDeviceEvent("USER_ARRIVED", ...)` 状态迁移（first-write-wins）。

- [ ] **Step 1: 写失败测试（追加到 WakeHistoryTest，风格对齐既有用例）**

测试名与断言（4 例，照 `USER_LEFT_HOME` 既有模式写）：
- `arrived_keeps_first_write_on_replay`：同一 plan 两次 `USER_ARRIVED`（不同时刻）→ `getArrivedAt()` 只记第一次
- `arrived_before_left_home_still_recorded`：先到 `USER_ARRIVED` 再到 `USER_LEFT_HOME`（乱序）→ 两个字段都各自保首次（WiFi 连上先于断连判定的极端乱序不丢数据）
- `unknown_event_type_leaves_arrived_null`：未知 type → `arrivedAt` 保持 null
- `arrived_after_dismissed_normal_order`：FIRED→DISMISSED→LEFT_HOME→ARRIVED 正常序 → 四字段齐备

- [ ] **Step 2: 运行确认失败**

Run: `./gradlew test --tests "com.wjh.wakewise.core.history.WakeHistoryTest"`
Expected: FAIL（`getArrivedAt` 不存在）

- [ ] **Step 3: 实现**

`WakeHistory` 加字段 `private Instant arrivedAt;` + javadoc（`USER_ARRIVED 事件写入，first-write-wins`）+ getter/setter（放 `leftHomeAt` 一组旁边）；`applyDeviceEvent` switch 加：

```java
            case "USER_ARRIVED" -> {
                // 字段级幂等：重放/重复上报只记第一次到达时刻（同 USER_LEFT_HOME 语义）
                if (arrivedAt == null) {
                    arrivedAt = occurredAt;
                }
            }
```

- [ ] **Step 4: 跑测试确认绿**

Run: `./gradlew test --tests "com.wjh.wakewise.core.history.WakeHistoryTest"`
Expected: PASS（含既有用例）

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/wjh/wakewise/core/history/WakeHistory.java android/app/src/test/java/com/wjh/wakewise/core/history/WakeHistoryTest.java
git commit -m "feat(history): USER_ARRIVED 事件状态迁移（first-write-wins）"
```

---

### Task 3: `OfflineDecisionOrchestrator` 接线 `USER_ARRIVED`

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/domain/OfflineDecisionOrchestrator.java`
- Modify: `android/app/src/test/java/com/wjh/wakewise/domain/OfflineDecisionOrchestratorTest.java`（`MemoryStore` 加 `recentCommuteSamples` 实现，照 `recentPrepSamples` 的 map 过滤写法）

**Interfaces:**
- Consumes: Task 2 的 `applyDeviceEvent("USER_ARRIVED", ...)`。
- Produces: `recordDeviceEvent` 接受 `"USER_ARRIVED"`（事件已知化：迁移状态 + 落流水）；`Store.recentCommuteSamples(int limit)` 端口方法；`recalibrate` 的 `USER_ARRIVED` 分支（调 Task 4 的 `recalibrateCommuteDuration`，Task 4 前先留 no-op 分支——**顺序说明**：本任务与 Task 4 可互换，先接事件后做校准更稳，分支体写空并在 Task 4 填）。

- [ ] **Step 1: 写失败测试**

追加用例到 `OfflineDecisionOrchestratorTest`（用既有 MemoryStore/fixtures 风格）：
- `userArrived_updatesWakeHistoryArrivedAt`：建计划 → 报 `USER_ARRIVED` → `findWakeHistoryByPlanId(planId).getArrivedAt()` 非空、`device_events` 流水有该行
- `userArrived_idempotent_on_replay`：同 eventId 重复报 → 跳过（既有 `eventExists` 路径）
- `userArrived_after_leftHome_records_both`：LEFT_HOME 后 ARRIVED → 两字段都有值
- `unknownEventType_still_logged`：报 `"WIFI_GHOST"` → 流水落库、状态不动（既有 default 分支行为回归）

- [ ] **Step 2: 运行确认失败**

Run: `./gradlew test --tests "com.wjh.wakewise.domain.OfflineDecisionOrchestratorTest"`
Expected: FAIL

- [ ] **Step 3: 实现（四处小改）**

1. `recordDeviceEvent` 的 switch：`"ALARM_FIRED", "ALARM_SNOOZED", "ALARM_ACKED", "USER_LEFT_HOME"` 后追加 `"USER_ARRIVED"`（同一 `applyDeviceEvent` 分支，无独立 case 体）
2. `recalibrate(String)` 加 `case "USER_ARRIVED" -> recalibrateCommuteDuration();`（Task 4 实现前先抛 UnsupportedOperationException 会让未知路径炸——不行，红线要求静默：**写空方法体 + TODO 注释**，Task 4 填）
3. `Store` 端口加 `List<com.wjh.wakewise.core.history.WakeHistory> recentCommuteSamples(int limit);`
4. `RoomStore`（`domain/RoomStore.java`）实现：调 Task 1 的 `WakeHistoryDao.recentCommuteSamples`

- [ ] **Step 4: 跑测试确认绿**

Run: `./gradlew test --tests "com.wjh.wakewise.domain.OfflineDecisionOrchestratorTest"`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/wjh/wakewise/domain/ android/app/src/test/java/com/wjh/wakewise/domain/OfflineDecisionOrchestratorTest.java
git commit -m "feat(domain): 编排器接线 USER_ARRIVED 事件与 commute 样本端口"
```

---

### Task 4: `CommuteDurationEstimator`（抄 PREP 作业）+ `+COMMUTE(n=N)` 先验注入

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/core/behavior/CommuteDurationEstimator.java`
- Create: `android/app/src/test/java/com/wjh/wakewise/core/behavior/CommuteDurationEstimatorTest.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/domain/OfflineDecisionOrchestrator.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/core/decision/DecisionEngine.java`（`BehavioralPriors` 扩字段 + modelVersion 拼接）

**Interfaces:**
- Consumes: Task 3 的 `Store.recentCommuteSamples` 与 `recalibrateCommuteDuration` 调用点。
- Produces: `CommuteDurationEstimator.estimate(List<Sample>, minSamples, maxSamples, shrinkageK, capMinutes)` → `Estimate(ratioP50, variance, sampleCount)`；`ALGORITHM_VERSION = "COMMUTE_SHRINK_V1"`；`Sample(Instant scheduledAt, double actualMinutes, int configuredCommuteMin)`；`DecisionEngine.BehavioralPriors` 增 `commuteRatioP50, commuteRatioP90, commuteSampleCount` 三字段（默认 `1.0, 1.0, 0`——**注意**：通勤的 P90 尾部由引擎既有 `TRAVEL_P90_FACTOR` 承担，比率先验只校 P50，尾部 1.0 表示"未校准"）。

- [ ] **Step 1: 写失败测试（估计器纯函数，7 例）**

- `empty_samples_returns_prior`：空列表 → `ratioP50=1.0, sampleCount=0`
- `insufficient_samples_returns_prior_with_count`：4 个样本（<minSamples=5）→ 先验值 + `sampleCount=4`
- `configured_zero_or_negative_dropped`：2 条 `configuredCommuteMin<=0` + 5 条正常 → n=5，零值条剔除
- `five_samples_shrunk_estimate`：5 样本全为"实际 60min ÷ 设定 40min = 1.5"→ ratioP50 ≈ `(5×1.5 + 5×1.0)/10 = 1.25`（公式逐位断言）
- `actual_minutes_clamped_to_cap`：实际 999min 截断到 capMinutes（180）后进比率
- `max_samples_window`：31 条样本 → 只取最近 30 条
- `ratio_clamped_to_bounds`：极端比率夹到 [0.5, 2.0]

- [ ] **Step 2: 运行确认失败**

Run: `./gradlew test --tests "com.wjh.wakewise.core.behavior.CommuteDurationEstimatorTest"`
Expected: FAIL（类不存在）

- [ ] **Step 3: 实现 `CommuteDurationEstimator`**

逐字节镜像 `PrepDurationEstimator`（同包、同结构）：
- `PRIOR_RATIO_P50 = 1.0`、`PRIOR_RATIO_P90` **= 1.0**（与 PREP 的 1.25 不同：通勤比率先验只锚 P50，尾部归引擎 `TRAVEL_P90_FACTOR` 管；`PRIOR_RATIO_VARIANCE = 0`，无先验尾部 → 方差全由样本经验分位推）
- `RATIO_MIN/MAX = 0.5/2.0`、`RATIO_SIGMA_FLOOR`：PREP 用 0.03，COMMUTE 通勤波动更大 → **0.05**
- 逻辑同构：filter configured>0 → sort by scheduledAt desc → limit maxSamples → clamp actual 到 [0, cap] → ratio = actual/configured → 分位数 R-7 → shrinkage 混合 → sigma floor → 比率夹取
- javadoc 写明与 PREP 的差异点（先验尾部 1.0 的原因）

- [ ] **Step 4: 跑估计器测试绿**

Run: `./gradlew test --tests "com.wjh.wakewise.core.behavior.CommuteDurationEstimatorTest"`
Expected: PASS

- [ ] **Step 5: 编排器接线（填 Task 3 留的空方法）**

`recalibrateCommuteDuration()`（照 `recalibratePrepDuration` 逐段镜像）：查 `recentCommuteSamples` → 组样本（`actualMinutes = Duration.between(leftHomeAt, arrivedAt)`，configured 取该 alarm 的 `rule.getCommuteMinutes()`，按 alarmId 缓存 rule 查询同 PREP）→ `estimate(...)` → `upsertBehaviorLearning(..., "COMMUTE_DURATION", ...)`；`BehaviorConfig` 加 `commuteMinSamples/commuteShrinkageK/commuteMaxSamples/commuteCapMinutes`（defaults 同 PREP：5/5/30/180）。
`priorsFor()` 末段镜像 PREP 门槛：`COMMUTE_DURATION` 行存在且版本匹配且 `sampleCount >= commuteMinSamples` → 注入 `BehavioralPriors` 的 commute 三字段。

- [ ] **Step 6: 写 DecisionEngine 消费测试**

DecisionEngineTest 追加 2 例：
- `commute_prior_applies_ratio_to_travel_p50`：`commuteRatioP50=1.25, commuteSampleCount=5` → `travelP50` 一段的输出与"commuteMinutes × 1.25"一致（通过 baselineWakeAt 差值断言，或直接断言 plan 因素/分钟数）
- `modelVersion_appends_commute_when_calibrated`：同上 priors → `modelVersion` 含 `+COMMUTE(n=5)`；`commuteSampleCount=0` → 不含

- [ ] **Step 7: 实现 DecisionEngine 侧（三处）**

1. `BehavioralPriors` record 加三字段 + 既有兼容构造器链（旧构造器默认 `1.0, 1.0, 0`；DEFAULTS 同步）
2. `evaluate`：`travelP50` 计算处乘 `priors.commuteRatioP50()`——**只在 `commuteSampleCount > 0` 时乘**（未校准=1.0 恒等，等价不加分支，但显式乘法让语义可见；与 PREP 的写法对齐）
3. modelVersion 拼接：`+PREP` 之后加 `if (priors.commuteSampleCount() > 0) modelVersion += "+COMMUTE(n=" + priors.commuteSampleCount() + ")";`

- [ ] **Step 8: 全量回归**

Run: `./gradlew test assembleDebug`
Expected: BUILD SUCCESSFUL，全绿

- [ ] **Step 9: Commit**

```bash
git add -A android/app/src/
git commit -m "feat(behavior): COMMUTE_DURATION 比率校准（COMMUTE_SHRINK_V1）与引擎先验注入"
```

---

### Task 5: SSID 配置存取（SharedPreferences）

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/domain/WifiPrefs.java`
- Test: 无独立单测（薄透传层，与 Wiring profile prefs 同模式；由 Task 6 状态机测试盖住取值语义）

**Interfaces:**
- Produces: `WifiPrefs.getHomeSsid(Context)` / `setHomeSsid(Context, String)` / `getWorkSsid(Context)` / `setWorkSsid(Context, String)`（static，SharedPreferences 文件 `wakewise_wifi`，key `homeSsid`/`workSsid`，trim 后空串归 null）

- [ ] **Step 1: 实现（一个类，模式照 `Wiring.loadProfile` 的 prefs 读写，加 javadoc：手填优先、家 SSID 有响铃时自动学习兜底）**

- [ ] **Step 2: 编译通过即收**

Run: `./gradlew assembleDebug`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add android/app/src/main/java/com/wjh/wakewise/domain/WifiPrefs.java
git commit -m "feat(domain): 家/公司 SSID 本地配置（SharedPreferences）"
```

---

### Task 6: 出门状态机 `DepartureState`（纯函数）+ 45 秒判定

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/alarm/DepartureStateMachine.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/alarm/DepartureStateMachineTest.java`

**Interfaces:**
- Consumes: 无（纯函数，自包含）。
- Produces: `DepartureStateMachine.evaluate(state, lastLostAt, event, nowMillis)` → `Result(nextState, shouldReportLeftHome, shouldStopService)`（`lastLostAt` 由调用方随状态保存，`LOST` 起表时刻）；状态枚举 `NOT_CONNECTED, CONNECTED_HOME, LOST, LEFT`（到达侧在服务层独立处理，状态机只管出门段）；事件枚举 `WIFI_CONNECTED_HOME, WIFI_LOST, WIFI_RECONNECTED, TIMEOUT_90MIN, MANUAL_LEFT`。

- [ ] **Step 1: 写失败测试（状态机纯函数，9 例）**

- `initial_not_connected_when_never_on_wifi`：`NOT_CONNECTED` 收任何事件不出门（Review Focus #1）
- `connected_home_lost_starts_grace`：`CONNECTED_HOME` + `WIFI_LOST(t)` → `LOST`，不报出门
- `lost_45s_elapsed_reports_departure`：`LOST` 状态 45_000ms 后任意事件评估 → 报出门、转 `LEFT`
- `lost_reconnect_within_45s_cancels`：`LOST` 30s 时 `WIFI_RECONNECTED` → 回 `CONNECTED_HOME`、不出门（Review Focus #2）
- `left_is_terminal`：`LEFT` 后任何事件 → `shouldStopService` 视到达侧是否启用，状态不再变
- `manual_left_before_wifi`：`MANUAL_LEFT` 任意状态 → 状态转 `LEFT`、**不**再报（手动已报过，幂等让先验保手动）
- `timeout_90min_stops_service`：任意状态 90min 后 → `shouldStopService=true`，不报出门
- `clock_not_monotonic_safe`：now 倒退（-5s）→ 状态不变不报不炸
- `grace_boundary_exactly_45s`：恰 45_000ms → 报出门（边界含）

- [ ] **Step 2: 运行确认失败**

Run: `./gradlew test --tests "com.wjh.wakewise.alarm.DepartureStateMachineTest"`
Expected: FAIL（类不存在）

- [ ] **Step 3: 实现（纯函数，无 Android 依赖）**

`evaluate(state, lastLostAt, event, nowMillis)` 内部判定：`WIFI_LOST` 事件把状态转 `LOST` 并记 `lastLostAt=now`；处于 `LOST` 且收到任意事件时若 `now - lastLostAt >= 45_000` → 出门。`Result` record 三字段。
javadoc 写明：45 秒是设计定值（用户拍板）；事件驱动语义（无轮询）；红线上抛说明。

- [ ] **Step 4: 跑测试绿**

Run: `./gradlew test --tests "com.wjh.wakewise.alarm.DepartureStateMachineTest"`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/wjh/wakewise/alarm/DepartureStateMachine.java android/app/src/test/java/com/wjh/wakewise/alarm/DepartureStateMachineTest.java
git commit -m "feat(alarm): 出门判定状态机（WiFi 断连 45s，事件驱动纯函数）"
```

---

### Task 7: `DepartureTrackerService` 前台服务 + NetworkCallback

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/alarm/DepartureTrackerService.java`
- Modify: `android/app/src/main/AndroidManifest.xml`
- Modify: `android/app/src/main/java/com/wjh/wakewise/alarm/RingtoneService.java:80-99`（ACTION_STOP/ACK 两处 `showLeftHomeNotification` 后追加启动 tracker）
- Modify: `strings.xml`（新文案）
- Test: 无单测（Android Service 层，真机验证项；状态机逻辑已被 Task 6 盖住）

**Interfaces:**
- Consumes: Task 5 的 `WifiPrefs`、Task 6 的 `DepartureStateMachine`、Task 3 的 `LocalEventReporter.report(context, planId, "USER_ARRIVED")` 模式、`Wiring.get(context).recordDeviceEvent`。
- Produces: `DepartureTrackerService.start(Context, String planId)`（静态便捷入口）；服务自身接收 `EXTRA_PLAN_ID`，90 分钟后自动 stopSelf。

- [ ] **Step 1: Manifest 注册（FOREGROUND_SERVICE 权限已有；新增类型权限按 API 验证结论）**

`<service android:name=".alarm.DepartureTrackerService" android:exported="false" android:foregroundServiceType="specialUse">` + `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="departure-detection"/>` + `FOREGROUND_SERVICE_SPECIAL_USE` 权限（**真机验证项**：若 ColorOS 拒绝 specialUse，改 `connectedDevice` 或无 type 按真机结论调整；此为 TODO 真机条目，不阻塞单测）。

- [ ] **Step 2: 实现服务（结构照 `RingtoneService` 的 Service 骨架）**

- `start(Context, planId)`：`ContextCompat.startForegroundService` + intent extra；try-catch 整体包裹静默失败（红线）
- `onStartCommand`：读 planId → 启前台通知（渠道 `wakewise_channel_alarm` 或新 `departure` 渠道，文案「正在检测出门」，低优先级 ongoing）→ `registerWifiCallback()`；`START_NOT_STICKY`
- **NetworkCallback 注册**（出门侧，无 SSID 读取——`NetworkRequest` 只按 `TRANSPORT_WIFI` 注册 `onAvailable/onLost`；判定"断的是不是家网"用 Task 8 的"当前连接 SSID 是否等于家 SSID"）：
  - 家 SSID 未配置且启动时连着 WiFi → `WifiPrefs.setHomeSsid(当前)` 自动学习（一次性，spec 兜底默认）
  - 启动时未连 WiFi → 状态机 `NOT_CONNECTED`，等 `onAvailable` 再起判
  - `onLost`/`onAvailable` → 每事件喂 `DepartureStateMachine.evaluate`，出门即 `LocalEventReporter.report(this, planId, "USER_LEFT_HOME")`
- **到达侧（仅 API 31+ 且 workSsid 非空）**：第二个 `NetworkRequest.Builder().setSsid(workSsid)` 的 callback，`onAvailable` → `LocalEventReporter.report(this, planId, "USER_ARRIVED")` → stopSelf
- 90 分钟 `Handler.postDelayed` 兜底 stopSelf；`onDestroy` 反注册 callback、撤通知
- 判出门后手动打卡通知（`RingtoneService` 那条）**不撤**——先到先得幂等，留着无害

- [ ] **Step 3: RingtoneService 两处挂接（ACTION_STOP 与 ACTION_ACK 的 `showLeftHomeNotification(planId)` 之后各加一行）**

```java
            DepartureTrackerService.start(this, planId);
```

（同样 try-catch 吞异常——挂接失败绝不能影响关闹钟主流程；`planId` 为 null 时 start 内部直接 return）

- [ ] **Step 4: strings.xml 补文案（notification title/text，中文）**

- [ ] **Step 5: 编译 + 全量回归**

Run: `./gradlew test assembleDebug`
Expected: BUILD SUCCESSFUL

- [ ] **Step 6: Commit**

```bash
git add -A android/app/src/main/
git commit -m "feat(alarm): DepartureTrackerService 前台服务（WiFi 断连判出门/连网判到达）"
```

---

### Task 8: 读当前 SSID 的 SSID probe（API 分层）

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/alarm/CurrentSsidProbe.java`
- Test: 无单测（纯 Android API 包装；行为由真机验证项盖住）

**Interfaces:**
- Consumes: 无。
- Produces: `CurrentSsidProbe.currentSsid(Context)` → `String`（null=不可得）：API ≥31 走 `ConnectivityManager.getActiveNetwork` + `NetworkCapabilities.getTransportInfo() instanceof WifiInfo`（`ssid()` 去引号去前缀）；API <31 走 `WifiManager.getConnectionInfo().getSSID()`；全 try-catch 返回 null。

- [ ] **Step 1: 实现（薄包装，javadoc 注明 API 31+ getTransportInfo 无需定位权限读法待真机核实，未核实前家 SSID 匹配可能失败→自动学习兜底退化为手填才生效）**

- [ ] **Step 2: 编译**

Run: `./gradlew assembleDebug`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add android/app/src/main/java/com/wjh/wakewise/alarm/CurrentSsidProbe.java
git commit -m "feat(alarm): 当前 SSID 探针（API 分层，失败归 null）"
```

---

### Task 9: 设置页 SSID 两字段 UI

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/ui/MeFragment.java`（「我的」页，家 SSID 手填 + 公司 SSID 手填，模式照 `mainColor` 行）
- Modify: `android/app/src/main/res/layout/fragment_me.xml`
- Modify: `strings.xml`
- Test: 无单测（UI 层，真机验证）

**Interfaces:**
- Consumes: Task 5 的 `WifiPrefs.get/setHomeSsid/get/setWorkSsid`。

- [ ] **Step 1: 布局加两行（家 WiFi 名 + 公司 WiFi 名，TextInputEditText，照页内既有输入行样式）**

- [ ] **Step 2: MeFragment 绑定：进页回显（WifiPrefs.get）、失焦/保存时 trim 后写回（空串写 null）**

- [ ] **Step 3: 文案（中文，hint「家里 WiFi 的名称（可选）」「公司 WiFi 的名称（可选）」+ 一句说明「填了会在闹钟关闭后自动检测出门/到达，不填则仅手动打卡」）**

- [ ] **Step 4: 编译 + 全量回归**

Run: `./gradlew test assembleDebug`
Expected: BUILD SUCCESSFUL

- [ ] **Step 5: Commit**

```bash
git add -A android/app/src/main/
git commit -m "feat(ui): 我的页 WiFi SSID 配置（家/公司，手填可选）"
```

---

### Task 10: TODO 留真机验证项 + 收尾

**Files:**
- Modify: `TODO.md`

- [ ] **Step 1: TODO 二节该条目改 `[~]`，追加真机验证清单**（setSsid 在 ColorOS 的权限/拦截行为、specialUse FGS 类型是否放行、前台通知实际观感、断连 45 秒听感、Room v10 迁移后闹钟重建、≥5 组样本后 `+COMMUTE(n=N)` 出现）

- [ ] **Step 2: 全量回归最终跑一次**

Run: `./gradlew test assembleDebug`
Expected: BUILD SUCCESSFUL，全绿

- [ ] **Step 3: Commit**

```bash
git add TODO.md
git commit -m "docs(todo): WiFi 判出门/到达——代码完成，真机验证项留痕"
```
