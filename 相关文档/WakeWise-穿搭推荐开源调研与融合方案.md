# 穿搭推荐 · 开源调研与 WakeWise 融合方案

> 2026-12 调研。目标：为「今日穿搭」卡片与小组件升级内容质量。
> 调研范围：穿搭/搭配推荐算法、搭配规则与知识库、数据集、虚拟试穿、配色工具。
> 结论先行：**开源界 90% 的"搭配推荐"是视觉兼容性模型（要用户衣橱图片），与 WakeWise"只看天气给建议"的问题域不同；真正能直接复用的是"规则 + 文案知识库"和"色彩协调规则"两类。**

## 零、先对齐现状：我们的基线是什么

`android/.../core/weather/OutfitAdvisor.java`（107 行）是一个**纯函数规则引擎**：

- 输入：`WeatherRisk`（体感温度、气温、风速/阵风、降水概率/雨量、UV、湿度）。
- 衣着：按体感温度 7 档（<0 / <8 / <14 / <19 / <24 / <29 / ≥29）给"标题 + 一句话摘要 + 完整建议"。
- 叠加：风力蒲福 8 档、降水 3 档、UV 2 档、湿度两端、极端温度/强预警。
- 输出：`Result(title, summary, List<Advice(kind, text)>)`，首页卡片 + 2x2 桌面小组件共用。

**因此真正缺的不是"算法"，而是三样东西**：

1. **文案颗粒度**：现在一句"薄外套 + 长袖"，没有"为什么"、没有分层（贴身层/中间层/外层）概念、没有场合。
2. **时段视角**：天气只聚合了晨间 05:00–10:00 窗口，无法回答"中午会不会热到要脱外套""晚归要不要带件厚的"。
3. **搭配维度**：完全没有"上装/下装/鞋/配饰怎么凑一套"和"颜色搭不搭"——这是用户理解的"穿搭"，我们现在给的是"该穿多厚"。

以下按这四个缺口分类评估。

---

## 一、规则与知识库（性价比最高，★★★）

### 1. `ushi02/what_to_wear` — 天气穿搭推荐（最接近我们的场景）★★★

- **功能**：输入城市/定位 → 拿 Open-Meteo 逐小时预报 → 按"上装/中间层/外套/下装/鞋"各挑一件 + 配件 + 提示；支持"明天"规划、自定义衣橱（没有的单品不再推荐）、中英双语。
- **可复用（重点）**：
  - `src/lib/recommend.ts` 的**分层选择模型**：贴身层按"白天最高体感"选（怕中午热），外套按"早晚最低体感"选（怕早晚凉），下装和鞋按"平均体感"选——三个不同温度基准，这是我们现在缺的关键认知。
  - `src/data/baseWardrobe.ts` 的**带温度区间的单品词表**（如 `衬衫 range [15,28]`、`薄羽绒 range [1,12]`、`防水靴 rain:3`），天然可做"温度→单品"的匹配，且附 `windproof`/`rain` 属性供风/雨加分。
  - **提示规则集**：温差 ≥10℃ 才提示"中午可脱外套"、晚 19 点后体感比白天最高低 ≥5℃ 才提示"晚归带外套"、和前一天差 ≥2℃ 提示"变冷/变暖"、什么都没触发也兜底一句（避免卡片整块消失）。
  - **"凑合"语义**：衣橱里没有完全合适的 → 挑最接近的并标 `fallback`，同时告诉用户"买这件会明显更合适"。
- **活跃度**：0★，36 commits，最近 push 2026-10；**无 LICENSE 文件**（README 只说 Open-Meteo 非商用免费）。Vite/TS、有测试与 CI。
- **评估**：**不引入代码（无许可证，法律上不能抄）**，但把它的**规则结构与文案逻辑重写**成 Java 纯函数，是本轮最大收益。我们已有 Open-Meteo 客户端，接逐小时全天数据成本很低。

### 2. `TracySteel/shimmer-strip` — 自托管衣橱 + 穿搭引擎 ★★

- **功能**：React + Express 的自托管照片衣橱，按天气组合"上衣/下装/鞋/配饰"，含 Chaos 模式、穿着记录。
- **可复用**：
  - `src/outfitEngine.js` 的 **`OUTFIT_RULES`/`WEATHER_CONFIG` 配置化**：5 档天气（Hot/Warm/Mild/Cold/Rainy）× `avoid`（回避类目）/ `prefer`（偏好类目）/ `layerChance`（叠穿概率）/ 额外配饰。把"天气→策略"做成数据而不是 if-else。
  - **结构组合规则**：一件式（连衣裙可加外套/开衫；连体裤可加内搭）vs 两件式（上装+下装），再加鞋/包/帽/首饰。
  - `src/colours.js` 的**颜色协调评分**：万能色集合（黑/白/奶油/灰/藏青/牛仔）9 分、同色 7 分、显式和谐表 10 分、同冷暖调 6 分、中性色缓冲 7 分、冷暖对撞 3 分，整套取两两平均。**简单、可解释、易实现**（见第五节评审）。
- **活跃度**：13★，31 commits，最近 push 2026-07，MIT。
- **评估**：MIT 可参考；但它是"用户拍了衣橱照片"的场景，我们**没有衣橱数据**，只能取它的"天气档位 → 类目策略"和"配色打分"两块思想，落到文案上（如"藏青外套配卡其裤更稳"）。

### 3. `xiaoming130/dressing-advice` — 26 度穿衣法则 ★★

- **功能**：Python 小工具，按"当日气温 + 衣物保暖度 = 26℃"给成套搭配；8 个温度区间的搭配表（≥28 短袖短裤 … ≤0 保暖内衣+厚毛衣+厚羽绒），并附风力/UV/湿度提示。
- **可复用**：**温度区间 → 成套搭配的对照表**，颗粒度比我们现在的 7 档更"成套"（上衣+下装+外套一起给，而不是只说"薄外套+长袖"）。区间与我们 7 档略有出入，可合并校准。
- **活跃度**：1★，MIT，2026-09。
- **评估**：数值表可对照参考，代码无价值（Python 小脚本）。注意"26 度法则"是民间经验，非标准，只能做科普文案，不能当科学依据。

### 4. `yuhinhsiung/clothesmate` — 本地 Android 衣柜 ★

- **功能**：Kotlin/Compose + Room 的纯本地衣柜，端侧 U²-Net 抠图、按天气+行程标签做**规则推荐**（含"推荐理由"与兜底组合）。
- **可复用**：**同为 Android + Room + 规则推荐**，且明确"天气缺失降级不影响其他功能"——和我们的降级哲学一致；其"推荐理由 + 兜底组合"的输出形态可直接对照。
- **活跃度**：2★，107 commits，Apache-2.0，最近 push 2026-11。
- **评估**：工程结构可借鉴（尤其天气降级与"今日"页的信息组织），规则内容看不到细节，价值中等。

### 5. `yinxiangpingfan/AiClouthes` — 中文 AI 穿搭助手 ★

- **功能**：Go + Fiber + SQLite，按实时天气推荐衣物、识别衣橱照片按场景搭配、AI 试穿；接高德天气、Vivo BlueLM/阿里云百炼。
- **活跃度**：6★，无 LICENSE，2026-06 后无更新。
- **评估**：中文场景与第三方选型可参考（高德天气与我们 ETA 同源），代码不建议引入（无许可证 + 依赖闭源 API）。

### 6. 标准与商业指数（不是代码，但最权威的文案依据）★★★

- **《穿衣气象指数》QX/T 385—2017**（中国气象局行业标准，2018-03-01 实施）：把穿衣指数定为 **1–7 级**，等级越高衣服越厚，综合考虑气温、湿度、风速、天空状况；标准出台前各地用 8 级体系（1–2 级夏季 <4mm 厚、3–5 级春秋 4–15mm、6–8 级冬季 >15mm）。
- **和风天气"生活指数"接口** `type=3` 穿衣指数：返回 `level`(1–8) + `category`（炎热/热/舒适/较舒适/较冷/冷/寒冷/严寒）+ `text` 建议文案，每级都有官方措辞。
- **可复用**：把我们 7 档映射到"炎热/热/舒适/…/严寒"的**官方分级词**，文案立刻有权威感；和风天气的 8 级文案可直接作为每档的措辞模板（若使用其 API 需按条款付费/授权，**只参考措辞不调接口**则无此问题）。
- **注意**：标准原文（含算法）需向气象出版社购买，网上流传的多是分级与示例，**不要宣称"符合 QX/T 385"**，只能说"参考其分级思路"。

---

## 二、搭配兼容性算法（学术，当前用不上，长期可埋点）★★

这一类的共同前提是**有单品图片/特征**，判断"这几件能不能搭成一套"（Compatibility Prediction）或"缺的那件该补什么"（Fill-in-the-Blank / CIR）。WakeWise 没有衣橱图片，**直接引入无输入**，但值得了解，未来若做"我的衣橱"功能可复用。

| 项目 | 功能 | 指标 | 活跃度 / 许可 | 评估 |
|---|---|---|---|---|
| [`bigohofone/outfit-transformer`](https://github.com/bigohofone/outfit-transformer)（原 owj0421） | CVPR'23 OutfitTransformer 实现，Transformer 学"整套穿搭"表示；CP + FITB + CIR | CP AUC 0.93→**0.95**（加 CLIP），FITB 67.02→**69.24** | 85★，MIT，2025-12 push | ★★ 代码质量尚可、有预计算 CLIP 特征，未来做衣橱时首选骨架 |
| [`WangXin93/fashion_compatibility_mcn`](https://github.com/WangXin93/fashion_compatibility_mcn) | ACM MM'19 多层比较网络，除预测兼容性还能**"诊断"是哪件破坏了搭配**并给出修订 | AUC 91.90 / FITB 64.35 | 88★，MIT，2024-08 push（代码停留 torch 1.0） | ★ 思路（诊断+修订）有意思，工程陈旧 |
| [`mvasil/fashion-compatibility`](https://github.com/mvasil/fashion-compatibility) | ECCV'18 类型感知嵌入，"同类型单品映射到可比较空间" | Polyvore Outfits 基准 | 173★，BSD-3，2025-12 push | ★ 经典基线，实现需老环境 |
| [`open-mmlab/mmfashion`](https://github.com/open-mmlab/mmfashion) | OpenMMLab 时尚工具箱：属性预测、识别检索、关键点、分割、**兼容性推荐**、虚拟试穿 | v0.4 起含兼容性模块 | 1.4k★，Apache-2.0，最后 release v0.5（2020-12），2024-05 后无 push | ★ 工具链完整但已停更，只作数据集/模型索引参考 |
| [`YiyanXu/DiFashion`](https://github.com/YiyanXu/DiFashion) | SIGIR'24 生成式穿搭推荐：扩散模型"生成"整套搭配 | — | 43★，无 LICENSE，2026-09 | ★ 生成式方向前沿，与文本建议无关 |

---

## 三、数据集（做不了端侧算法，但能喂"知识"和评测）★★

| 数据集 | 内容 | 许可 | 用途 |
|---|---|---|---|
| [Maryland Polyvore](https://github.com/xthan/polyvore-dataset)（`xthan/polyvore-dataset`） | 21,889 套搭配（17,316/1,497/3,076 划分），含单品名/类别/价格 | Apache-2.0（代码）；**原图 URL 已失效**（Polyvore 被 SSense 收购），需从 Kaggle 镜像取图 | 搭配兼容性基准的"祖师爷"，135★ |
| [Polyvore Outfits](https://huggingface.co/datasets/mvasil/polyvore-outfits)（type-aware） | 更大规模，nondisjoint/disjoint 划分，含成套与填空任务 | 学术用途 | ECCV'18 起的主流基准，~6GB |
| [Fashionpedia](https://github.com/KMnP/fashionpedia-api) | 27 主类 + 19 部件 + **294 细粒度属性** 的 ontology + 48K 带掩码图像 | API BSD-2；图像来自 iMaterialist 竞赛，**商用需核对** | 属性体系（面料/版型/领型/袖长）可直接整理成"搭配知识词典" |
| [DeepFashion / DeepFashion2](https://github.com/switchablenorms/deepfashion2) | 原版 80 万图 + **1000 描述性属性**；DF2 为 49 万图、13 类、检测/分割/检索 | 无 LICENSE 文件；原版官方要求**非商用科研** | 属性词表可参考；商用红线明确 |
| [AiDLab fAshIon-Data](https://github.com/AemikaChow/AiDLab-fAshIon-Data) | 数据集索引：FashionAI 属性、O4U（**个人**搭配偏好）、A100（搭配美学）等 | **仅学术**，商用需邮件申请 | 找数据集的总目录，100★ |

**评估**：我们不做视觉模型，数据集**不直接引入**；唯一有价值的用法是 ① 从 Fashionpedia 属性体系里抄一份"面料/版型"术语表，让文案更具体（"选棉麻透气"而非"选透气面料"）；② 若未来做衣橱，Polyvore 是标准评测集。**注意所有"个人搭配"类数据集（O4U）都只许学术用。**

---

## 四、虚拟试穿（与当前产品无关，属"要不要做新功能"的决策）★

用户要求"一并列入"，故列出；但对"优化推荐建议内容"**没有帮助**——它们输出图片，不输出建议。

| 项目 | 功能 | 许可（关键） | 活跃度 | 评估 |
|---|---|---|---|---|
| [IDM-VTON](https://github.com/yisol/IDM-VTON)（ECCV'24） | 扩散模型真实场景试衣，社区生态最好（ComfyUI、一键包） | **CC BY-NC-SA 4.0（不可商用）** | 5.3k★，2026-10 push | ★ 效果好但许可红线；商用需另训/换许可 |
| [OOTDiffusion](https://github.com/levihsu/OOTDiffusion)（AAAI'25） | 半身/全身可控试衣，权重公开 | **CC BY-NC-SA 4.0（不可商用）** | 6.6k★，2024-05 后静默 | ★ 同上 |
| [CatVTON](https://github.com/Zheng-Chong/CatVTON-Page)（ICLR'25） | 仅 899M 参数的轻量试衣，concat 即插即用，训练/推理都省 | 权重 [HF `zhengchong/CatVTON`](https://huggingface.co/zhengchong/CatVTON) 为 **CC BY-NC-SA 4.0**；原代码仓已迁为项目页 | 项目页 1.9k★ | ★ 轻量适合端侧探索，但许可同样非商用 |
| [Leffa](https://github.com/franciszzj/Leffa)（CVPR'25） | "attention 流场"减少细节失真，试衣 + 姿态迁移统一 | **MIT（唯一明确可商用）** | 1.7k★，2025-09 push | ★★ 若将来要做试穿，这是**唯一许可干净**的选项 |
| [OutfitAnyone](https://github.com/HumanAIGC/OutfitAnyone)（阿里） | 效果最好的试衣 demo | **权重未开源**（HF 仅托管 demo） | 6.0k★，2024-07 后无更新 | ★ 只可围观 |
| [awesome-virtual-try-on](https://github.com/minar09/awesome-virtual-try-on) | 论文/代码/数据集总目录 | — | 3.2k★，2026-12 push | 找 VTON 的第一入口 |
| [everything-virtual-try-on](https://github.com/tryonlabs/everything-virtual-try-on) | 同上，更精简 | — | 19★，2024 中停更 | 备用 |

**评估**：**本轮不建议引入**。试穿是重资产（GPU、模型体积、移动端不可行），且与"晨间一句话建议"的产品叙事无关；若未来要做"我的衣柜 + 试穿"，Leffa（MIT）是唯一可商用的起点。

---

## 五、色彩与配色工具（低成本提升文案"搭配感"）★★

### 1. `colour-science/colour` — 色彩科学 Python 库 ★★
- 2.7k★，BSD-3，2026-12 仍在 push（最活跃的一个）。
- 提供 CIE Lab/LCh、OkLab、CAM16-UCS 等感知均匀色彩空间，`delta_E()` 支持 **CIEDE2000** 等多种色差；**不做"配色和谐"判定**，只提供色差与转换。
- **可复用**：若要给"两件颜色搭不搭"一个客观分数，CIEDE2000 是行业标准。但注意：**色差小 ≠ 搭配好**（同色系过近反而单调），所以纯色差不能替代规则。

### 2. `material-foundation/material-color-utilities` — HCT 色彩系统 ★★
- 2.3k★，Apache-2.0，2026-12 仍在维护；Google Material 3 的配色基础库，含 HCT 空间、色调/色度/明度调节、可访问性对比度。
- **可复用**：适合做"同色系深浅分层"（monochrome）与"强调色"的生成，比手写十六进制表靠谱。

### 3. `color-js/color.js` — 前端色彩库 ★
- 2.3k★，MIT，CSS Color 4 参考实现；支持 DeltaE 76/2000/CMC/Jz 与色域映射。若未来做 Web 端可参考。

### 4. 直接可抄的"配色规则表"：`shimmer-strip/src/colours.js` ★★★（见第一节）
不必引入库：**万能色 + 显式和谐表 + 冷暖调 + 中性缓冲**这套规则，20 行代码就能实现，且解释性远好于色差数值——正好适合"给你一句话建议"的形态。它的问题也明确：配对**有方向性**（Pink→Purple 有分、Purple→Pink 无分）、不反向检查，抄的时候要修。

**评估**：本轮只抄"配色规则表"（零依赖）；`colour-science` 留给未来"我的衣橱"做客观色差时再引入，且它是 Python 库，我们后端是 Java，需要另找 Java 实现（如 `colormath` 的 Java 移植）或自己实现 CIEDE2000（公式公开，约 30 行）。

---

## 六、LLM 造型师知识包（与我们已有的 LLM 解释链路天然契合）★★★

### `googlarz/fashion-skill` — Claude Code 造型师技能 ★★★

- **功能**：一份 `SKILL.md` + 15 篇 `references/`，教 LLM 做"深度个性化造型顾问"：体型/季节色彩分析、衣橱盘点、按场合出 2–3 套 look 并解释"为什么适合你"、购前检查、衣橱公式（formula）自动识别、穿着反馈学习。
- **可复用（重点）**：
  - `references/color-palette.md`：**四季色彩体系**（Cool Winter / Warm Autumn / …）+ "最佳色/强调色/避开色/规则"的输出结构——可直接变成"你的色彩档案"字段。
  - `references/formulas.md`：**穿搭公式自动识别**——同一"上装+下装+鞋"组合被记录 ≥3 次且反馈 positive 就叫一个公式，并按"全深色+通勤=Dark Office"自动命名。这与 WakeWise 的"行为学习"思路同构：**用历史行为沉淀个人规则**。
  - `references/outfit-builder.md`：**"为什么这样搭"的侧栏结构**（比例/色彩/领型/肩宽各一条，"具体到人而非通用建议"）；以及"匹配度"的构成（色彩体系契合 + 场合 + 比例）。
  - `references/photos.md` / `wardrobe-sprint.md`：拍照录入衣橱的引导话术。
- **活跃度**：26★，CC BY 4.0（**允许商用，需署名**），2026-05。
- **评估**：**本轮最值得抄的"提示词资产"**。我们的 `LlmPromptBuilder`/`LlmExplanationGenerator` 已有成熟的"只改文案、不编数字"红线，把这套知识结构接进去，可让穿搭建议从"一句话"升级为"一句话 + 三条理由"，且全部走 LLM 降级兜底（AI 失败 → 模板）。

### `melaniesigrid/OutfitOracle` — 天气 AI 造型师（仅参考，非开源）★
- Expo/RN + Cloudflare Worker → Claude，按城市天气 + 用户温度敏感度（怕冷/正常/怕热）+ 场合出结构化造型（5–6 件，每件含类别/名称/搭配细节/点缀色）。
- **许可**：**© 2026 保留所有权利，明确禁止复制/修改/在产品中使用**。
- **可复用**：只可读 README 的**产品形态**（温度敏感度作为输入、结构化 JSON 输出、装扮人格），不可抄代码/提示词。

---

## 七、综合评估与落地建议

### 按性价比排序

| 优先级 | 做什么 | 依据 | 工作量 |
|---|---|---|---|
| **P0** | 把 `OutfitAdvisor` 从"单层温度档"升级为**分层 + 温差**规则 | `what_to_wear/recommend.ts` 的三基准 + 温差/变暖变冷提示 | ✅ **已落地（2026-12-07，零迁移）**：分层 + 成套一行 + 与昨天对比；「白天最高 vs 早晚最低」需快照全天字段，留二期 |
| **P0** | 文案分级对齐**官方穿衣指数措辞**（炎热/热/舒适/…/严寒） | QX/T 385 + 和风天气 8 级文案 | ✅ **已落地（2026-12-07）**：7→8 档并补边界测试 |
| **P1** | 每套建议补 **1–3 条"为什么"/搭配要点** | `fashion-skill/outfit-builder.md` 的侧栏结构；`shimmer-strip/OUTFIT_RULES` 的 avoid/prefer | ✅ **已落地（2026-12-08）**：`OutfitReasoner` 模板理由（≤3 条）打底 + `OutfitReasonGenerator` 锁事实 LLM 润色（失败回落模板）；只拉天气路径调 LLM、缓存路径复用；小组件不显示 |
| **P1** | 加**颜色协调**提示（如"深色外套配浅色内搭更稳"） | `shimmer-strip/colours.js` 的万能色/和谐表（注意修方向性 bug） | ✅ **已落地（2026-12-07）**：`ColorHarmony` 纯函数（双向登记修方向性 bug）+ 我的页选常穿主色 + 卡片尾部一行配色建议；零迁移 |
| **P2** | 场合维度（通勤/运动/休闲） | `fashion-skill` 场合模板；`OutfitOracle` 的场合输入 | 需 UI 加选择，牵动首页/编辑页 |
| **P2** | "我的衣橱"（拍照/录入 → 从自己有的里挑） | `what_to_wear` 的 fallback/better 语义、`clothesmate` 的端侧抠图 | 大功能，需 Room 新表 + 抠图模型（U²-Net），单独立项 |
| **P3** | LLM 个性化理由 + 行为学习沉淀"穿搭公式" | `fashion-skill/formulas.md` 与现有 `BehaviorLearning` 同构 | 依赖 P1，且需埋"今天这套穿了吗"的反馈入口 |

### 明确不建议

- **搭配兼容性模型**（OutfitTransformer / MCN / mmfashion）：无衣橱图片输入，接了也是空转；且 mmfashion 已停更、MCN 环境陈旧。
- **虚拟试穿**（IDM-VTON / OOTDiffusion / CatVTON）：全部 **CC BY-NC-SA（不可商用）**，且与"晨间建议"产品叙事无关。唯一可商用的是 **Leffa（MIT）**，留作未来选项。
- **数据集**（Polyvore / DeepFashion / O4U）：均限学术，且我们不做视觉模型；只取 Fashionpedia 的**属性词表**做文案术语。
- **`what_to_wear` 的代码**：无 LICENSE，**不能复制代码**，只能读思路后重写——这点必须写进实现注释，避免后续误抄。

### 许可证速查（引入前必看）

| 可商用 | 项目 |
|---|---|
| ✅ MIT | outfit-transformer 实现、Leffa、shimmer-strip、dressing-advice、color.js |
| ✅ Apache-2.0 | mmfashion、marqo-FashionCLIP、material-color-utilities、clothesmate |
| ✅ BSD-3 | colour-science、mvasil/fashion-compatibility |
| ✅ CC BY 4.0（需署名） | fashion-skill |
| ⚠️ 学术/需申请 | Polyvore、DeepFashion(2)、Fashionpedia 图像、AiDLab 全部 |
| ❌ 不可商用 | IDM-VTON、OOTDiffusion、CatVTON（CC BY-NC-SA） |
| ❌ 无许可证（不可抄代码） | what_to_wear、OutfitOracle（明确保留权利）、AiClouthes |

### 与项目约定的衔接

- 改动仍遵循"**AI 可以失败，闹钟不能**"：所有新增理由/配色建议都走确定性规则优先、LLM 仅做润色、失败回落模板。
- `OutfitAdvisor` 是纯函数，改造须保**同输入同输出**与现有 `OutfitAdvisorTest` 可回放；新字段为增量，不破坏 `Result` 既有语义。
- 实现完成后同步 README「已知限制」与路演文档「实现状态速览」；README 第 202 行"未做昼夜温差、湿度、紫外线"已与实际不符（UV/湿度已接入），一并更正。
- 落地项按惯例登记进 `TODO.md`。

---

## 附：一句话逐个点评

- **what_to_wear**：规则结构最好的"同题作文"，无许可证 → 只学不抄。
- **shimmer-strip**：配色规则表最实用，MIT 可参考；场景是"有衣橱"。
- **dressing-advice**：26 度法则的成套对照表，民间经验，仅作数值参考。
- **clothesmate**：同为 Android+Room+规则推荐，参考工程结构与降级方式。
- **outfit-transformer**：要做"我的衣橱"时的首选模型骨架，当前无输入。
- **fashion_compatibility_mcn**：唯一会"指出哪件不搭"的，思路值得记，工程太旧。
- **fashionpedia**：唯一对"文案术语"有价值的资源（属性体系）。
- **IDM-VTON / OOTDiffusion / CatVTON**：效果好但不可商用，且不产出建议。
- **Leffa**：唯一 MIT 的可商用试穿，留作后手。
- **colour-science / material-color-utilities**：未来做客观配色评分时用，本轮只抄规则表。
- **fashion-skill**：LLM 造型知识包，CC BY 可商用，与现有 LLM 链路最契合。
