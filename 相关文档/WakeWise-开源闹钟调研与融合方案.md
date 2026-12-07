# 开源闹钟调研 → WakeWise 融合落地方案

> 2026-12 调研。结论：开源界没有"天气+行为算动态唤醒时间"的同类项目（WakeWise 的定位仍是空白），可借鉴的是局部模块。按 **性价比 × 契合度** 排序。

## 一、渐进音量 + 唤醒确认（Fossify Clock + QRAlarm 轻量版）★★★

**参考项目**：[Fossify Clock](https://github.com/FossifyOrg/Clock)（渐进音量、活跃维护）；[QRAlarm](https://github.com/sweakpl/qralarm-android)（扫二维码/算术挑战才能关闹钟，GPL-3.0，纯 Kotlin 单模块）。

**为什么值得做**：WakeWise 的核心承诺是"几点前必须到达"，算出的唤醒时间往往早于习惯时间——如果用户被提前唤醒后翻身睡回去，产品价值归零。渐进音量让"被提前叫醒"更温和；唤醒确认则把"这次唤醒是否有效"变成可采集的信号。

**借鉴内容与落点**：

- **渐进音量** → Android `alarm/RingtoneService`：响铃后前 N 秒（默认 30s）用 `AudioManager`/`MediaPlayer.setVolume` 从 20% 线性爬升到 100%，贪睡重响时从头爬。抄 Fossify 的默认参数即可，无需引入其代码。
- **唤醒确认（轻量版）** → Android `alarm/AlarmReceiver` / 响铃页：不做二维码（依赖打印标签，门槛高），做**算术题或长按滑块**才能关闭。QRAlarm 证明这套交互的核心是"延迟满足 + 强制清醒"，轻量实现即可达到 90% 效果。
- **确认结果回传** → 复用现有事件链路：`LocalEventReporter.report(ctx, planId, type)` → outbox → 后端 `WakeHistory.applyDeviceEvent`。新增事件类型 `ALARM_ACKED`（用户通过挑战）与现有 `ALARM_SNOOZED`/`ALARM_DISMISSED` 区分语义：
  - `ALARM_FIRED`（已有）→ 响铃
  - `ALARM_SNOOZED`（已有）→ 用户点了贪睡（挑战失败/逃避）
  - `ALARM_ACKED`（新增）→ 通过挑战，视为"真醒了"
- **反哺行为学习** → 后端 `domain/behavior/WakeLatencyEstimator`：现有 WAKE_LATENCY = dismissedAt − 首次响铃，贪睡被计入延迟。引入 ACKED 后可拆出更干净的信号：`ackLatency = ackedAt − triggeredAt`（挑战耗时本身也是睡意程度的代理变量），作为新 featureKey 或新 segment 喂给 `BehaviorLearning`。注意按现有惯例：新 feature 走 Flyway 新增迁移（V6+），且只增强估计算法、失败不影响主链路。

**量级**：客户端约 2 个文件改动 + 后端 1 个事件 case + 1 个 Flyway 迁移。风险低，可独立成 MR。

## 二、布防健壮性加固（对照 AOSP DeskClock）★★★

**参考项目**：AOSP/LineageOS DeskClock（[F-Droid 维护 fork](https://f-droid.org/en/packages/com.best.deskclock)）——闹钟可靠性工程的教科书。

**现状盘点（已比预期扎实，先核对再补齐）**：

- ✅ `setAlarmClock()` 已在用（`AlarmScheduler`），且有真机教训注释：ColorOS 上 `setExactAndAllowWhileIdle` 被降级，`setAlarmClock` 是 OEM ROM 上唯一可靠路径——**此项无需动**。
- ✅ `SCHEDULE_EXACT_ALARM` + `USE_EXACT_ALARM` 双权限已声明。
- ✅ 开机/升级重排已有：`BootReceiver` 处理 `BOOT_COMPLETED` / `QUICKBOOT_POWERON` / `MY_PACKAGE_REPLACED`，走 `rescheduleAllFromCache()` 离线兜底 + `PlanSyncWorker` 异步自愈。
- ✅ 周期性自愈已有：`PlanSyncWorker` 里"重排一次自愈"。

**需要核对/补齐的点（按 AOSP 对照出的差距）**：

1. **时区与时间变更重排（最大的缺口）**：Manifest 只监听了 `BOOT_COMPLETED`，未监听 `TIMEZONE_CHANGED` 和 `TIME_SET`。用户跨时区飞行或手动改系统时间后，AlarmManager 闹钟的时刻语义会漂移。AOSP DeskClock 对这两个广播都会触发重排。补法：`BootReceiver` 的 intent-filter 加这两个 action，`onReceive` 里按 `rescheduleAllFromCache` 的现有路径走即可（闹钟时间按 epoch millis 存，时区变化本身不改 epoch，但需重新核对"已过去"的判定与显示）。
2. **`canScheduleExactAlarms()` 状态变化**：Android 14+ 用户可能在设置里撤销精确闹钟权限。`USE_EXACT_ALARM`（闹钟类 app 专属）在 API 33+ 恒 granted，但保险起见可在 `MeFragment` 的引导区加一条对 `canScheduleExactAlarms()` 的检查与跳转（现有 `SCHEDULE_EXACT_ALARM` 声明是 fallback）。
3. **闹钟触发前的不变式校验**：AOSP 在响铃时会校验"该闹钟仍处于启用状态"。WakeWise 的 `AlarmReceiver` 触发时可加一道"Room 里该 planId 仍 pending"的检查，防止布防/作废竞态导致已作废计划响铃（`PlanSyncWorker` 注释里提过"过去时刻 → setExact 立即触发"的坑，属同类问题）。

**量级**：第 1 点是实打实的缺口，改动小；第 2、3 点是防御性加固，可一并做。纯客户端，不碰后端。

## 三、天气条件触发"早出发"提示（参考 AlarmIf 思路，自实现）★★

**参考思路**：商业 app AlarmIf（iOS，天气感知闹钟——下雨自动提早叫醒/提示）。开源界没有对应实现，但 WakeWise 的天气因子天然覆盖了其核心（`DecisionEngine` 已按 `WeatherRisk` 提前唤醒时刻），缺的只是**晨间那一刻的"为什么"**。

**与现有天气因子结合**：决策引擎已经算出"因下雨提前 15 分钟"，但用户醒来只看到闹钟早响了，不知道原因。落点：

- **后端**：`MorningContextService`（`domain/morning`）的晨间简报里已有天气上下文，补充一个结构化的 `wakeReason` 字段（如"降雨概率 70%，通勤 ETA 增加 12 分钟，已提前 15 分钟唤醒"）——数据全在 `WeatherRisk` + travel ETA 模块里，主要是组装与透出。
- **Android**：`RingtoneService` 响铃/闹钟页（`ui`）展示该理由文案，`MorningBriefCache` 已有缓存通道。无需新调 API，纯透传。
- 这一步对产品叙事价值高：它把"闹钟早响了"从打扰变成"AI 帮你避开了雨"——正是路演文档里想讲的差异化，成本却很低。

**量级**：后端 1 个 DTO 字段 + 组装逻辑，Android 文案展示。注意遵守"AI 可以失败，闹钟不能"：理由缺失时静默降级为普通文案。

## 四、其他一句话参考

- **Suntimes**（[F-Droid](https://f-droid.org/en/packages/com.forrestguice.suntimeswidget)）：日出/日落等相对时间点触发的闹钟调度实现，若未来加"光照辅助唤醒"或季节性作息可回头看；当前用不上。
- **QRAlarm** 完整版（扫浴室里的码才能关）：如果轻量版确认机制上线后"睡回去"仍是高发 outcome，再升级为扫码强制起床，作为二期。
- **ClockPlus**（[GitHub](https://github.com/philliphsu/ClockPlus)，停更）：两个自定义时间选择器的交互设计可参考，工程价值不大。

## 落地顺序建议

1 → 2 → 3（一、二可并行：一个偏体验、一个偏加固；三依赖一期晨间简报结构）。每项独立 MR，均不触碰决策引擎纯函数语义（`DecisionEngine` 的行为学习增强走既有"增强链路失败不影响主链路"约束）。
