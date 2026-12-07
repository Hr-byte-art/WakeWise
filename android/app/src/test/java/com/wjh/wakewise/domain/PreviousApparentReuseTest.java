package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.weather.WeatherRisk;
import com.wjh.wakewise.data.LocalDtos.MorningContextDto;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 首页两段式渲染下的"与昨天对比"稳定性：
 * phase0 读到的简报带对比提示，phase1 用缓存重建时拿不到昨日历史——
 * 若不复用上一份简报里的昨日均值，提示会先出现后消失（闪烁）。
 */
public class PreviousApparentReuseTest {

    private WeatherRisk risk(double temp) {
        return new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0, 0, temp, 0, null, 0.95,
                temp, 0, 0);
    }

    private MorningContextDto stored(WeatherRisk risk, Double prev) {
        MorningContextDto dto = new MorningContextDto();
        dto.weatherRisk = risk;
        dto.previousApparentC = prev;
        return dto;
    }

    @Test
    public void reusesStoredPreviousWhenSameWeather() {
        WeatherRisk current = risk(12);
        MorningContextDto last = stored(risk(12), 16.0);
        assertThat(LocalMorningBrief.reusedPreviousApparent(current, last)).isEqualTo(16.0);
    }

    @Test
    public void ignoresStoredPreviousWhenWeatherChanged() {
        // 天气快照已更新（体感不同）→ 旧对比不再适用
        assertThat(LocalMorningBrief.reusedPreviousApparent(risk(5), stored(risk(12), 16.0)))
                .isNull();
    }

    @Test
    public void noStoredBriefOrNoStoredPreviousYieldsNull() {
        assertThat(LocalMorningBrief.reusedPreviousApparent(risk(12), null)).isNull();
        assertThat(LocalMorningBrief.reusedPreviousApparent(risk(12), stored(risk(12), null))).isNull();
        assertThat(LocalMorningBrief.reusedPreviousApparent(null, stored(risk(12), 16.0))).isNull();
    }
}
