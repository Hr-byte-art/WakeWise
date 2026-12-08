package com.wjh.wakewise.core.weather;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 配色协调规则（纯函数、确定性）：用户选一个常穿主色，推荐能与之搭配的颜色。
 *
 * 规则来源为经验法则整理（灵感来自 shimmer-strip 的 colours.js，但修掉了其
 * 配对表有方向性的 bug——本类在构造期双向登记，保证 A→B 与 B→A 同时存在）：
 *  - 万能色（黑/白/米/灰/藏青/牛仔蓝）与几乎所有颜色不冲突，推荐时优先；
 *  - 显式和谐对按冷暖同调、中性缓冲原则登记，绝不登记冷暖对撞对
 *    （如红-绿、黄-紫）；
 *  - 推荐只取前 3 个，避免文案过长。
 * 色名只认调色板内的中文名；未知/空白/null 一律返回空建议，由上层静默跳过。
 */
public final class ColorHarmony {

    /** 调色板顺序（选择器展示用，固定顺序不可用 Set.of 的无序迭代）。 */
    private static final List<String> PALETTE_ORDERED = List.of(
            "黑", "白", "灰", "米", "藏青", "牛仔蓝", "棕", "红", "粉", "黄", "绿", "紫");

    private static final Set<String> PALETTE = Set.copyOf(PALETTE_ORDERED);

    /** 万能色：与任意色搭配都不出错，推荐时排在最前。 */
    private static final Set<String> UNIVERSAL = Set.of("黑", "白", "米", "灰", "藏青", "牛仔蓝");

    /** 和谐表（无向语义，双向登记）：键为色名，值为与之协调的色名（插入序）。 */
    private static final Map<String, List<String>> HARMONY = buildHarmony();

    private ColorHarmony() {
    }

    private static Map<String, List<String>> buildHarmony() {
        Map<String, Set<String>> table = new LinkedHashMap<>();
        for (String color : PALETTE) {
            table.put(color, new LinkedHashSet<>());
        }
        // 登记时自动双向，保证对称性（测试 harmonyTableIsSymmetric 钉住）
        pair(table, "藏青", "白"); pair(table, "藏青", "米"); pair(table, "藏青", "红");
        pair(table, "藏青", "粉"); pair(table, "藏青", "黄");
        pair(table, "红", "黑"); pair(table, "红", "白"); pair(table, "红", "米"); pair(table, "红", "灰");
        pair(table, "绿", "棕"); pair(table, "绿", "米"); pair(table, "绿", "白"); pair(table, "绿", "藏青");
        pair(table, "紫", "白"); pair(table, "紫", "米"); pair(table, "紫", "灰"); pair(table, "紫", "粉");
        pair(table, "黄", "灰"); pair(table, "黄", "白"); pair(table, "黄", "牛仔蓝");
        pair(table, "粉", "灰"); pair(table, "粉", "白"); pair(table, "粉", "米");
        pair(table, "棕", "米"); pair(table, "棕", "白"); pair(table, "棕", "牛仔蓝");
        pair(table, "牛仔蓝", "白"); pair(table, "牛仔蓝", "米"); pair(table, "牛仔蓝", "灰");
        pair(table, "黑", "白"); pair(table, "黑", "灰"); pair(table, "黑", "米");
        pair(table, "灰", "白"); pair(table, "灰", "米");
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> e : table.entrySet()) {
            result.put(e.getKey(), List.copyOf(e.getValue()));
        }
        return Collections.unmodifiableMap(result);
    }

    private static void pair(Map<String, Set<String>> table, String a, String b) {
        table.get(a).add(b);
        table.get(b).add(a);
    }

    /** 色名是否在调色板内（null/空白 false）。 */
    public static boolean known(String colorName) {
        return colorName != null && PALETTE.contains(colorName.trim());
    }

    /** 调色板（供测试枚举对称性与设置页选择器）。 */
    public static Set<String> palette() {
        return PALETTE;
    }

    /** 调色板固定顺序（设置页主色选择器用）。 */
    public static List<String> paletteInOrder() {
        return PALETTE_ORDERED;
    }

    /** 该色的完整配对列表（包级可见）；未知色返回空列表。 */
    static List<String> suggestAll(String colorName) {
        if (colorName == null) {
            return List.of();
        }
        return HARMONY.getOrDefault(colorName.trim(), List.of());
    }

    /**
     * 给主色的配色建议：万能色优先、最多 3 个（按登记序稳定排序）。
     * 未知色/空白/null 返回空列表。
     */
    public static List<String> suggest(String colorName) {
        List<String> all = suggestAll(colorName);
        if (all.isEmpty()) {
            return List.of();
        }
        List<String> sorted = new ArrayList<>(all);
        // List.sort 稳定：万能色排前，同类保持登记序
        sorted.sort((x, y) -> {
            boolean xu = UNIVERSAL.contains(x);
            boolean yu = UNIVERSAL.contains(y);
            if (xu == yu) {
                return 0;
            }
            return xu ? -1 : 1;
        });
        return List.copyOf(sorted.subList(0, Math.min(3, sorted.size())));
    }
}
