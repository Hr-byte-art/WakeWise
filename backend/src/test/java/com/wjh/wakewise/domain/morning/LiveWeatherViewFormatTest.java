package com.wjh.wakewise.domain.morning;

import com.wjh.wakewise.domain.travel.AmapResponseParser;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * formatLive 纯函数单测：实况摘要组装（纯展示，摘要不含 reportTime，
 * 缓存命中路径该字段为 null）；实况不可用时返回 null 由调用方兜底。
 */
class LiveWeatherViewFormatTest {

    @Test
    void formatLiveComposesSummary() {
        var live = new AmapResponseParser.LiveWeather("5", "小雨", "87", "东北", "≤3", "2026-12-10 06:32:18");
        assertThat(MorningContextService.formatLive(live)).isEqualTo("现在 5°C · 小雨 · 湿度 87%");
    }

    @Test
    void formatLiveNullReturnsNull() {
        assertThat(MorningContextService.formatLive(null)).isNull();
    }
}
