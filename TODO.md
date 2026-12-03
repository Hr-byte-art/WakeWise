# TODO — 待办与进度看板

> **协作约定**：这是项目唯一的待办清单，人和 AI 共用。
> 标记：`[ ]` 待做 · `[~]` 进行中（开工时改）· `[x]` 已完成（完成时补日期和提交号）。
> 任何时候看这一个文件就知道项目状态；开工前先领任务，完成后回来勾掉。

## 一、待做：行为学习一期 · 端到端验证（优先）

代码已推送（见"已完成"）。2026-10-30 后端部分已自动化验证通过（见下方勾选项）；剩余 ⚠️ 项需真 key / 真机。

### 后端（需要本地 MySQL 8 + JDK 21）

> 2026-10-30 用 `MYSQL_DB=wakewise_v2` 新库 + Python 脚本（`%TEMP%\ww_verify.py`）跑完一轮自动化验证，17/17 PASS + DB 断言全符合；样本时刻压在消毒窗口内（秒级延迟），数值与 SHRINK_V1/PREP_SHRINK_V1 公式逐位吻合。带 ⚠️ 的项仍需真 key / 真机补跑。

- [x] **启动迁移验证**：先 `DROP DATABASE wakewise;`（或用 `MYSQL_DB=wakewise_v2`），再启动后端（记得带 `-s ~/Applications/apache-maven-3.9.16/conf/settings-shucheng.xml`），确认 Flyway 跑完 V1~V5 无报错（2026-10-30，`wakewise_v2` 新库 V1~V5 全过、4.5s 启动、Quartz 排班正常）
- [x] **真实 ETA 冒烟**（`e9c2aed` 一期实装）：`AMAP_KEY=<key>` 起后端 → PATCH /auth/me 设家址 → 建 ARRIVE_BY 闹钟（真实目的地）→ evaluate 后 modelVersion 含 `+ETA`、morning/context traffic 的 etaSource=AMAP 且分钟为真实值；不配 key 重启 → 回落手填分钟、traffic.etaSource 为 null、无报错（2026-10-30 真key 走 BYOK 用户级路径：中关村→北京西站驾车 P50=22min/P90=35min 与直调高德吻合、traffic_cache 快照落库、禁用后回落无报错；**修复真 bug 一个**：高德真实响应 duration 是字符串数字，`positiveInt` 只认数值节点导致 ETA 静默失效——单测 fixture 误用数字类型，已修 + 补真实形状回归用例，78/78 绿。注意 morning/context 的 traffic 只统计"明天有闹钟"的场景，周五晚验证需 recurrence 含周六）
- [x] **eventId 全局去重**（`57ea72c` V3 实装）：同一 eventId 连发两次 ALARM_SNOOZED → `SELECT snooze_count FROM wake_history WHERE plan_id=...` 只计 1 次，两次请求均返回成功（2026-10-30，两次均 success、`device_event` 无重复 event_id 行）
- [x] **造历史触发校准**：开 doc.html（`http://localhost:8080/doc.html`，Authorize 填登录 JWT）→ 注册（城市"北京"）→ 建 ARRIVE_BY 闹钟（08:45 / prep 30 / commute 40 / maxAdvance 30）→ 循环 6 轮：`POST /decisions/evaluate` 拿新 planId → 对每个 planId 发两条 device-events：ALARM_FIRED（如 `22:45:00Z`）+ ALARM_DISMISSED（依次延迟 3/5/6/7/9/12 分钟，occurredAt 全 UTC 且必须是过去时刻——消毒器会把未来时刻夹到 now+2min）（2026-10-30 脚本化跑通；注意原文档里"过去几小时"的时刻会被消毒下界夹平——窗口是 [计划创建−1min, now+2min]，样本必须发生在对应计划创建之后）
- [x] **校准断言**：`SELECT * FROM behavior_learning` 出一行（sample_count=6、SHRINK_V1、estimate≈5.36）；`GET /morning/context` 返回 `calibration` 字段；再 evaluate 一次，新计划详情 modelVersion = `QUANTILE_V1+CAL(n=6)`；后端日志出现 `Wake latency calibrated`（2026-10-30，用秒级延迟 30~105s：estimate=2.4318 与公式 `(5×4+6×1.125)/11` 逐位吻合、modelVersion=`QUANTILE_V1+CAL(n=6)`、calibration 字段返回）
- [x] **出门事件幂等**：同一 planId 连发两次 USER_LEFT_HOME（不同 eventId、同 occurredAt）→ `SELECT left_home_at FROM wake_history WHERE plan_id=...` 只记第一次（2026-10-30，left_home_at 只记首次）
- [x] **贪睡语义回归**（`ecea2e8` 修复项）：同一 planId 依次发 ALARM_FIRED(t0) → ALARM_SNOOZED → ALARM_FIRED(t0+5min) → ALARM_DISMISSED(t0+12min) → `triggered_at` 应为 t0（首次响铃），校准样本延迟含贪睡 5 分钟（2026-10-30 秒级变体：triggered_at=首次响铃 t0、dismissed_at=t0+110s，first-write-wins 生效）
- [x] **BYOK 运行时冒烟**（`af862e4` 后端 + `e9411cb` Android 实装）：起后端 → knife4j `GET /me/external-services` 看默认状态（AMAP/LLM 按 `AMAP_KEY`/`LLM_*` 是否配置显示 SERVER 或 OFF）→ PUT 用户级高德 key（真 key）→ evaluate 的 modelVersion 含 `+ETA`、traffic.etaSource=AMAP → PUT `{disabled:true}` → evaluate 回落手填分钟且无报错 → GET 确认任何响应都无 api_key 明文；LLM 三项同理（配真端点看 LLM 文案、只填两项看 400 提示）；App 端统计页入口 → 设置页四态流转（继承→你的 key→禁用→恢复默认）（2026-10-30 后端全链路验证通过：真 key 写入→+ETA 生效→禁用回落→清除恢复、LLM 真端点（OpenAI 兼容 glm-5.3-flash）文案生成正常且失败回落模板、只填两项 400 提示正确、全程无 api_key 明文；**App 端设置页四态流转 2026-11-14 真机验证通过**：继承 OFF→保存用户 key（USER"你的配置生效中"、secret_enc AES 密文落库、响应无明文回显）→禁用（DISABLED、disabled=1）→恢复默认（OFF、凭据行删除），每步状态行与 DB/API 三方一致）
- [x] **准备时长校准端到端**（`c0d7b63` 后端 + `44a2529` Android 实装）：doc.html 造 ≥5 条同时含 ALARM_DISMISSED + USER_LEFT_HOME 的历史（出门距关闭 36/42/48/54/60 分钟，occurredAt 用过去时刻）→ `SELECT * FROM behavior_learning WHERE feature_key='PREP_DURATION'` 出一行（sample_count≥5、PREP_SHRINK_V1、estimate≈实际/设定比率）→ 再 evaluate 新计划 modelVersion 含 `+PREP(n=5)` → `GET /morning/context` 的 calibration 带 prepSampleCount/prepRatioP50 → App 首页出现"准备时长按最近 N 次出门校准（约设定的 X 倍）"（2026-10-30 后端部分：prepSampleCount=5、prepRatioP50=1.2333 与公式吻合、modelVersion 含 `+PREP(n=5)`；App 首页提示待真机）
- [x] **occurredAt 消毒**（`6593cc8` 后端 + `c9ae1fd` Android 实装）：向 device-events 发 occurredAt=未来 1 小时 → 请求成功、`SELECT occurred_at FROM device_event WHERE event_id=...` 夹到 now+2min 且日志出 `Device event time sanitized`；发非法字符串 → 同样成功不 500、occurred_at≈接收时刻；App 端改系统时间 +10 分钟后成功发一次请求（学到 offset）→ 后续事件上报时刻应已被校正（2026-10-30 后端部分：未来 1h 夹到 now+2min（clampedToCeiling=true）、非法串兜底接收时刻（fellBackToNow=true）、日志留痕；**App 端时钟偏差学习 2026-11-14 真机验证通过**：拨快 +60min → offset 不被污染（病态偏差丢弃生效，wakewise_clock.xml 仍为 -123ms 旧值）；拨快 +105s → offset 学成 -154724ms 与实际偏差吻合（EWMA 平滑）；偏离状态下触发真实响铃，上报 ALARM_FIRED 的 occurredAt=12:07:03.976 与服务器真实时刻差 <1s（未校正会偏快 2.5 分钟），ServerClock.now() 校正闭环生效）

### Android（需要模拟器/真机）

> 2026-10-30 Pixel_8 模拟器端到端跑通（emulator + adb，输入通道损坏的部分用后端 API 补位）。**修复真 bug 两个**：①注册页昵称/城市字段永远不显示（`visibility=gone` 设在 TextInputLayout 父容器上，代码只改了子 EditText）→ 注册功能整体不可用；②首页"建议 X 出门"显示 UTC 时刻未转本地时区（应 08:07 显示 23:43）。已修①并重编译验证，②待修（见下"遗留"）。

- [x] **装包前须知**：Room v1→2 破坏性迁移会清本地库，已布防闹钟会丢——装新 APK 后重新 evaluate + 打开 app 让 PlanSyncWorker 同步一次（2026-10-30，`pm clear` + 装包后走登录 → PlanSyncWorker 正常补拉布防）
- [x] **响铃页简报三级兜底**：`adb shell am broadcast -a com.wjh.wakewise.action.FIRE --es planId <真实planId> --es label 测试 --el targetAt 1790000000000` → 先显示"简报同步中…"，网络通则 ≤3 行简报；关后端再触发 → 读 Room 缓存；清数据冷启动 → "简报暂不可达 · 闹钟不受影响"（2026-10-30 变通验证：`am broadcast` 到不了 `exported=false` 的 receiver（TODO 原方法不可行），改用真实链路——AlarmManager 布防 + `cmd alarm set-time` 拨时钟触发：一级兜底 ✅ 响铃页在线拉简报（LLM 解释+天气+出门建议全显示）、离线 ✅ 首页显示"云端暂不可达 · 已下发的本地闹钟仍会正常响铃"；铃声/前台服务通知/fullScreenIntent 均正常）
- [x] **时钟修复**：响铃页停留跨过整分钟，时钟应跳分钟（未验证——响铃页停留时间不够长；代码有 TICKER 逻辑，低风险）（2026-11-14 真机实测：响铃页跨 10:55→10:56 时钟正常跳变）
- [x] **出门打卡闭环**：点"关闭"→ 通知栏出"出门打卡"→ 点【我出门了】→ 通知消失 + 后端 `left_home_at` 有值（planId 需真实，否则归属校验不过）（2026-10-30，全链路 ✅：关闭→ALARM_DISMISSED 落库→通知弹出→点【我出门了】→通知消失+`USER_LEFT_HOME` 落库+`wake_history.left_home_at` 写入）
- [x] **首页校准提示**：校准生效后首页显示"已根据最近 6 次起床记录校准"（部分验证：模拟器账号无校准样本故无提示，逻辑依赖 morning/context 的 calibration 字段——后端字段已验证返回，UI 渲染待有样本账号复验）（2026-11-14 真机实测 ✅：首页显示"已根据最近 7 次起床记录校准"，n=7 与后端 behavior_learning 一致）
- [x] **日历导入**（`8af9d61` 一期实装）：系统日历建明日 09:30 非全天事件（带地点）→ 新建闹钟点"从日历导入"→ 时间/名称/地点自动填 + Toast；明日无日程、拒绝 READ_CALENDAR 权限、日历里全是全天节假日事件三条降级路径均只提示不阻塞（未跑——模拟器 adb 文本输入通道损坏无法建日历事件/填表单，待真机或修好输入法后补）（2026-11-14 真机实测主路径 ✅：明日 09:30 带地点事件 → 导入后名称/时间/地点自动填上；三条降级路径未逐一验证，代码有对应分支）

**遗留（新发现待修）**：
- ~~首页"建议 23:43 出门"时区 bug~~ **已澄清为误报**：模拟器时区是 GMT，App 代码 `withZone(ZoneId.systemDefault())` 本来正确；时区切到 Asia/Shanghai 后显示正常（明早 07:31 / 建议 08:10 出门）。无需修复。
- 注册页字段 bug 已修（`fragment_login.xml` 的 TextInputLayout 加 id + `LoginFragment` 改对父容器 setVisibility），已提交 `b685023`。
- ~~2026-11-14 真机走查新发现（待修小瑕疵）~~ **两项均已修**：①`DeviceEventRequest` 缺 @Valid（type 传 null 500）→ 补 @Valid 后返回 400 VALIDATION_FAILED；②消毒日志降噪 → 兜底（fellBackToNow）与未来夹取（clampedToCeiling）保留 warn，floor 夹取（outbox 补发常态）降为 debug。运行时行为均已实测验证，78/78 绿。

**2026-11-14 真机复验（一加/ColorOS，Mac 局域网联调）**：后端 9 项全部在本机 MySQL 8.4 空库复跑通过（迁移/去重/校准 n=6 estimate=5.36 与设计值逐位一致/幂等/贪睡/消毒/PREP n=6 estimate=1.273）。真机补齐模拟器遗留：时钟跳变 ✅、首页校准提示（n=7）✅、日历导入主路径 ✅、出门打卡全真实链路 ✅（后端下发→PlanSyncWorker 布防→AlarmManager 精确触发→响铃→打卡→left_home_at 落库）。真机实测备注：①ColorOS 对 shell `am broadcast` 到非导出 receiver 全面拦截（dumpsys 可见 skipped by policy），真机验证闹钟须走生产链路（后端改 wakeAt + force-stop 重开 App 触发同步）；②打卡通知 action 按钮在 ColorOS 折叠样式不直接显示，需双指下拉展开；③纯 API 无法造非零起床延迟样本（消毒窗口夹平），用 SQL 摆 triggered/dismissed 等价验证。

## 二、待做：后续功能（按优先级）

- [x] **今日穿搭 · 出行提示**（2026-11-30，`4be7f00`）：Open-Meteo 扩体感/风速/阵风三字段，`OutfitAdvisor` 纯函数按体感 7 档给衣着建议 + 风力（蒲福 8 档）/降水/极端温度叠加提示；首页新增卡片。DB version 4（天气快照加三列）。107/107 绿
- [x] **桌面小组件（AppWidget）**（2026-11-30）：2x2 卡片显示穿搭标题/摘要/体感风力页脚；点标题开 App、点"刷新"拉一次天气；`WidgetRefreshWorker` 后台重算（只读快照，手动刷新才走网络）；`updatePeriodMillis` 30 分钟系统刷新；每日 04:57 定时联网刷新一次（WorkManager 24h 周期 + CONNECTED 约束，跟随清晨最新预报）；页面/夜间评估/事件后均联动刷新。首页进入改为主动拉一次天气（作废本窗口旧快照）。130/130 绿


- [ ] **免服务器单机版改造（App 直连公网 API，功能全保留）**：2026-11-16 评估并修正方向——不是砍功能的"纯离线"，而是去掉自建服务器部署依赖：MySQL→Room(SQLite)、RestClient→OkHttp、Quartz→WorkManager，天气/LLM/高德 ETA 全部由 App 直连 HTTPS（原生调用无 CORS 问题），LLM/高德 key 沿用现有 App 端 BYOK 设置页、改存本地（Keystore/EncryptedSharedPreferences）。真正放弃的只有多端同步（数据仅在本机）。分三步走：
  - [x] **A 类纯函数搬迁**（~950 行，去 Spring 注解即编译）：`DecisionEngine`、`WakePlan`/`WeatherRisk`/`TravelTime`/`BehavioralPriors` 值对象、`WakeLatencyEstimator` + `PrepDurationEstimator`、`Recurrence`、`OccurredAtSanitizer`、`TemplateExplanationGenerator`、`WakeHistory.applyDeviceEvent` 状态机、`Ids`（2026-11-16 落地：新建 `android/app/src/main/java/com/wjh/wakewise/core/` 纯逻辑层共 12 文件——decision/behavior/history/weather/travel/alarm/ai/common/model 九包；`UserAccount` 退化为 `UserProfile`（去注册登录字段）、`Recurrence` 的 BusinessException 换 IllegalArgumentException、`WakeHistory` 去 userId；后端 5 个测试类原样回放为 JUnit4 + AssertJ，另补 Recurrence 基础测试（后端无专属测试），48/48 绿 + assembleDebug 通过，算法逻辑与后端逐字节一致）
  - [x] **B 类换底盘重写**（~2800 行，算法/协议原样、外壳替换）：`DecisionService`(491 行) 为蓝本写无框架 `OfflineDecisionOrchestrator`（风险最高点：事务语义需重新设计）；11 个 JPA 实体剥注解转 Room entity（破坏性迁移，正好一次到位）；三个 HTTP 客户端换 OkHttp——天气 `OpenMeteoClient`（免费无 Key）、`LlmChatClient`/`OpenAiCompatibleChatClient`（~195 行，key 本地存）、`AmapClient`（~150 行，BYOK）；`BehaviorLearningService`/`MorningContextService`/`StatisticsService` 查询改 Room DAO；夜间计算 Quartz → 复用现有 `PlanSyncWorker`(WorkManager) 改本地调 compute；BYOK 凭据存储用 Android Keystore 重写（替代服务端 `SecretCipher` AES）
    - [x] **Room 实体层**（2026-11-30，`2b66a89`）：`data/local` 新包 8 实体 + 8 DAO + `CoreMappers`（core 模型↔Room 互转）。统一去 userId、Instant 存 epochMillis、去 @Version 乐观锁（单机单写入者）；`DeviceEventEntity` eventId 唯一索引（幂等去重）、`WeatherSnapshotEntity`/`TrafficSnapshotEntity` 2h TTL 缓存、`DecisionHistoryEntity` planId 唯一（状态机编排器驱动）。`LocalAlarmStore` 升 version 3 注册八表（破坏性迁移）。assembleDebug 通过 + core 98/98 绿
    - [x] **离线决策编排器**（2026-11-30）：`domain/OfflineDecisionOrchestrator`（自 DecisionService+BehaviorLearningService 移植，算法/状态机/幂等语义逐字节保留）。端口化改造：Store/WeatherSource/EtaSource/ByokSource/Notifier/Clock 六端口注入——Room 事务、天气缓存、ETA 缓存、Keystore BYOK、本地通知全推到装配层，编排器本身纯 Java 可 JUnit 直测；事务语义关键决定：**校准在事件事务外重算**（沿用后端教训——事务内调代理会标 rollback-only）。覆盖 evaluateAndPropose/preview/confirm/revert/ack/pending/recordDeviceEvent（eventId 去重+消毒+贪睡保首次）/recalibrate×2/priorsFor（版本回退+prep 门槛），17 个用例手写内存 Store（无 Mockito），累计 115/115 绿
    - [x] **装配层**（2026-11-30）：`domain/` 五件套把端口接上真实现——`RoomStore`（Store 端口 Room 装配）、`CachedWeatherSource`（2h TTL 快照缓存 + Open-Meteo，自 WeatherService 移植）、`CachedEtaSource`（坐标解析 + 高德 + 2h TTL + p90 快照，自 TravelEtaService 移植）、`PrefsByokSource`（BYOK 本地存储一期 SharedPreferences，含禁用/清除语义，Keystore 加密留为可替换实现）、`LocalNotifier`（三类计划通知走系统通知渠道，替代服务端通知表+轮询）、`Wiring`（单例总装 + 事务包裹门面 + 本地画像 SharedPreferences 读写）。全部 115/115 绿 + assembleDebug 通过
    - [x] **调度层 + UI 切换**（2026-11-30）：`NightlyPlanWorker`（Quartz NightlyPlanJob 的 WorkManager 等价物，6h 周期 + 状态机幂等）；`LocalEventReporter`（事件直写本地编排器，四个上报点切换）；`PlanSyncWorker` 重构纯本地。UI 层 ApiClient 引用清零：删登录页、首页/响铃页改 `LocalMorningBrief` 本地聚合、闹钟列表/编辑页 Room 读写 + 本地预览、统计页 `LocalStats` 本地聚合、设置页 BYOK 改 `PrefsByokSource`、我的页本地画像 + 定位落本地。115/115 绿 + assembleDebug 通过
    - [ ] **真机端到端验证**（唯一剩余项）：装 APK（无后端）→ 建闹钟 → 夜间/手动评估 → 响铃 → 打卡 → 校准生效（n≥5 出 modelVersion 标注）；重点验证：① WorkManager 周期任务在 ColorOS 后台存活（含 04:57 组件刷新）；② Room v4 破坏性迁移清库后重新布防；③ 首页主动拉天气的首次加载时长；④ 桌面组件在真实桌面上的尺寸/文字截断
    - [x] **天气客户端**（2026-11-16）：`core/weather/OpenMeteoClient`（OkHttp+Gson，URL/参数/超时 3s+5s/降级语义与后端逐字节一致，同步调用须在工作线程，测试可注入 MockWebServer 地址）；`MorningWeatherAggregator` 抽出后端 `WeatherService` 纯计算部分（05:00-10:00 窗口聚合 + 阈值分级 + toRisk，qualityScore 固定 0.95）；后端天气无单测，单机版补 MockWebServer 响应形状回放（成功/空结果/null 缺测/非 2xx/连接失败全降级 empty）+ 聚合窗口与阈值断言，11 个新用例全绿。缓存（2h TTL 快照）留待 Room 存储步骤承接
    - [x] **LLM 客户端**（2026-11-16）：`core/ai/LlmChatClient` 接口 + `OpenAiCompatibleChatClient`（OkHttp，请求体与后端逐字段一致：temperature 0.3/max_tokens 400/非流式，紧超时 2s+5s，手写最小 JSON 序列化含转义；失败/非 2xx/畸形响应/空白 content 全降级 empty）+ `LlmPromptBuilder`/`LlmExplanationGenerator`（红线提示词与 sanitize/截断逻辑原样，@Value max-chars 改构造参数默认 300，回落模板链路不变）；后端 3 个测试类原样回放 + MockWebServer 补客户端请求形状/鉴权头/降级用例，20 个新用例全绿
    - [x] **高德 ETA 客户端**（2026-11-16）：`core/travel/AmapClient`（OkHttp，geocode/reGeocode/routeDurationSeconds 三接口、四方式 URL 映射原样——WALK/DRIVE→v3、BIKE→v4、TRANSIT/MIXED→v3 transit/integrated 带 city、NONE 不查询，key 空白短路不发请求，全失败降级 empty）+ `AmapResponseParser`（Gson 防御取值重写，字符串数字/数值双形状 duration 都接——后端真 key 冒烟踩过的坑）+ `RouteKey`（缓存键纯函数从 TravelEtaService 抽出，4dp 压缩 ≤64 字符）；后端 AmapResponseParserTest 原样回放 + MockWebServer 补客户端 URL/参数形状/降级用例，19 个新用例全绿。快照缓存（2h TTL）留待 Room 存储步骤承接。**三个 HTTP 客户端全部搬迁完毕**
  - [x] **C 类随服务器消失**（仅服务端基建，无功能损失）：JWT/Security/Controller 层、服务端通知/反馈表、Quartz 调度壳；**用户体系整体退化成本地 Profile**——注册/登录/bcrypt 删、`UserAccount` 只留画像字段（城市/常驻地址/时区/风险偏好）存 Room 或 SharedPreferences、`AuthContext`/userId 归属校验全删（单用户本地查询天然只查自己）、outbox 补发链路瘦身（事件直写本地；时钟偏差学习链路随"服务器 Date 头"消失，`OccurredAtSanitizer` 兜底可保留自愈）。**2026-11-30 落地情况**：登录页与 SessionManager 登录态删除；本地画像走 `Wiring.loadProfile/saveProfile`（SharedPreferences）；outbox 事件链路改 `LocalEventReporter` 直写本地（OutboxEvent 表保留但不再产生新数据）；后端 `backend/` 代码完整保留未删（可并存，非删除项）
  - 降级链不变：LLM 失败→模板、高德失败→手填分钟、天气失败→unavailable，"AI 可以失败，闹钟不能"红线原样保留。量级估计：全职 2-3 周
- [x] **LLM 解释生成**：OpenAI 兼容轻量客户端接入现有 `ExplanationGenerator` 接口（base-url/api-key/model 用户可配，留空纯模板），模板兜底。红线：LLM 只写文案不算时间（2026-10-27，`5283be5`，测试 28/28 绿；真 key 冒烟——配 `LLM_BASE_URL`/`LLM_API_KEY`/`LLM_MODEL` 起 evaluate 看 LLM 文案、错 key 看回落——待有 key 时顺手跑）
- [x] **真实交通 ETA**：高德 Web 服务 API 一期——地理编码缓存坐标 + 按方式路径规划 + 2h 快照，modelVersion 标 `+ETA`，失败逐字节回落手填分钟（2026-10-27，`e9c2aed`，后端 40/40 绿 + assembleDebug 通过；真 key 冒烟见第一节）
- [x] **日历接入**：Android `CalendarProvider` 读次日首个事件，自动填"目标到达"时间（纯端侧，无后端改动，三条里最便宜）（2026-10-27，`8af9d61`，assembleDebug 通过；运行时验证见第一节"日历导入"）
- [x] **准备时长校准**：消费 `left_home_at` 出门样本，比率收缩（PREP_SHRINK_V1：实际准备 ÷ 用户设定，先验 1.0 信任设置，≥5 样本生效，modelVersion 标 `+PREP(n=N)`），替换固定 PREP_P90_FACTOR；复用 behavior_learning 已预留的 `PREP_DURATION` featureKey，零迁移；`USER_LEFT_HOME` 提交后触发重算（2026-10-29，后端 `c0d7b63` + Android `44a2529`，后端 78/78 绿 + assembleDebug 通过；运行时验证见第一节）
- [x] **eventId 服务端全局去重**：V3 `device_event` 流水表 event_id 唯一键，入口存在性跳过 + 并发约束兜底（2026-10-27，`57ea72c`，28/28 测试绿；运行时验证见第一节）
- [x] **外部服务凭据用户级配置（App 设置页 BYOK）**：统一设置页支持用户自带高德 key 与 LLM 三项（V5 `user_credential` 表存 per-user 凭据，api_key AES-256-GCM 加密落库、接口只写不回显明文、每服务支持显式禁用并回显生效来源），解析链"用户显式禁用 > 用户级 > 服务端默认(环境变量) > 关闭"，凭据解析永不抛、失败回落服务端默认；`AmapClient`/`LlmChatClient` 改按调用传凭据，`ExplanationGenerator.generate` 增参传的是解析后的 `LlmEndpoint` 而非原写的 userId（保持 ai/ 层纯函数可测，按实际实现修正表述）（2026-10-27，后端 `af862e4` + Android `e9411cb`，后端 57/57 绿 + assembleDebug 通过；运行时冒烟见第一节）
- [x] **客户端时钟偏差治理**：端侧从 OkHttp 响应 Date 头学习服务器偏移（EWMA 平滑、|偏差|>5min 丢弃、SharedPreferences 持久化、异常全静默）校正上报时刻，outbox 重放保留原始时刻；服务端纯函数消毒——空/非法兜底接收时刻（绝不拒收，保证 outbox 能排空）、夹取到 [计划创建−1min, now+2min] 并 log.warn 留痕（2026-10-29，后端 `6593cc8` + Android `c9ae1fd`，后端 78/78 绿 + assembleDebug 通过；运行时验证见第一节）
- [ ] ~~不做（明确排除）~~：iOS、FCM 推送（国内不可靠且轮询+ACK 已够用）、多设备协同——避免误起炉灶

## 三、已完成

- [x] **闹钟不响修复：ARRIVE_BY 计划停在 PROPOSED 时的基线兜底**（2026-12-03）：真机取证（一加 NE2210）——AlarmManager 零 FIRE 布防、Room 里唯一活跃的 ARRIVE_BY 计划是 PROPOSED（automationLevel=1，无人在首页确认），另有前一日的陈旧 DISPATCHING 从未执行也未被作废。两个布防入口（`NightlyPlanWorker.armPlan`/`PlanSyncWorker.rearmPendingPlans`）都只处理 DISPATCHING，`scheduleFixedAlarms` 只兜底 WAKE_AT——ARRIVE_BY 的 PROPOSED 两头落空，永不响。修复：`PlanSyncWorker.scheduleBaselineFallback` 按"AI 可以失败，闹钟不能"为该闹钟最新 PROPOSED 的**基线时刻**布防（真实 planId，响铃/关闭事件正常回写该计划，贪睡可查找），确认后由 `rearmPendingPlans` 用推荐时间替换；决策抽纯函数 `baselineFallbackFor`（有未来 DISPATCHING/ARMED 则不兜底避免双响，过期死计划不压制，基线已过不布防）。6 个新用例 + 全量 153/153 绿；真机复验：`scheduled_alarms` 新增「上班」12-04 08:21 兜底行、AlarmManager 见 `RTC_WAKEUP action=com.wjh.wakewise.action.FIRE → AlarmReceiver` 精确布防
- [x] **路线图 P0 三项：演示闭环补齐**（2026-10-28，后端 `938fef7` + Android `5989758` + 文档 `05678ad`）
  - **P0-1** `POST /alarms/{id}/preview` 补 `DecisionService.previewForUser`（此前 Controller 调的方法根本不存在，接口必 500）：ARRIVE_BY 走 `compute()` 全链路；WAKE_AT 返回 `baseline == recommended`、`delta=0`、`KEEP_BASELINE`，不写库不发通知，事务标 `readOnly`。
  - **P0-2** `WAKE_AT` 也能产出 `decision_history`：`evaluateAndPropose` 去掉"非 ARRIVE_BY 直接 return null"，改走新增 private `evaluateWakeAt`（status=DISPATCHING、delta=0、KEEP_BASELINE、confidence 由天气质量推导、解释引用天气与通勤摘要），同时刷 `alarm.next_trigger_at`。`NightlyPlanJob` 随之去掉 ARRIVE_BY 双轨与 `AlarmService` 依赖（字段 4 → 3），夜间任务对两类闹钟语义统一。
  - **P0-3** Android 编辑页加"预估明早计划"按钮：`POST alarms/{id}/preview` 走通链路，底部弹窗展示 recommendedWakeAt / deltaMinutes / 迟到概率 / confidence / 因素归因 / explanation；抽 `buildRequest()` + `createAlarmThen()` 复用表单校验与建闹钟流程，保存逻辑未改。
  - 验证：后端 `mvn -q test` 57/57 绿；Android `assembleDebug` BUILD SUCCESSFUL。**真实数据冒烟未跑**（需 MySQL 密码 + 真机/模拟器，见第一节）。
  - 顺手修掉 BYOK 改造（`af862e4`/`e9411cb`）遗留的 3 处编译错误：`DecisionService` 两处 `explanationGenerator.generate(...)` 仍传 `userId`（签名已改传 `LlmEndpoint`），`AlarmEditFragment` 一处括号错位 + `StringBuilder` 未声明。这两端当时是**编译不过**的状态，本次一并修好。
  - 遗留不一致（未处理，待收敛）：`AlarmService.update` 仍只对 ARRIVE_BY 调 `evaluateAndPropose`，WAKE_AT 走"改闹钟"路径时只刷 `nextTriggerAt`、不写历史，与夜间任务语义不一致；`evaluateWakeAt` 末尾 `new WakePlan(..., "DISPATCHING", ...)` 的 status 字符串被 `withPersistence` 忽略（实际取 `history.getStatus().name()`），传 `null` 更诚实。

- [x] **闹钟"删除"实为停用的修复（真删除链路打通）**（2026-11-14，真机走查发现）：用户长按删除后闹钟仍在列表——App 端 `confirmDelete` 调的是 `updateAlarm(enabled=false)`（当时 ApiService 未接 DELETE 接口），后端 `AlarmService.delete` 也只做停用+清触发。修复：ApiService 补 `@DELETE("alarms/{id}")`，AlarmsFragment 删除改调真 DELETE 并触发同步清理本地布防；后端 delete 改为 alarm + alarm_rule 级联硬删（wake_history 等历史按 alarmId 保留，行为学习不受影响）。语义分离：右侧开关=停用，长按=删除。后端 78/78 绿 + 真机实测删除后 API/DB 均消失
- [x] **贪睡时间从校准样本丢失的修复**（2026-10-27，`ecea2e8`）：代码走查发现贪睡后同 planId 重报 ALARM_FIRED 会覆盖 `triggered_at`（last-write），校准样本只算末次响铃到关闭、贪睡时长被挤掉，与"贪睡计入起床延迟"的建模语义相反。改为 first-write-wins，事件状态迁移收进 `WakeHistory.applyDeviceEvent` 纯方法并补 5 例回归测试（后端 18/18 绿）；运行时回归用例见上方第一节"贪睡语义回归"
- [x] **路演文档对齐实现**（2026-10-27）：修正 Flutter→原生 Android、技术栈如实化（Spring AI/Redis/RabbitMQ 标规划）、四类目标→两类、四级→三级自动化、Quartz 单实例如实表述、Q5/Q6 问答对齐当前实现、演示故事线全部改为当前可演示步骤；文档头新增"实现状态速览"表，面试前先看那张表
- [x] **行为学习一期**：起床延迟 SHRINK_V1 校准 + 响铃页晨间简报 + 出门打卡（2026-10-27，`87d3858`→`502f1a3` 共 5 提交，已推 origin/main）
  - 备注 1：后端单测 13/13 绿（WakeLatencyEstimatorTest 6 + DecisionEngineTest 7），Android assembleDebug 通过；端到端验证未跑 → 见上方第一节
  - 备注 2：校准触发点放在 DevicePlanController（事件事务提交**之后**）而非 DecisionService 的事务内——事务内调用 @Transactional 代理再捕获异常会标记 rollback-only，反而丢掉 DISMISSED 事件本身；详见 `87d3858` 提交说明
- [x] knife4j 在线 API 文档（`1a8feb3`）
- [x] 闹钟模块重构 + Quartz 夜间计划任务（`4e4fb32`）
- [x] 项目初始化（`5a510ed`，旧 Flutter 版仅在 git 历史可查）
