# 高德实况天气接入（Live Weather Enhancement）设计

日期：2026-12-10
状态：待批准

## 1. 意图与为什么

用户希望天气链路也用上高德（每月 5000 次免费配额）。排查确认：**全项目天气数据全部来自 Open-Meteo（无需 key），从未调用过高德天气接口**，所以高德控制台天气调用量为 0。

原始设想是"高德补气象预警"，但查阅高德官方文档后确认 `/v3/weather/weatherInfo` **没有预警字段**（alert/warning 不存在，深度气象能力需商务工单），该方案不成立。

高德天气真正独有的价值是**实况天气（extensions=base）**：
- 当前气温、天气现象（汉字）、湿度、风向风力，**每小时更新多次**；
- Open-Meteo 只有逐小时**预报**，没有"此刻"；
- 高德是国内源，在 Open-Meteo（境外服务）不可达时可作补充事实来源。

因此定位为：**实况增强**——Open-Meteo 继续管预报与决策，高德只负责"现在天气"的展示。

## 2. 目标 / 非目标 / 反目标

**目标**
1. 首页天气明细、响铃页简报、后端晨间简报中展示"此刻天气"（现在 X°C、天气现象、湿度/风力）。
2. 复用现有 BYOK 高德 key 与凭据解析链，不新增 key 配置项。
3. 高德实况失败时静默降级，界面回落现状，**绝不影响闹钟主链路**。

**非目标**
1. 不替换 Open-Meteo；决策引擎输入 `WeatherRisk` 的语义与来源不变。
2. 不改 `WeatherSnapshot` / `weather_cache` 的表结构与含义。
3. 不做气象预警（高德天气接口无此能力）；现有 `alertLevel`（Open-Meteo weather code ≥ 95）保持不变。
4. 不做双源交叉校验/投票（用户已选定不做）。

**反目标（即使技术可行也算失败）**
- 任何实况天气的失败导致闹钟不响、计划不评估或界面空白。
- 为了实况天气引入新的必填配置（key 缺失时必须整体静默）。

## 3. 约束

- 高德天气接口：`GET https://restapi.amap.com/v3/weather/weatherInfo?key=&city=<adcode>&extensions=base`
  - `city` 必须为 **adcode**（行政区划码），不是城市名或坐标；
  - 成功标志 `status=="1"`，数据在 `lives[0]`：`temperature` / `weather` / `humidity` / `winddirection` / `windpower` / `reporttime`；数字字段在真实响应里是**字符串**（与现有 `positiveInt` 同一坑）。
  - key 必须是"Web 服务"类型；非该类型会返回错误码而非数据。
- 高德地理编码响应 `geocodes[0].adcode` 可直接拿到 adcode——复用现有 geocode 调用即可，无需新增接口。
- 配额 5000 次/月；按 30 分钟 TTL、仅用户可见页面触发估算，用量 < 1000 次/月，余量充足。
- 工程姿态沿用现有约定：紧超时（3s/5s）、全异常 `Optional.empty()`、解析器纯函数可回放测试、中文注释。
- 后端与 Android 端同构移植（现有 AmapClient 也是双份镜像）。

## 4. 考虑过的方案

| 方案 | 说明 | 结论 |
|---|---|---|
| A 容灾备份 | 高德与 Open-Meteo 互为主备 | 弃：高德只有按天预报+实况，接不了逐小时决策输入，硬做主备会把决策链路改粗，风险大、收益低 |
| B 双源并记 | 两源都拉、都落库、字段并存做对比 | 弃（用户已选 C）：多一倍调用与存储，但高德预报颗粒度不足以做有价值的对比 |
| C 预警增强 | Open-Meteo 管预报，高德补气象预警 | 弃：**文档核实高德天气接口无预警字段** |
| **D 实况增强（选定）** | Open-Meteo 管预报与决策，高德只补"此刻天气"展示 | **采用**：改动面小、职责清晰、符合"AI 可以失败，闹钟不能" |

## 5. 设计（选定方案 D）

### 5.1 数据流

```
城市名 ──geocode（现有）──▶ adcode ──weatherInfo?extensions=base──▶ lives[0]
                                                                    │
                                              30 分钟缓存 ◀─────────┘
                                                                    │
              ┌───────────────────────────────┬─────────────────────┘
     后端 MorningContextService       Android LocalMorningBrief → HomeFragment / AlarmRingActivity
```

缓存键为 city；缓存行同时存 adcode，过期后重新 geocode 取码（每 30 分钟最多一次额外 geocode）。

### 5.2 后端改动

| 位置 | 改动 |
|---|---|
| `AmapClient` | 新增 `liveWeather(String adcode, String key)` → `Optional<LiveWeather>`；`LiveWeather` 记录 `temperatureC, weather, humidity, windDirection, windPower, reportTime`；key 空白直接 empty |
| `AmapResponseParser` | 新增两个纯函数：`extractAdcode(JsonNode)`（geocode 响应）、`parseLiveWeather(JsonNode)`（weatherInfo 响应，字符串数字兼容） |
| `LiveWeatherService`（新） | `getLive(UserAccount user, AmapAccess access)`：缓存（30min TTL）→ geocode 取 adcode → weatherInfo → 落缓存；任何失败返回 `Optional.empty()` |
| `V6__live_weather_cache.sql`（新） | `live_weather_cache(city, adcode, temperature_c, weather, humidity, wind_direction, wind_power, observed_at, expires_at, ...)`，索引 `(city, expires_at)` |
| `MorningContextService` | 简报组装处调用 `LiveWeatherService`，新增 `LiveWeatherView` 字段；失败为 null，序列化字段为空 |

### 5.3 Android 改动

| 位置 | 改动 |
|---|---|
| `core/travel/AmapClient` | 镜像 `liveWeather` |
| `core/travel/AmapResponseParser` | 镜像 `extractAdcode` / `parseLiveWeather` |
| `domain/CachedLiveWeatherSource`（新） | Room 表 `live_weather_snapshot`（Room 破坏性迁移，按项目既有约定接受清库）；30min TTL；失败静默 |
| `LocalMorningBrief` / `LocalDtos` | `MorningContextDto` 增加 `liveWeather`（可空） |
| `HomeFragment` | 天气明细行追加"现在 X°C · 天气现象"（实况为空则不追加） |
| `AlarmRingActivity` | 简报天气行优先展示实况温度，缺失回落预报摘要 |

### 5.4 缓存与配额

- TTL 30 分钟（高德实况每小时更新多次，30 分钟是新鲜度与配额的平衡点）。
- 仅用户进入首页/响铃/拉取晨间简报时触发，不在后台轮询。
- 预估：每人每天 5–20 次，月用量远低于 5000 次上限。

### 5.5 错误处理与降级

- key 空白 / 非 Web 服务 key / 网络失败 / 解析失败 → `Optional.empty()`，界面回落现状。
- 后端记录 `log.warn` 一条，不抛出；`MorningContextService` 整体 `@Transactional(readOnly)` 不受影响。
- 实况与决策解耦：`DecisionService` 与引擎完全不读实况。

### 5.6 测试

- `AmapResponseParser` 新增纯函数单测：正常响应、status=0、lives 缺字段、数字为字符串、空数组。
- `LiveWeatherService` 缓存命中/过期路径以纯 JUnit + 内存仓储桩验证（不引入 Mockito/Spring 上下文）。
- 手工验证：配置 BYOK key 后首页出现实况；清 key 后界面回落且无报错。

## 6. 遗留给实现者的决定

1. `LiveWeatherService` 是否另设全局开关（`wakewise.amap.live-weather-enabled`）——建议**不设**，key 存在即启用，减少配置面。
2. 首页实况的展示文案排版以现有 `txtWeatherDetail` 拼接风格为准，不新增布局资源。
3. 实现分支：`feature/20261210-amap-live-weather-wangjh`（从 `origin/master` 切出）。
