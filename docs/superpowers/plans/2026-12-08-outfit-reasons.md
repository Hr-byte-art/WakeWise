# 穿搭「为什么」理由行 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 首页穿搭卡新增「为什么这样穿」理由行：规则模板打底（确定性），有 BYOK 端点时 LLM 在锁死事实上润色，失败一律回落模板。

**Architecture:** `OutfitAdvisor` 纯函数不动。新增 `core/weather/OutfitReasoner` 纯函数产出 ≤3 条模板理由；`core/ai/OutfitReasonGenerator` 同 `LlmExplanationGenerator` 模式做可选润色（端点来源 `PrefsByokSource.llmEndpoint()`）；`LocalMorningBrief` 只在拉天气路径调生成器，只读缓存路径复用缓存理由（体感未变时），结果存 `MorningContextDto.outfitReasons`。小组件与响铃页不渲染。

**Tech Stack:** Java 17、JUnit 4.13 + AssertJ 3.26（手写 FakeClient 替身，不引 Mockito）。

**Spec:** `docs/superpowers/specs/2026-12-08-outfit-reasons-design.md`

## Global Constraints

- 「AI 可以失败，闹钟不能」：生成器永不抛；端点不完整/失败/空白 → 模板；天气不可用 → 理由为空、卡片原样不显示。
- LLM 红线：只能使用输入事实中的数字与措辞，禁止编造/推算温度、风速、降水与颜色结论（系统提示明示）。
- `pullWeather=false`（只读缓存）路径**禁止**调 LLM/网络——首页 phase1 是零网络快路径。
- 不改 `OutfitAdvisor` 既有签名与输出顺序；不新增 Room 列（`version = 7` 不变）；理由走 MorningBriefStore 的 Gson 缓存。
- 无新依赖；注释中文；测试风格同既有。

## Review Focus

1. **生成器抛异常**（FakeClient 替身直接 throw）→ 回落模板、不向上抛。由 Task 2 测试钉住。
2. **LLM 编造数字**：prompt 事实清单只含允许的数字，系统提示含量化红线；测试断言 user prompt 含体感/风力数字、system prompt 含「禁止编造」。完全消除编造不可能，靠事实锁定+截断兜底。
3. **缓存路径误调 LLM**：`pullWeather=false` 时只复用/模板现算。由 Task 3 的复用纯函数测试 + 代码走查钉住。
4. **缓存理由张冠李戴**：复用必须以体感相等为门（同 `reusedPreviousApparent`）。由 Task 3 测试钉住。
5. **小组件/响铃页回归**：不渲染理由区；`WidgetContentTest` 不受影响。

---

### Task 1: OutfitReasoner 模板理由（纯函数）

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/core/weather/OutfitReasoner.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/core/weather/OutfitReasonerTest.java`

**Interfaces:**
- Produces: `public static List<String> templateReasons(WeatherRisk weather, OutfitAdvisor.Result outfit, Double previousDayApparentC, String mainColor)` —— 最多 3 条，顺序固定：[衣着主因, 风/雨, 对比或配色]；天气不可用或 outfit 不可用返回空列表。
- Produces: `public static String joinTemplates(List<String> reasons)` —— 以「；」连接并保证句末「。」；空列表返回 `""`（Task 2/3 共用拼接规则，含在此定义）。
- Consumes: `WeatherRisk` 字段（`apparentTemperatureC` 缺失时回落 `temperatureC`，与 `OutfitAdvisor` 同口径）、`windLevel()`、`heavy()/moderate()/light()`、`OutfitAdvisor.Result`（仅判 `available()`）、`ColorHarmony.known/suggest`。

**模板规则**（数字一律取天气字段格式化整数）：
1. 衣着主因（按体感 fe）：`fe<=0`「体感已低于冰点，保暖层不能少」；`0<fe<8`「体感只有 {fe}℃，单层会被冷透」；`8<=fe<14`「体感 {fe}℃，早晚偏凉」；`14<=fe<19`「体感 {fe}℃，单层偏薄」；`19<=fe<24`「体感 {fe}℃在舒适区，一层刚好」；`24<=fe<29`「体感 {fe}℃偏热，透气优先」；`fe>=29`「体感 {fe}℃很热，清凉透气优先」。
2. 风/雨（二选一）：先判大雨 `heavy()` →「明早有较强降水，{rainMm}mm，防泼水外套和防水鞋更稳妥」；否则风力 ≥4 级（取 max(风速,阵风)）→「风力 {level} 级（{wind} km/h），普通外套挡不住穿透的风」；否则中雨/小雨 →「明早有降水（概率 {p}%），带伞并避开浅色鞋」。
3. 对比或配色：`previousDayApparentC != null && |fe-prev|>=2` →「比昨天{冷|暖} {abs}℃，{多穿一层|可少穿一层}」；否则主色已知且 `suggest` 非空 →「你常穿{mainColor}，配 {join(、)} 都稳妥」。
不足 3 条有多少给多少（至少衣着主因 1 条，除非天气不可用）。

- [ ] **Step 1: 写失败测试**

```java
@Test public void coldWindyMorningGivesCauseChain() {
    List<String> r = OutfitReasoner.templateReasons(
            weather(5, 3, 30, 42, 0, 0), OutfitAdvisor.advise(weather(5, 3, 30, 42, 0, 0)), null, null);
    assertThat(r).hasSize(2);
    assertThat(r.get(0)).contains("3℃");
    assertThat(r.get(1)).contains("风力").contains("42");
}
@Test public void compareAndColorFillThirdSlot() {
    WeatherRisk w = weather(2, 2, 0, 0, 0, 0);
    List<String> withPrev = OutfitReasoner.templateReasons(w, OutfitAdvisor.advise(w), 6.0, "藏青");
    assertThat(withPrev.get(2)).contains("比昨天冷 4℃");
    List<String> withColor = OutfitReasoner.templateReasons(w, OutfitAdvisor.advise(w), null, "藏青");
    assertThat(withColor.get(2)).contains("藏青").contains("白");
}
@Test public void unavailableWeatherGivesNoReasons() {
    assertThat(OutfitReasoner.templateReasons(null, null, null, null)).isEmpty();
    assertThat(OutfitReasoner.templateReasons(WeatherRisk.unavailable(),
            OutfitAdvisor.Result.unavailable(), null, null)).isEmpty();
}
@Test public void mildDayStillExplainsClothing() {
    WeatherRisk w = weather(22, 22, 0, 0, 0, 0);
    assertThat(OutfitReasoner.templateReasons(w, OutfitAdvisor.advise(w), null, null))
            .hasSize(1);
}
```

（`weather(...)` 测试辅助方法与 `OutfitAdvisorTest` 同款，在本测试类内自带一份。）

- [ ] **Step 2: 跑测试确认变红**

Run: `cd android && ./gradlew testDebugUnitTest --tests "com.wjh.wakewise.core.weather.OutfitReasonerTest"`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现 `OutfitReasoner`**

按上列规则组装；`fe` 与 `OutfitAdvisor` 同样回落（`apparent > -100 ? apparent : temperature`）。

- [ ] **Step 4: 跑测试确认变绿**（同 Step 2 命令，Expected: PASS）

- [ ] **Step 5: 提交**

```bash
git commit -am "feat(android): OutfitReasoner 穿搭模板理由（纯函数）"
```

---

### Task 2: OutfitReasonGenerator（LLM 可选润色）

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/core/ai/OutfitReasonGenerator.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/core/ai/OutfitReasonGeneratorTest.java`

**Interfaces:**
- Consumes: Task 1 的 `templateReasons`；`LlmChatClient.chat(system, user, endpoint)`；`LlmEndpoint.complete()`。
- Produces: `public String generate(WeatherRisk weather, OutfitAdvisor.Result outfit, Double previousDayApparentC, String mainColor, LlmEndpoint endpoint)` —— 返回拼接好的一段理由（模板以「；」连接、句末「。」；LLM 输出经净化截断 ≤120 字）；天气不可用返回 `""`（空串）。**永不抛异常**。

**行为**：
- 模板列表为空 → 返回 `""`，不调 client。
- 端点 null/不完整 → 返回模板拼接。
- 端点完整 → system 含「禁止编造…数字」红线与字数上限；user 为结构化事实清单（体感/风级阵风/降水/温差/主色与建议色/档位标题/模板要点，仅允许引用这些数字）。client 返回非空 → 净化（折叠空白、去 `**`/`` ` ``/`#`、截断 120 字）后返回；空/异常/抛错 → 模板拼接。

- [ ] **Step 1: 写失败测试**（手写 FakeClient 同 `LlmExplanationGeneratorTest` 模式，记录最后一次 system/user）

```java
@Test public void fallsBackToTemplateWithoutEndpoint() {
    String text = generator(new FakeClient(Optional.of("不该被用"))).generate(w, outfit, null, null, null);
    assertThat(text).contains("3℃");
}
@Test public void usesLlmTextWhenEndpointComplete() {
    String text = generator(new FakeClient(Optional.of("**明早很冷又刮风**，穿厚外套再加毛衣更稳。")))
            .generate(w, outfit, null, null, ENDPOINT);
    assertThat(text).doesNotContain("*").startsWith("明早");
}
@Test public void clientFailureFallsBackAndNeverThrows() {
    LlmChatClient boom = (s, u, e) -> { throw new RuntimeException("boom"); };
    assertThat(generator(boom).generate(w, outfit, null, null, ENDPOINT)).contains("3℃");
    assertThat(generator(new FakeClient(Optional.empty())).generate(w, outfit, null, null, ENDPOINT))
            .contains("3℃");
}
@Test public void promptLocksFactsAndLimits() {
    FakeClient fake = new FakeClient(Optional.of("润色后。"));
    generator(fake).generate(w, outfit, 6.0, "藏青", ENDPOINT);
    assertThat(fake.lastSystem).contains("禁止编造");
    assertThat(fake.lastUser).contains("42"); // 阵风数字已注入，LLM 只能引用这些
}
@Test public void unavailableWeatherReturnsEmpty() {
    assertThat(generator(new FakeClient(Optional.of("x")))
            .generate(WeatherRisk.unavailable(), OutfitAdvisor.Result.unavailable(), null, null, ENDPOINT))
            .isEmpty();
}
```

- [ ] **Step 2: 跑测试确认变红**（编译失败）

Run: `cd android && ./gradlew testDebugUnitTest --tests "com.wjh.wakewise.core.ai.OutfitReasonGeneratorTest"`

- [ ] **Step 3: 实现 `OutfitReasonGenerator`**

构造参数 `(LlmChatClient client)` 与 `(client, maxChars)` 双构造（默认 120），镜像 `LlmExplanationGenerator` 的 sanitize/fallback 结构；整体包 try/catch 兜底模板。

- [ ] **Step 4: 跑测试确认变绿**（同 Step 2）

- [ ] **Step 5: 提交**

```bash
git commit -am "feat(android): OutfitReasonGenerator LLM 润色（失败回落模板）"
```

---

### Task 3: 接线（Wiring + LocalMorningBrief + DTO）

**Files:**
- Modify: `android/app/src/main/java/com/wjh/wakewise/data/LocalDtos.java`（`MorningContextDto` 增 `public String outfitReasons;`）
- Modify: `android/app/src/main/java/com/wjh/wakewise/domain/Wiring.java`（装配 `outfitReasoner` 字段）
- Modify: `android/app/src/main/java/com/wjh/wakewise/domain/LocalMorningBrief.java`（生成/复用理由，写入 dto）
- Test: `android/app/src/test/java/com/wjh/wakewise/domain/OutfitReasonsReuseTest.java`（复用判定纯函数）

**Interfaces:**
- Produces:
  - `public final OutfitReasonGenerator outfitReasoner;`（`Wiring` 字段，与 `byok` 并列装配；client 实例可与唤醒解释共用同一 `OpenAiCompatibleChatClient`）。
  - `LocalMorningBrief` 包级静态纯函数：`static String reusedOutfitReasons(WeatherRisk current, MorningContextDto last)` —— 体感相等且 `last.outfitReasons` 非空白时返回它，否则 `null`。
- Consumes: Task 2 的 `generate(...)`；`wiring.byok.llmEndpoint()`。

**接线规则**（`build()` 中 `dto.outfit` 赋值之后）：
```java
if (risk != null && risk.available()) {
    dto.outfit = advise(risk, previous, user.getMainColor());
    if (pullWeather) {
        dto.outfitReasons = wiring.outfitReasoner.generate(
                risk, dto.outfit, previous, user.getMainColor(), wiring.byok.llmEndpoint());
    } else {
        String reused = reusedOutfitReasons(risk, MorningBriefStore.read(context));
        dto.outfitReasons = reused != null ? reused
                : joinTemplates(OutfitReasoner.templateReasons(risk, dto.outfit, previous, user.getMainColor()));
    }
}
```
（模板拼接规则与 Task 2 生成器一致：`；` 连接、句末「。」；抽成 `OutfitReasoner.joinTemplates(List<String>)` 供两处共用，Task 2 实现时一并提供。）

- [ ] **Step 1: 写失败测试（复用判定）**

```java
@Test public void reusesCachedReasonsWhenApparentUnchanged() {
    MorningContextDto last = new MorningContextDto();
    last.weatherRisk = risk(12); last.outfitReasons = "缓存里的理由。";
    assertThat(LocalMorningBrief.reusedOutfitReasons(risk(12), last)).isEqualTo("缓存里的理由。");
}
@Test public void ignoresCachedReasonsWhenWeatherChanged() {
    MorningContextDto last = new MorningContextDto();
    last.weatherRisk = risk(12); last.outfitReasons = "缓存里的理由。";
    assertThat(LocalMorningBrief.reusedOutfitReasons(risk(5), last)).isNull();
    assertThat(LocalMorningBrief.reusedOutfitReasons(risk(12), null)).isNull();
    MorningContextDto blank = new MorningContextDto();
    blank.weatherRisk = risk(12); blank.outfitReasons = " ";
    assertThat(LocalMorningBrief.reusedOutfitReasons(risk(12), blank)).isNull();
}
```

- [ ] **Step 2: 跑测试确认变红**

Run: `cd android && ./gradlew testDebugUnitTest --tests "com.wjh.wakewise.domain.OutfitReasonsReuseTest"`
Expected: 编译失败。

- [ ] **Step 3: 实现三处改动**（DTO 字段、Wiring 装配、LocalMorningBrief 接线 + `reusedOutfitReasons` + `OutfitReasoner.joinTemplates`）

- [ ] **Step 4: 跑测试 + 全量确认绿**

Run: `cd android && ./gradlew testDebugUnitTest --rerun-tasks && ./gradlew assembleDebug`
Expected: 全绿 + BUILD SUCCESSFUL。走查：`pullWeather=false` 分支无 `generate(` 调用字样。

- [ ] **Step 5: 提交**

```bash
git commit -am "feat(android): 理由接线（拉天气路径生成/缓存路径复用）"
```

---

### Task 4: 首页卡片渲染理由行

**Files:**
- Modify: `android/app/src/main/res/layout/fragment_home.xml`（`card_outfit` 内 `txt_outfit_items` 之后增 `txt_outfit_reasons`）
- Modify: `android/app/src/main/java/com/wjh/wakewise/ui/HomeFragment.java:190-208`（outfit 渲染块）

**Interfaces:**
- Consumes: Task 3 的 `MorningContextDto.outfitReasons`。
- UI 规格：`TextView` id `txt_outfit_reasons`，`textSize 12sp`、次要色、上下间距对齐 items 行；`render` 中 outfit 可用且 reasons 非空白 → VISIBLE 并设文案「为什么这样穿：{reasons}」，否则 GONE。卡片整体不可用时保持现有 GONE 行为。

- [ ] **Step 1: 改布局 + 渲染代码**

照 `txt_outfit_items` 的样式复制一个 TextView（id 改名、初始 `visibility=gone`、tools:text 给示例可删）。

- [ ] **Step 2: 编译 + 全量回归**

Run: `cd android && ./gradlew assembleDebug && ./gradlew testDebugUnitTest --rerun-tasks`
Expected: BUILD SUCCESSFUL + 全绿（无 UI 单测惯例，以编译+回归为准；真机验收记 TODO）。

- [ ] **Step 3: 提交**

```bash
git commit -am "feat(android): 首页穿搭卡显示「为什么这样穿」理由行"
```

---

### Task 5: 文档同步

**Files:**
- Modify: `README.md`（穿搭条目补理由行一句）
- Modify: `相关文档/WakeWise-简历与项目路演.md:18`（速览行补「为什么理由」）
- Modify: `TODO.md`（「穿搭建议补『为什么』理由」条目改 `[x]` 并补提交号；在「真机验证穿搭 P0/P1」条目后补记理由行待真机）
- Modify: `相关文档/WakeWise-穿搭推荐开源调研与融合方案.md`（P1 理由行标「已落地」）

- [ ] **Step 1: 四处同步**（不写未实现内容：场合维度、衣橱、LLM 公式仍未做）

- [ ] **Step 2: 最终验证**

Run: `cd android && ./gradlew testDebugUnitTest --rerun-tasks && ./gradlew assembleDebug`
Expected: 全绿。

- [ ] **Step 3: 提交**

```bash
git commit -am "docs: 同步穿搭理由行落地状态"
```
