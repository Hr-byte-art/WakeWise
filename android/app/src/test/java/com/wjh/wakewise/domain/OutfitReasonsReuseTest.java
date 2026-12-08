package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.weather.WeatherRisk;
import com.wjh.wakewise.data.LocalDtos.MorningContextDto;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 缓存路径理由复用：只读缓存重建不打网络，天气未变时复用上一份简报的理由，
 * 避免 phase0（缓存带理由）→ phase1（重建无理由）的闪烁（同 previousApparentC 套路）。
 */
public class OutfitReasonsReuseTest {

    private WeatherRisk risk(double temp) {
        return new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0, 0, temp, 0, null, 0.95,
                temp, 0, 0);
    }

    private MorningContextDto stored(WeatherRisk risk, String reasons) {
        MorningContextDto dto = new MorningContextDto();
        dto.weatherRisk = risk;
        dto.outfitReasons = reasons;
        dto.outfitReasonsKey = LocalMorningBrief.reasonsKey(risk, null);
        return dto;
    }

    @Test
    public void reusesCachedReasonsWhenApparentUnchanged() {
        assertThat(LocalMorningBrief.reusedOutfitReasons(risk(12), stored(risk(12), "缓存里的理由。"), null))
                .isEqualTo("缓存里的理由。");
    }

    @Test
    public void ignoresCachedReasonsWhenWindChanged() {
        // 体感相同但风变了（阵风 50）→ 缓存理由（平静版）作废，不复用
        MorningContextDto last = stored(risk(12), "缓存里的理由。");
        WeatherRisk windy = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0, 0, 12, 0, null, 0.95,
                12, 30, 50);
        assertThat(LocalMorningBrief.reusedOutfitReasons(windy, last, null)).isNull();
    }

    @Test
    public void ignoresCachedReasonsWhenWeatherChanged() {
        assertThat(LocalMorningBrief.reusedOutfitReasons(risk(5), stored(risk(12), "缓存里的理由。"), null))
                .isNull();
    }

    @Test
    public void ignoresCachedReasonsWhenMainColorChanged() {
        MorningContextDto last = stored(risk(12), "「藏青」可配：白。");
        last.outfitReasonsKey = LocalMorningBrief.reasonsKey(risk(12), "藏青");
        assertThat(LocalMorningBrief.reusedOutfitReasons(risk(12), last, "红")).isNull();
        assertThat(LocalMorningBrief.reusedOutfitReasons(risk(12), last, "藏青")).isNotNull();
    }

    @Test
    public void noStoredBriefOrBlankReasonsYieldsNull() {
        assertThat(LocalMorningBrief.reusedOutfitReasons(risk(12), null, null)).isNull();
        assertThat(LocalMorningBrief.reusedOutfitReasons(risk(12), stored(risk(12), " "), null)).isNull();
        assertThat(LocalMorningBrief.reusedOutfitReasons(risk(12), stored(risk(12), null), null)).isNull();
        assertThat(LocalMorningBrief.reusedOutfitReasons(null, stored(risk(12), "缓存。"), null)).isNull();
    }
}
