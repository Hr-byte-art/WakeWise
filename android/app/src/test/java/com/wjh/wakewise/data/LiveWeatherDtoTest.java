package com.wjh.wakewise.data;

import com.wjh.wakewise.core.travel.AmapResponseParser;
import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 高德实况摘要组装（LiveWeatherDto.of，镜像后端 formatLive 的两个场景）：
 * 实况成功 → "现在 5°C · 小雨 · 湿度 87%"；实况不可用（null）→ null（UI 回落现状）。
 * 摘要不含 reportTime（缓存命中路径该字段为 null，Task 5 契约）。
 */
public class LiveWeatherDtoTest {

    @Test
    public void ofComposesLiveSummary() {
        // reportTime 取 null（镜像缓存命中路径），证明摘要不依赖该字段
        AmapResponseParser.LiveWeather live = live("5", "小雨", "87", "东北", "≤3", null);

        LocalDtos.LiveWeatherDto dto = LocalDtos.LiveWeatherDto.of(live);

        assertThat(dto).isNotNull();
        assertThat(dto.summary).isEqualTo("现在 5°C · 小雨 · 湿度 87%");
    }

    @Test
    public void ofNullReturnsNull() {
        // 实况失败（empty → null）：DTO 为 null，UI 回落现有预报摘要，绝不抛出
        assertThat(LocalDtos.LiveWeatherDto.of(null)).isNull();
    }

    private static AmapResponseParser.LiveWeather live(String temperatureC, String weather,
                                                        String humidity, String windDirection,
                                                        String windPower, String reportTime) {
        AmapResponseParser.LiveWeather snapshot = new AmapResponseParser.LiveWeather();
        snapshot.temperatureC = temperatureC;
        snapshot.weather = weather;
        snapshot.humidity = humidity;
        snapshot.windDirection = windDirection;
        snapshot.windPower = windPower;
        snapshot.reportTime = reportTime;
        return snapshot;
    }
}
