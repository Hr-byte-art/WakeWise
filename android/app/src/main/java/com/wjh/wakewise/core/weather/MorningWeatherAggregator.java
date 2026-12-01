package com.wjh.wakewise.core.weather;

import java.time.LocalTime;
import java.util.Optional;

/**
 * 晨间窗口（05:00-10:00 本地时间）天气聚合（自 backend WeatherService.fetchAndCache
 * 的纯计算部分抽出，逻辑逐字节保留）。
 *
 * 缓存层（2h TTL 快照表）属存储职责，单机版由 Room 侧承接，不在 core 层。
 */
public final class MorningWeatherAggregator {

    static final int WINDOW_START_HOUR = 5;
    static final int WINDOW_END_HOUR = 10;

    private MorningWeatherAggregator() {
    }

    /**
     * 聚合 HourlyForecast 为晨间天气快照；窗口内无数据（全缺测）返回 empty。
     */
    public static Optional<Snapshot> aggregate(OpenMeteoClient.HourlyForecast hourly) {
        double tempSum = 0;
        double apparentSum = 0;
        double windMax = 0;
        double gustMax = 0;
        double uvMax = 0;
        double humiditySum = 0;
        int tempCount = 0;
        double precipProbMax = 0;
        double precipMmTotal = 0;
        int codeMax = 0;
        for (int i = 0; i < hourly.time().size(); i++) {
            LocalTime hour = LocalTime.parse(hourly.time().get(i).substring(11));
            if (hour.getHour() < WINDOW_START_HOUR || hour.getHour() >= WINDOW_END_HOUR) {
                continue;
            }
            tempSum += hourly.temperatureC().get(i);
            apparentSum += hourly.apparentAt(i);
            windMax = Math.max(windMax, hourly.windAt(i));
            gustMax = Math.max(gustMax, hourly.gustAt(i));
            uvMax = Math.max(uvMax, hourly.uvAt(i));
            humiditySum += hourly.humidityAt(i);
            tempCount++;
            precipProbMax = Math.max(precipProbMax, hourly.precipProbability().get(i));
            precipMmTotal += hourly.precipMm().get(i);
            codeMax = Math.max(codeMax, hourly.weatherCode().get(i));
        }
        if (tempCount == 0) {
            return Optional.empty();
        }
        return Optional.of(new Snapshot(round(tempSum / tempCount, 2),
                round(precipProbMax / 100.0, 4),
                round(precipMmTotal, 2),
                codeMax,
                codeMax >= 95 ? "WARNING" : null,
                round(apparentSum / tempCount, 2),
                round(windMax, 1),
                round(gustMax, 1),
                round(uvMax, 1),
                round(humiditySum / tempCount, 0)));
    }

    /** 快照 → 决策引擎消费的 WeatherRisk（自 WeatherService.toRisk 移植）。 */
    public static WeatherRisk toRisk(Snapshot snapshot) {
        if (snapshot == null) {
            return WeatherRisk.unavailable();
        }
        double precipProbability = snapshot.precipProbability();
        double precipMm = snapshot.precipMm();
        String level = precipProbability >= 0.60 || precipMm >= 5.0 ? WeatherRisk.LEVEL_HEAVY
                : precipProbability >= 0.30 || precipMm >= 1.5 ? WeatherRisk.LEVEL_MODERATE
                : precipProbability >= 0.05 || precipMm >= 0.2 ? WeatherRisk.LEVEL_LIGHT
                : WeatherRisk.LEVEL_NONE;
        // 单机版 qualityScore 固定 0.95（后端快照表同值），置信度推导 0.65+0.30×0.95≈0.94
        return new WeatherRisk(true, level, precipProbability, precipMm,
                snapshot.temperatureC(), snapshot.weatherCode(), snapshot.alertLevel(), 0.95,
                snapshot.apparentTemperatureC(), snapshot.windSpeedKmh(), snapshot.windGustKmh(),
                snapshot.uvIndex(), snapshot.humidity());
    }

    /** 晨间窗口聚合快照（Room 侧落库时补 id/city/forecastTime/observedAt/expiresAt）。 */
    public record Snapshot(double temperatureC, double precipProbability, double precipMm,
                           int weatherCode, String alertLevel,
                           double apparentTemperatureC, double windSpeedKmh, double windGustKmh,
                           double uvIndex, double humidity) {

        /** 兼容旧调用点（无体感/风力）。 */
        public Snapshot(double temperatureC, double precipProbability, double precipMm,
                        int weatherCode, String alertLevel) {
            this(temperatureC, precipProbability, precipMm, weatherCode, alertLevel,
                    temperatureC, 0, 0, 0, 0);
        }
    }

    private static double round(double value, int scale) {
        return java.math.BigDecimal.valueOf(value)
                .setScale(scale, java.math.RoundingMode.HALF_UP).doubleValue();
    }
}
