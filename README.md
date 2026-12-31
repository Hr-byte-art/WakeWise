# 知晨 WakeWise — AI Morning Assistant

> **让每一次起床，都恰到好处。**
> Wake up at the right time, not just on time.

WakeWise 不是一个"根据天气提前几分钟"的闹钟，而是一套晨间决策系统：用户设定的是"几点前必须到达"，系统在夜间综合天气、通勤、日程与个人历史行为，算出最佳可行唤醒时间，并且每次调整都带原因、置信度和一键撤销。

产品设计、API 契约与数据库设计见 [`相关文档/`](./相关文档/)。

## 技术栈（免服务器单机版）

| 层 | 技术 | 说明 |
|---|---|---|
| 客户端 | **原生 Android（Java 17 + XML + ViewBinding）** | 精确闹钟、全屏响铃、开机重排、离线兜底 |
| 决策与存储 | **App 内置 `core/` 纯逻辑层 + Room(SQLite)** | 决策引擎、行为学习、状态机全部跑在端上，无需部署任何服务 |
| 后台调度 | WorkManager（夜间评估 6h 周期 + 桌面组件每日 04:57） | 替代原 Quartz 夜间任务 |
| 外部数据 | Open-Meteo（天气，免 Key，含体感/风力）；LLM 文案（OpenAI 兼容端点，可选）；高德路径规划（可选） | App 直连公网 HTTPS，失败自动降级 |
| 凭据 | BYOK 本地存储（EncryptedSharedPreferences / Android Keystore） | 用户自带 LLM / 高德 key，AES-256-GCM 加密 |

> **架构变更说明（2026-11-30）**：项目已从「Spring Boot 后端 + Android 客户端」改造为**单机 App**——算法层原样移植进 App（`core/` 包，与后端逐字节一致并有测试回放），数据层 MySQL→Room，网络层 RestClient→OkHttp，调度 Quartz→WorkManager。**安装 APK 即可使用，无需部署服务器**。唯一放弃的能力是多端同步（数据仅在本机）。
>
> `backend/` 的 Spring Boot 实现完整保留在仓库中（未删除），可作为服务端形态继续使用或作为算法参照。旧版（Flutter + Spring Boot）代码在 git 历史 `5a510ed` 中可查。

## 目录结构

```
WakeWise/
├── 相关文档/            # PRD、API 设计、数据库设计、路演材料
├── backend/             # Spring Boot 后端
│   └── src/main/java/com/wjh/wakewise/
│       ├── common/          # 统一响应、错误码、异常处理
│       ├── config/          # Security / JWT
│       ├── agent/           # Quartz 夜间计划任务（默认 22:00）
│       ├── ai/              # 解释生成端口（OpenAI 兼容 LLM 改写 + 确定性模板兜底）
│       └── domain/
│           ├── user/        # 注册/登录
│           ├── alarm/       # 闹钟 CRUD + 规则
│           ├── behavior/    # 行为学习（起床延迟 SHRINK_V1 + 准备时长比率 PREP_SHRINK_V1 校准）
│           ├── weather/     # Open-Meteo 客户端 + 缓存降级
│           ├── travel/      # 高德地理编码/路径规划 + ETA 缓存降级
│           ├── decision/    # 分位数决策引擎 + 计划状态机 + 设备同步
│           ├── morning/     # 晨间简报
│           ├── statistics/  # 周度统计
│           ├── history/     # 晨间执行历史
│           ├── notification/# 站内通知
│           └── feedback/    # 反馈
└── android/             # 原生 Android 客户端（单机版主体）
    └── app/src/main/java/com/wjh/wakewise/
        ├── core/            # 纯逻辑层（无 Android/框架依赖，JUnit 直测）
        │   ├── decision/    #   分位数决策引擎 + WakePlan
        │   ├── behavior/    #   SHRINK_V1 / PREP_SHRINK_V1 估计器
        │   ├── history/     #   事件状态机 + occurredAt 消毒
        │   ├── weather/     #   Open-Meteo 客户端 + 晨间聚合 + OutfitAdvisor 穿搭建议
        │   ├── travel/      #   高德客户端 + 响应解析 + 缓存键
        │   ├── ai/          #   解释生成端口（LLM 改写 + 确定性模板兜底）
        │   ├── alarm/       #   重复规则
        │   ├── model/       #   Alarm / AlarmRule / UserProfile
        │   └── common/      #   ULID
        ├── data/local/      # Room 八表（闹钟/规则/睡眠记录/决策历史/事件/行为学习/天气缓存/交通缓存）
        ├── data/            # 已布防闹钟缓存、晨间简报缓存、本地库装配
        ├── domain/          # 单机版编排层
        │   ├── OfflineDecisionOrchestrator  # 决策编排（六端口可测）
        │   ├── RoomStore / CachedWeatherSource / CachedEtaSource / PrefsByokSource / LocalNotifier
        │   ├── LocalMorningBrief / LocalStats  # 晨间简报 / 周统计本地聚合
        │   └── Wiring         # 总装入口 + 事务门面 + 本地画像
        ├── alarm/           # AlarmManager 精确调度、响铃前台服务、开机重排、事件本地写
        ├── calendar/         # CalendarProvider 明日首个事件读取（导入闹钟）
        ├── sync/            # NightlyPlanWorker 夜间评估、PlanSyncWorker 本地排程
        ├── widget/          # 桌面穿搭小组件（AppWidget + 每日刷新）
        ├── network/         # 服务端版残留（单机版不再调用，保留供后端版使用）
        └── ui/              # 首页 / 闹钟 / 统计 / 设置 / 我的 / 全屏响铃页
```

## 快速启动

### Android（单机版，推荐）

要求：Android Studio（Ladybug+，AGP 8.5）或 JDK 17 + Gradle Wrapper。

```bash
cd android
./gradlew assembleDebug        # 产物：app/build/outputs/apk/debug/app-debug.apk
```

安装 APK 即可用，**无需任何服务器**。首次使用在「我的」页填城市（如"北京"）以启用天气；可选在设置页填自己的 LLM / 高德 key。

### 后端（可选，服务端形态）

`backend/` 保留完整的 Spring Boot 实现，如需服务端形态：

```bash
cd backend
# Windows (PowerShell/Git Bash)
MYSQL_USER=root MYSQL_PASSWORD=你的密码 mvn spring-boot:run
# Linux/macOS
MYSQL_USER=root MYSQL_PASSWORD=你的密码 mvn spring-boot:run
```

- 数据库默认名 `wakewise`，首次启动自动建库并执行 Flyway 迁移（`createDatabaseIfNotExist=true`）。
- ⚠️ 如果本机存在**旧版实现留下的 `wakewise` 库**，新旧 schema 冲突会导致启动失败。请先 `DROP DATABASE wakewise;`，或用 `MYSQL_DB=wakewise_v2` 指定新库名。
- JWT 密钥、端口、夜间任务 cron 见 `application.yaml`，均可通过环境变量覆盖（`JWT_SECRET`、`SERVER_PORT`、`WAKEWISE_NIGHTLY_PLAN_CRON`）。
- **LLM 解释文案（可选，默认关闭）**：三个环境变量 `LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL` 配置任意 OpenAI 兼容端点，未配置时使用确定性模板文案（行为与旧版一致）。常用 base-url（给到 `/v1` 为止）：

  | 服务商 | base-url | model 示例 |
  |---|---|---|
  | DeepSeek | `https://api.deepseek.com/v1` | `deepseek-chat` |
  | OpenAI | `https://api.openai.com/v1` | `gpt-4o-mini` |
  | 通义千问 | `https://dashscope.aliyuncs.com/compatible-mode/v1` | `qwen-plus` |
  | Kimi | `https://api.moonshot.cn/v1` | `moonshot-v1-8k` |

  红线：LLM 只做文案改写（提示词只含引擎算好的事实，禁止编造/推算时间），失败/超时/空白输出一律即时回落模板——AI 可以失败，闹钟不能。
- **真实交通 ETA（可选，默认关闭）**：`AMAP_KEY`（高德 Web 服务 key）+ App 统计页设置"常驻地址（家）"，闹钟目的地照旧填地址文本；三者齐备后通勤分钟来自高德路径规划（按出行方式选步行/骑行/公交/驾车），失败回落手填分钟。

### Android 使用流程（单机版）

1. 安装 APK → 直接进入主界面（**无注册登录**，数据仅在本机）。
2. 「我的」页填城市（如"北京"）与常驻地址——城市用于天气，常驻地址用于通勤 ETA；可选「定位当前位置」自动取坐标。
3. 设置页可选填自己的 LLM 三项（文案改写）与高德 key（真实通勤），
   key 加密存 Android Keystore，不填则分别回落确定性模板 / 手填通勤分钟。
4. 新建"目标到达"闹钟（编辑页可"从日历导入"明日首个日程、可"预估明早计划"当场看推荐）。
5. 首页进入时主动拉一次天气，展示：明早唤醒时间 / 调整原因 / 天气 / **今日穿搭与出行提示**。
6. 桌面可加 2x2「知晨 · 穿搭」小组件——每天 04:57 自动联网刷新，也可点"刷新"手动更新。
7. 夜间 WorkManager 周期评估 → 本地 AlarmManager 精确布防 → 全屏响铃 → 关闭/贪睡/出门打卡 → 行为学习自动校准。

## 核心设计

### 决策引擎（`DecisionEngine`，确定性、可审计）

```
RequiredTime      = 起床延迟 + 准备时长 + 通勤时长 + 安全余量      （各段按 P50/P90 正态近似）
CandidateWakeTime = D − Quantile(RequiredTime, q)
```

- 分位数 `q` 由用户风险偏好决定：睡眠优先≈P60 / 平衡≈P75 / 保守≈P90。
- 起床延迟 P50/P90 支持按用户历史校准：从 `wake_history` 真实样本（dismissedAt − triggeredAt）算经验分位数并与全局先验收缩混合（SHRINK_V1）；样本不足 5 条时保持固定先验，冷启动行为与旧版一致，校准参与决策时 modelVersion 标注 `QUANTILE_V1+CAL(n=N)`。
- 硬约束：调整必须落在 `[基准−最大提前, 基准+最大延后]` 内，且不晚于目标前 15 分钟；延后需用户显式授权。
- 平静期规则：无外部风险信号且提前量不足 10 分钟时不折腾，保持原计划（计划变化成本）。
- 迟到概率用正态 CDF 闭式计算；输出带因素归因（通勤波动余量 / 降水增量 / 安全余量）。解释文案默认确定性模板，配置 LLM 后由模型改写——但提示词只含引擎算好的事实且明令禁止编造时间，LLM 不参与时间计算，失败即时回落模板。

### 可靠性链路（AI 可以失败，闹钟不能）

```
WorkManager 周期评估 → WakePlan(PROPOSED/DISPATCHING)，落 Room decision_history
  → 用户确认（L2 且高置信度可自动）→ DISPATCHING
  → 本地 ACK → AlarmManager 精确布防 → 先建新后删旧 → ARMED
  → 响铃/关闭/贪睡 → LocalEventReporter 直写本地（消毒 + 状态迁移 + 幂等去重）
  → 关闭后可"出门打卡"（USER_LEFT_HOME）→ 触发准备时长比率校准（PREP_SHRINK_V1）
```

ARRIVE_BY 计划停在 PROPOSED（无人确认）时，`PlanSyncWorker` 会兜底按**基线时刻**布防——确认前闹钟不会缺席，用户点确认后替换为推荐时刻（2026-12-03 修复：此前两头落空导致真机闹钟不响）。

闹钟布防用 `AlarmManager.setAlarmClock()`（用户可见闹钟语义，状态栏出图标）：2026-12-04 真机修复了 `setExactAndAllowWhileIdle` 在 ColorOS 被降级为 1 小时窗口的问题（布防 08:21 → 亮屏后 08:57 才响）。**零窗口不代表完全免疫 OEM 后台策略**：2026-12-16 在同机复现 Hans 闹钟代理，退到桌面后同一条 `window=0 flags=0x9` 的 AlarmClock 实际 `whenElapsed` 被延后整整 3 天，回前台解除代理后恢复。改为系统「完全允许后台行为」后，短时后台/锁屏抽查未复现延后，且一次锁屏测试到点启动响铃服务；尚缺独立人耳确认与跨夜验证，不能只凭设置或 setAlarmClock 注册成功保证长期准点。

- 新计划未 ACK 前，旧计划永不下线；同闹钟 ACK 成功后旧计划才标记 SUPERSEDED。
- **系统强停（ColorOS o-stop / force-stop）后的恢复**：系统强停会置包 stopped 并清空 AlarmManager 布防，此后隐式广播（含开机广播）不投递、WorkManager 不调度——应用侧无法在被强停后自行醒来。打开 App 时 `AlarmGuard.onAppOpen` 先读 `ApplicationExitInfo`（API 30+）识别上次布防之后是否被强停过，再立刻同步重排一次布防（不依赖 WorkManager 调度时延）；检测到强停会在首页显示警示条、我的页「后台运行权限」改警示态，点此跳应用详情页引导去 ColorOS 电池/自启动设置放行。**根本防线仍在用户侧**：请把 WakeWise 加入系统自启动/电池无限制白名单。
- 全程本地：无网络也能完成评估、布防、响铃、打卡与校准（天气/ETA/LLM 只是增强）。
- 天气/外部 API 失败：置信度降级、继续用基准计划，不阻塞响铃。
- 天气快照 2h TTL 缓存；首页主动刷新会作废旧快照，响铃页/组件只读缓存不打网络。

### API 一览（`/api/v1`，服务端形态专用；单机版不经 HTTP，逻辑等价地走 `OfflineDecisionOrchestrator`）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/auth/register` `/auth/login` | 注册/登录（返回 JWT） |
| GET/PATCH | `/auth/me` | 资料 / 更新常驻地址（家，ETA 出发地） |
| GET/POST/PATCH/DELETE | `/alarms[/{id}]` | 闹钟 CRUD（乐观锁版本） |
| POST | `/alarms/{id}/preview` | 即时预览计划 |
| POST | `/decisions/evaluate` | 生成正式计划 |
| GET | `/decisions/{planId}` | 计划详情/解释 |
| POST | `/decisions/{planId}/confirm` `/revert` | 确认 / 撤销恢复 |
| GET | `/device-plans/pending` | 端侧拉取待同步计划 |
| POST | `/device-plans/{planId}/ack` | 本地调度成功回执 → ARMED |
| POST | `/device-events` | 响铃/关闭/贪睡事件（幂等） |
| GET | `/morning/context` | 晨间简报（唤醒/出门/天气/交通/首事件） |
| GET | `/notifications` | 站内通知 |
| POST | `/feedback` | 反馈 |
| GET | `/statistics/weekly` | 周度统计 |

完整契约见《相关文档/WakeWise-API设计.md》（MVP 有少量精简：评估为同步返回、认证为 JWT、未引入 RabbitMQ/Redis——按 PRD 路线图它们属于 V1）。后端启动后也可访问在线文档 `http://localhost:8080/doc.html`（knife4j），点 Authorize 填入登录返回的 JWT 即可直接调试接口。

## 已知限制（诚实清单）

> 本节与实际代码同步维护。单机版（2026-11-30 起）的边界如下。

### 架构层面

- **无多端同步**：数据仅存在本机 Room。换机/重装 App 数据不迁移（Room 破坏性迁移会清库，见下）。这是选单机版的唯一功能代价。
- **单用户**：无注册/登录/多账号；"用户"即本机使用者。原服务端的 JWT / 归属校验在单机版不存在（本地查询天然只查自己）。
- **Room 迁移**：当前 v15。v12→v13（节假日感知）、v13→v14（天气快照晨间气温区间）、v14→v15（`alarm_rules.minAdjustMin` 起调门槛）均走**显式非破坏 Migration**，用户已布防闹钟保留；其它 version 升级仍回落 `fallbackToDestructiveMigration`（会清空本地数据，已布防闹钟需重新评估，生产化需补正式迁移）。v12→v13（节假日感知：`alarms.holidayAware` 列 + `holiday_cache` 表）走**显式非破坏 Migration**，用户已布防闹钟保留；其它 version 升级仍回落 `fallbackToDestructiveMigration`（会清空本地数据，已布防闹钟需重新评估，生产化需补正式迁移）。
- **后端并存**：`backend/` 的 Spring Boot 实现完整保留、可单独运行，但 App 已不再调用它。两套实现共享同一套算法语义（`core/` 由后端逐字节移植 + 测试回放保证），改动算法需两边同步。

### 能力降级（相对服务端形态）

- **天气来源分工（2026-12-10 起）**：预报与决策引擎输入仍全部来自 Open-Meteo（免 Key、免费层）；高德实况天气（extensions=base）只负责首页/响铃页/后端晨间简报的"此刻天气"展示（BYOK key，见下方高德条目），**key 未配置或高德调用失败时实况自动缺失、界面回落现状，不影响预报与闹钟**。实况缓存 30 分钟 TTL（后端 `live_weather_cache` 表 Flyway V6；Android Room v12 破坏性迁移清本地库）。
- **LLM 文案默认走模板**：单机版无服务端默认 key，用户不填 LLM 三项即永远是确定性模板（行为正确、只是文案不"活"）。填了走 OpenAI 兼容端点，失败即时回落模板。
- **高德 ETA 与实况天气需用户自带 key**：未配置时通勤分钟一直是手填值（`modelVersion` 不带 `+ETA`），实况天气自动缺失回落（首页/响铃页只显示 Open-Meteo 预报，无"此刻"行）。高德 key 一把通吃 ETA 与实况（同一 Web 服务 key）。
- **桌面组件依赖系统后台策略**：WorkManager 周期任务在部分国产 ROM（ColorOS/MIUI 等）可能被推迟；组件还有 `updatePeriodMillis` 30 分钟兜底与手动刷新。
- **系统强停后的闹钟恢复**：ColorOS 的 `o-stop`/force-stop 会清掉 AlarmManager 布防并让包进入 stopped 状态，期间重启也不会重排（收不到 `BOOT_COMPLETED`）——见"可靠性链路"里的 `AlarmGuard`：下次打开 App 会立刻补回布防并提示去系统设置放行（2026-12-15 真机取证，此前连续两天未响的根因）。应用无法在被强停期间自行醒来，防复发仍需用户侧把 App 加入自启动/电池白名单；不以常驻后台作为方案。
- **ColorOS Hans 冻结/闹钟代理（2026-12-16 可重复实证）**：App 未退出也可能在退后台时被 `proxyAlarmsByUid` 接管；同一条精确 AlarmClock 的 requester 不变，但实际 whenElapsed 被推迟 259200000ms（3 天），回前台 `unproxyAlarmsByUid` 后恢复。deviceidle 白名单未阻止该行为；`AlarmGuard` 的打开重排与强停提示不解决这层代理。启用「完全允许后台行为」后，短时后台/锁屏抽查未再观察到延后，一次锁屏测试也触发了响铃服务和闹钟音频请求；仍需人耳确认与跨夜长时验收，建议保留系统时钟备份。
- **首页主动拉天气**：进入首页会拉一次 Open-Meteo（失败静默回落缓存），首次加载比纯读缓存慢约 1-2s。
- ~~时钟偏差学习~~ **已移除**：原实现从服务器响应 `Date` 头学习偏移，单机版无服务器响应头，改为直接用本机时间；`OccurredAtSanitizer` 兜底自愈逻辑保留。

### 已实装但有限制

- **行为学习与个人晨间统计**：起床延迟 SHRINK_V1（≥5 有效样本生效）+ 准备时长比率 PREP_SHRINK_V1（≥5 样本生效），首页显示校准提示；统计页展示本周准时率、闹钟调整/建议采纳情况、贪睡次数，以及有完整事件记录时的响铃到关闭、准备与通勤平均时长；可进入晨间记录页按日期（全部/7天/30天/自定义）、闹钟与结果筛选历史。统计与明细均只读本机已有记录，样本不足显示「暂无」；`alarm_rule` 无历史版本，历史样本按闹钟"当前"设定折算。通勤时长仍以手填为主（ETA 生效时除外）。
- **重复日快捷 + 法定节假日感知（2026-12-11 起）**：编辑页重复区有"工作日/周末/每天"三枚快捷 Chip。"工作日"= 周一~五 + 法定节假日感知（内置 2026/2027 国办公告数据：春节国庆等假期当天不响、调休补班的周六日照响）；手动改动任一周几即退回字面语义。内置表覆盖到 2027 年，**超出年份降级为字面周一~五**（编辑页会提示），每年 11 月国办发布次年安排后需随版本补一年数据；编辑页另有"刷新节假日"手动按钮可在线拉最新数据（数据源 NateScarlet/holiday-cn，每日抓取国办公告；失败零影响、继续用现有表）。
- **WiFi 判出门/到达**：关闹钟后自动检测离家/到达，为行为学习采集样本。依赖精确定位权限；无权限时检测不启动，手动打卡照常。2026-12-18 补强了深睡补偿：宽限期用单调时钟计算，到达回调结束服务前会补结算离家事件；目的地到达在 LOST 状态下可直接确认出门，短于 45 秒时以断连锚点记出门时间，宽限期已满则仍按 45 秒到点记时。网络回调与计时任务统一投递到主线程，事件落库串行化。2026-12-18 验证：Android 全量单测 358 项通过、`assembleDebug` 成功；新版 APK 保留数据安装到一加 NE2210（Android 16），主界面启动未见崩溃。出门跟踪服务与真实 WiFi 事件链路尚未触发验证；ColorOS 的目的地 `WifiNetworkSpecifier` 回调行为仍待测试，通勤样本需同时有出门和到达事件。
- **考勤打卡到达时间三来源（2026-12-31）**：① 企业微信/钉钉/飞书 BYOK 自动同步（设置页三张卡片，需公司管理员建自建应用并开考勤权限；未配置零网络）；② 「我的 → 导入打卡时间（考勤导出）」手动导入 CSV/文本（一列「打卡时间」，如 `2026-12-31 08:41`，格式容错 + UTF-8/GBK 自适应）；③ WiFi 到达检测。三者谁先到用谁（同日已执行计划的 arrivedAt 只写一次），映射 `USER_ARRIVED` → 通勤校准（COMMUTE_SHRINK_V1，≥5 样本生效）。真机已用导入路径验证通勤样本积累（4 天 → sampleCount=4）。
- **企业微信打卡到达校准（2026-12-31 实装，待凭据验证）**：设置页「企业微信打卡」BYOK 卡片（corpid + secret + userid），`AttendanceSyncWorker` 每 3 小时拉当日最早上班打卡，映射为当天已执行计划的 `USER_ARRIVED` → 通勤校准；与 WiFi 到达检测互为兜底（谁先来用谁）。**需企业管理员建自建应用并开「打卡数据」权限**——凭据未配置时该链路安静不启用（零网络），WiFi 检测照旧。钉钉/飞书已留 `AttendanceEndpoint` 接口扩展位，未实装。
- **通勤校准（COMMUTE_SHRINK_V1）比率按手填设定校准**：样本分母取闹钟当前手填通勤分钟（非历史样本期的 ETA 快照，逐计划回放复杂度不成比例），消费时比率乘在"手填或 ETA"的合并基数上——ETA 分支隐含同向偏差假设（手填基数学得的慢偏移乘到 ETA 上方向正确）。该口径留待真机数据积累后迭代；WiFi 判出门/到达整链路**待真机验证**。
- **穿搭与出行提示**：`OutfitAdvisor` 纯函数给出「成套一行」（上装 · 下装 · 鞋）+ 分层结构（贴身层/中间层/外层，仅需叠穿的档位输出）+ 蒲福风级 8 档 + 降水 3 档 + 紫外线/湿度提示；档位对齐《穿衣气象指数》/和风天气的 8 级等级词（炎热/热/舒适/较舒适/较冷/冷/寒冷/严寒）；`start_date` 前移一天一次拉 48 小时，差值 ≥2℃ 时给「比昨天冷/暖 X℃」；设置里选了常穿主色时尾部追加配色建议（ColorHarmony 规则表）；卡片另有「为什么这样穿」理由行（`OutfitReasoner` 模板理由打底，配 BYOK LLM 时锁事实润色，失败回落模板）。天气快照只存晨间 05:00–10:00 聚合值，**未做「白天最高 vs 早晚最低」的时段温差与晚归提示**（需给快照加全天字段，属 Room v8 破坏性迁移，留待二期）。
- **日历接入**：编辑页"从日历导入"读明日首个非全天事件；多日历账户选择、后台自动读取为规划。
- **"预估明早计划"在单机版已不落库**：直接调本地引擎预览（`wiring.preview`），不会留下闹钟记录；服务端形态下仍是"保存后预览"（先建闹钟再查），两套行为不一致。
- **BYOK 加密**：key 存 EncryptedSharedPreferences（Keystore AES-256-GCM）；加密库初始化失败会降级明文存储（可用性优先）。凭据连通性校验、多凭据轮换为规划。
- **天气缓存与共享**：2h TTL，按 city + 晨间窗口键控；主动刷新会先作废旧快照以看到最新预报。

### 明确不做

- iOS、FCM 推送、多设备协同——避免误起炉灶。

## 历史版本

- `5a510ed`：初版实现（Spring Boot 规则引擎 + Flutter 客户端），已于工作区删除、仅存于 git 历史，供对照。
