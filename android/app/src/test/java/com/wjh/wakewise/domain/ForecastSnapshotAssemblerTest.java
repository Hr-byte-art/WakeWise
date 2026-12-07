package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.weather.MorningWeatherAggregator;
import com.wjh.wakewise.core.weather.OpenMeteoClient;
import com.wjh.wakewise.core.weather.OutfitAdvisor;
import com.wjh.wakewise.core.weather.WeatherRisk;

import org.junit.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 今日快照装配的日期过滤：48 小时（昨日+今日）响应里，昨日 05-10 点绝不能
 * 混入今日快照。抽取为纯方法后可直接断言（原接线在 Room 路径里无法单测）。
 */
public class ForecastSnapshotAssemblerTest {

    private static final LocalDate TARGET = LocalDate.of(2027, 1, 1);

    @Test
    public void todaySnapshotIgnoresYesterdayHours() {
        // 昨日 07:00 的 99℃ 与今日 06:00 的 3℃ 混在一次响应中
        OpenMeteoClient.HourlyForecast forecast = new OpenMeteoClient.HourlyForecast(
                List.of("2026-12-31T07:00", "2027-01-01T06:00"),
                List.of(99.0, 3.0),
                List.of(100, 20), List.of(9.9, 0.1), List.of(95, 2));

        Optional<MorningWeatherAggregator.Snapshot> snap =
                CachedWeatherSource.assembleSnapshot(forecast, TARGET);
        assertThat(snap).isPresent();
        assertThat(snap.get().temperatureC()).isEqualTo(3.0);
        assertThat(snap.get().weatherCode()).isEqualTo(2);
    }

    @Test
    public void previousDayIsReadFromYesterdayHoursOnly() {
        OpenMeteoClient.HourlyForecast forecast = new OpenMeteoClient.HourlyForecast(
                List.of("2026-12-31T05:00", "2026-12-31T09:00", "2027-01-01T05:00"),
                List.of(2.0, 4.0, 30.0),
                List.of(0, 0, 0), List.of(0.0, 0.0, 0.0), List.of(1, 1, 1));
        assertThat(CachedWeatherSource.assemblePreviousApparent(forecast, TARGET)).contains(3.0);
    }

    @Test
    public void malformedEntriesAreSkippedNotFatal() {
        // 只有日期没有时刻的畸形条目：应被跳过，其余有效昨日数据照用（2.0），
        // 今日快照（今日 06:00）仍正常产出——"AI 可以失败，闹钟不能"
        OpenMeteoClient.HourlyForecast forecast = new OpenMeteoClient.HourlyForecast(
                List.of("2026-12-31", "2026-12-31T07:00", "2027-01-01T06:00"),
                List.of(0.0, 2.0, 3.0),
                List.of(0, 0, 0), List.of(0.0, 0.0, 0.0), List.of(1, 1, 1));

        assertThat(CachedWeatherSource.assemblePreviousApparent(forecast, TARGET)).contains(2.0);
        assertThat(CachedWeatherSource.assembleSnapshot(forecast, TARGET)).isPresent();
    }

    @Test
    public void malformedTodayEntryDoesNotThrow() {
        // 今日某条时刻缺 HH:mm：aggregate 应跳过而非抛异常（否则整日天气被判不可用）
        OpenMeteoClient.HourlyForecast forecast = new OpenMeteoClient.HourlyForecast(
                List.of("2027-01-01", "2027-01-01T06:00"),
                List.of(0.0, 3.0),
                List.of(0, 0), List.of(0.0, 0.0), List.of(1, 1));
        assertThat(CachedWeatherSource.assembleSnapshot(forecast, TARGET))
                .get().extracting(MorningWeatherAggregator.Snapshot::temperatureC).isEqualTo(3.0);
    }

    @Test
    public void nullPreviousIsSkippedByAdvisor() {
        WeatherRisk risk = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0, 0, 12, 0, null, 0.95,
                12, 0, 0);
        OutfitAdvisor.Result r = OutfitAdvisor.advise(risk,
                CachedWeatherSource.assemblePreviousApparent(
                        new OpenMeteoClient.HourlyForecast(List.of(), List.of(), List.of(),
                                List.of(), List.of()), TARGET).orElse(null));
        assertThat(r.items()).noneMatch(a -> a.text().contains("比昨天"));
    }
}
