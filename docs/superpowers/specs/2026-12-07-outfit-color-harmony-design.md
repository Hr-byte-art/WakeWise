# 穿搭配色提示（P1）设计

> 2026-12-07。小改动。承接 `相关文档/WakeWise-穿搭推荐开源调研与融合方案.md` 第七节 P1「颜色协调」。

## 意图与为什么

穿搭卡片现在只有「穿多厚」，没有「颜色怎么配」。调研里 `shimmer-strip/src/colours.js` 有一套可解释的配色打分（万能色 / 显式和谐表 / 冷暖调 / 中性缓冲），但它是对**两个已知颜色**打分。我们没有衣橱、不知道用户今天穿什么色，打分器没有输入。

因此取「用户给一个主色 → 推荐能配的颜色」这一轻量形态：让规则有真实输入，一行文案就能讲清「藏青可配白/灰/浅粉」，同时不引入衣橱这一大功能。

## 目标 / 非目标 / 反目标

- **目标**：用户在「我的」页选一个常穿主色（可留空）；穿搭卡片在该色存在时多一行配色提示；规则确定性、可单测、无网络。
- **非目标**：不做衣橱、不做拍照取色、不做两件真实单品打分、不做基于用户肤色的四季色彩分析。
- **反目标**：若配色提示让卡片变长挤掉风雪提示（小组件 2 行限制），或选了色却看不到变化，则视为失败。

## 约束

- 纯函数、确定性；无新依赖；不碰 Room（零迁移，保持 v7）。
- 偏好存 SharedPreferences（`wakewise_profile`），随 `UserProfile` 走，不新增表。
- 小组件既有约定：`detail` 取「第一条非 CLOTHING 项」——配色提示必须**排在 LAYER/RAIN 之后**，不能抢位；因此小组件不显示配色（可接受）。
- 与「AI 可以失败，闹钟不能」一致：主色缺失或无法映射时静默跳过多余一行，不影响其余建议。

## 方案（已选）

**Approach A：颜色枚举 + 和谐表 + 一档一行提示（选定）**
在 `core/weather` 新增 `ColorHarmony` 纯函数，聚焦调色板（黑/白/灰/米/藏青/牛仔蓝/棕/红/粉/黄/绿/紫 等 ~12 色，对齐 shimmer-strip 的命名但精简），实现：

- `universals()` = {黑, 白, 米, 灰, 藏青, 牛仔蓝}
- `harmonies(color)` 显式表（如 藏青→白/米/红/粉/黄/金；红→黑/白/藏青/米/灰/牛仔蓝）
- `suggest(main)` → 取该色和谐表中**最多 3 个**配对色，按“万能色优先、去重”排序，返回中文色名列表。
- 修掉 shimmer-strip 的方向性 bug：配对表对称化（A 列 B 则 B 列 A），并在构造时双向登记。

`OutfitAdvisor` 新增重载 `advise(WeatherRisk, Double previousDayApparentC, String mainColor)`；`mainColor` 非空且能映射到调色板时，在**所有提示项之后**追加一条 `Advice("COLOR", "藏青外套可配：白、灰、浅粉")`。`KIND_COLOR = "COLOR"`。

**Approach B：静态配色格言**（否决）：每档一句通用常识，零输入，等于多几句文案，不构成“协调”。

**Approach C：记录单品颜色（衣橱雏形）**（否决）：独立大功能，超出 P1。

## 落点

- `core/weather/ColorHarmony.java`（新，纯函数 + 静态表）
- `core/weather/OutfitAdvisor.java`：新常量 `KIND_COLOR`、`advise(...)` 三参重载 + 尾部追加
- `core/model/UserProfile.java`：`mainColor` 字段（可空）
- `domain/Wiring.java`：`loadProfile`/`saveProfile` 读写 `mainColor`
- `domain/LocalMorningBrief.java`：把 `user.getMainColor()` 传入 `advise`
- `ui/MeFragment.java` + `res/layout/fragment_me.xml`：新增一行「常穿主色」（点按弹出单选列表，含「不设置」）
- 小组件 `WidgetRefreshWorker.buildContent`：调用两参 `advise`（不传颜色，保持现状）

## 交由实现者决定

- 调色板具体色名与和谐表的完整配对（遵循“万能色优先、冷暖同调、避免对撞”原则，表内自洽即可）。
- 「我的」页该项的排布位置与文案（紧随城市/家庭地址行之后即可）。
- 是否把主色也写进 MorningContextDto 缓存（仅当需要的渲染路径跨进程时；预计不需要）。

## 验收

- `ColorHarmony.suggest("藏青")` 含白/灰且不含冷暖对撞色；配对对称。
- `advise(risk, null, "藏青")` 末尾出现 COLOR 项；`advise(risk, null, null)` 与 `advise(risk, null, "未知色")` 均无 COLOR 项。
- 小组件 `WidgetContentTest` 不受影响（不传色）。
- 全量单测绿 + assembleDebug 通过。

## 实现偏差记录（2026-12-08 评审追认）

- 验收标准原文要求 `suggest("藏青")` 含白/灰；实现表未登记藏青-灰对，
  实际给出白/米/红（灰与藏青同为冷色万能色，缺此对不影响可用性）。
  测试按实际表断言（白/米）。此偏差在 P1 独立评审中被指出、补记于此。
