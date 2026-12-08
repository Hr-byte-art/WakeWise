# 穿搭「为什么」理由行 设计

> 2026-12-08。小改动。承接 TODO 第二节「穿搭建议补『为什么』理由」与调研报告第七节 P1。

## 意图与为什么

穿搭卡片现在只给结论（穿什么、风雨提示、配色），用户不知道为什么。补 1–3 条具体理由（如「体感 3℃ 又阵风 42 km/h，单件挡不住风」），让建议可信、也可学。

## 目标 / 非目标 / 反目标

- **目标**：首页穿搭卡新增一行「为什么这样穿」理由区（最多 3 条要点或润色后的一段话）；无 key/LLM 失败时用确定性模板，行为与今天完全一致（只是多一行）。
- **非目标**：小组件不显示理由（2 行上限，保风雪提示）；响铃页不显示；不做场合维度（单独立项）；不学用户衣橱。
- **反目标**：理由行挤掉既有提示、LLM 编造数字、或让首页秒显变慢（phase0/1 是缓存路径，禁止打网络）。

## 约束

- 「AI 可以失败，闹钟不能」：LLM 任何失败（未配置/超时/异常/空白）→ 确定性模板；模板本身失败 → 不显示理由区。
- 红线同 wake 解释：LLM 只能使用输入事实中的数字与措辞，禁止编造/推算温度、风速、颜色结论（复用 `LlmPromptBuilder` 的约束写法）。
- `OutfitAdvisor` 保持纯函数与既有签名不变（理由在外层组装，不污染决策/建议纯函数）。
- 不新增 Room 列、不改 DB version（理由经 MorningBriefStore 的 Gson 缓存随 dto 走，与 `previousApparentC` 同模式）。

## 方案（已选：规则事实 + LLM 可选润色）

**Approach A：纯规则模板**（否决为唯一方案）：确定性、离线，但文案模板感强、无「具体到人」感。

**Approach B：规则事实 + LLM 润色（选定）**：
1. `core/weather/OutfitReasoner`（新，纯函数）：输入 `WeatherRisk + OutfitAdvisor.Result + previousApparentC + mainColor`，输出最多 3 条模板理由（衣着主因 > 风/雨 > 对比/配色，按存在性截取）。每条带事实数字（体感、阵风、雨量、温差）。
2. `core/ai/OutfitReasonGenerator`（新，同 `LlmExplanationGenerator` 模式）：端点不完整直接走模板；完整时用锁死事实的 prompt（系统提示同红线）请 LLM 改写成一段话（≤120 字），sanitize+截断；失败/空白回落模板拼接。
3. 接线（`LocalMorningBrief`）：**只在 `pullWeather=true` 路径**调用生成器（此时已在网络路径上），结果存 `dto.outfitReasons` 并随简报缓存；`pullWeather=false`（只读缓存）时，若天气未变（同 `reusedPreviousApparent` 判法：体感相等）复用缓存中的理由，否则用模板现算（不打网络）。
4. 渲染（`HomeFragment` + 卡片布局）：新增一列理由区（标题「为什么这样穿」+ 内容），空时 GONE；小组件与响铃页不渲染。

**Approach C：纯 LLM 自由生成**（否决）：无 key 整行消失且数字不可控。

## 数据与结构

- `MorningContextDto` 增字段 `public String outfitReasons;`（Gson 缓存载体，随简报落 MorningBriefStore；非 Room 列）。
- `OutfitReasoner.templateReasons(...)` 返回 `List<String>`（≤3）；`OutfitReasonGenerator.generate(weather, result, prev, mainColor, llmEndpoint)` 返回 `String`（模板拼接或 LLM 一段话）。
- 端点来源复用 `Wiring` 已有的 `PrefsByokSource.llmEndpoint()`；生成器在 `Wiring` 构造时装配（同 `LlmExplanationGenerator`）。

## 交由实现者决定

- 模板理由的具体措辞与优先级细节（须在测试里钉住数字来源：体感用 apparent、风用蒲福级、对比用 prev 差值）。
- LLM prompt 的事实清单字段排版（照 `LlmPromptBuilder.facts` 的结构即可）。
- 理由区在卡片内的排布（items 之下、配色行之后）。

## 验收

- 无主色/无历史/LLM 未配置时，模板理由仍输出（衣着主因至少 1 条）；天气不可用则理由为空、卡片不显示。
- `OutfitReasonGenerator` 在端点未配置、client 抛异常、输出空白三种情况下都回落模板且不抛。
- 缓存路径（pullWeather=false）不产生网络调用（代码走查 + 既有测试不回归）；天气未变时复用缓存理由，体感变化后用模板现算。
- 小组件 `WidgetContentTest` 与首页既有渲染不受影响；全量单测绿 + assembleDebug 通过。
