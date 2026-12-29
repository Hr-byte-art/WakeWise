package com.wjh.wakewise.core.weather;

import org.junit.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 晨间窗口聚合测试（自 backend WeatherService 聚合逻辑补的行为断言）：
 * 05:00-10:00 窗口过滤、阈值分级、全缺测降级。
 */
public class MorningWeatherAggregatorTest {

    private OpenMeteoClient.HourlyForecast forecast(List<String> time, List<Double> temps,
                                                     List<Integer> probs, List<Double> mm,
                                                     List<Integer> codes) {
        return new OpenMeteoClient.HourlyForecast(time, temps, probs, mm, codes);
    }

    @Test
    public void aggregatesOnlyMorningWindowHours() {
        // 04:00 在窗外、05:00-09:00 在窗内、10:00 起在窗外
        OpenMeteoClient.HourlyForecast hourly = forecast(
                List.of("2026-11-17T04:00", "2026-11-17T05:00", "2026-11-17T09:00", "2026-11-17T10:00"),
                List.of(-1.0, 2.0, 6.0, 100.0),
                List.of(100, 40, 20, 100),
                List.of(9.9, 0.6, 0.2, 9.9),
                List.of(99, 61, 2, 99));

        Optional<MorningWeatherAggregator.Snapshot> snapshot = MorningWeatherAggregator.aggregate(hourly);

        assertThat(snapshot).isPresent();
        // 均温只含 2.0/6.0；降水概率取窗内最大 40；雨量只加窗内 0.6+0.2；code 取窗内最大 61
        assertThat(snapshot.get().temperatureC()).isEqualTo(4.0);
        assertThat(snapshot.get().precipProbability()).isEqualTo(0.4);
        assertThat(snapshot.get().precipMm()).isEqualTo(0.8);
        assertThat(snapshot.get().weatherCode()).isEqualTo(61);
        assertThat(snapshot.get().alertLevel()).isNull();
    }

    @Test
    public void morningTemperatureRangeOnlyCountsWindowHours() {
        // 窗外 04:00 的 -9 / 10:00 的 20 不参与区间；窗内 -1 / 0 / 4 → 区间 -1~4
        OpenMeteoClient.HourlyForecast hourly = forecast(
                List.of("2026-11-17T04:00", "2026-11-17T05:00", "2026-11-17T07:00",
                        "2026-11-17T09:00", "2026-11-17T10:00"),
                List.of(-9.0, -1.0, 0.0, 4.0, 20.0),
                List.of(0, 0, 0, 0, 0),
                List.of(0.0, 0.0, 0.0, 0.0, 0.0),
                List.of(1, 1, 1, 1, 1));

        Optional<MorningWeatherAggregator.Snapshot> snapshot = MorningWeatherAggregator.aggregate(hourly);

        assertThat(snapshot).isPresent();
        assertThat(snapshot.get().morningTempMinC()).isEqualTo(-1.0);
        assertThat(snapshot.get().morningTempMaxC()).isEqualTo(4.0);
        WeatherRisk risk = MorningWeatherAggregator.toRisk(snapshot.get());
        assertThat(risk.hasMorningRange()).isTrue();
        assertThat(risk.morningTempMinC()).isEqualTo(-1.0);
        assertThat(risk.morningTempMaxC()).isEqualTo(4.0);
    }

    @Test
    public void legacySnapshotWithoutRangeFallsBackToSingleTemperature() {
        // 5 参兼容构造（旧缓存/旧回放）：无区间，hasMorningRange=false，展示回落单一均值
        MorningWeatherAggregator.Snapshot legacy = new MorningWeatherAggregator.Snapshot(20, 0.0, 0.0, 0, null);
        WeatherRisk risk = MorningWeatherAggregator.toRisk(legacy);
        assertThat(risk.hasMorningRange()).isFalse();
        assertThat(risk.morningTempMinC()).isEqualTo(WeatherRisk.TEMP_MISSING);
    }

    @Test
    public void thunderstormCodeSetsWarningAlert() {
        OpenMeteoClient.HourlyForecast hourly = forecast(
                List.of("2026-11-17T07:00"), List.of(20.0), List.of(70), List.of(6.0), List.of(95));
        Optional<MorningWeatherAggregator.Snapshot> snapshot = MorningWeatherAggregator.aggregate(hourly);

        assertThat(snapshot).isPresent();
        assertThat(snapshot.get().alertLevel()).isEqualTo("WARNING");
    }

    @Test
    public void noWindowHoursReturnsEmpty() {
        OpenMeteoClient.HourlyForecast hourly = forecast(
                List.of("2026-11-17T03:00", "2026-11-17T23:00"),
                List.of(1.0, 2.0), List.of(50, 50), List.of(1.0, 1.0), List.of(1, 1));
        assertThat(MorningWeatherAggregator.aggregate(hourly)).isEmpty();
    }

    @Test
    public void toRiskMapsThresholdLevels() {
        // 降水概率 70%/雨量 6.0 → HEAVY
        MorningWeatherAggregator.Snapshot heavy = new MorningWeatherAggregator.Snapshot(20, 0.70, 6.0, 95, "WARNING");
        assertThat(MorningWeatherAggregator.toRisk(heavy).level()).isEqualTo(WeatherRisk.LEVEL_HEAVY);
        // 40%/1.5mm → MODERATE
        MorningWeatherAggregator.Snapshot moderate = new MorningWeatherAggregator.Snapshot(20, 0.40, 1.5, 61, null);
        assertThat(MorningWeatherAggregator.toRisk(moderate).level()).isEqualTo(WeatherRisk.LEVEL_MODERATE);
        // 10%/0.3mm → LIGHT
        MorningWeatherAggregator.Snapshot light = new MorningWeatherAggregator.Snapshot(20, 0.10, 0.3, 2, null);
        assertThat(MorningWeatherAggregator.toRisk(light).level()).isEqualTo(WeatherRisk.LEVEL_LIGHT);
        // 无降水 → NONE
        MorningWeatherAggregator.Snapshot none = new MorningWeatherAggregator.Snapshot(20, 0.0, 0.0, 0, null);
        assertThat(MorningWeatherAggregator.toRisk(none).level()).isEqualTo(WeatherRisk.LEVEL_NONE);

        WeatherRisk risk = MorningWeatherAggregator.toRisk(moderate);
        assertThat(risk.available()).isTrue();
        assertThat(risk.qualityScore()).isEqualTo(0.95);
    }

    @Test
    public void aggregatesApparentTemperatureAndWind() {
        // 窗口内：体感 2/8 均值 5；风速最大 25；阵风最大 40；窗外大风不应计入
        OpenMeteoClient.HourlyForecast hourly = new OpenMeteoClient.HourlyForecast(
                List.of("2026-11-17T05:00", "2026-11-17T08:00", "2026-11-17T23:00"),
                List.of(3.0, 7.0, 30.0),
                List.of(10, 20, 90),
                List.of(0.0, 0.1, 5.0),
                List.of(1, 2, 95),
                List.of(2.0, 8.0, 35.0),      // apparent_temperature
                List.of(25.0, 12.0, 80.0),    // wind_speed_10m
                List.of(40.0, 18.0, 120.0));  // wind_gusts_10m

        Optional<MorningWeatherAggregator.Snapshot> snapshot = MorningWeatherAggregator.aggregate(hourly);

        assertThat(snapshot).isPresent();
        assertThat(snapshot.get().apparentTemperatureC()).isEqualTo(5.0);
        assertThat(snapshot.get().windSpeedKmh()).isEqualTo(25.0);
        assertThat(snapshot.get().windGustKmh()).isEqualTo(40.0);

        WeatherRisk risk = MorningWeatherAggregator.toRisk(snapshot.get());
        assertThat(risk.apparentTemperatureC()).isEqualTo(5.0);
        assertThat(risk.windGustKmh()).isEqualTo(40.0);
        assertThat(risk.windLevel()).isEqualTo(5); // 阵风 40 km/h
    }

    @Test
    public void missingWindFieldsDegradeToZero() {
        // 旧形状（无体感/风力列）：体感回落气温，风力 0 → 无风力建议
        OpenMeteoClient.HourlyForecast hourly = forecast(
                List.of("2026-11-17T07:00"), List.of(18.0), List.of(0), List.of(0.0), List.of(1));
        Optional<MorningWeatherAggregator.Snapshot> snapshot = MorningWeatherAggregator.aggregate(hourly);

        assertThat(snapshot).isPresent();
        assertThat(snapshot.get().apparentTemperatureC()).isEqualTo(18.0);
        assertThat(snapshot.get().windSpeedKmh()).isZero();
        assertThat(MorningWeatherAggregator.toRisk(snapshot.get()).windLevel()).isZero();
    }

    @Test
    public void nullSnapshotDegradesToUnavailable() {
        WeatherRisk risk = MorningWeatherAggregator.toRisk(null);
        assertThat(risk.available()).isFalse();
    }

    @Test
    public void datedAggregateIgnoresPreviousDayHours() {
        // 48 小时数据：昨日 07:00 的 99℃ 与今日 06:00 的 3℃ 混在一次响应中
        OpenMeteoClient.HourlyForecast hourly = forecast(
                List.of("2026-12-31T07:00", "2027-01-01T06:00"),
                List.of(99.0, 3.0),
                List.of(100, 20), List.of(9.9, 0.1), List.of(95, 2));
        Optional<MorningWeatherAggregator.Snapshot> snap =
                MorningWeatherAggregator.aggregate(hourly, java.time.LocalDate.of(2027, 1, 1));
        assertThat(snap).isPresent();
        assertThat(snap.get().temperatureC()).isEqualTo(3.0);
        assertThat(snap.get().weatherCode()).isEqualTo(2);
    }

    @Test
    public void previousDayMeanIgnoresTodayAndWindowEdges() {
        OpenMeteoClient.HourlyForecast hourly = forecast(
                List.of("2026-12-31T04:00", "2026-12-31T05:00", "2026-12-31T09:00",
                        "2026-12-31T10:00", "2027-01-01T05:00"),
                List.of(0.0, 2.0, 4.0, 99.0, -99.0),
                List.of(0, 0, 0, 0, 0), List.of(0.0, 0.0, 0.0, 0.0, 0.0), List.of(1, 1, 1, 1, 1));
        // 只取 12-31 的 05/09 两点（体感缺省=气温，均值 3.0）；跨年边界正确
        assertThat(MorningWeatherAggregator.previousDayApparentMean(hourly, java.time.LocalDate.of(2027, 1, 1)))
                .contains(3.0);
        // 数据里没有 12-30 → 14:00 那天，返回 empty
        assertThat(MorningWeatherAggregator.previousDayApparentMean(hourly, java.time.LocalDate.of(2026, 12, 31)))
                .isEmpty();
    }

    @Test
    public void computesDayProfileFromFullDayRows() {
        // 全天行：05:00 体感缺省=气温 10（晨间窗口），13:00 最高 26，22:00 晚间 16
        OpenMeteoClient.HourlyForecast hourly = forecast(
                List.of("2026-11-17T05:00", "2026-11-17T13:00", "2026-11-17T22:00", "2026-11-17T23:00"),
                List.of(10.0, 26.0, 16.0, 14.0),
                List.of(0, 0, 0, 0), List.of(0.0, 0.0, 0.0, 0.0), List.of(1, 1, 1, 1));
        Optional<MorningWeatherAggregator.Snapshot> snap =
                MorningWeatherAggregator.aggregate(hourly, java.time.LocalDate.of(2026, 11, 17));
        assertThat(snap).isPresent();
        assertThat(snap.get().dayMaxApparentC()).isEqualTo(26.0);
        assertThat(snap.get().dayMinApparentC()).isEqualTo(10.0);
        assertThat(snap.get().eveningApparentC()).isEqualTo(15.0); // 22/23 两点均值
    }
}
