package com.wjh.wakewise.core.weather;

/**
 * 决策引擎消费的晨间天气风险摘要（自 backend/domain/weather 移植）。
 * available=false 表示数据不可用（降级路径）。
 */
public record WeatherRisk(
        boolean available,
        String level,
        double precipProbability,
        double precipMm,
        double temperatureC,
        Integer weatherCode,
        String alertLevel,
        double qualityScore,
        /** 体感温度（℃）；Data missing 时为 temperatureC 本身。 */
        double apparentTemperatureC,
        /** 最大风速（km/h，晨间窗口内最大值）；数据缺失为 0。 */
        double windSpeedKmh,
        /** 最大阵风（km/h）；数据缺失为 0。 */
        double windGustKmh,
        /** 晨间最大紫外线指数（0-11+）；缺测为 0。 */
        double uvIndex,
        /** 晨间平均相对湿度（%）；缺测为 0。 */
        double humidity,
        /** 全天最高体感（℃）；无全天数据时为 DAY_MISSING。 */
        double dayMaxApparentC,
        /** 全天最低体感（℃）；无全天数据时为 DAY_MISSING。 */
        double dayMinApparentC,
        /** 晚间（19:00 起）平均体感（℃）；无全天数据时为 DAY_MISSING。 */
        double eveningApparentC,
        /** 晨间窗口最低气温（℃）；缺测为 TEMP_MISSING。 */
        double morningTempMinC,
        /** 晨间窗口最高气温（℃）；缺测为 TEMP_MISSING。 */
        double morningTempMaxC) {

    /** 全天画像缺测哨兵（旧构造/旧缓存）。 */
    public static final double DAY_MISSING = 999.0;

    /** 气温缺测哨兵（旧构造/旧缓存无气温区间）。 */
    public static final double TEMP_MISSING = 999.0;

    /** 是否有晨间气温区间。 */
    public boolean hasMorningRange() {
        return morningTempMinC < 900 && morningTempMaxC < 900;
    }

    public static final String LEVEL_NONE = "NONE";
    public static final String LEVEL_LIGHT = "LIGHT";
    public static final String LEVEL_MODERATE = "MODERATE";
    public static final String LEVEL_HEAVY = "HEAVY";

    public static WeatherRisk unavailable() {
        return new WeatherRisk(false, LEVEL_NONE, 0, 0, 0, null, null, 0.0, 0, 0, 0, 0, 0,
                DAY_MISSING, DAY_MISSING, DAY_MISSING, TEMP_MISSING, TEMP_MISSING);
    }

    /** 兼容旧调用点的八参构造：体感/风力/UV/湿度缺省。 */
    public WeatherRisk(boolean available, String level, double precipProbability, double precipMm,
                       double temperatureC, Integer weatherCode, String alertLevel, double qualityScore) {
        this(available, level, precipProbability, precipMm, temperatureC, weatherCode, alertLevel,
                qualityScore, temperatureC, 0, 0, 0, 0, DAY_MISSING, DAY_MISSING, DAY_MISSING,
                TEMP_MISSING, TEMP_MISSING);
    }

    /** 十一参兼容构造（UV/湿度缺省）。 */
    public WeatherRisk(boolean available, String level, double precipProbability, double precipMm,
                       double temperatureC, Integer weatherCode, String alertLevel, double qualityScore,
                       double apparentTemperatureC, double windSpeedKmh, double windGustKmh) {
        this(available, level, precipProbability, precipMm, temperatureC, weatherCode, alertLevel,
                qualityScore, apparentTemperatureC, windSpeedKmh, windGustKmh, 0, 0,
                DAY_MISSING, DAY_MISSING, DAY_MISSING, TEMP_MISSING, TEMP_MISSING);
    }

    /** 是否有完整全天画像（最高/最低/晚间体感齐全）。 */
    public boolean hasDayProfile() {
        return dayMaxApparentC < 900 && dayMinApparentC < 900 && eveningApparentC < 900;
    }

    /** 十三参兼容构造（全天画像缺测）：旧调用点与旧测试回放用。 */
    public WeatherRisk(boolean available, String level, double precipProbability, double precipMm,
                       double temperatureC, Integer weatherCode, String alertLevel, double qualityScore,
                       double apparentTemperatureC, double windSpeedKmh, double windGustKmh,
                       double uvIndex, double humidity) {
        this(available, level, precipProbability, precipMm, temperatureC, weatherCode, alertLevel,
                qualityScore, apparentTemperatureC, windSpeedKmh, windGustKmh, uvIndex, humidity,
                DAY_MISSING, DAY_MISSING, DAY_MISSING, TEMP_MISSING, TEMP_MISSING);
    }

    /** 十六参兼容构造（无晨间气温区间）：旧调用点与旧测试回放用。 */
    public WeatherRisk(boolean available, String level, double precipProbability, double precipMm,
                       double temperatureC, Integer weatherCode, String alertLevel, double qualityScore,
                       double apparentTemperatureC, double windSpeedKmh, double windGustKmh,
                       double uvIndex, double humidity,
                       double dayMaxApparentC, double dayMinApparentC, double eveningApparentC) {
        this(available, level, precipProbability, precipMm, temperatureC, weatherCode, alertLevel,
                qualityScore, apparentTemperatureC, windSpeedKmh, windGustKmh, uvIndex, humidity,
                dayMaxApparentC, dayMinApparentC, eveningApparentC, TEMP_MISSING, TEMP_MISSING);
    }

    /** 紫外线等级：0-2 低 / 3-5 中 / 6-7 高 / 8+ 很高。 */
    public int uvLevel() {
        if (uvIndex < 3) return 0;
        if (uvIndex < 6) return 1;
        if (uvIndex < 8) return 2;
        return 3;
    }

    /** 风力等级（蒲福风级简化：按 km/h 分档，用于穿搭与出行提示）。 */
    public int windLevel() {
        double max = Math.max(windSpeedKmh, windGustKmh);
        if (max >= 62) return 7;   // 大风
        if (max >= 50) return 6;
        if (max >= 39) return 5;
        if (max >= 29) return 4;
        if (max >= 20) return 3;
        if (max >= 12) return 2;
        if (max >= 6) return 1;
        return 0;
    }

    public boolean heavy() {
        return available && (precipProbability >= 0.60 || precipMm >= 5.0);
    }

    public boolean moderate() {
        return available && !heavy() && (precipProbability >= 0.30 || precipMm >= 1.5);
    }

    public boolean light() {
        return available && !heavy() && !moderate() && (precipProbability >= 0.05 || precipMm >= 0.2);
    }

    public boolean severeAlert() {
        return available && weatherCode != null && (weatherCode >= 95 || (weatherCode >= 65 && weatherCode < 70));
    }
}
