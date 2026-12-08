# 穿搭配色提示（P1）实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 用户选一个常穿主色，穿搭卡片多一行「藏青外套可配：白、灰、浅粉」；ColorHarmony 纯函数 + Me 页一行入口，零迁移。

**Architecture:** 颜色知识全部静态化在 `core/weather/ColorHarmony`（调色板 + 对称化和谐表 + `suggest`），`OutfitAdvisor` 增三参重载在尾部追加 `KIND_COLOR` 项；主色经 `UserProfile`/SharedPreferences 贯通到 `LocalMorningBrief`；小组件路径不传色保持现状。UI 参照 MeFragment 既有 `setSingleChoiceItems` 对话框模式。

**Tech Stack:** Java 17、JUnit 4.13 + AssertJ 3.26、MaterialAlertDialogBuilder（已有）。

**Spec:** `docs/superpowers/specs/2026-12-07-outfit-color-harmony-design.md`

## Global Constraints

- 纯函数、确定性；无新依赖；Room 保持 `version = 7`，不新增/修改任何 `@Entity` 字段。
- 主色存 SharedPreferences（`wakewise_profile`，key `mainColor`），随 `UserProfile` 走。
- 配色项 `KIND_COLOR` 必须排在**所有提示之后**（小组件取「第一条非 CLOTHING 项」的约定不破，小组件不显示配色）。
- 主色缺失、空白或不在调色板内 → 静默跳过，不抛异常不影响其余建议。
- 注释与 UI 文案用中文；测试纯 JUnit4 + AssertJ 行为断言。

## Review Focus

1. **未知/空主色**（"荧光紫"、""、null）→ 无 COLOR 项、不崩。由 Task 2 测试钉住。
2. **和谐表对称性**（A→B 则 B→A）：构造期双向登记，随机取色对断言对称。由 Task 1 测试钉住。
3. **suggest 不含冷暖对撞**（如 红 vs 绿、黄 vs 紫 不应同时出现在推荐里）。由 Task 1 测试钉住。
4. **小组件不受影响**：两参 `advise` 不传色，`WidgetContentTest` 原样通过。由 Task 2 步骤运行钉住。
5. **颜色与档位文案互不干扰**：COLOR 项存在时既有 LAYER/RAIN/TIP 顺序不变。由 Task 2 测试钉住。

---

### Task 1: ColorHarmony 纯函数

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/core/weather/ColorHarmony.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/core/weather/ColorHarmonyTest.java`

**Interfaces:**
- Produces:
  - `public static boolean known(String colorName)` —— 在调色板内返回 true（`null`/空白 false）。
  - `public static java.util.List<String> suggest(String colorName)` —— 最多 3 个配对色（中文色名），未知色返回空列表。顺序：万能色优先，其次表序。
  - `static java.util.List<String> suggestAll(String colorName)` —— 完整配对表（包级可见，测试对称性用）。
  - `static java.util.Set<String> palette()` —— 调色板（包级可见，供测试对称性断言）。
- 调色板（12 色）：`黑 白 灰 米 藏青 牛仔蓝 棕 红 粉 黄 绿 紫`。
- 万能色 `UNIVERSAL = {黑, 白, 米, 灰, 藏青, 牛仔蓝}`。
- 和谐表（构造时双向登记保证对称；按「冷暖同调、中性缓冲、无对撞」原则填，示例锚点）：藏青↔白/米/红/粉/黄；红↔黑/白/藏青/米/灰；绿↔棕/米/白/藏青；紫↔白/米/灰/粉；黄↔藏青/灰/白/牛仔蓝；粉↔灰/藏青/白/米/紫；棕↔米/白/绿/牛仔蓝。**禁止登记对撞对**（红-绿、黄-紫、红-牛仔蓝外的冷暖跨对）。
- 冷暖分类供实现自查：暖 = {米, 红, 粉, 黄, 棕}，冷 = {藏青, 牛仔蓝, 绿, 紫, 灰}，黑/白为中性。

- [ ] **Step 1: 写失败测试**

```java
@Test public void suggestNavyFavorsUniversals() {
    assertThat(ColorHarmony.suggest("藏青")).contains("白", "米");
    assertThat(ColorHarmony.suggest("藏青")).hasSizeLessThanOrEqualTo(3);
}
@Test public void unknownColorYieldsEmpty() {
    assertThat(ColorHarmony.suggest(null)).isEmpty();
    assertThat(ColorHarmony.suggest("荧光紫")).isEmpty();
    assertThat(ColorHarmony.known("荧光紫")).isFalse();
    assertThat(ColorHarmony.known("藏青")).isTrue();
    assertThat(ColorHarmony.known(null)).isFalse();
}
@Test public void harmonyTableIsSymmetric() {
    // 对每个已登记对 (a→b)，断言 b→a 也在表中：shimmer-strip 的方向性 bug 不许复现
    for (String a : ColorHarmony.palette()) {
        for (String b : ColorHarmony.suggestAll(a)) {
            assertThat(ColorHarmony.suggestAll(b)).contains(a);
        }
    }
}
@Test public void suggestionsNeverCrossWarmColdClash() {
    assertThat(ColorHarmony.suggest("红")).doesNotContain("绿", "紫");
    assertThat(ColorHarmony.suggest("黄")).doesNotContain("紫", "绿");
}
```

注：`suggestAll` 为包级 `static List<String> suggestAll(String)`（完整配对，不截 3 个），测试对称性用。

- [ ] **Step 2: 跑测试确认变红**

Run: `cd android && ./gradlew testDebugUnitTest --tests "com.wjh.wakewise.core.weather.ColorHarmonyTest"`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现 `ColorHarmony`**

静态 `LinkedHashMap<String, List<String>> HARMONY` 双向登记（`register(a, b)` 同时放两向）；`suggest` 取 `HARMONY.get(name)` 按万能色优先排序后截 3。

- [ ] **Step 4: 跑测试确认变绿**（同 Step 2 命令，Expected: PASS）

- [ ] **Step 5: 提交**

```bash
git commit -am "feat(android): ColorHarmony 配色规则纯函数（对称和谐表）"
```

---

### Task 2: OutfitAdvisor 三参重载

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/core/weather/OutfitAdvisor.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/core/weather/OutfitAdvisorTest.java`

**Interfaces:**
- Consumes: Task 1 的 `known`/`suggest`。
- Produces:
  - `public static final String KIND_COLOR = "COLOR";`
  - `public static Result advise(WeatherRisk weather, Double previousDayApparentC, String mainColor)`；现有两参与单参重载委托为 `(weather, prev, null)`。
  - COLOR 项文案：`"「" + mainColor + "」可配：" + String.join("、", suggest)`。

- [ ] **Step 1: 写失败测试**

```java
@Test public void colorSuggestionAppendedAsLastAdvice() {
    OutfitAdvisor.Result r = OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0), null, "藏青");
    assertThat(r.items()).anyMatch(a -> OutfitAdvisor.KIND_COLOR.equals(a.kind())
            && a.text().contains("藏青").contains("白"));
    // COLOR 必须是最后一项（不抢小组件/首页的首条非衣着位）
    assertThat(r.items().get(r.items().size() - 1).kind()).isEqualTo(OutfitAdvisor.KIND_COLOR);
}
@Test public void unknownOrNullColorOmitsColorAdvice() {
    assertThat(OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0), null, null).items())
            .noneMatch(a -> OutfitAdvisor.KIND_COLOR.equals(a.kind()));
    assertThat(OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0), null, "荧光紫").items())
            .noneMatch(a -> OutfitAdvisor.KIND_COLOR.equals(a.kind()));
    assertThat(OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0), null, " ").items())
            .noneMatch(a -> OutfitAdvisor.KIND_COLOR.equals(a.kind()));
}
@Test public void colorAdviceDoesNotReorderExistingKinds() {
    OutfitAdvisor.Result with = OutfitAdvisor.advise(weather(3, 3, 30, 55, 0.4, 2), null, "藏青");
    List<String> kinds = with.items().stream().map(OutfitAdvisor.Advice::kind).toList();
    // 风→雨→层的相对顺序保持
    assertThat(kinds.indexOf(OutfitAdvisor.KIND_WIND)).isLessThan(kinds.indexOf(OutfitAdvisor.KIND_RAIN));
    assertThat(kinds.indexOf(OutfitAdvisor.KIND_RAIN)).isLessThan(kinds.indexOf(OutfitAdvisor.KIND_LAYER));
}
```

- [ ] **Step 2: 跑测试确认变红**（`KIND_COLOR` 未定义，编译失败）

Run: `cd android && ./gradlew testDebugUnitTest --tests "com.wjh.wakewise.core.weather.OutfitAdvisorTest"`

- [ ] **Step 3: 实现重载**

`mainColor` 非空白且 `ColorHarmony.known(mainColor)` 时，在「与昨天对比」之后追加 `Advice(KIND_COLOR, ...)`；`suggest` 为空也跳过。

- [ ] **Step 4: 跑测试 + 小组件回归确认绿**

Run: `cd android && ./gradlew testDebugUnitTest --tests "com.wjh.wakewise.core.weather.*" --tests "com.wjh.wakewise.widget.WidgetContentTest"`
Expected: PASS（小组件走两参重载，不受影响）。

- [ ] **Step 5: 提交**

```bash
git commit -am "feat(android): 穿搭建议尾部追加配色调（KIND_COLOR）"
```

---

### Task 3: UserProfile 主色字段 + Wiring 读写 + LocalMorningBrief 接线

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/core/model/UserProfile.java`（`mainColor` 字段 + getter/setter）
- Modify: `android/app/src/main/java/com/wjh/wakewise/domain/Wiring.java:104-137`（`loadProfile`/`saveProfile` 增 `mainColor`）
- Modify: `android/app/src/main/java/com/wjh/wakewise/domain/LocalMorningBrief.java:74`（`advise(risk, previous, user.getMainColor())`）
- Test: 无新测试文件——`UserProfile` 是纯 POJO；接线正确性由 Task 4 的真机路径与既有 `advise` 测试共同覆盖。**但须写一条接线断言**：在 `ForecastSnapshotAssemblerTest`（或新建 `MainColorAdviceTest`）中补一条：`advise(risk, null, "藏青")` 输出含 COLOR（已在 Task 2 覆盖）——故本任务测试为：`Wiring.saveProfile/loadProfile` 无法脱离 Android Context 单测，改以**代码走查步骤**替代（见 Step 3 校验）。

**Interfaces:**
- Produces: `UserProfile.getMainColor()/setMainColor(String)`；`LocalMorningBrief` 调用点改为三参。
- Consumes: Task 2 的三参 `advise`。

- [ ] **Step 1: 加字段与读写（代码走查替代 TDD 的说明写进提交信息）**

`UserProfile` 增 `private String mainColor;` 与 getter/setter（对齐既有字段风格，无参构造默认 null）。`loadProfile` 增 `user.setMainColor(prefs.getString("mainColor", null));`；`saveProfile` 增 `.putString("mainColor", user.getMainColor())`。

- [ ] **Step 2: LocalMorningBrief 接线**

第 74 行改为 `OutfitAdvisor.advise(risk, previous, user.getMainColor())`；`user` 已在 `build` 方法作用域内（`wiring.loadProfile(context)` 的返回值）。

- [ ] **Step 3: 全量测试 + 编译校验（走查验证）**

Run: `cd android && ./gradlew testDebugUnitTest --rerun-tasks && ./gradlew assembleDebug`
Expected: 全绿 + BUILD SUCCESSFUL；`grep -n "mainColor" Wiring.java UserProfile.java LocalMorningBrief.java` 三处命中。

- [ ] **Step 4: 提交**

```bash
git commit -am "feat(android): 主色偏好贯通（UserProfile/Wiring/晨间简报）"
```

---

### Task 4: Me 页「常穿主色」入口

**Files:**
- Modify: `android/app/src/main/res/layout/fragment_me.xml`（家庭地址行后复制一行同构 row：`btn_main_color` + `txt_main_color_value`）
- Modify: `android/app/src/main/res/values/strings.xml`（标题/副标题/对话框标题/「不设置」）
- Modify: `android/app/src/main/java/com/wjh/wakewise/ui/MeFragment.java`
- Test: UI 无单测惯例（现有 MeFragment 亦无）；验证 = 编译 + 走查 + 既有套件不回归。

**Interfaces:**
- Consumes: Task 3 的 `getMainColor/setMainColor`；Task 1 的 `palette()`。
- Produces: Me 页一行可点击行；对话框 `setSingleChoiceItems(调色板标签数组, 当前索引, …)` + 「不设置」清除项；保存后 `binding.txtMainColorValue` 更新。

**行为规格**：
- 行文案：标题「常穿主色」，副标题「穿搭卡片的配色参考」。
- 对话框：`MaterialAlertDialogBuilder` + `setSingleChoiceItems`（含全部 12 色中文 + 末尾「不设置」）；选中即保存、dismiss 不保存（对齐 POI 选择器模式）。
- 保存后 Toast「已保存」；选「不设置」→ `setMainColor(null)`。
- 保存后无需作废天气快照（配色不依赖天气），但**下一次首页进入刷新**时生效（简报是每次 build 重算的，天然满足）。

- [ ] **Step 1: 布局与字符串**

复制 `btn_home_address` 行结构为 `btn_main_color`（标题/值两个 TextView），放在家庭地址行之后；strings 增 `me_row_main_color_title/sub`、`me_main_color_dialog_title`、`me_main_color_none`、`me_main_color_saved`。

- [ ] **Step 2: MeFragment 逻辑**

`binding.btnMainColor.setOnClickListener(v -> promptMainColor());`；`promptMainColor()` 用调色板数组 + 「不设置」构建 `setSingleChoiceItems`（当前值预选中）；`saveMainColor(String|Null)` 走 `Async.run` 保存 + 主线程回显 + Toast（照抄 `saveCity` 的骨架，去掉天气快照清理与 PlanSyncWorker）。

- [ ] **Step 3: 编译 + 全量回归**

Run: `cd android && ./gradlew assembleDebug && ./gradlew testDebugUnitTest --rerun-tasks`
Expected: BUILD SUCCESSFUL + 全绿。

- [ ] **Step 4: 提交**

```bash
git commit -am "feat(android): 我的页新增「常穿主色」选择入口"
```

---

### Task 5: 文档同步

**Files:**
- Modify: `README.md:202`（穿搭条目补配色一句）
- Modify: `相关文档/WakeWise-简历与项目路演.md:18`（速览行补「主色配色提示」）
- Modify: `TODO.md`（新增 `[x]` 条目）
- Modify: `相关文档/WakeWise-穿搭推荐开源调研与融合方案.md`（P1 行标「已落地」）
- Modify: `docs/superpowers/specs/2026-12-07-outfit-color-harmony-design.md`（若实现与设计有偏差，在文末记 Ruling）

- [ ] **Step 1: 四处文档同步**（措辞照抄设计验收；注意不写「四季色彩分析」等未做内容）

- [ ] **Step 2: 最终验证**

Run: `cd android && ./gradlew testDebugUnitTest --rerun-tasks && ./gradlew assembleDebug`
Expected: 全绿。

- [ ] **Step 3: 提交**

```bash
git commit -am "docs: 同步 P1 配色提示落地状态"
```
