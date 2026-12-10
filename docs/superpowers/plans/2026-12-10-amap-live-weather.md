# 高德实况天气接入 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 双端接入高德实况天气（`/v3/weather/weatherInfo?extensions=base`），在首页/响铃页/晨间简报展示"此刻天气"，Open-Meteo 预报链路与决策引擎完全不动。

**Architecture:** 城市名 → 现有 geocode 提取 `adcode` → weatherInfo 拿实况 → 30 分钟 TTL 缓存（后端 MySQL `live_weather_cache` / Android Room `live_weather_snapshot`）→ UI 展示。key 复用 BYOK 解析链；全链路静默降级。

**Tech Stack:** Spring Boot 3.3（Jackson `JsonNode`、Spring Data JPA、Flyway V6）/ Android Java 17（OkHttp、Gson、Room v11→v12）。

**Spec:** `docs/superpowers/specs/2026-12-10-amap-live-weather-design.md`

## Global Constraints

- 实况链路任何失败 → `Optional.empty()` / null，绝不抛出、绝不影响闹钟主链路（"AI 可以失败，闹钟不能"）。
- key 空白（BYOK 未配置）时直接返回 empty，不发网络请求。
- 高德真实响应数字字段是字符串（"18"）；解析须兼容字符串与数字两种（沿用 `positiveInt` 的坑注）。
- 解析器纯函数、确定性，测试用字面 JSON 夹具直接断言；测试风格纯 JUnit5 + AssertJ，不引入 Mockito/Spring 上下文。
- 后端 Maven 一律 `mvn -s /Users/jefferywang/Applications/apache-maven-3.9.16/conf/settings-shucheng.xml`。
- Android Room 迁移是破坏性的（升 version 清本地库，已知且接受）。
- 注释与 UI 文案中文。
- 分支：`feature/20261210-amap-live-weather-wangjh`（从 `origin/master` 切出，见用户全局备注）。
- 后端实体/缓存镜像 `TrafficSnapshot` 模式；DTO 风格沿用 `MorningContextService` 的 record。

## Review Focus

- **key 非"Web 服务"类型**：高德返回 status=0/infocode≠10000 → 解析必须 empty 而非半解析。
- **lives 为空数组或字段缺失**（小 adcode 无实况）：解析返回 empty，UI 回落预报摘要，不显示乱字段。
- **adcode 缓存后城市改了**：缓存键为 city 字符串，换城自然 miss 重新 geocode，不会串城。
- **30 分钟 TTL 判定用 `expiresAt > now`**（镜像 `findFresh` 语义），不要用 `observedAt`。
- **响铃页在主线程**：实况查询必须在已有的后台线程路径内执行，不得新增主线程网络。

（以上 1、2 由 Task 2/4 的解析测试覆盖；3、4 由 Task 3/5 的缓存查询语义覆盖；5 由 Task 6 的接线位置约束覆盖。）

---

### Task 1: 后端 — 解析器扩展（extractAdcode + parseLiveWeather）

**Files:**
- Modify: `backend/src/main/java/com/wjh/wakewise/domain/travel/AmapResponseParser.java`
- Test: `backend/src/test/java/com/wjh/wakewise/domain/travel/AmapResponseParserTest.java`

**Interfaces:**
- Consumes: 现有 `JsonNode`、`Optional` 风格。
- Produces:
  - `public static Optional<String> extractAdcode(JsonNode root)` — geocode 响应取 `geocodes[0].adcode`；
  - `public static Optional<LiveWeather> parseLiveWeather(JsonNode root)`；
  - `public record LiveWeather(String temperatureC, String weather, String humidity, String windDirection, String windPower, String reportTime)` — 嵌套于 `AmapResponseParser`，字段全 String（高德原样字符串，展示层直接用）。

- [ ] **Step 1: 写失败测试**（追加进 `AmapResponseParserTest`）

```java
@Test
void adcodeExtractsFromGeocodeResponse() {
    var root = json("""
            {"status":"1","info":"OK","geocodes":[
              {"location":"120.16,30.28","adcode":"330106"}]}
            """);
    assertThat(AmapResponseParser.extractAdcode(root)).contains("330106");
}

@Test
void adcodeEmptyOrFailedReturnsEmpty() {
    assertThat(AmapResponseParser.extractAdcode(json("{\"status\":\"0\",\"geocodes\":[]}"))).isEmpty();
    assertThat(AmapResponseParser.extractAdcode(json("{\"status\":\"1\",\"geocodes\":[]}"))).isEmpty();
    assertThat(AmapResponseParser.extractAdcode(json("{\"status\":\"1\",\"geocodes\":[{\"location\":\"120.1,30.2\"}]}"))).isEmpty();
}

@Test
void liveWeatherParsesLivesZero() {
    var root = json("""
            {"status":"1","count":"1","info":"OK","infocode":"10000","lives":[
              {"province":"浙江","city":"杭州","adcode":"330106",
               "weather":"小雨","temperature":"5",
               "winddirection":"东北","windpower":"≤3",
               "humidity":"87","reporttime":"2026-12-10 06:32:18"}]}
            """);
    var live = AmapResponseParser.parseLiveWeather(root);
    assertThat(live).isPresent();
    assertThat(live.get().temperatureC()).isEqualTo("5");
    assertThat(live.get().weather()).isEqualTo("小雨");
    assertThat(live.get().humidity()).isEqualTo("87");
}

@Test
void liveWeatherFailedOrEmptyReturnsEmpty() {
    // status=0（key 非法/类型错误）、lives 空数组、缺字段、null root 全部 empty
    assertThat(AmapResponseParser.parseLiveWeather(
            json("{\"status\":\"0\",\"info\":\"INVALID_USER_KEY\",\"lives\":[]}"))).isEmpty();
    assertThat(AmapResponseParser.parseLiveWeather(
            json("{\"status\":\"1\",\"lives\":[]}"))).isEmpty();
    assertThat(AmapResponseParser.parseLiveWeather(
            json("{\"status\":\"1\",\"lives\":[{\"weather\":\"小雨\"}]}"))).isEmpty();
    assertThat(AmapResponseParser.parseLiveWeather(null)).isEmpty();
}
```

- [ ] **Step 2: 跑测试确认失败**（新方法不存在）

Run: `cd backend && mvn -s <settings> test -Dtest=AmapResponseParserTest`
Expected: 编译失败（`extractAdcode`/`parseLiveWeather`/`LiveWeather` 不存在）

- [ ] **Step 3: 实现两个纯函数**

在 `AmapResponseParser` 内实现：`extractAdcode` 镜像 `extractGeocode`（取 `geocodes[0].adcode`，status=="1" 且非空白）；`parseLiveWeather` 校验 status=="1" → `lives[0]` → 五个字段（weather/temperature/humidity/winddirection/windpower）任一缺失或空白返回 empty，reporttime 缺失容忍为 null。`LiveWeather` record 嵌套定义。

- [ ] **Step 4: 跑测试确认通过**

Run: `cd backend && mvn -s <settings> test -Dtest=AmapResponseParserTest`
Expected: PASS（全部用例）

- [ ] **Step 5: 提交**

```bash
git add backend/src/main/java/com/wjh/wakewise/domain/travel/AmapResponseParser.java \
        backend/src/test/java/com/wjh/wakewise/domain/travel/AmapResponseParserTest.java
git commit -m "feat(weather): 高德实况/ adcode 解析纯函数"
```

---

### Task 2: 后端 — AmapClient.liveWeather + LiveWeatherService + V6 迁移

**Files:**
- Modify: `backend/src/main/java/com/wjh/wakewise/domain/travel/AmapClient.java`
- Create: `backend/src/main/java/com/wjh/wakewise/domain/weather/LiveWeatherSnapshot.java`
- Create: `backend/src/main/java/com/wjh/wakewise/domain/weather/LiveWeatherSnapshotRepository.java`
- Create: `backend/src/main/java/com/wjh/wakewise/domain/weather/LiveWeatherService.java`
- Create: `backend/src/main/resources/db/migration/V6__live_weather_cache.sql`
- Test: `backend/src/test/java/com/wjh/wakewise/domain/weather/LiveWeatherServiceTest.java`

**Interfaces:**
- Consumes: Task 1 的 `AmapResponseParser.extractAdcode` / `parseLiveWeather` / `AmapResponseParser.LiveWeather`；现有 `AmapClient.geocode(address, key)`、`CredentialService.AmapAccess`。
- Produces:
  - `AmapClient`: `public Optional<AmapResponseParser.LiveWeather> liveWeather(String adcode, String key)`；
  - `LiveWeatherService`: `public Optional<AmapResponseParser.LiveWeather> getLive(UserAccount user, CredentialService.AmapAccess access)`（后续 Task 3 的唯一消费入口）；
  - Repository 方法 `Optional<LiveWeatherSnapshot> findFirstByCityAndExpiresAtAfterOrderByObservedAtDesc(String city, Instant now)`。

- [ ] **Step 1: 写失败测试** `LiveWeatherServiceTest`（纯 JUnit + 内存桩，不引 Mockito）

`LiveWeatherService` 构造器依赖收窄为可测端口：`(LiveWeatherSnapshotRepository repository, AmapClient amapClient)`。测试子类化/桩：内存 `LiveWeatherSnapshotRepository`（Map 实现）+ `AmapClient` 桩（`liveWeather` 按注入返回，geocode 返回固定坐标响应不做——service 走 adcode 缓存列优先）。用例：

```java
// 1. key 空白：直接 empty，不触网络（桩计数为 0）
// 2. 缓存命中（expiresAt > now）：返回缓存值，不调 AmapClient（桩计数 0）
// 3. 缓存过期：调 weatherInfo（桩返回 live），落新缓存（expiresAt = now+30min），返回值正确
// 4. weatherInfo 失败（桩 empty）：返回 empty，旧缓存行不误删
// 5. adcode 为空时调 geocode 链取码（桩 geocode 返回带 adcode 的响应）再查天气
```

- [ ] **Step 2: 跑测试确认失败**

Run: `cd backend && mvn -s <settings> test -Dtest=LiveWeatherServiceTest`
Expected: 编译失败（类不存在）

- [ ] **Step 3: 实现**

`AmapClient.liveWeather`：镜像 `geocode` 的 URL 构造（`https://restapi.amap.com/v3/weather/weatherInfo`，参数 key/city/`extensions=base`）+ `parseLiveWeather`。`LiveWeatherSnapshot` 实体镜像 `TrafficSnapshot`（id `@Column(length=26)`、city、adcode `length=8`、weather/temperatureC/humidity/windDirection/windPower `length=16`、observedAt/expiresAt；`@PrePersist` 不设 id——由 service 用 `Ids.newId()`，与 TrafficSnapshot 一致）。`V6__live_weather_cache.sql` 建表 + `KEY idx_live_weather (city, expires_at)`。`LiveWeatherService.getLive` 流程：access 不可用→empty；city 空白→empty；查缓存（`findFirstByCityAndExpiresAtAfter...`）命中→返回；未命中→ adcode 取（snapshot 无行则 `AmapClient.geocode(user.getCity(), key)` + `extractAdcode`；geocode 失败→empty）→ `liveWeather(adcode, key)` → 落缓存（TTL 30 分钟）→ 返回。整个方法体 try-catch 包裹 `log.warn` 返回 empty。

- [ ] **Step 4: 跑测试确认通过**（并跑全量后端测试防回归）

Run: `cd backend && mvn -s <settings> test`
Expected: PASS（含 Task 1 与既有全部测试）

- [ ] **Step 5: 提交**

```bash
git add backend/src/main/java/com/wjh/wakewise/domain/weather/ \
        backend/src/main/java/com/wjh/wakewise/domain/travel/AmapClient.java \
        backend/src/main/resources/db/migration/V6__live_weather_cache.sql \
        backend/src/test/java/com/wjh/wakewise/domain/weather/LiveWeatherServiceTest.java
git commit -m "feat(weather): 高德实况服务（30min TTL 缓存 + V6 迁移）"
```

---

### Task 3: 后端 — 晨间简报注入 LiveWeatherView

**Files:**
- Modify: `backend/src/main/java/com/wjh/wakewise/domain/morning/MorningContextService.java`

**Interfaces:**
- Consumes: Task 2 的 `LiveWeatherService.getLive(UserAccount, AmapAccess)`（依赖注入进构造器）。
- Produces: `MorningContextView` 新增字段 `LiveWeatherView liveWeather`（record：`String summary, String reportTime`，summary 形如 `"现在 5°C · 小雨 · 湿度 87%"`；不可用为 null）。

- [ ] **Step 1: 写失败测试**（`MorningContextService` 现无直接单测——本任务为纯展示组装，最小验证用一条 slice 断言；若引入 Spring 上下文违反项目测试纪律，则以 `LiveWeatherView` 组装函数抽出为静态纯函数 `formatLive(AmapResponseParser.LiveWeather)` 并单测之）

测试（新建 `backend/src/test/java/com/wjh/wakewise/domain/morning/LiveWeatherViewFormatTest.java`）：

```java
@Test
void formatLiveComposesSummary() {
    var live = new AmapResponseParser.LiveWeather("5", "小雨", "87", "东北", "≤3", "2026-12-10 06:32:18");
    assertThat(MorningContextService.formatLive(live)).isEqualTo("现在 5°C · 小雨 · 湿度 87%");
}

@Test
void formatLiveNullReturnsNull() {
    assertThat(MorningContextService.formatLive(null)).isNull();
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `cd backend && mvn -s <settings> test -Dtest=LiveWeatherViewFormatTest`
Expected: 编译失败（`formatLive` 不存在）

- [ ] **Step 3: 实现**

`MorningContextService` 构造器加 `LiveWeatherService` 参数；`forUser` 末段（`weatherService.getMorningRisk` 附近）调 `liveWeatherService.getLive(user, amapAccess)`（`amapAccess` 已在循环前解析，直接复用），`formatLive` 静态纯函数生成摘要，塞进 `MorningContextView` 新字段。

- [ ] **Step 4: 跑全量后端测试确认通过**

Run: `cd backend && mvn -s <settings> test`
Expected: PASS

- [ ] **Step 5: 提交**

```bash
git add backend/src/main/java/com/wjh/wakewise/domain/morning/MorningContextService.java \
        backend/src/test/java/com/wjh/wakewise/domain/morning/LiveWeatherViewFormatTest.java
git commit -m "feat(morning): 晨间简报展示高德实况天气"
```

---

### Task 4: Android — 解析器与客户端镜像

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/core/travel/AmapResponseParser.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/core/travel/AmapClient.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/core/travel/AmapResponseParserTest.java`

**Interfaces:**
- Consumes: Gson `JsonObject`/`JsonElement` 风格（现有文件）。
- Produces:
  - `AmapResponseParser`: `static Optional<String> extractAdcode(JsonObject root)`、`static Optional<LiveWeather> parseLiveWeather(JsonObject root)`、`static final class LiveWeather`（字段与后端 record 同名：temperatureC/weather/humidity/windDirection/windPower/reportTime，String）；
  - `AmapClient`: `public Optional<AmapResponseParser.LiveWeather> liveWeather(String adcode, String key)`。

- [ ] **Step 1: 写失败测试**（追加进现有 `AmapResponseParserTest`，Gson `JsonParser.parseString` 夹具，用例对齐 Task 1 的四个场景）

```java
@Test
void adcodeExtractsFromGeocodeResponse() { /* {"status":"1","geocodes":[{"adcode":"330106",...}]} → contains("330106") */ }
@Test
void adcodeEmptyOrFailedReturnsEmpty() { /* status=0 / 空数组 / 缺 adcode → empty */ }
@Test
void liveWeatherParsesLivesZero() { /* 小雨/5/87 → 字段断言 */ }
@Test
void liveWeatherFailedOrEmptyReturnsEmpty() { /* status=0 / lives 空 / 缺字段 / null → empty */ }
```

- [ ] **Step 2: 跑测试确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests 'com.wjh.wakewise.core.travel.AmapResponseParserTest'`
Expected: 编译失败

- [ ] **Step 3: 实现**（语义与后端逐字节对齐；`liveWeather` 镜像 `geocode` 的 HttpUrl 构造 + execute）

- [ ] **Step 4: 跑测试确认通过**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests 'com.wjh.wakewise.core.travel.AmapResponseParserTest'`
Expected: PASS

- [ ] **Step 5: 提交**

```bash
git add android/app/src/main/java/com/wjh/wakewise/core/travel/AmapResponseParser.java \
        android/app/src/main/java/com/wjh/wakewise/core/travel/AmapClient.java \
        android/app/src/test/java/com/wjh/wakewise/core/travel/AmapResponseParserTest.java
git commit -m "feat(weather): Android 端高德实况/ adcode 解析与客户端"
```

---

### Task 5: Android — Room 实体 + CachedLiveWeatherSource

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/data/local/LiveWeatherSnapshotEntity.java`
- Create: `android/app/src/main/java/com/wjh/wakewise/data/local/LiveWeatherSnapshotDao.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/LocalAlarmStore.java`（version 11→12，注册实体与 DAO）
- Create: `android/app/src/main/java/com/wjh/wakewise/domain/CachedLiveWeatherSource.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/domain/CachedLiveWeatherSourceTest.java`

**Interfaces:**
- Consumes: Task 4 的 `AmapClient.liveWeather` / `AmapResponseParser.extractAdcode` / `LiveWeather`；Room 模式参照 `TrafficSnapshotEntity`/`TrafficSnapshotDao`（字段 public、epochMilli long）。
- Produces: `CachedLiveWeatherSource.get(UserProfile user, String amapKey)` → `Optional<AmapResponseParser.LiveWeather>`（`LocalMorningBrief` 装配入口，Task 6 消费）。Room 库 version 12（破坏性迁移，清库已知接受）。

- [ ] **Step 1: 写失败测试** `CachedLiveWeatherSourceTest`（镜像 `CachedEtaSource` 的测试手法：桩 `LocalAlarmStore`/DAO 内存实现 + 桩 `AmapClient`）

用例（对齐 Task 2 的五个场景）：key 空白不触网 / 缓存命中不触网 / 过期重拉落缓存 / 失败回落 empty / 无 adcode 先 geocode。

- [ ] **Step 2: 跑测试确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest --tests 'com.wjh.wakewise.domain.CachedLiveWeatherSourceTest'`
Expected: 编译失败

- [ ] **Step 3: 实现**

`LiveWeatherSnapshotEntity` 镜像 `TrafficSnapshotEntity`（public 字段：id、city、adcode、weather、temperatureC、humidity、windDirection、windPower、observedAt、expiresAt、createdAt，全 epochMilli long）。DAO：`@Query("SELECT * FROM live_weather_snapshot WHERE city = :city AND expiresAt > :now ORDER BY observedAt DESC LIMIT 1")` + `insert`。`LocalAlarmStore` version 12、entities 注册、`liveWeatherSnapshotDao()`。`CachedLiveWeatherSource.get`：镜像 `CachedEtaSource.estimate` 的守卫序（key 空白→empty；缓存命中→转 `LiveWeather`；miss→ geocode 取 adcode（城市无缓存时）→ `liveWeather` → 落缓存 TTL 30min → 返回）；整体 try-catch 返回 empty。注意：geocode 调用同线程，调用方已在工作线程（与 CachedEtaSource 同一约束）。

- [ ] **Step 4: 跑测试确认通过**（并跑相关模块测试）

Run: `cd android && ./gradlew :app:testDebugUnitTest`
Expected: PASS

- [ ] **Step 5: 提交**

```bash
git add android/app/src/main/java/com/wjh/wakewise/data/local/LiveWeatherSnapshotEntity.java \
        android/app/src/main/java/com/wjh/wakewise/data/local/LiveWeatherSnapshotDao.java \
        android/app/src/main/java/com/wjh/wakewise/data/LocalAlarmStore.java \
        android/app/src/main/java/com/wjh/wakewise/domain/CachedLiveWeatherSource.java \
        android/app/src/test/java/com/wjh/wakewise/domain/CachedLiveWeatherSourceTest.java
git commit -m "feat(weather): Android Room 实况快照缓存（v12 破坏性迁移）"
```

---

### Task 6: Android — LocalMorningBrief 装配与双 UI 展示

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/LocalDtos.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/domain/LocalMorningBrief.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/ui/HomeFragment.java:268-290`
- Modify: `android/app/src/main/java/com/wjh/wakewise/ui/AlarmRingActivity.java:170-180`
- Test: 复用既有 `LocalMorningBrief` 相关测试模式（如有）；无则纯装配函数抽出单测。

**Interfaces:**
- Consumes: Task 5 的 `CachedLiveWeatherSource.get(UserProfile, String)`；`Wiring.byok.amapKey()`（参照 `AlarmEditFragment:303` 的取 key 手法）。
- Produces: `MorningContextDto` 新字段 `public LiveWeatherDto liveWeather;`（`LocalDtos` 内新增 `LiveWeatherDto { public String summary; }`，summary 中文形如 `"现在 5°C · 小雨 · 湿度 87%"`）。

- [ ] **Step 1: 写失败测试**（`LocalMorningBrief` 的装配若已有测试类则追加用例：实况成功→dto.liveWeather.summary 正确；实况失败→dto.liveWeather 为 null，其余字段不受影响。无现成测试类则把 summary 组装抽为 `LocalDtos.LiveWeatherDto.of(LiveWeather)` 静态纯函数并单测两个场景。）

- [ ] **Step 2: 跑测试确认失败**

Run: `cd android && ./gradlew :app:testDebugUnitTest`
Expected: 新用例编译失败或断言失败

- [ ] **Step 3: 实现**

`LocalMorningBrief.build`：在天气段（`pullWeather`/`fillWeather` 之后、UI 渲染前）调 `cachedLiveWeatherSource.get(user, wiring.byok.amapKey())`，成功则 `dto.liveWeather = LiveWeatherDto.of(live)`，失败 null。注意 `build` 本身在后台线程（调用方 executor），实况查询可同步执行。`HomeFragment` 天气明细行首段（`txtWeatherDetail` 拼接处）若 `liveWeather != null` 则 `detail.insert(0, summary + "\n")` 式前缀（实况在前、预报明细在后）。`AlarmRingActivity.renderBrief`：天气行 `brief.liveWeather != null` 时优先用 `liveWeather.summary`，缺失回落现有 `brief.weather.summary`。

- [ ] **Step 4: 跑全量单测 + assembleDebug**

Run: `cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: PASS / BUILD SUCCESSFUL

- [ ] **Step 5: 提交**

```bash
git add android/app/src/main/java/com/wjh/wakewise/data/LocalDtos.java \
        android/app/src/main/java/com/wjh/wakewise/domain/LocalMorningBrief.java \
        android/app/src/main/java/com/wjh/wakewise/ui/HomeFragment.java \
        android/app/src/main/java/com/wjh/wakewise/ui/AlarmRingActivity.java
git commit -m "feat(ui): 首页与响铃页展示高德实况天气"
```

---

### Task 7: 文档同步 + TODO 看板

**Files:**
- Modify: `TODO.md`（新增条目 `[x]` 含提交号）
- Modify: `README.md`「已知限制（诚实清单）」（天气来源口径更新：实况走高德 BYOK、预报仍 Open-Meteo）
- Modify: `相关文档/WakeWise-简历与项目路演.md`「实现状态速览」表（同口径一行）

- [ ] **Step 1: 三处文档同步更新**（措辞照 CLAUDE.md 协作入口要求：不宣称未实装的东西；实况链路如实写"BYOK key 未配置时自动回落"）

- [ ] **Step 2: 提交**

```bash
git add TODO.md README.md 相关文档/WakeWise-简历与项目路演.md
git commit -m "docs: 同步高德实况天气接入口径"
```
