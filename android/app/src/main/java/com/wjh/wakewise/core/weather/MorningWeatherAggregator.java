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
        return aggregate(hourly, null);
    }

    /**
     * 按日期过滤后再聚合：拉两天数据（昨日+今日）时必须传 targetDate，
     * 否则昨日的 05:00-10:00 会混入今日快照。targetDate 为 null 时不按日期过滤（兼容旧调用）。
     */
    public static Optional<Snapshot> aggregate(OpenMeteoClient.HourlyForecast hourly,
                                               java.time.LocalDate targetDate) {
        double tempSum = 0;
        double tempMin = Double.POSITIVE_INFINITY;
        double tempMax = Double.NEGATIVE_INFINITY;
        double apparentSum = 0;
        double windMax = 0;
        double gustMax = 0;
        double uvMax = 0;
        double humiditySum = 0;
        int tempCount = 0;
        double precipProbMax = 0;
        double precipMmTotal = 0;
        int codeMax = 0;
        double dayMax = Double.NEGATIVE_INFINITY;
        double dayMin = Double.POSITIVE_INFINITY;
        double eveningSum = 0;
        int eveningCount = 0;
        int dayCount = 0;
        for (int i = 0; i < hourly.time().size(); i++) {
            String t = hourly.time().get(i);
            if (t.isBlank() || t.length() < 13) {
                continue; // 畸形时刻（缺 HH:mm）跳过，不让整日天气降级
            }
            if (targetDate != null && !t.startsWith(targetDate.toString())) {
                continue;
            }
            LocalTime hour = LocalTime.parse(t.substring(11));
            // 全天画像：在日期过滤之后、晨间窗口过滤之前累积（整天体感最高/最低/晚间均值）
            double apparent = hourly.apparentAt(i);
            dayMax = Math.max(dayMax, apparent);
            dayMin = Math.min(dayMin, apparent);
            dayCount++;
            if (hour.getHour() >= 19) {
                eveningSum += apparent;
                eveningCount++;
            }
            if (hour.getHour() < WINDOW_START_HOUR || hour.getHour() >= WINDOW_END_HOUR) {
                continue;
            }
            double hourTemp = hourly.temperatureC().get(i);
            tempSum += hourTemp;
            tempMin = Math.min(tempMin, hourTemp);
            tempMax = Math.max(tempMax, hourTemp);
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
                round(humiditySum / tempCount, 0),
                dayCount == 0 ? WeatherRisk.DAY_MISSING : round(dayMax, 2),
                dayCount == 0 ? WeatherRisk.DAY_MISSING : round(dayMin, 2),
                eveningCount == 0 ? WeatherRisk.DAY_MISSING : round(eveningSum / eveningCount, 2),
                round(tempMin, 2),
                round(tempMax, 2)));
    }

    /**
     * 昨日 05:00-10:00 体感均值（℃）：用于"比昨天冷/暖 X℃"提示。
     * 只取 targetDate 前一天、小时在晨间窗口内的点；无数据返回 empty。
     */
    public static java.util.Optional<Double> previousDayApparentMean(
            OpenMeteoClient.HourlyForecast hourly, java.time.LocalDate targetDate) {
        if (hourly == null || targetDate == null) {
            return java.util.Optional.empty();
        }
        String yesterday = targetDate.minusDays(1).toString();
        double sum = 0;
        int count = 0;
        for (int i = 0; i < hourly.time().size(); i++) {
            String t = hourly.time().get(i);
            if (t.isBlank() || t.length() < 13 || !t.startsWith(yesterday)) {
                continue;
            }
            int hour = LocalTime.parse(t.substring(11)).getHour();
            if (hour < WINDOW_START_HOUR || hour >= WINDOW_END_HOUR) {
                continue;
            }
            sum += hourly.apparentAt(i);
            count++;
        }
        return count == 0 ? java.util.Optional.empty() : java.util.Optional.of(sum / count);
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
                snapshot.uvIndex(), snapshot.humidity(),
                snapshot.dayMaxApparentC(), snapshot.dayMinApparentC(), snapshot.eveningApparentC(),
                snapshot.morningTempMinC(), snapshot.morningTempMaxC());
    }

    /** 晨间窗口聚合快照（Room 侧落库时补 id/city/forecastTime/observedAt/expiresAt）。 */
    public record Snapshot(double temperatureC, double precipProbability, double precipMm,
                           int weatherCode, String alertLevel,
                           double apparentTemperatureC, double windSpeedKmh, double windGustKmh,
                           double uvIndex, double humidity,
                           double dayMaxApparentC, double dayMinApparentC, double eveningApparentC,
                           double morningTempMinC, double morningTempMaxC) {

        /** 兼容旧调用点（无体感/风力）。 */
        public Snapshot(double temperatureC, double precipProbability, double precipMm,
                        int weatherCode, String alertLevel) {
            this(temperatureC, precipProbability, precipMm, weatherCode, alertLevel,
                    temperatureC, 0, 0, 0, 0,
                    WeatherRisk.DAY_MISSING, WeatherRisk.DAY_MISSING, WeatherRisk.DAY_MISSING,
                    WeatherRisk.TEMP_MISSING, WeatherRisk.TEMP_MISSING);
        }

        /** 兼容旧调用点（无晨间温度区间）。 */
        public Snapshot(double temperatureC, double precipProbability, double precipMm,
                        int weatherCode, String alertLevel,
                        double apparentTemperatureC, double windSpeedKmh, double windGustKmh,
                        double uvIndex, double humidity,
                        double dayMaxApparentC, double dayMinApparentC, double eveningApparentC) {
            this(temperatureC, precipProbability, precipMm, weatherCode, alertLevel,
                    apparentTemperatureC, windSpeedKmh, windGustKmh, uvIndex, humidity,
                    dayMaxApparentC, dayMinApparentC, eveningApparentC,
                    WeatherRisk.TEMP_MISSING, WeatherRisk.TEMP_MISSING);
        }
    }

    private static double round(double value, int scale) {
        return java.math.BigDecimal.valueOf(value)
                .setScale(scale, java.math.RoundingMode.HALF_UP).doubleValue();
    }
}
