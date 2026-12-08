package com.wjh.wakewise.core.weather;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 晨间穿搭与出行建议（纯函数、确定性）：按体感温度分档给出衣着建议，
 * 再叠加风力、降水、阵风三个维度做提醒。所有阈值集中在本类，便于调整。
 *
 * 体感温度优先（apparentTemperature），缺失回落气温；风力取风速与阵风的较大值
 * （穿衣感受取决于瞬时风感）。
 */
public final class OutfitAdvisor {

    /** 一条建议：kind 用于 UI 分组着色，text 直接展示。 */
    public record Advice(String kind, String text) {
    }

    /** 建议聚合：title 为卡片标题，items 为分条内容。 */
    public record Result(String title, String summary, List<Advice> items) {

        public boolean available() {
            return title != null;
        }

        public static Result unavailable() {
            return new Result(null, null, List.of());
        }
    }

    public static final String KIND_CLOTHING = "CLOTHING";
    public static final String KIND_WIND = "WIND";
    public static final String KIND_RAIN = "RAIN";
    public static final String KIND_TIP = "TIP";
    /** 分层结构：贴身层 / 中间层 / 外层（仅在有叠穿时输出）。 */
    public static final String KIND_LAYER = "LAYER";
    /** 主色配色（排在所有提示之后；只有用户设了常穿主色时才输出）。 */
    public static final String KIND_COLOR = "COLOR";

    private OutfitAdvisor() {
    }

    public static Result advise(WeatherRisk weather) {
        return advise(weather, null);
    }

    /**
     * @param previousDayApparentC 昨日晨间体感均值（℃）；null 表示无历史，跳过"与昨天对比"。
     *                             由 Open-Meteo 48 小时响应算出，属增强信息，缺失不影响其余建议。
     */
    public static Result advise(WeatherRisk weather, Double previousDayApparentC) {
        return advise(weather, previousDayApparentC, null);
    }

    /**
     * @param mainColor 用户常穿主色（调色板中文名）；null/空白/未知色跳过配色项。
     */
    public static Result advise(WeatherRisk weather, Double previousDayApparentC, String mainColor) {
        return advise(weather, previousDayApparentC, mainColor, null);
    }

    /**
     * @param occasion 场合代码：COMMUTE（通勤）/ SPORT（运动）；null/日常/未知按无场合处理。
     */
    public static Result advise(WeatherRisk weather, Double previousDayApparentC, String mainColor,
                                String occasion) {
        return advise(weather, previousDayApparentC, mainColor, occasion, List.of());
    }

    /** 衣橱单品（核心值对象）：category 为 TOP/BOTTOM/OUTER/SHOES/ACCESSORY，color 为调色板中文名。 */
    public record OwnedItem(String category, String color) {
    }

    /**
     * @param owned 衣橱单品（可空/空=无衣橱数据，行为与四参一致）：鞋子单品会具体化摘要鞋段，
     *              与主色协调的已有单品会让配色建议落到实处，缺外套时给"缺一件"提示。
     */
    public static Result advise(WeatherRisk weather, Double previousDayApparentC, String mainColor,
                                String occasion, List<OwnedItem> owned) {
        List<OwnedItem> safeOwned = owned == null ? List.of() : owned;
        if (weather == null || !weather.available()) {
            return Result.unavailable();
        }
        double feels = weather.apparentTemperatureC() > -100
                ? weather.apparentTemperatureC() : weather.temperatureC();
        List<Advice> items = new ArrayList<>();

        // 1. 衣着主体：按体感分档
        Clothing clothing = clothingFor(feels);
        items.add(new Advice(KIND_CLOTHING, clothing.text));

        // 2. 风力：影响外套厚度与出行体验
        double wind = Math.max(weather.windSpeedKmh(), weather.windGustKmh());
        int level = weather.windLevel();
        if (level >= 6) {
            items.add(new Advice(KIND_WIND, String.format(Locale.US,
                    "风力 %d 级（%.0f km/h），注意防风，建议穿防风外套并避开高空坠物区域", level, wind)));
        } else if (level >= 4) {
            items.add(new Advice(KIND_WIND, String.format(Locale.US,
                    "风力 %d 级（%.0f km/h），建议外套选防风款", level, wind)));
        } else if (level >= 2) {
            items.add(new Advice(KIND_WIND, String.format(Locale.US, "微风（%.0f km/h），体感舒适", wind)));
        }

        // 3. 降水：与衣物材质/装备联动
        if (weather.heavy()) {
            items.add(new Advice(KIND_RAIN, "较强降水，建议防泼水外套 + 雨伞，鞋选防水款"));
        } else if (weather.moderate()) {
            items.add(new Advice(KIND_RAIN, "有中雨，记得带伞，避免浅色鞋"));
        } else if (weather.light()) {
            items.add(new Advice(KIND_RAIN, "可能有零星小雨，带把折叠伞更稳妥"));
        }

        // 3.4 分层结构：紧跟在降水之后（小组件取"第一条非衣着项"仍命中风力/降水）
        for (String layer : clothing.layers) {
            items.add(new Advice(KIND_LAYER, layer));
        }

        // 3.5 紫外线：防晒提示（白天出门相关）
        if (weather.uvLevel() >= 2) {
            items.add(new Advice(KIND_TIP, weather.uvLevel() >= 3
                    ? String.format(Locale.US, "紫外线很强（UV %.1f），务必防晒：帽子/墨镜/防晒霜", weather.uvIndex())
                    : String.format(Locale.US, "紫外线较强（UV %.1f），建议涂防晒", weather.uvIndex())));
        }

        // 3.6 湿度：影响体感（闷热/干冷）
        if (weather.humidity() >= 80) {
            items.add(new Advice(KIND_TIP, String.format(Locale.US,
                    "湿度较高（%.0f%%），衣物选透气排汗的", weather.humidity())));
        } else if (weather.humidity() > 0 && weather.humidity() <= 30) {
            items.add(new Advice(KIND_TIP, String.format(Locale.US,
                    "空气干燥（%.0f%%），注意补水与润肤", weather.humidity())));
        }

        // 4. 附加提示：昼夜温差、极端温度
        if (feels <= 0) {
            items.add(new Advice(KIND_TIP, "体感低于冰点，注意保暖防滑"));
        } else if (feels >= 30) {
            items.add(new Advice(KIND_TIP, "体感偏热，注意防晒与补水，选透气面料"));
        } else if (weather.severeAlert()) {
            items.add(new Advice(KIND_TIP, "有强天气预警，出门前再确认一次天气"));
        }

        // 4.5 全天画像：昼夜温差（中午脱外套）与晚归降温（需快照全天字段，缺测跳过）
        if (weather.hasDayProfile()) {
            double swing = weather.dayMaxApparentC() - weather.dayMinApparentC();
            if (swing >= 10 && !clothing.layers.isEmpty()) {
                items.add(new Advice(KIND_TIP, String.format(Locale.US,
                        "昼夜温差 %.0f℃（最高 %.0f℃），中午可脱外套", swing, weather.dayMaxApparentC())));
            }
            if (weather.eveningApparentC() <= weather.dayMaxApparentC() - 5
                    && weather.eveningApparentC() < 19) {
                items.add(new Advice(KIND_TIP, String.format(Locale.US,
                        "晚间体感降到 %.0f℃，晚归记得带件外套", weather.eveningApparentC())));
            }
        }

        // 5. 与昨天对比（差 ≥2℃ 才提示；无历史静默跳过；放在最后不影响小组件取"第一条非衣着项"）
        if (previousDayApparentC != null) {
            double diff = feels - previousDayApparentC;
            if (Math.abs(diff) >= 2) {
                int abs = (int) Math.round(Math.abs(diff));
                items.add(new Advice(KIND_TIP, diff < 0
                        ? "比昨天冷 " + abs + "℃，加件外套"
                        : "比昨天暖 " + abs + "℃，可少穿一层"));
            }
        }

        // 6. 主色配色（排在最后：小组件取"第一条非衣着项"不受影响；无主色静默跳过；
        //    衣橱里有协调色单品时落到实处）
        if (mainColor != null && !mainColor.isBlank() && ColorHarmony.known(mainColor)) {
            java.util.List<String> matches = ColorHarmony.suggest(mainColor);
            if (!matches.isEmpty()) {
                OwnedItem ownedMatch = null;
                for (OwnedItem item : safeOwned) {
                    if (item != null && item.color() != null
                            && matches.contains(item.color().trim())
                            && ("BOTTOM".equals(item.category()) || "OUTER".equals(item.category())
                            || "SHOES".equals(item.category()))) {
                        ownedMatch = item;
                        break;
                    }
                }
                if (ownedMatch != null) {
                    items.add(new Advice(KIND_COLOR,
                            "你衣橱里的" + ownedMatch.color().trim() + "色" + categoryName(ownedMatch.category())
                                    + "，和" + mainColor.trim() + "很搭"));
                } else {
                    items.add(new Advice(KIND_COLOR,
                            "「" + mainColor.trim() + "」可配：" + String.join("、", matches)));
                }
            }
        }

        // 场合调整：运动换鞋段+透气提示；通勤加仪表提示；其余（含未知）不改变建议
        // 衣橱：有鞋单品先具体化鞋段（运动场合再覆盖），需要外套却没有外套单品时提示缺一件
        String summary = clothing.summary;
        OwnedItem ownedShoes = null;
        boolean hasOuter = false;
        for (OwnedItem item : safeOwned) {
            if (item == null) {
                continue;
            }
            if ("SHOES".equals(item.category()) && ownedShoes == null) {
                ownedShoes = item;
            }
            if ("OUTER".equals(item.category())) {
                hasOuter = true;
            }
        }
        if (ownedShoes != null && !"SPORT".equals(occasion)) {
            String[] segments = summary.split(" · ");
            if (segments.length == 3) {
                String c = ownedShoes.color() == null ? "" : ownedShoes.color().trim();
                segments[2] = c.isEmpty() ? "鞋" : c + "色鞋";
                summary = String.join(" · ", segments);
            }
        }
        if (!safeOwned.isEmpty() && !clothing.layers.isEmpty() && !hasOuter) {
            items.add(new Advice(KIND_TIP, "衣橱里还没有外套单品，这套的外层需要另配一件"));
        }
        if ("SPORT".equals(occasion)) {
            String[] segments = summary.split(" · ");
            if (segments.length == 3) {
                segments[2] = "运动鞋";
                summary = String.join(" · ", segments);
            }
            items.add(new Advice(KIND_TIP, "运动场合：穿透气速干，鞋选抓地款"));
        } else if ("COMMUTE".equals(occasion)) {
            items.add(new Advice(KIND_TIP, "通勤场合：外套选利落防风款，注意仪表整洁"));
        }

        return new Result(clothing.title, summary, items);
    }

    /**
     * 体感温度分档：8 档对齐《穿衣气象指数》/和风天气穿衣指数的等级词
     * （炎热/热/舒适/较舒适/较冷/冷/寒冷/严寒），每档含标题、一句话摘要与完整建议。
     */
    private record Clothing(String title, String summary, String text, List<String> layers) {
    }

    private static Clothing clothingFor(double feels) {
        if (feels >= 29) {
            return new Clothing("炎热 · 清凉", "短袖 · 短裤 · 凉鞋",
                    "炎热（体感 " + fmt(feels) + "℃）：短袖短裤，注意防晒，多补充水分", List.of());
        }
        if (feels >= 24) {
            return new Clothing("热 · 短袖", "短袖 · 薄长裤/裙 · 运动鞋",
                    "热（体感 " + fmt(feels) + "℃）：短袖 T 恤 + 薄长裤或裙装，选透气面料", List.of());
        }
        if (feels >= 19) {
            return new Clothing("舒适 · 单层", "长袖/衬衫 · 长裤 · 休闲鞋",
                    "舒适（体感 " + fmt(feels) + "℃）：长袖单层即可，室内外都合适", List.of());
        }
        if (feels >= 14) {
            return new Clothing("较舒适 · 薄外套", "薄外套 + 长袖 · 长裤 · 运动鞋",
                    "较舒适（体感 " + fmt(feels) + "℃）：薄外套 + 长袖上衣，可随身带一件",
                    List.of("贴身层：长袖 T 恤", "外层：薄外套或开衫"));
        }
        if (feels >= 8) {
            return new Clothing("较冷 · 外套", "夹克/风衣 + 薄毛衣 · 长裤 · 休闲鞋",
                    "较冷（体感 " + fmt(feels) + "℃）：夹克或风衣 + 薄毛衣，注意脖子和手腕保暖",
                    List.of("贴身层：长袖打底", "中间层：薄毛衣或针织衫", "外层：夹克或风衣"));
        }
        if (feels >= 0) {
            return new Clothing("冷 · 厚外套", "厚外套 + 毛衣 · 长裤 · 靴子",
                    "冷（体感 " + fmt(feels) + "℃）：厚外套或大衣 + 毛衣 + 长裤，注意颈部和手部保暖",
                    List.of("贴身层：长袖打底", "中间层：毛衣或卫衣", "外层：大衣或厚外套"));
        }
        if (feels >= -5) {
            return new Clothing("寒冷 · 羽绒", "羽绒服 + 毛衣 · 加绒裤 · 保暖靴",
                    "寒冷（体感 " + fmt(feels) + "℃）：羽绒服 + 毛衣 + 加绒裤，戴好围巾手套",
                    List.of("贴身层：保暖内衣", "中间层：厚毛衣", "外层：羽绒服"));
        }
        return new Clothing("严寒 · 重保暖", "羽绒服 + 厚毛衣 · 加绒裤 · 保暖靴",
                "严寒（体感 " + fmt(feels) + "℃）：羽绒服 + 厚毛衣 + 加绒裤，围巾手套帽子齐全",
                List.of("贴身层：保暖内衣 + 加绒内胆", "中间层：厚毛衣", "外层：厚羽绒服 + 围巾手套"));
    }

    private static String categoryName(String category) {
        if (category == null) {
            return "单品";
        }
        return switch (category) {
            case "TOP" -> "上装";
            case "BOTTOM" -> "下装";
            case "OUTER" -> "外套";
            case "SHOES" -> "鞋";
            case "ACCESSORY" -> "配饰";
            default -> category;
        };
    }

    private static String fmt(double value) {
        return String.format(Locale.US, "%.0f", value);
    }
}
