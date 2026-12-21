# 晨间记录筛选查看 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在统计页增加独立晨间记录页面，允许用户筛选并查看本机保存的起床历史。

**Architecture:** 统计页通过 MainActivity 打开新的 MorningRecordsFragment。Fragment 在后台读取 Room 的全部 wake_history 与 alarms，按本地日期、闹钟、结果筛选并显示只读列表；筛选不改数据库 schema。

**Tech Stack:** Android 原生 Java、Room、ViewBinding、AndroidX Fragment、Material 控件、`DatePickerDialog`。

**Spec:** `docs/superpowers/specs/2026-12-21-morning-records-filter-design.md`

## Global Constraints

- 只读本地数据，不增加 Room 表或迁移。
- 日期使用设备本地时区；自定义起止日期含两端。
- 不推断缺失事件时间；没有数据时明确显示暂无。
- 维持现有 Android Java/ViewBinding/Material UI 模式，不新增依赖。
- 本任务只编译验证，不新增或运行测试。

## Review Focus

- 自定义起止日期跨日边界：结束日必须包含全天记录；在 Task 1 验证筛选使用 inclusive date boundaries。
- 闹钟被删除后历史记录仍应可见：按 alarmId 匹配失败时显示“已删除闹钟”；在 Task 1 验证 fallback 文案。
- UNKNOWN 或部分事件记录：结果筛选不能误归为准时/迟到，缺失时间不得伪造；在 Task 1 验证映射与展示分支。
- 空数据库或筛选无匹配：显示空态而非空白崩溃；在 Task 1 验证页面状态。
- 页面切后台再返回：记录与筛选控件需按现有 Fragment 生命周期重新加载/刷新；在 Task 1 验证 `onResume` 刷新不丢当前筛选。

---

### Task 1: 实现晨间记录筛选页面

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/local/WakeHistoryDao.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/ui/MainActivity.java`
- Modify: `android/app/src/main/java/com/wjh/wakewise/ui/StatsFragment.java`
- Create: `android/app/src/main/java/com/wjh/wakewise/ui/MorningRecordsFragment.java`
- Create: `android/app/src/main/res/layout/fragment_morning_records.xml`
- Modify: `android/app/src/main/res/values/strings.xml`
- Modify: `README.md`
- Modify: `相关文档/WakeWise-简历与项目路演.md`
- Modify: `TODO.md`

**Interfaces:**
- Consumes: `WakeHistoryEntity` and `AlarmEntity`; existing `LocalAlarmStore`, `Async`, ViewBinding, and `MainActivity.show(Fragment)` patterns.
- Produces: `WakeHistoryDao.listAll(): List<WakeHistoryEntity>` and `MainActivity.openMorningRecords(): void`; MorningRecordsFragment owns date/alarm/outcome filter state and record rendering.

- [x] **Step 1: Add an all-history DAO query and navigation entry**

  Add `@Query("SELECT * FROM wake_history ORDER BY scheduledAt DESC") List<WakeHistoryEntity> listAll()` to WakeHistoryDao. Add `openMorningRecords()` in MainActivity, using the existing `show(...)` method, and add a “查看记录” button to StatsFragment’s existing statistics layout with a click listener to that method.

- [x] **Step 2: Add the record page layout and copy**

  Create a scrollable fragment layout with three filter controls (date range, alarm, outcome), a match count, an empty-state label, and a vertical record container. Add strings for presets 全部/最近7天/最近30天/自定义, outcomes 全部/准时/迟到/未完成, unknown alarm, record labels, and empty states. Keep all user-facing copy in Chinese.

- [x] **Step 3: Implement asynchronous record loading and filters**

  In MorningRecordsFragment, load all wake records and alarms on `Async.run`, then render on the main thread. Provide date presets and inclusive custom range using `DatePickerDialog`; use spinner selections for alarm and outcome. Filter by `scheduledAt` in the device zone, map outcome `SUCCESS` to 准时 and `LATE` to 迟到, and group null/other outcomes as 未完成. Resolve current alarm names by id and use 已删除闹钟 if absent. Preserve filters when the view resumes and refresh records without resetting selections.

- [x] **Step 4: Render available record facts and empty states**

  Render date, alarm, result, scheduled wake time, any existing trigger/dismiss timestamps, snooze count, and preparation/commute durations only when each pair of source timestamps is present and ordered. Never synthesize event times. Show a dedicated no-records message for an empty database and a distinct no-match message after filtering.

- [x] **Step 5: Update project status documentation**

  Update README’s implemented capability summary, the project overview status table, and TODO with the filtered local morning history feature. Preserve and do not rewrite unrelated in-progress entries.

- [x] **Step 6: Compile the Android app and inspect the diff**

  Run `cd android && ./gradlew :app:assembleDebug`; expected: `BUILD SUCCESSFUL`. Run `git diff --check`; expected: no output. Review changed paths to confirm existing unrelated alarm edits remain untouched.
