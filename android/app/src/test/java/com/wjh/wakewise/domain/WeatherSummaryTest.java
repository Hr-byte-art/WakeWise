package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.weather.WeatherRisk;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 首页天气摘要文案：明早 05-10 点有气温区间时展示「最低~最高°C」，
 * 旧缓存（无区间）回落单一平均温；避免与「现在」实况混读。
 */
public class WeatherSummaryTest {

    private static WeatherRisk risk(double temp, double apparent, double min, double max) {
        return new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0, 0, temp, 0, null, 0.95,
                apparent, 5, 10, 1.2, 84,
                WeatherRisk.DAY_MISSING, WeatherRisk.DAY_MISSING, WeatherRisk.DAY_MISSING,
                min, max);
    }

    @Test
    public void usesMorningTemperatureRangeWhenAvailable() {
        assertThat(LocalMorningBrief.weatherSummary(risk(0.0, -3.0, -1.0, 4.0)))
                .isEqualTo("无降水，-1~4°C（体感 -3°C）");
    }

    @Test
    public void fallsBackToSingleAverageWithoutRange() {
        assertThat(LocalMorningBrief.weatherSummary(
                risk(0.0, -3.0, WeatherRisk.TEMP_MISSING, WeatherRisk.TEMP_MISSING)))
                .isEqualTo("无降水，0°C（体感 -3°C）");
    }
}
