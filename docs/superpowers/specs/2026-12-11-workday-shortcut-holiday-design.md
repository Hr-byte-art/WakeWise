# 闹钟"工作日/周末/每天"快捷重复 + 法定节假日感知 — 设计

日期：2026-12-11
状态：已批准（含 2026-12-11 后补需求：手动刷新按钮 + 在线缓存）；设计含构建评审修正

## 意图与动机

创建/编辑闹钟时，重复日目前只能逐个勾选七个 CheckBox。用户要的是：

1. **快捷选择**：一键选"工作日""周末""每天"，不用逐个点。
2. **工作日 ≠ 字面周一~五**：中国法定节假日（春节、国庆等）当天不响；调休补班的周六/周日要响。

用户明确选择**内置离线节假日表**（不走在线 API），保持排程零网络依赖（"AI 可以失败，闹钟不能"）。

## 目标

- 编辑页重复区加一排快捷项：工作日 / 周末 / 每天；点选后整批设置七个周几复选框，仍可手动微调。
- "工作日"模式语义为"工作日历日"：法定节假日跳过、调休补班日包含。
- 节假日判断为纯函数 + 静态内置数据，可回放、确定性。

## 非目标 / 反目标

- 不做"仅一次（不重复）"模式。
- 不改后端（当前跑的是 Android 单机版；后端 `DecisionService` 的同款逻辑以后有需要再移植）。
- 不做自动后台刷新节假日表、不做用户自定义节假日。
- "周末"快捷项按字面周六/日处理（调休补班的周六仍响，是字面语义的一部分）——不做"周末的节假日感知镜像"。若用户反馈需要再加。

## 现状（改动会碰到的）

- UI：[fragment_alarm_edit.xml](../../../android/app/src/main/res/layout/fragment_alarm_edit.xml) 一排 7 个 CheckBox，`collectRecurrence()` 拼成 `"MO,TU,..."` CSV；编辑回填时按 CSV 勾选。
- 排程：`Recurrence.nextOccurrence(days, time, zone, after)`（core 纯函数，Android 与后端各一份同源拷贝）只看 `DayOfWeek`，循环上限 7 天。调用点：
  - `PlanSyncWorker.nextOccurrenceMillis` — WAKE_AT 固定闹钟本地布防；
  - `OfflineDecisionOrchestrator` 三处 — ARRIVE_BY 计划评估（baseline/target 推算）。
- 存储：`AlarmEntity.recurrence` CSV 列；`Alarm` core 模型同名字段（Android 自有拷贝，与后端模型字段对齐是惯例）。

## 方案选择（已与用户讨论）

**节假日数据来源**：内置离线表 vs 在线 API + 缓存。选**内置**：数据量小（每年几十条）、排程永不依赖网络；代价是跨年需随版本更新，覆盖外年份降级为字面周一~五。

**"工作日"语义的存储表示**，两个候选：

- A（选）：`Alarm`/`AlarmEntity` 新增可空 `holidayAware` 布尔，`recurrence` 仍存 `"MO,TU,WE,TH,FR"`。解析逻辑不变，语义开关独立成列，向后兼容（旧行 null = 字面语义）。
- B：`recurrence` 存特殊 token（如 `"WORKDAY"`）。省一列，但 `Recurrence.parse` 的输入契约被污染，Android/backend 两份同源实现分叉，回显/编辑回填都要特判。

选 A。

**节假日表在线刷新（用户后补需求）**：编辑页给"工作日"提示区配一个手动"刷新"按钮，点击后在线拉最新官方安排并缓存本地。两个候选：

- A（选）：手动按钮 + Room 缓存表。点刷新 → 请求公共节假日数据源 → 成功则写入缓存表、覆盖提示年份随之更新；失败 Toast 提示、继续用内置表。无任何后台自动刷新，排程读表路径不变（内置表为底、缓存表覆盖）。
- B：自动定期后台同步（WorkManager 周期任务）。数据更"常"新，但把网络因素悄悄引进闹钟链路附近、多一个后台任务和电量开销，且官方数据一年一发，自动刷新收益极低。

选 A：手动刷新与"AI 可以失败，闹钟不能"的原则最相容——刷新永远只是增强，失败不改变任何已布防闹钟的行为。

**在线数据源**：用免费公共 API（如 `holiday.api` 系或国内可直连的等价源，实现时核实可用性与字段口径——须能区分"放假"与"调休补班"两类）。**口径对不上的数据宁可不写缓存**（拉下来只有放假日没有补班日，就当失败处理），防止半张表让工作日判断比不刷新更错。

## 设计

### 1. 节假日日历（新增 core 纯类）

`core/alarm/ChinaHolidayCalendar`（静态数据 + 纯函数）：

- 输入 `LocalDate`，输出该日类型：`HOLIDAY`（法定节假日）/ `SWAPPED_WORKDAY`（调休补班日）/ `NORMAL`。
- 查询顺序：**Room 缓存表优先、内置静态表兜底**——缓存表里有的年份用缓存数据，没有的年份回落内置表（例：内置 2026/2027，缓存拉到 2028，则 2028 用缓存、2026/2027 用内置，两段拼接）。缓存注入通过参数传入（`ChinaHolidayCalendar.lookup(date, cachedOverrides)`），核心类本身仍是无状态纯函数，不持有 Room 引用，单测可回放。
- 内置 2026、2027 两年国务院办公厅放假安排，数据已核对官方原文（见下表，实现时逐条录入并再对一遍原文，不凭记忆）：
  - 2026 年（国办发明电〔2025〕7号）：元旦 1/1~1/3 放假、1/4(日)补班；春节 2/15~2/23 放假、2/14(六)与 2/28(六)补班；清明 4/4~4/6 无调休；劳动节 5/1~5/5 放假、5/9(六)补班；端午 6/19~6/21 无调休；中秋 9/25~9/27 无调休；国庆 10/1~10/7 放假、9/20(日)与 10/10(六)补班。
  - 2027 年（国办发明电〔2026〕10号）：元旦 1/1~1/3 无调休；春节 2/5~2/13 放假、1/31(日)与 2/14(日)补班；清明 4/3~4/5 无调休；劳动节 5/1~5/5 放假、5/8(六)补班；端午 6/9 无调休；中秋 9/15 无调休；国庆 10/1~10/7 放假、9/26(日)与 10/9(六)补班。
  - 注意：放假区间内的周末也是假期（整段区间全标 HOLIDAY），补班日标 SWAPPED_WORKDAY。
- 覆盖范围外日期返回 `NORMAL`（降级为字面语义），并提供 `covers(LocalDate)` / 数据表最大覆盖日期供 UI 提示。
- 纯静态、无状态，决策引擎确定性不受影响。

### 2. 工作日语义的下次触发计算

`Recurrence` 新增重载（不改旧签名，三处调用点按需切换）：

```
nextOccurrence(days, holidayAware, time, zone, after)
```

- `holidayAware=false`（或 null）：与现状完全一致。
- `holidayAware=true`：候选日除"周几在集合内"外，还要满足"非 HOLIDAY"；**调休补班的周六/日视为工作日**（`SWAPPED_WORKDAY` 时即使周几不在集合内也触发）。
- 循环上限从 7 天提高到足够跨最长假期（春节 8 天）+ 降级安全余量，取 30 天；找不到再抛现有异常。
- 调用点接入：`PlanSyncWorker.nextOccurrenceMillis` 与 `OfflineDecisionOrchestrator` 三处传入 `alarm.getHolidayAware()`。

### 3. 数据层

- Android `Alarm` core 模型加 `Boolean holidayAware`（可空，null = 字面）。
- `AlarmEntity`（表名 `alarms`）加可空 `Boolean holidayAware` 字段（Room 原生映射为 INTEGER 列）。
- `CoreMappers` 双向映射补字段。
- Room v12 → v13：用**非破坏性迁移**（`ALTER TABLE alarms ADD COLUMN holidayAware INTEGER`）+ 保留 `fallbackToDestructiveMigration` 兜底，只是加列，不值得清库丢用户已布防闹钟。

### 4. 编辑页 UI

- 周几 CheckBox 行上方加一排 Material Chip（水平排列）：`工作日` `周末` `每天`。
- 交互：
  - 点"工作日"：勾选一~五、清六日，置 `holidayAware=true`；
  - 点"周末"：勾六日、清工作日，`holidayAware=false`；
  - 点"每天"：全勾，`holidayAware=false`；
  - **用户手动改动任一周几复选框：清除当前选中 Chip，`holidayAware=false`**（变成"自定义"，字面语义）。工作日模式+额外勾周六这种组合不做（语义太绕）。
  - Chip 程序化设置（点击处理/回填）对复选框调用 `setChecked()` 会触发 `OnCheckedChangeListener`——用手动改动时才挂的监听器或重入守卫，保证程序化设置不会自清 Chip。
  - 新建闹钟默认：XML 现状是周一~五默认勾选，默认无 Chip 选中（字面语义，与旧行为一致）；重复点击已选中的 Chip 为幂等 no-op。
- 回填（编辑已有闹钟）：`holidayAware && days=={MO..FR}` → "工作日" Chip 选中；`days=={SA,SU}` → "周末"；全选 → "每天"；其他 → 无 Chip 选中。
- 提示文案：选了"工作日"时，若 `[今天, 今天+30]` 内存在节假日表未覆盖的日期，重复标签旁小字提示"节假日规则覆盖至 <最大覆盖年>，超出按周一~五处理"（年份从内置表+缓存表合并推导，不硬编码）。提示行内配**"刷新"文字按钮**：点击 → 异步拉取（期间按钮禁用转圈）→ 成功写缓存并更新提示与 Toast"已更新至 XXXX 年"；失败 Toast"刷新失败，继续使用当前规则"（网络/解析/口径不对都算失败）。刷新失败不弹重试对话框，用户想再试再点。strings.xml 中文文案，遵循现有惯例。
- 刷新链路实现（增强链路纪律）：网络请求与缓存写入都在 `Async.run` 里做、不阻塞 UI；缓存写入用 REQUIRES_NEW 或后台线程直写（参考实况天气缓存的教训：readOnly 事务里 save 静默丢）；刷新失败绝不影响 `save()`/排程，连 Toast 都不进主链路异常路径。
- `buildForm()` 把 `holidayAware` 带进 `AlarmForm` → `toCore()`。

### 5. 节假日缓存表（Room）

- 新增 `HolidayCacheEntity`（`holiday_cache` 表：date 主键 + 类型），随 v12→v13 迁移一并建表。
- 刷新成功时**整年覆盖写**（按年份 delete+insert，不做增量合并，避免半张表）；同一年的数据要么内置、要么缓存最新版，不混。
- 排程读表（`PlanSyncWorker`/`OfflineDecisionOrchestrator` 调 `ChinaHolidayCalendar.lookup`）时把缓存数据作为 overrides 传入——查询走 Room 已有连接，纯函数核心不变。

### 6. 显示口径

首页/响铃页目前不展示 recurrence 文本，本次不动。编辑页 Chip 状态即唯一展示面。

## 留给实现者的

- 2026/2027 官方放假安排的逐日数据录入（数据已在本文档核对，录入后再对一遍原文）。
- 在线节假日数据源的最终选定（免费公共 API，须能同时给出放假日与调休补班日；口径不全即视为失败不写缓存）。
- Chip 的 Material 样式细节与现有编辑页视觉一致性（现有页是朴素 Material3 风格、`MaterialButton` 已在用，`com.google.android.material.chip.Chip` 在 classpath 上，不引入新依赖；ChipGroup singleSelection 与三枚 filter chip 由实现者择一）。
- Chip 交互逻辑抽成纯函数的落点（现有测试无 `ui` 包，选一个合适的包名）。
- 单测用例清单见下。

## 测试（纯 JUnit5 + AssertJ，无 Mockito）

- `ChinaHolidayCalendarTest`：已知节假日/调休日判定、覆盖范围外降级、缓存 overrides 优先于内置表、按年整段拼接（缓存 2028 + 内置 2026/2027）。
- `RecurrenceWorkdayTest`：
  - 节假日当天跳过、次日正常；
  - 调休补班周六触发（即使 SA 不在 days）；
  - 周期跨越春节 8 天连休后首个工作日返回；
  - `holidayAware=null/false` 行为与旧逻辑逐位一致（回归）；
  - 覆盖范围外日期回退字面周一~五。
- 刷新链路的响应解析抽纯函数：正常 JSON → 数据、口径缺补班字段 → 拒绝（返回空）、坏 JSON → 拒绝，均不抛出。
- Chip 交互逻辑抽成纯函数（输入当前 days+flag+点击动作 → 输出 days+flag），照 `WifiScanFilter` 的模式单测。

## 项目约定遵循

- 决策引擎纯函数、可回放：节假日表是静态输入，确定性保持。
- 改动开工时在 TODO.md 领任务（`[ ]` → `[~]`），完成后补提交号。
- 注释与 UI 文案中文；不宣称未实装的东西（README 已知限制清单若涉及"重复仅周几"的描述需同步）。
