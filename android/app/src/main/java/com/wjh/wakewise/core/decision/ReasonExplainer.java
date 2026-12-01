package com.wjh.wakewise.core.decision;

import com.wjh.wakewise.core.travel.TravelTime;
import com.wjh.wakewise.core.weather.WeatherRisk;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 「为什么调整」的用户视角解释（纯函数）。
 *
 * 背景：引擎内部归因是数学项（通勤时长波动余量 / 安全余量 / 起床延迟余量），
 * 对用户没有意义。用户想知道的是"下雨了？会堵车？"这类**真实原因**。
 *
 * 本类把引擎项 + 天气/路况事实翻译成人话，并给出优先级排序：
 * 降水 > 大风 > 紫外线 > 路况波动 > 起床习惯 > 通用安全余量。
 */
public final class ReasonExplainer {

    /** 一条原因：icon 用于 UI 强调，title 一行概括，detail 补充量化依据。 */
    public record Reason(String icon, String title, String detail) {
    }

    private ReasonExplainer() {
    }

    /**
     * @param weather 晨间天气（可 unavailable）
     * @param travel  真实 ETA（可 unavailable）
     * @param factors 引擎归因（用于判断是否需要出行/习惯类解释）
     * @param deltaMinutes 调整分钟数（负数=提前，正数=延后，0=不动）
     */
    public static List<Reason> explain(WeatherRisk weather, TravelTime travel,
                                       List<WakePlan.Factor> factors, int deltaMinutes) {
        List<Reason> reasons = new ArrayList<>();
        boolean weatherOk = weather != null && weather.available();

        if (weatherOk) {
            // 1. 降水：最能驱动用户理解的"提前"
            if (weather.heavy()) {
                reasons.add(new Reason("🌧", "有较强降水",
                        String.format(Locale.US, "降水概率 %.0f%%，累计 %.1fmm",
                                weather.precipProbability() * 100, weather.precipMm())));
            } else if (weather.moderate()) {
                reasons.add(new Reason("🌦", "有中雨",
                        String.format(Locale.US, "降水概率 %.0f%%",
                                weather.precipProbability() * 100)));
            } else if (weather.light()) {
                reasons.add(new Reason("🌂", "可能有零星小雨",
                        String.format(Locale.US, "降水概率 %.0f%%",
                                weather.precipProbability() * 100)));
            }

            // 2. 大风：影响骑行/步行速度
            int windLevel = weather.windLevel();
            if (windLevel >= 5) {
                reasons.add(new Reason("💨", "风力较大",
                        String.format(Locale.US, "%d 级（%.0f km/h），骑行/步行会更慢",
                                windLevel, Math.max(weather.windSpeedKmh(), weather.windGustKmh()))));
            } else if (windLevel >= 3) {
                reasons.add(new Reason("💨", "有风",
                        String.format(Locale.US, "%d 级（%.0f km/h）", windLevel, weather.windSpeedKmh())));
            }

            // 3. 极端温度：穿衣与体感
            double feels = weather.apparentTemperatureC();
            if (feels <= 0) {
                reasons.add(new Reason("🥶", "体感严寒",
                        String.format(Locale.US, "体感 %.0f°C，出门需要更多准备时间", feels)));
            } else if (feels >= 33) {
                reasons.add(new Reason("🥵", "体感炎热",
                        String.format(Locale.US, "体感 %.0f°C", feels)));
            }

            // 4. 紫外线：白天外出的提醒（不驱动调整，但用户想知道）
            if (weather.uvLevel() >= 2) {
                reasons.add(new Reason("☀️", weather.uvLevel() >= 3 ? "紫外线很强" : "紫外线较强",
                        String.format(Locale.US, "UV %.1f，建议防晒", weather.uvIndex())));
            }

            // 5. 湿度：闷热/干冷的体感来源
            if (weather.humidity() >= 80) {
                reasons.add(new Reason("💧", "湿度较高",
                        String.format(Locale.US, "%.0f%%，体感更闷", weather.humidity())));
            } else if (weather.humidity() > 0 && weather.humidity() <= 30) {
                reasons.add(new Reason("🏜", "空气干燥",
                        String.format(Locale.US, "%.0f%%，注意补水", weather.humidity())));
            }
        }

        // 5. 路况波动：真实 ETA 生效 + 引擎给出通勤余量时才有意义
        boolean hasTravelRisk = factors != null && factors.stream()
                .anyMatch(f -> "TRAVEL_TAIL_RISK".equals(f.code()) || "TRAFFIC_P90_INCREASE".equals(f.code()));
        if (hasTravelRisk) {
            int travelRisk = factors.stream()
                    .filter(f -> "TRAVEL_TAIL_RISK".equals(f.code()) || "TRAFFIC_P90_INCREASE".equals(f.code()))
                    .mapToInt(WakePlan.Factor::impactMinutes).sum();
            boolean realEta = travel != null && travel.available();
            reasons.add(new Reason("🚦", realEta ? "路况可能波动" : "通勤时间留了余量",
                    String.format(Locale.US, "拥堵时可能多花约 %d 分钟", travelRisk)));
        }

        // 6. 起床习惯：校准过的用户才展示（说明"你平时起床需要多久"）
        boolean hasWakeHabit = factors != null && factors.stream()
                .anyMatch(f -> "WAKE_LATENCY_MARGIN".equals(f.code()));
        if (hasWakeHabit) {
            int wakeRisk = factors.stream()
                    .filter(f -> "WAKE_LATENCY_MARGIN".equals(f.code()))
                    .mapToInt(WakePlan.Factor::impactMinutes).sum();
            if (wakeRisk >= 3) {
                reasons.add(new Reason("⏰", "给起床留了缓冲",
                        String.format(Locale.US, "按你的习惯约需 %d 分钟才起床", wakeRisk)));
            }
        }

        // 7. 兜底：没有任何具体原因却说"调整了"，说明是通用安全余量
        if (reasons.isEmpty() && deltaMinutes != 0) {
            reasons.add(new Reason("🛡", "预留了安全余量",
                    "为了更稳妥，整体留了几分钟缓冲"));
        }
        return reasons;
    }

    /** 一行摘要（首页大标题下方用）：取最重要的原因标题。 */
    public static String headline(List<Reason> reasons) {
        if (reasons == null || reasons.isEmpty()) {
            return null;
        }
        Reason first = reasons.get(0);
        return first.icon() + " " + first.title();
    }
}
