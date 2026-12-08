package com.wjh.wakewise.core.weather;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 穿搭模板理由（纯函数、确定性）：把天气事实翻译成"为什么这样穿"的一句话要点。
 *
 * 顺序固定：衣着主因 > 风/雨（二选一）> 与昨天对比或主色配色，最多 3 条。
 * 数字全部取自 WeatherRisk 实测字段（体感优先、缺失回落气温，与 OutfitAdvisor 同口径）；
 * 本类不做任何推算，只陈述事实与常识因果。LLM 润色在 core/ai 层，本类只产模板。
 */
public final class OutfitReasoner {

    private OutfitReasoner() {
    }

    public static List<String> templateReasons(WeatherRisk weather, OutfitAdvisor.Result outfit,
                                               Double previousDayApparentC, String mainColor) {
        if (weather == null || !weather.available() || outfit == null || !outfit.available()) {
            return List.of();
        }
        double feels = weather.apparentTemperatureC() > -100
                ? weather.apparentTemperatureC() : weather.temperatureC();
        List<String> reasons = new ArrayList<>(3);

        // 1. 衣着主因
        reasons.add(clothingReason(feels));

        // 2. 风/雨（二选一）：大雨优先，其次大风，其次一般降水
        double wind = Math.max(weather.windSpeedKmh(), weather.windGustKmh());
        if (weather.heavy()) {
            reasons.add(String.format(Locale.US,
                    "明早有较强降水（概率 %.0f%%，雨量 %.0fmm），防泼水外套和防水鞋更稳妥",
                    weather.precipProbability() * 100, weather.precipMm()));
        } else if (weather.windLevel() >= 4) {
            reasons.add(String.format(Locale.US,
                    "风力 %d 级（%.0f km/h），普通外套挡不住穿透的风", weather.windLevel(), wind));
        } else if (weather.moderate() || weather.light()) {
            reasons.add(String.format(Locale.US,
                    "明早有降水（概率 %.0f%%，雨量 %.0fmm），带伞并避开浅色鞋",
                    weather.precipProbability() * 100, weather.precipMm()));
        }

        // 3. 与昨天对比（优先）；无对比时用主色配色
        if (previousDayApparentC != null && Math.abs(feels - previousDayApparentC) >= 2) {
            double diff = feels - previousDayApparentC;
            int abs = (int) Math.round(Math.abs(diff));
            reasons.add(diff < 0
                    ? "比昨天冷 " + abs + "℃，多穿一层"
                    : "比昨天暖 " + abs + "℃，可少穿一层");
        } else if (mainColor != null && ColorHarmony.known(mainColor)) {
            List<String> matches = ColorHarmony.suggest(mainColor);
            if (!matches.isEmpty()) {
                reasons.add("你常穿" + mainColor.trim() + "，配 " + String.join("、", matches) + " 都稳妥");
            }
        }

        return List.copyOf(reasons.subList(0, Math.min(3, reasons.size())));
    }

    /** 模板拼接：以「；」连接，保证句末「。」；空列表返回空串。 */
    public static String joinTemplates(List<String> reasons) {
        if (reasons == null || reasons.isEmpty()) {
            return "";
        }
        String joined = String.join("；", reasons).trim();
        if (!joined.endsWith("。")) {
            joined += "。";
        }
        return joined;
    }

    private static String clothingReason(double feels) {
        if (feels <= 0) {
            return "体感已低于冰点，保暖层不能少";
        }
        if (feels < 8) {
            return "体感只有 " + fmt(feels) + "℃，单层会被冷透";
        }
        if (feels < 14) {
            return "体感 " + fmt(feels) + "℃，早晚偏凉";
        }
        if (feels < 19) {
            return "体感 " + fmt(feels) + "℃，单层偏薄";
        }
        if (feels < 24) {
            return "体感 " + fmt(feels) + "℃在舒适区，一层刚好";
        }
        if (feels < 29) {
            return "体感 " + fmt(feels) + "℃偏热，透气优先";
        }
        return "体感 " + fmt(feels) + "℃很热，清凉透气优先";
    }

    private static String fmt(double value) {
        return String.format(Locale.US, "%.0f", value);
    }
}
