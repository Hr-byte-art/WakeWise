# 闹钟工作日快捷重复 + 节假日感知 + 手动刷新缓存 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 编辑页加"工作日/周末/每天"快捷 Chip；"工作日"语义感知中国法定节假日（假期跳过、调休补班照响），节假日表内置 2026/2027 官方数据、可手动在线刷新缓存。

**Architecture:** `ChinaHolidayCalendar` 纯函数（内置静态表 + Room 缓存 overrides 参数传入）；`Recurrence.nextOccurrence` 加 `holidayAware` 重载，4 个调用点切换；`Alarm`/`AlarmEntity` 加可空 `holidayAware` 列（Room v12→v13 非破坏迁移 + 新建 `holiday_cache` 表）；编辑页 Chip 行 + 提示行 + 刷新按钮（增强链路，失败零影响）。

**Tech Stack:** Android Java 17 + ViewBinding + Material3 Chip + Room + OkHttp3；测试 JUnit4 + AssertJ + MockWebServer（`app/src/test`，纯 JVM，无 Mockito）。

**Spec:** `docs/superpowers/specs/2026-12-11-workday-shortcut-holiday-design.md`

## Global Constraints

- 决策引擎纯函数、确定性、可回放：`ChinaHolidayCalendar` 无状态，缓存数据作参数注入（不持 Room 引用）。
- 增强链路纪律：在线刷新任何失败只 Toast + 继续用现有表，不进 `save()`/排程异常路径；缓存写入在后台线程直写（Room 后台线程无事务上下文，不存在 readOnly 丢写问题——见 memory 教训，别把写放进只读事务）。
- 注释与 UI 文案中文；测试纯 JUnit + AssertJ 行为断言。
- 测试命令统一：`cd android && ./gradlew test --tests "<pattern>"`；全量 `./gradlew test`（当前 254 全绿，收尾须保持）。
- 节假日数据只录核对过的官方口径（spec 内已附 2026〔2025〕7号、2027〔2026〕10号 全文要点，录入时逐条对照）。

## Review Focus

最可能咬人的五类输入/失效模式（每个都钉了测试）：

1. 跨年边界：2027-12-30（周四，已覆盖）建的工作日闹钟，2028-01-03（周一，未覆盖）必须照常触发——不能因表到边界就永不触发。→ Task 2 Step 1 用例 d。
2. 调休补班日的"非工作日集合"分支：holidayAware=true 且 days 不含周六时，补班周六仍要触发（这是语义核心，最易写反）。→ Task 2 Step 1 用例 c。
3. 缓存表半张/口径缺补班数据被写入：解析层宁可拒绝（返回 empty），不能让"只有放假日没有补班日"的数据进缓存——那会让工作日判断比不刷新更错。→ Task 5 Step 1 用例 3/4。
4. Chip 程序化 `setChecked` 误触发"手动改动→清 Chip"守卫：回填/点 Chip 时必须不把自己清掉。→ Task 6 Step 1 用例 5。
5. 旧行 `holidayAware=null` 与旧 7 天循环行为逐位一致：flag 关闭时 30 天循环不能改变任何既有结果（非空 day 集合 8 天内必命中，行为恒等）。→ Task 2 Step 1 用例 e。

---

### Task 1: ChinaHolidayCalendar 纯函数 + 内置 2026/2027 数据

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/core/alarm/ChinaHolidayCalendar.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/core/alarm/ChinaHolidayCalendarTest.java`

**Interfaces:**
- Produces:
  - `public enum DayType { HOLIDAY, SWAPPED_WORKDAY, NORMAL }`
  - `public static DayType typeOf(LocalDate date)` — 只查内置表
  - `public static DayType typeOf(LocalDate date, Map<LocalDate, DayType> overrides)` — 缓存覆盖优先（overrides 为 null/空 = 只查内置）
  - `public static boolean covers(LocalDate date)` — 内置表含该日期
  - `public static OptionalInt coveredThroughYear()` — 内置表覆盖的最大年份（提示文案用）
  - `public static Set<LocalDate> knownDates()` — 内置表全部日期（测试与拼接用）
- 无 Consumes（纯静态，零依赖）。

- [ ] **Step 1: 写失败测试**

```java
// ChinaHolidayCalendarTest.java —— 纯 AssertJ
// 1) 2026 已知日：2026-02-17 HOLIDAY（春节中段）；2026-02-14 SWAPPED_WORKDAY（春节补班周六）；
//    2026-02-16 HOLIDAY（假期中的周一）；2026-03-02（周一）NORMAL
// 2) 2027 已知日：2027-02-08 HOLIDAY（春节中段）；2027-01-31 SWAPPED_WORKDAY（周日补班）；
//    2027-09-15 HOLIDAY（中秋）；2027-10-09 SWAPPED_WORKDAY（周六补班）
// 3) 覆盖范围外：2028-05-01 → NORMAL；covers(2028-01-01) false
// 4) coveredThroughYear → 2027
// 5) overrides 优先：overrides 含 2028-01-01=HOLIDAY 时 typeOf 返回 HOLIDAY，
//    且同 map 里 2026-02-17 的内置值不受影响（缓存只覆盖自己有的日期）
// 6) overrides null 与空 map 行为一致（= 只查内置）
```

- [ ] **Step 2: 跑测试确认失败**

Run: `cd android && ./gradlew test --tests "com.wjh.wakewise.core.alarm.ChinaHolidayCalendarTest"`
Expected: 编译失败 `ChinaHolidayCalendar` 不存在。

- [ ] **Step 3: 实现 `ChinaHolidayCalendar`**

- 数据结构：`private static final Map<LocalDate, DayType> BUILTIN`（`Map.ofEntries` 静态初始化，日期逐条录入）。
- 录入清单（按 spec 核对过的官方原文，逐条对照不得凭记忆）：
  - 2026（〔2025〕7号）：HOLIDAY = 1/1~1/3、2/15~2/23、4/4~4/6、5/1~5/5、6/19~6/21、9/25~9/27、10/1~10/7；SWAPPED = 1/4(日)、2/14(六)、2/28(六)、5/9(六)、9/20(日)、10/10(六)。
  - 2027（〔2026〕10号）：HOLIDAY = 1/1~1/3、2/5~2/13、4/3~4/5、5/1~5/5、6/9、9/15、10/1~10/7；SWAPPED = 1/31(日)、2/14(日)、5/8(六)、9/26(日)、10/9(六)。
- `typeOf(date, overrides)`：`overrides != null ? overrides.getOrDefault(date, BUILTIN.getOrDefault(date, NORMAL)) : BUILTIN.getOrDefault(date, NORMAL)`。
- 实现后先自查一遍：把录入的日期与上方清单逐条 diff（少一天/错一天都会让排程静默错）。

- [ ] **Step 4: 跑测试确认通过**

Run: `cd android && ./gradlew test --tests "com.wjh.wakewise.core.alarm.ChinaHolidayCalendarTest"`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add android/app/src/main/java/com/wjh/wakewise/core/alarm/ChinaHolidayCalendar.java \
        android/app/src/test/java/com/wjh/wakewise/core/alarm/ChinaHolidayCalendarTest.java
git commit -m "feat(core): 中国法定节假日日历纯函数（内置2026/2027官方安排）"
```

---

### Task 2: Recurrence.nextOccurrence holidayAware 重载

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/core/alarm/Recurrence.java:45-60`
- Test: `android/app/src/test/java/com/wjh/wakewise/core/alarm/RecurrenceWorkdayTest.java`（新建）

**Interfaces:**
- Consumes: `ChinaHolidayCalendar.DayType`、`ChinaHolidayCalendar.typeOf(LocalDate, Map)`（Task 1）。
- Produces:
  - `public static Instant nextOccurrence(Set<DayOfWeek> days, Boolean holidayAware, LocalTime time, ZoneId zone, Instant after, Map<LocalDate, ChinaHolidayCalendar.DayType> holidayOverrides)`
  - 旧两参/三参签名保持不变且委托到新重载（`holidayAware=null`、overrides=null）——4 个既有调用点编译不受影响。
  - 语义：候选日须 `days.contains(dow)`；`holidayAware=true` 时另须 `typeOf != HOLIDAY`，且 `typeOf == SWAPPED_WORKDAY` 的日期无视 days 集合直接命中；循环上限 30 天（flag 开关两态下行为与旧逻辑恒等：非空 days 8 天内必中）。

- [ ] **Step 1: 写失败测试**

```java
// RecurrenceWorkdayTest.java —— 关键断言（时间一律显式 ZoneId "Asia/Shanghai"）
// 固定: DAYS_MO_FR = EnumSet.of(MO..FR), TIME 07:30, after = 2026-02-13T18:00+08:00（周五晚）
// a) 假期跳过: holidayAware=true → 2026-02-24（周二）07:30（2/14补班六不在days但不中？
//    注意: 2/14 是 SWAPPED_WORKDAY，holidayAware=true 时无视 days 直接命中 → 结果是 2/14 07:30！
//    （补班周六优先于下一个工作日——语义即"调休补班日视为工作日"，当天就该响）
// b) 字面回归: holidayAware=null → 2026-02-16（周一）07:30（假期中的周一照常，字面语义）
// c) 补班日触发: after=2026-09-18T18:00+08:00、days=EnumSet.range(MO,FR) → 9/20(日补班) 07:30
// d) 跨覆盖边界: after=2027-12-29T18:00、holidayAware=true → 2027-12-30（周四，覆盖内）
//    after=2027-12-31T18:00 → 2028-01-03（周一，表外降级字面）
// e) flag 全等: holidayAware=false/null 且 days 非空时，结果与旧 7 天循环逐位一致
//    （抽 5 组常规 case 跑双轨断言相等）
// f) 空表不炸: holidayAware=true、overrides=null（只用内置）行为正确
// g) 异常保留: days 为空集合 + holidayAware=true（非 null）→ 仍抛 IllegalArgumentException
//    （注意: parse(null/blank) 返回 allOf 是 Recurrence.parse 的既有行为，nextOccurrence
//     的空集合仅出现在直接传 EnumSet.noneOf 时——保留现有抛错路径）
```

- [ ] **Step 2: 跑测试确认失败**

Run: `cd android && ./gradlew test --tests "com.wjh.wakewise.core.alarm.RecurrenceWorkdayTest"`
Expected: 编译失败（重载不存在）。

- [ ] **Step 3: 实现重载**

- 旧签名委托新重载（`null, null` 尾参）。
- 新算法：`for i in 0..29` 遍历候选日；`DayType t = holidayAware ? typeOf(date, overrides) : null`；命中条件 `(days.contains(dow) && t != HOLIDAY) || (holidayAware && t == SWAPPED_WORKDAY)`；`!candidate.isAfter(after)` 跳过（保留现有边界语义：after 当天时刻之后才算）。找不到抛现有 `IllegalArgumentException("无法计算下一次触发时间")`。

- [ ] **Step 4: 跑测试 + 既有 RecurrenceTest 回归**

Run: `cd android && ./gradlew test --tests "com.wjh.wakewise.core.alarm.Recurrence*" --tests "com.wjh.wakewise.core.alarm.ChinaHolidayCalendarTest"`
Expected: 全 PASS。

- [ ] **Step 5: 提交**

```bash
git add android/app/src/main/java/com/wjh/wakewise/core/alarm/Recurrence.java \
        android/app/src/test/java/com/wjh/wakewise/core/alarm/RecurrenceWorkdayTest.java
git commit -m "feat(core): Recurrence 工作日语义重载（假期跳过/补班照响/30天窗口）"
```

---

### Task 3: Alarm 模型 + Room 实体 + v13 迁移

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/core/model/Alarm.java`（字段+getter/setter，跟现有 `recurrence` 的样式）
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/local/AlarmEntity.java:28` 附近（`public Boolean holidayAware;` + 注释）
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/local/CoreMappers.java:28-69`（`toEntity`/`toCore` 各加一行映射）
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/LocalAlarmStore.java`（version=13、实体清单加 `HolidayCacheEntity.class`、`addMigrations`、DAO 访问器）
- Create: `android/app/src/main/java/com/wjh/wakewise/data/local/HolidayCacheEntity.java`
- Create: `android/app/src/main/java/com/wjh/wakewise/data/local/HolidayCacheDao.java`

**Interfaces:**
- Consumes: 无（纯字段/表新增）。
- Produces:
  - `Alarm.getHolidayAware()/setHolidayAware(Boolean)`（null = 字面语义）。
  - `AlarmEntity.holidayAware`（public Boolean 字段，Room 映 INTEGER 可空列）。
  - `HolidayCacheEntity`：`@Entity(tableName = "holiday_cache")`，`@PrimaryKey public LocalDate date;` + `public String dayType;`（"HOLIDAY"/"SWAPPED_WORKDAY"）——镜像 `LiveWeatherSnapshotEntity` 的 public 字段风格。
  - `HolidayCacheDao`：
    - `@Query("SELECT * FROM holiday_cache") List<HolidayCacheEntity> listAll();`
    - `@Query("DELETE FROM holiday_cache WHERE date >= :from AND date <= :to") void deleteRange(LocalDate from, LocalDate to);`
    - `@Insert void insertAll(List<HolidayCacheEntity> rows);`
  - `LocalAlarmStore.holidayCacheDao()` 访问器；`Migration MIGRATION_12_13 = new Migration(12, 13) { migrate: ALTER TABLE alarms ADD COLUMN holidayAware INTEGER; CREATE TABLE holiday_cache(...) }`（建表 SQL 须与 `HolidayCacheEntity` 的生成 schema 一致——从 Room 生成的 `expected` 编译期校验拿不到（exportSchema=false），所以手写 SQL 后必须真机/模拟器跑一次装包验证（Task 7 收尾））。

- [ ] **Step 1: 改实体与映射，编译通过**

按 Interfaces 写全部字段/映射/DAO/实体清单/version=13/Migration。Migration 的 `CREATE TABLE` SQL：`CREATE TABLE IF NOT EXISTS holiday_cache (date TEXT NOT NULL, dayType TEXT NOT NULL, PRIMARY KEY(date))`（Room 对 LocalDate 列用 TEXT ISO 存，与 Entity 注解一致即可）。

- [ ] **Step 2: 编译 + 全量测试**

Run: `cd android && ./gradlew assembleDebug test`
Expected: 编译过、254+ 新增测试全绿（v13 破坏兜底只在运行时真迁移失败才触发，JVM 测试不碰库）。

- [ ] **Step 3: 提交**

```bash
git add android/app/src/main/java/com/wjh/wakewise/core/model/Alarm.java \
        android/app/src/main/java/com/wjh/wakewise/data/local/AlarmEntity.java \
        android/app/src/main/java/com/wjh/wakewise/data/local/CoreMappers.java \
        android/app/src/main/java/com/wjh/wakewise/data/local/HolidayCacheEntity.java \
        android/app/src/main/java/com/wjh/wakewise/data/local/HolidayCacheDao.java \
        android/app/src/main/java/com/wjh/wakewise/data/LocalAlarmStore.java
git commit -m "feat(data): holidayAware 列 + holiday_cache 表（Room v13 非破坏迁移）"
```

---

### Task 4: 排程调用点接入 holidayAware

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/sync/PlanSyncWorker.java:303-310`（`nextOccurrenceMillis`）
- Modify: `android/app/src/main/java/com/wjh/wakewise/domain/OfflineDecisionOrchestrator.java:168-169, 189-190, 227-228`（三处）
- Modify: `android/app/src/main/java/com/wjh/wakewise/domain/Wiring.java`（构造 orchestrator 时传入节假日数据源——见 Interfaces）
- Test: `android/app/src/test/java/com/wjh/wakewise/sync/HolidayAwareSchedulingTest.java`（新建，纯函数级）

**Interfaces:**
- Consumes: Task 2 的 `nextOccurrence(days, holidayAware, time, zone, after, overrides)`；Task 3 的 `holidayCacheDao()`。
- Produces:
  - `PlanSyncWorker.nextOccurrenceMillis(Alarm alarm)` 增加重载 `nextOccurrenceMillis(Alarm alarm, Map<LocalDate, ChinaHolidayCalendar.DayType> overrides)`（旧签名保留、内部传 null——供既有测试编译通过）；实现从 store 读缓存 overrides：新增包级静态方法 `static Map<LocalDate, ChinaHolidayCalendar.DayType> loadHolidayOverrides(LocalAlarmStore store)`（listAll → 转 Map，空表返回 null）。
  - `OfflineDecisionOrchestrator` 加构造字段 `private final HolidaySource holidaySource;`，新内部接口 `public interface HolidaySource { Map<LocalDate, ChinaHolidayCalendar.DayType> overrides(); }`（与既有 `EtaSource`/`ByokSource` 接口同款风格，构造参数追加）；三处 `nextOccurrence` 调用改为 `nextOccurrence(days, alarm.getHolidayAware(), time, zone, clock.now(), holidaySource.overrides())`。
  - `Wiring`：`holidaySource` 生产实现 = `() -> loadHolidayOverrides(db)`（每次调用现读，不做内存缓存——排程低频，读一次 Room 无所谓，避免缓存失效问题）。
  - 注意：`loadHolidayOverrides` 在 `store.inTx` 事务内被调用（orchestrator 路径）也没问题——它是纯读。

- [ ] **Step 1: 写失败测试**

```java
// HolidayAwareSchedulingTest.java —— 测 loadHolidayOverrides + 传参链路纯函数行为
// 1) Alarm holidayAware=true + WAKE_AT、after=2026-02-13T18:00 → nextOccurrenceMillis 等价时刻
//    = 2026-02-14T07:30+08:00（补班周六直接命中——钉死调用点确实把 flag 和 overrides 传进去了）
//    做法: 用假 store？不行，无 Mockito——改为直接测静态纯函数组合:
//    nextOccurrence(DAYS_MO_FR, true, 07:30, zone, after, null) 的返回（对 Task 2 的回归复测）
//    + loadHolidayOverrides 用 Room in-memory: Room.inMemoryDatabaseBuilder + Migration 测试
//      helper（androidx.room:room-testing 若无则手跑 runMigrationsAndValidate——检查 build.gradle，
//      没有依赖就纯手测 DAO 转换: 用 in-memory 建库 insert 三行 → listAll → 转换 Map 断言）
// 2) overrides 传入后 typeOf 生效: map 含 2028-01-01=HOLIDAY 时 after=2027-12-31T18:00
//    的结果从 2028-01-03 变为 2028-01-04（周一假期跳过）
```

- [ ] **Step 2: 跑测试确认失败**

Run: `cd android && ./gradlew test --tests "com.wjh.wakewise.sync.HolidayAwareSchedulingTest"`
Expected: 编译失败（重载/接口不存在）。

- [ ] **Step 3: 实现四处接入**

按 Interfaces 改。注意 `OfflineDecisionOrchestrator` 既有测试构造（若有测试直接 new orchestrator）需同步加参数——搜 `new OfflineDecisionOrchestrator(` 全仓核对，测试用 `() -> null` 假源。

- [ ] **Step 4: 跑全量测试**

Run: `cd android && ./gradlew test`
Expected: 全绿（既有 orchestrator 相关测试构造点已同步修）。

- [ ] **Step 5: 提交**

```bash
git add android/app/src/main/java/com/wjh/wakewise/sync/PlanSyncWorker.java \
        android/app/src/main/java/com/wjh/wakewise/domain/OfflineDecisionOrchestrator.java \
        android/app/src/main/java/com/wjh/wakewise/domain/Wiring.java \
        android/app/src/test/java/com/wjh/wakewise/sync/HolidayAwareSchedulingTest.java
git commit -m "feat(sync): 排程四调用点接入节假日感知（缓存overrides注入）"
```

---

### Task 5: 在线刷新链路（客户端 + 解析纯函数 + 缓存写入）

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/core/alarm/HolidayApiParser.java`
- Create: `android/app/src/main/java/com/wjh/wakewise/domain/HolidayTableRefresher.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/core/alarm/HolidayApiParserTest.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/domain/HolidayTableRefresherTest.java`（MockWebServer）

**Interfaces:**
- Consumes: Task 3 的 `HolidayCacheDao`；OkHttp（镜像 `AmapClient` 的用法）；MockWebServer（build.gradle 已有）。
- Produces:
  - `HolidayApiParser.parse(String json, int year)` → `Optional<YearData>`，其中 `record YearData(int year, Map<LocalDate, DayType> days)`。口径规则：每条记录须同时含放假日列表与补班日列表；**补班字段缺失或空 → 整年拒绝（empty）**；任何解析异常 → empty（不抛）。
  - `HolidayTableRefresher`：
    - 构造 `HolidayTableRefresher(HolidayCacheDao dao)`（生产）/ 包私有 `(dao, String baseUrl)`（测试注 MockWebServer url）。
    - `public RefreshResult refresh()`，`record RefreshResult(boolean ok, int updatedThroughYear, String message)`——工作线程调用（与 `CachedLiveWeatherSource` 同约束）；内部：请求 → 解析（当年 + 任何表外年份，至少请求当年）→ 成功后按年 deleteRange+insertAll 整年覆盖写 → 返回结果；任何失败返回 `ok=false` + 中文 message，**不写任何缓存**。
  - 数据源 URL：实现时核实选定（免费公共 API，如 `timor.tech` 中国节假日 API 的 `/api/holiday/year/{year}`，字段 `holiday.{ fest: [..], rest: [..] }` 口径先验证——fest=放假、rest 补班语义须与官方通知对得上；对不上就换源，宁可不发版此功能也不录错数据）。真机联网验证放 Task 7。

- [ ] **Step 1: 写失败测试（HolidayApiParserTest）**

```java
// 1) 正常 JSON（含 fest+rest 两年段）→ 解析出正确 Map（抽 2026 的 2/14 SWAPPED、2/17 HOLIDAY 验证）
// 2) 只有 fest 无 rest 字段 → Optional.empty()（口径不全拒绝）
// 3) rest 空数组 + 有调休日的年份 → empty（宁可不要）
//    ——注意: 官方确实存在无调休的年份（如 2027 全年调休日非空，但端午中秋不调休是节日级不调休，
//    年级 rest 列表仍非空；若 API 年级 rest 恒空说明口径对不上 → 同样 empty，双保险）
//    修正口径: rest 缺失/空 → 仅当该年 fest 中存在"周末日期被包含"时才判为口径失败？
//    不行——简化且安全: rest 字段缺失 → empty；rest 空数组 → 接受（该年真无调休）。
//    （把"rest 空=接受"钉进测试，避免把 2027 这类年份错误拒绝）
// 4) 坏 JSON → empty 不抛
// 5) 未知字段多余 → 正常忽略
```

- [ ] **Step 2: 写失败测试（HolidayTableRefresherTest）**

```java
// MockWebServer:
// 1) 200 + 正常 body → dao 里出现该年整段数据（in-memory Room）+ RefreshResult.ok=true
// 2) 500 → ok=false、缓存表保持空
// 3) 200 但口径缺 rest → ok=false、缓存表保持空（半张表不落库——Review Focus 3）
// 4) 超时/断连（MockWebDispatcher 或 socket failure）→ ok=false 不抛
// 5) 已有旧缓存行，刷新失败 → 旧行原样保留
```

- [ ] **Step 3: 跑测试确认失败**

Run: `cd android && ./gradlew test --tests "com.wjh.wakewise.core.alarm.HolidayApiParserTest" --tests "com.wjh.wakewise.domain.HolidayTableRefresherTest"`
Expected: 编译失败。

- [ ] **Step 4: 实现 Parser + Refresher**

- Parser 用 `org.json`（Android 平台库，测试可用 `json` 断言——注意纯 JVM 测试 `org.json` 不可用！Android 单测 classpath 缺它：改用 OkHttp 的 `okio` + 手写最小 JSON 提取，或引 `org.json:json:20240303` testImplementation。**实现时二选一并写进代码注释**；最稳妥：`testImplementation 'org.json:json:20240303'` + 主代码 `org.json`（Android runtime 自带），MockWebServer 测试里两者可用）。
- Refresher 镜像 `AmapClient` 的 OkHttp 调用（10s 超时、GET、失败 catch-all）；写入用 `deleteRange(year-01-01, year-12-31)` + `insertAll`，包在一个 `db.runInTransaction`（通过传入 `RoomDatabase` 或在 DAO 层用 `@Transaction` 默认方法——实现时选 DAO `@Transaction` 默认方法，最简）。

- [ ] **Step 5: 跑测试确认通过**

Run: `cd android && ./gradlew test --tests "com.wjh.wakewise.core.alarm.HolidayApiParserTest" --tests "com.wjh.wakewise.domain.HolidayTableRefresherTest"`
Expected: PASS。

- [ ] **Step 6: 提交**

```bash
git add android/app/src/main/java/com/wjh/wakewise/core/alarm/HolidayApiParser.java \
        android/app/src/main/java/com/wjh/wakewise/domain/HolidayTableRefresher.java \
        android/app/src/test/java/com/wjh/wakewise/core/alarm/HolidayApiParserTest.java \
        android/app/src/test/java/com/wjh/wakewise/domain/HolidayTableRefresherTest.java \
        android/app/build.gradle
git commit -m "feat(refresh): 节假日表在线刷新（口径校验拒绝半张表，整年覆盖写缓存）"
```

---

### Task 6: 编辑页 UI（Chip 行 + 提示行 + 刷新按钮 + 表单/回填）

**Files:**
- Modify: `android/app/src/main/res/layout/fragment_alarm_edit.xml:68-94`（`label_days` 与周几行之间插 Chip 行；周几行下加提示+刷新行）
- Modify: `android/app/src/main/res/values/strings.xml`（新文案）
- Create: `android/app/src/main/java/com/wjh/wakewise/ui/RepeatChipLogic.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/ui/RepeatChipLogicTest.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/ui/AlarmEditFragment.java`（接线）

**Interfaces:**
- Consumes: Task 1（coveredThroughYear）、Task 5（HolidayTableRefresher.refresh）、Task 3（Alarm.setHolidayAware）。
- Produces:
  - `RepeatChipLogic`（纯函数，镜像 `WifiScanFilter` 模式）：
    - `record State(EnumSet<DayOfWeek> days, Boolean holidayAware)`
    - `enum Quick { WORKDAY, WEEKEND, EVERYDAY }`
    - `static State apply(Quick quick)` — WORKDAY→MO~FR+true；WEEKEND→{SA,SU}+false；EVERYDAY→all+false
    - `static State onManualDayToggle(State current)` — `holidayAware=false`（days 由 UI 复选框自身管理）
    - `static Optional<Quick> detect(State current)` — 回填判定（WORKDAY 需 days==MO~FR 且 holidayAware true；WEEKEND/EVERYDAY 需 flag null/false）
    - `static boolean needsCoverageHint(State current, LocalDate today)` — holidayAware 且 `[today, today+30]` 有未覆盖日
  - `AlarmForm.holidayAware` 字段 + `buildForm()` 采集 + `toCore()` 写入。
  - ViewBinding 新 id：`chipGroupRepeat`（内含 `chipWorkday`/`chipWeekend`/`chipEveryday` 三枚 filter chip，`ChipGroup.checkable` + `singleSelection`）、`textHolidayHint`、`btnRefreshHoliday`。

- [ ] **Step 1: 写失败测试（RepeatChipLogicTest）**

```java
// 1) apply(WORKDAY) → days=MO~FR、holidayAware=TRUE
// 2) apply(WEEKEND) → {SA,SU}、null/false；apply(EVERYDAY) → all、false
// 3) onManualDayToggle: (MO~FR, true) → (MO~FR, false)——flag 掉、days 不动
// 4) detect: (MO~FR,true)→WORKDAY；(MO~FR,false)→empty（字面周一~五不显示工作日 Chip）
//    ({SA,SU},null)→WEEKEND；all→EVERYDAY；(MO,WE,false)→empty
// 5) 程序化设置守卫（Review Focus 4）: fragment 侧接线规则写不进纯函数测试，
//    钉接口契约: onManualDayToggle 只在用户点击时被调用（Fragment 用 OnClickListener 挂
//    复选框而非 OnCheckedChangeListener，或用重入 boolean 守卫——两者其一，代码注释说明）
// 6) needsCoverageHint: (MO~FR, true, today=2026-12-11) → false（30 天内 2027 已覆盖）
//    today=2027-12-15 → true（窗口进 2028 未覆盖）
```

- [ ] **Step 2: 跑测试确认失败**

Run: `cd android && ./gradlew test --tests "com.wjh.wakewise.ui.RepeatChipLogicTest"`
Expected: 编译失败。

- [ ] **Step 3: 实现 RepeatChipLogic 纯函数**

按 Interfaces 签名写。`needsCoverageHint` 实现：`i in 0..30` 遍历，任一天 `!ChinaHolidayCalendar.covers(date)` 且 `holidayAware` → true。**注意**：覆盖判定须合并缓存表——Fragment 接线时把"缓存年份列表"也算进覆盖（读 dao listAll 的年份集合与内置 coveredThroughYear 合并）。纯函数签名因此加参数：`needsCoverageHint(State, LocalDate today, Set<Integer> coveredYears)`。

- [ ] **Step 4: 布局 + strings + Fragment 接线**

- 布局：`label_days` 下方插 `<ChipGroup>`（三枚 `com.google.android.material.chip.Chip`，`style="@style/Widget.Material3.Chip.Filter"`，`checkable=true`，文本"工作日""周末""每天"）；周几 `HorizontalScrollView` 下加横向 `LinearLayout`：`textHolidayHint`（13sp，alpha 0.6，默认 `visibility=gone`）+ `btnRefreshHoliday`（Material 组件 `MaterialButton`，`style="@style/Widget.Material3.Button.TextButton"`，文本"刷新节假日"）。
- strings.xml：`chip_workday` 工作日、`chip_weekend` 周末、`chip_everyday` 每天、`holiday_hint_cover_until` 节假日规则覆盖至 %1$d 年，超出按周一~五处理、`holiday_refresh_ok` 已更新至 %1$d 年、`holiday_refresh_failed` 刷新失败，继续使用当前规则、`holiday_refreshing` 正在刷新…
- Fragment 接线（`onCreateView`）：
  - Chip 点击：`RepeatChipLogic.apply` → 程序化设 7 个复选框（**用重入守卫**：设前 `suppressDayListeners=true`，设完 false；复选框挂 `OnClickListener`（用户点击才回调，天然区分程序化 setChecked——选这条路，注释说明））→ 按 `needsCoverageHint` 切 `textHolidayHint` 可见性与文案。
  - 复选框 `OnClickListener`：调 `onManualDayToggle` 置 flag=false + 清 ChipGroup 勾选（`chipGroupRepeat.clearCheck()`）。
  - 刷新按钮：置 disabled + 文案"正在刷新…"→ `Async.run(() -> refresher.refresh())` → `Async.main`：恢复按钮、ok=true 更新提示文案 + Toast"已更新至 X 年"、失败 Toast"刷新失败，继续使用当前规则"。refresher 实例：`new HolidayTableRefresher(store.holidayCacheDao())`（每次构造或字段持有皆可）。
  - `buildForm()`：`form.holidayAware = RepeatChipLogic.detect(...)` 后的 state.holidayAware（即当前 `dayHolidayAware` 字段值）。
  - `loadExisting()`：回填复选框后调 `RepeatChipLogic.detect(state)` 选中对应 Chip；`holidayAware` 字段从 `entity.holidayAware` 读。
  - `AlarmForm.toCore()`：`alarm.setHolidayAware(holidayAware)`。
  - Fragment 加 `private Boolean dayHolidayAware = null;` 状态字段（chip/复选框交互维护）。

- [ ] **Step 5: 编译 + 全量测试**

Run: `cd android && ./gradlew assembleDebug test`
Expected: 编译过、全绿。

- [ ] **Step 6: 提交**

```bash
git add android/app/src/main/res/layout/fragment_alarm_edit.xml \
        android/app/src/main/res/values/strings.xml \
        android/app/src/main/java/com/wjh/wakewise/ui/RepeatChipLogic.java \
        android/app/src/main/java/com/wjh/wakewise/ui/AlarmEditFragment.java \
        android/app/src/test/java/com/wjh/wakewise/ui/RepeatChipLogicTest.java
git commit -m "feat(ui): 重复日快捷Chip（工作日节假日感知）+ 提示与手动刷新按钮"
```

---

### Task 7: 真机/模拟器端到端验证 + TODO/README 收尾

**Files:**
- Modify: `TODO.md`（领任务 `[~]` → 完成 `[x]` + 提交号）
- Modify: `README.md`（已知限制清单若有"重复仅周几"口径则更新）

**Interfaces:**
- Consumes: 全部前序任务的可运行 APK。

- [ ] **Step 1: 装包验证（v13 迁移真跑）**

Run: 模拟器/真机装 debug APK（`./gradlew assembleDebug` + adb install）。
Expected: 启动无崩溃（Room v12→v13 迁移真的跑过——JVM 测试不碰真库，这是唯一能暴露手写 Migration SQL 错误的地方）；已有闹钟数据仍在（非破坏迁移生效）。

- [ ] **Step 2: 功能走查（真机/模拟器）**

- 编辑页：点"工作日"→ 复选框一~五勾、六日清、工作日 Chip 高亮；勾"周六"→ Chip 全清（变自定义）；重进编辑页回填正确。
- 建一个工作日 WAKE_AT 闹钟（时间设在下次触发跨节假日边界，如 2026-12-31 傍晚设 07:30 → 应排到 2027-01-01 跳过 → 2027-01-04 周一）→ 检查 Room `scheduled_alarms` 表 `wakeAtMillis` 与预期一致（adb 拉库或 UI 显示）。
- 刷新按钮：飞行模式点 → Toast 失败、无崩溃；有网点（数据源已核实）→ Toast 成功 + 提示年份更新。真机不联网验证也可接受（数据源若最终未定，标记 TODO 遗留项——诚实清单纪律）。

- [ ] **Step 3: TODO.md / README.md 同步 + 收尾提交**

- TODO.md 对应条目标 `[x]` + 提交号 + 验证结论（含未验证项如实标注）。
- README「已知限制」核对更新。

```bash
git add TODO.md README.md
git commit -m "docs: 工作日重复+节假日感知收尾（TODO/README同步）"
```

---

## Self-Review 记录

- Spec 覆盖：快捷 Chip（Task 6）、工作日语义（Task 2）、内置表（Task 1）、Room 迁移（Task 3）、排程接入（Task 4）、手动刷新+缓存+口径拒绝（Task 5）、UI 提示与刷新按钮（Task 6）、真机验证（Task 7）、TODO/README 同步（Task 7）——全覆盖。后端不动（spec 非目标）。
- 类型一致性：`typeOf(LocalDate, Map<LocalDate, DayType>)` 贯穿 Task 1/2/4/5；`HolidayCacheDao` 方法名在 Task 3/5 一致；`RepeatChipLogic.State` 在 Task 6 内自洽；Task 5 步骤编号已修正为 1→2→3→4→5→6 连续。
- Review Focus 五条全部钉到测试（见各 Task）。
- 比例：计划长度与 spec 相称，代码块只有测试断言要点与数据清单。
