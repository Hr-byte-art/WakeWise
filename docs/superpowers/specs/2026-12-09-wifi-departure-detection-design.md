# WiFi 判出门/到达 设计

> 2026-12-09。小改动（一个完整 MR）。承接 2026-12-09 头脑风暴对话：把行为学习的样本采集从「手动打卡」变成 WiFi 事件驱动，并补上「实际通勤时长」这个缺失的学习维度。

## 意图与为什么

现状校准链路有结构性缺陷——样本全靠手动：

- `PREP_DURATION`（准备时长比率）要 ≥5 个样本才生效，忘点一次「我出门了」通知就少一个样本，校准收敛慢。
- 「出门 → 到达目的地」这段实际通勤**完全没有记录也没有学习**（`wake_history` 无到达字段，`behavior_learning` 只有 WAKE_LATENCY / PREP_DURATION 两个 featureKey），通勤预估永远是 ETA 或手填，从不回头看真实值。

用户提出的替代信号：**WiFi 断连/连上**。比定位轮询便宜（事件驱动、无轮询）、无定位权限（出门判定侧）、阈值天然贴物理直觉（家路由覆盖半径 ≈ 楼栋范围）。手动打卡保留为兜底，自动判定失败静默退回——与「AI 可以失败，闹钟不能」红线同构。

## 现状基线（侦察结论）

- 出门打卡纯手动：`RingtoneService` 关闹钟时发「我出门了」通知（2h timeoutAfter）→ `LeftHomeReceiver` → `LocalEventReporter.report(planId, "USER_LEFT_HOME")` → `OfflineDecisionOrchestrator.recordDeviceEvent` 写流水 + `wake_history.leftHomeAt`（first-write-wins 幂等）+ 触发 PREP 重算。
- 关闹钟后进程无任何存活锚点：唯一前台服务是 `RingtoneService`（mediaPlayback），关闹钟即 stopSelf；出门打卡只是普通通知。
- 定位能力仅「我的」页设家址一次性取点（`LocationManagerCompat.getCurrentLocation`），Manifest 只有 `ACCESS_COARSE_LOCATION`，无 FusedLocation。
- 家坐标在 `UserProfile.homeLng/homeLat`（JSON 持久化）；目的地坐标在 `AlarmEntity.destLng/destLat`（高德 POI 选点）。
- `minSdk 26 / targetSdk 34`；`NetworkRequest.Builder.setSsid()` 系统级 SSID 匹配为 API 31+。
- 一加 NE2210 / ColorOS（真机，API 33+，`setSsid` 可用）；无 GMS，无 geofence 捷径。

## 目标 / 非目标 / 反目标

- **目标**：① WiFi 断连自动判定出门，自动补 `USER_LEFT_HOME` 样本（手动优先、自动兜底，谁先谁算）；② API 31+ 连上指定（公司）WiFi 自动记 `arrivedAt`；③ 新 featureKey `COMMUTE_DURATION` 学习实际通勤 ÷ 预估通勤比率。
- **非目标**：不做 GPS geofence 兜底；不做多地点/多 WiFi/多 SSID 列表；不做轨迹记录；API 26–30 不做到达检测（只做出门）；后端 `backend/` 目录不动（单机版功能）。
- **反目标**：WiFi 判定失败/超时以任何形式影响闹钟主链路；自动判定覆盖手动打卡（幂等 first-write-wins 必须保持）；为读 SSID 引入持续后台定位。

## 约束

- **红线**：`DepartureTrackerService` 启动失败、监听异常、90 分钟超时、响铃时未连 WiFi——全部静默降级，退回纯手动打卡路径，绝不报错弹窗、绝不影响布防/响铃。
- **幂等**：出门事件走现有 `WakeHistory.applyDeviceEvent` first-write-wins——自动报与手动点并存时先到先得，语义不变。
- **前台服务**：Android 8+ 后台无法收 NetworkCallback，必须前台服务挂着；通知可见、可划掉（划掉=放弃本轮自动判定，不是 bug）。
- **权限**：出门判定监听网络层断连（`ConnectivityManager.NetworkCallback`），**不读 SSID、不加权限**。到达判定 API 31+ 用 `setSsid` 系统匹配；**`setSsid` 在 ColorOS 上是否需要定位权限、是否被放行，列为真机验证项，不做纸上推演**——若需要，用户已拍板接受为「读一次 SSID」升 FINE 的代价（见对话），具体到计划阶段定。
- Room v10 破坏性迁移清本地库（项目一贯接受），一次加齐所有列，不分两次升版本。

## 方案（已选：WiFi 事件驱动，砍掉定位轮询）

头脑风暴考虑过三条路：

**A：定位轮询**（原始提议，否决）：闹钟响后每 60–90s 查坐标、距家 >150m 判出门。可行但要 FINE 权限 + 通知常驻 + 持续耗电；室内定位最不准时（人在家里）恰是最需要区分的时刻。

**B：WiFi 断连/连上事件（选定）**：断家 WiFi 45 秒 → 出门；连公司 WiFi → 到达。事件驱动零轮询、出门侧无权限、阈值贴物理直觉；代价是到达侧 SSID 匹配的版本/权限矩阵要真机验证。

**C：混合（WiFi 主 + GPS 兜底）**（否决）：复杂度翻倍，WiFi 失败的当天退手动即可，无 geofence 捷径（无 GMS）。

选定方案细节：

1. **出门判定**：闹钟关闭（`RingtoneService` 的 ACTION_STOP/ACK 流程，与现有发出门打卡通知同一时机）时启动 `DepartureTrackerService`（前台服务，90 分钟上限自动 stopSelf）。注册 `NetworkCallback` 监听 `TRANSPORT_WIFI` 网络的 `onLost`/`onAvailable`。家 WiFi 网络层断开 ≥**45 秒**（用户已定）且期间未重连 → 报 `USER_LEFT_HOME`。响铃时根本没连 WiFi（夜里关 WiFi 人群）→ 当天跳过自动判定，纯手动。
2. **家 SSID 识别**：设置页手填为准；未手填时首次响铃自动学习（响铃时连着的就是家）——学习结果存 SharedPreferences，与「主色」配置同款位置。
3. **到达判定**（仅 API 31+）：已判定出门后服务继续监听；用 `setSsid(公司SSID)` 的 `NetworkRequest` 匹配连上 → 记 `arrivedAt`（新字段）。公司 SSID 只手填、不自动学（公司多 AP 同名/异名无从推断哪个是目标）。未手填公司 SSID → 只做出门，到达静默跳过。
4. **学习维度**：`OfflineDecisionOrchestrator` 新增 `recalibrateCommuteDuration`（抄 `recalibratePrepDuration` 作业）：比率 = (arrivedAt − leftHomeAt) ÷ 预估通勤分钟（有 ETA 用 ETA，否则手填 commuteMinutes），同款 SHRINK 收缩、≥5 样本生效、modelVersion 标 `+COMMUTE(n=N)`。到达事件提交后触发重算（事务外，同 PREP 教训）。
5. **新事件类型**：`USER_ARRIVED`（与 `USER_LEFT_HOME` 同构：eventId 幂等、occurredAt 消毒、first-write-wins）。

## 数据与结构

- `WakeHistoryEntity` 加 `arrivedAt` 列（epochMillis，可空）——**唯一必须进 Room 的字段**；`LocalAlarmStore` 升 version 10（破坏性迁移）。`core/history/WakeHistory` 纯模型同步加字段与 `applyDeviceEvent` 的 `USER_ARRIVED` 迁移。
- SSID 配置（家/公司）走 SharedPreferences（`Wiring` 装配层读写，同 `mainColor` 模式），不进 Room，避免无谓加表。
- `BehaviorLearningEntity.featureKey` 枚举扩 `COMMUTE_DURATION`（现有列结构直接容纳，无迁移）。
- `DepartureTrackerService`（新，`alarm/` 包）：Manifest 注册，`foregroundServiceType` 到计划阶段定（`location`/`specialUse`/`connectedDevice` 的取舍取决于 setSsid 验证结论）；通知文案「正在检测出门」级别，低调但诚实。

## 交由实现者决定

- `setSsid` 在 ColorOS 的权限/拦截行为（真机验证项，验证结论直接决定 foregroundServiceType 与是否升 FINE）。
- 断连 45 秒的计时实现（onLost 起表、onAvailable 撤表；进程被杀后状态恢复与否）。
- 通知的具体文案与渠道（沿用闹钟渠道还是新渠道）。
- 「响铃时连着的就是家」的自动学习触发点细节（服务启动时读一次当前网络）。

## 验收

- 正常链路：关闹钟 → 前台服务启动 → 走离家断 WiFi 45s → `USER_LEFT_HOME` 自动落库、`left_home_at` 有值；连公司 WiFi → `arrivedAt` 落库；≥5 组样本后 `behavior_learning` 出 `COMMUTE_DURATION` 行、modelVersion 含 `+COMMUTE(n=N)`。
- 手动兜底：响铃时未连 WiFi / 服务启动失败 / 用户划掉通知——手动打卡通知原样可用，打卡后 `left_home_at` 正常写入；手动先点、自动后触发时以手动为准（幂等不破坏）。
- 超时：90 分钟内未出门自动停服务、无报错、无残留通知。
- 降级：公司 SSID 未配置 → 到达静默跳过；API <31 → 到达不生效（出门正常）。
- 全量单测绿 + assembleDebug 通过；Room v10 迁移后 `user_version=10` 且闹钟可重建布防。
