# 衣橱虚拟人台预览 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 衣橱页点击单品即在人台上看到上身示意效果（部位染色，可叠整套、可取消）。

**Architecture:** 三层：`core/wardrobe/TryOnColors`（色名→低饱和色十六进制的纯函数，JVM 可测）→ `ui/TryOnView`（Canvas 自绘人台，按 category 染部位）→ `WardrobeActivity`/布局改造（整行点选，选中态只在内存）。

**Tech Stack:** 原生 Android（Java 17 + ViewBinding 不涉及，Canvas/Paint），Room 不动（仍 v14）。

**Spec:** `docs/superpowers/specs/2026-12-28-wardrobe-mannequin-preview-design.md`

## Global Constraints

- 不新增任何依赖；Room 版本仍为 14，无迁移、无表改动。
- 测试纯 JUnit4（`org.junit.Test`）+ AssertJ，不引入 Mockito/Robolectric/Spring 上下文。
- 注释与 UI 文案用中文；色值常量用十六进制字符串（JVM 测试可断言，不依赖 `android.graphics.Color`）。
- 提交信息末尾带 `Co-Authored-By: BaoCode <noreply@baocode.dev>`。
- 验证命令统一在 `android/` 下跑：`./gradlew test`（单测）、`./gradlew assembleDebug`（编译）。

## Review Focus

- 色名不在调色板（用户旧数据/脏数据）→ 必须回落占位色而非崩溃或返回 null。测试：`Task 1 Step 1` 的 unknown 分支。
- null/空白色名（"不限色"落库为空串）→ 同样回落占位色。测试：`Task 1 Step 1` 的 blank/null 分支。
- 12 个调色板色名一个不漏都有映射。测试：`Task 1 Step 1` 的全枚举断言。
- 同类别后选覆盖先选（一件外套替换另一件）→ `Task 3` 交互里 Map 以 category 为键天然覆盖；实现时不得改成以 itemId 为键。
- 选中态退出页面即清（不落库、不残留）→ 选中 Map 是 Activity 成员且不持久化；`Task 3` 实现时核对无任何写库调用。

---

### Task 1: 色名→颜色纯函数映射

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/core/wardrobe/TryOnColors.java`
- Test: `android/app/src/test/java/com/wjh/wakewise/core/wardrobe/TryOnColorsTest.java`

**Interfaces:**
- Consumes: `com.wjh.wakewise.core.weather.ColorHarmony.paletteInOrder()`（返回 12 个中文色名的 `List<String>`，已存在）。
- Produces: `public static String colorFor(String colorName)`——入参色名，返回 `"#RRGGBB"` 字符串；`public static final String PLACEHOLDER`（"#E9E9E4"）；`public static final String UNSELECTED`（"#F0F0EC"）。Task 2/3 用这三个名字。

- [ ] **Step 1: Write the failing test**

```java
package com.wjh.wakewise.core.wardrobe;

import com.wjh.wakewise.core.weather.ColorHarmony;
import org.junit.Test;
import static org.assertj.core.api.Assertions.assertThat;

public class TryOnColorsTest {

    @Test
    public void 调色板十二色全有映射且不冲突() {
        for (String name : ColorHarmony.paletteInOrder()) {
            String hex = TryOnColors.colorFor(name);
            assertThat(hex).startsWith("#").hasSize(7);
        }
        // 互不相同的色名给互不相同、且都不是占位/未选中色的值
        assertThat(ColorHarmony.paletteInOrder().stream()
                .map(TryOnColors::colorFor).distinct()).hasSize(12);
    }

    @Test
    public void 未知与空白色名回落占位色() {
        assertThat(TryOnColors.colorFor("荧光紫")).isEqualTo(TryOnColors.PLACEHOLDER);
        assertThat(TryOnColors.colorFor("")).isEqualTo(TryOnColors.PLACEHOLDER);
        assertThat(TryOnColors.colorFor(null)).isEqualTo(TryOnColors.PLACEHOLDER);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd android && ./gradlew test --tests "com.wjh.wakewise.core.wardrobe.TryOnColorsTest"`
Expected: 编译失败，`TryOnColors` 不存在。

- [ ] **Step 3: Implement `TryOnColors`**

静态不可实例化 final 类。私有 `Map<String, String>`（`Map.of` 或 static 块）按 spec 固定 12 个值：黑 #26262B、白 #F2F2EF、灰 #9C9C9A、米 #E6DCC8、藏青 #2E3A54、牛仔蓝 #5B7A9D、棕 #7A5642、红 #A63A38、粉 #DEB5B3、黄 #D3AE4E、绿 #5E7350、紫 #6C5B7B。`colorFor` 做 `trim` 后查表，查不到返回 `PLACEHOLDER`。

- [ ] **Step 4: Run test to verify it passes**

Run: `cd android && ./gradlew test --tests "com.wjh.wakewise.core.wardrobe.TryOnColorsTest"`
Expected: PASS（2 个测试）。

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/wjh/wakewise/core/wardrobe/TryOnColors.java \
        android/app/src/test/java/com/wjh/wakewise/core/wardrobe/TryOnColorsTest.java
git commit -m "feat(wardrobe): 色名到人台颜色纯函数映射

Co-Authored-By: BaoCode <noreply@baocode.dev>"
```

---

### Task 2: 人台自绘 View

**Files:**
- Create: `android/app/src/main/java/com/wjh/wakewise/ui/TryOnView.java`

**Interfaces:**
- Consumes: `TryOnColors.colorFor/PLACEHOLDER/UNSELECTED`（Task 1）；category 码 `"TOP"/"BOTTOM"/"OUTER"/"SHOES"/"ACCESSORY"`（与 `WardrobeActivity.CATEGORY_CODES` 一致）。
- Produces: `public void setWorn(String category, int colorInt)`——设置该类别部位颜色并重绘（同类别覆盖；传 `Color.parseColor(TryOnColors.PLACEHOLDER)` 语义上为"该件为不限色"，非脱下）；`public void clear(String category)`——脱掉该类别（回到 `UNSELECTED`）；`public void clearAll()`。Task 3 用这三个方法。

- [ ] **Step 1: Implement `TryOnView extends View`**

构造器 `(Context, AttributeSet)` 两个（XML 布局需要）。内部 `Map<String, Integer> worn`（category→colorInt，五个键预填 `UNSELECTED` 色）。

`onDraw` 布局（按 spec，示意不写实；画布以 `getWidth()/getHeight()` 归一，最小边约 1:2.6 人形比例）：
- 头：圆；颈：小矩形；躯干：圆角矩形；双臂：沿躯干两侧的窄圆角矩形（肩到腕）；双腿：两条窄圆角矩形（胯到踝）；双脚：两个扁矩形。所有部位底色 = `UNSELECTED` 或 worn 色。
- 染色映射：TOP=躯干+双臂上段（肩到肘）；BOTTOM=双腿；OUTER=双臂外侧半段+躯干左右两侧叠外套轮廓（画在 TOP 之上、露出 2dp 内里）；SHOES=双脚；ACCESSORY=手侧小方包（约 14dp 方块）。
- `setWorn/clear/clearAll` 改 map 后 `invalidate()`。五个未知 category 码直接忽略（`worn` 只认预填的键）。

中文 Javadoc：说明"示意人台、不写实；选中态不持久化"。

- [ ] **Step 2: Run build to verify it compiles**

Run: `cd android && ./gradlew assembleDebug`
Expected: BUILD SUCCESSFUL（新文件无引用错误；纯 View 暂无单测，视觉留待 Task 3 联调后人工/模拟器验证）。

- [ ] **Step 3: Commit**

```bash
git add android/app/src/main/java/com/wjh/wakewise/ui/TryOnView.java
git commit -m "feat(wardrobe): Canvas 人台 View，按类别染部位

Co-Authored-By: BaoCode <noreply@baocode.dev>"
```

---

### Task 3: 衣橱页接入人台与点选交互

**Files:**
- Modify: `android/app/src/main/res/layout/activity_wardrobe.xml`
- Modify: `android/app/src/main/java/com/wjh/wakewise/ui/WardrobeActivity.java`
- Modify: `TODO.md`（在衣橱相关条目附近补一行完成记录）

**Interfaces:**
- Consumes: `TryOnView.setWorn/clear/clearAll`（Task 2）；`TryOnColors.colorFor/PLACEHOLDER`（Task 1）；`WardrobeEntities.WardrobeItemEntity{id, category, color}`。
- Produces: 无（页面终点）。

- [ ] **Step 1: 布局加人台与提示**

`activity_wardrobe.xml` 的说明文字下方、`wardrobe_empty` 之前插入：`com.wjh.wakewise.ui.TryOnView`（`layout_width` 约见方、`layout_height="260dp"`、`layout_gravity="center_horizontal"`、`marginTop` 16dp）+ 其下 13sp 次要色提示文案"点下面的单品，立刻看到上身效果；再点一次脱下"。

- [ ] **Step 2: Activity 点选逻辑**

`WardrobeActivity` 加成员 `Map<Long, WardrobeItemEntity> selected`（itemId→item；选中态只在内存，onDestroy 自然清空，不落库）。`rowView` 改造：

- 整行 `setOnClickListener`：未选中 → `selected.put(item.id, item)`，`tryOnView.setWorn(item.category, Color.parseColor(TryOnColors.colorFor(item.color)))`；已选中 → `selected.remove(item.id)`，`tryOnView.clear(item.category)`（同类别后选覆盖先选：由 `setWorn` 的 map 语义保证——再次点别的同类单品时先 remove 旧 itemId 再 put 新的）。
- 行视觉：选中时 label 前加 "✓ " 前缀或色点（实现者定一种）；删除按钮点击事件保持独立（先于行点击消费，勿让删除触发选中）。
- `refresh()` 重建列表后按 `selected` 恢复各行选中态与 `tryOnView` 染色（删除单品时同步从 `selected` 移除并 `clear` 该类别）。

- [ ] **Step 3: Run all tests and build**

Run: `cd android && ./gradlew test assembleDebug`
Expected: 全部测试 PASS（含 Task 1 与既有回归），BUILD SUCCESSFUL。

- [ ] **Step 4: TODO.md 记录**

在 TODO.md 衣橱/穿搭相关小节补一行：`[x] 衣橱虚拟人台预览（点选单品部位染色，零网络零依赖，选中态不落库）`，日期 2026-12-29，不含提交号（提交后再补可留 TODO 流程）。

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/res/layout/activity_wardrobe.xml \
        android/app/src/main/java/com/wjh/wakewise/ui/WardrobeActivity.java TODO.md
git commit -m "feat(wardrobe): 衣橱点选单品即人台上身预览

Co-Authored-By: BaoCode <noreply@baocode.dev>"
```

---

## 真机/模拟器人工验证（非任务，实现完成后建议跑一遍）

安装 debug 包 → 我的 → 我的衣橱：录几件不同类别单品 → 点"白色上装"看躯干染白 → 点"藏青下装"看双腿染藏青 → 再点另一件上装看覆盖 → 点已选中项看脱下 → 删除已选中单品看人台同步清空。
