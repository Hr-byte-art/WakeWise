package com.wjh.wakewise.core.weather;

import org.junit.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 穿搭理由模板（纯函数）：衣着主因 > 风/雨 > 对比或配色，最多 3 条。 */
public class OutfitReasonerTest {

    private WeatherRisk weather(double tempC, double apparentC, double windKmh, double gustKmh,
                                double precipProb, double precipMm) {
        String level = precipProb >= 0.60 || precipMm >= 5.0 ? WeatherRisk.LEVEL_HEAVY
                : precipProb >= 0.30 || precipMm >= 1.5 ? WeatherRisk.LEVEL_MODERATE
                : precipProb >= 0.05 || precipMm >= 0.2 ? WeatherRisk.LEVEL_LIGHT
                : WeatherRisk.LEVEL_NONE;
        return new WeatherRisk(true, level, precipProb, precipMm, tempC, 0, null, 0.95,
                apparentC, windKmh, gustKmh);
    }

    @Test
    public void coldWindyMorningGivesCauseChain() {
        WeatherRisk w = weather(5, 3, 30, 42, 0, 0);
        List<String> r = OutfitReasoner.templateReasons(w, OutfitAdvisor.advise(w), null, null);
        assertThat(r).hasSize(2);
        assertThat(r.get(0)).contains("3℃");
        assertThat(r.get(1)).contains("风力").contains("42");
    }

    @Test
    public void compareAndColorFillThirdSlot() {
        WeatherRisk w = weather(2, 2, 0, 0, 0, 0);
        List<String> withPrev = OutfitReasoner.templateReasons(w, OutfitAdvisor.advise(w), 6.0, "藏青");
        assertThat(withPrev).hasSize(2);
        assertThat(withPrev.get(1)).contains("比昨天冷 4℃");
        List<String> withColor = OutfitReasoner.templateReasons(w, OutfitAdvisor.advise(w), null, "藏青");
        assertThat(withColor.get(1)).contains("藏青").contains("白");
    }

    @Test
    public void unavailableWeatherGivesNoReasons() {
        assertThat(OutfitReasoner.templateReasons(null, null, null, null)).isEmpty();
        assertThat(OutfitReasoner.templateReasons(WeatherRisk.unavailable(),
                OutfitAdvisor.Result.unavailable(), null, null)).isEmpty();
    }

    @Test
    public void mildDayStillExplainsClothing() {
        WeatherRisk w = weather(22, 22, 0, 0, 0, 0);
        assertThat(OutfitReasoner.templateReasons(w, OutfitAdvisor.advise(w), null, null))
                .hasSize(1);
    }

    @Test
    public void precipReasonShowsBothProbabilityAndMm() {
        // heavy 由概率触发、雨量 0 时不能只写"（0mm）"；moderate 由雨量触发、概率 0 时不能写"概率 0%"
        WeatherRisk byProb = weather(15, 15, 0, 0, 0.8, 0);
        assertThat(OutfitReasoner.templateReasons(byProb, OutfitAdvisor.advise(byProb), null, null))
                .anyMatch(t -> t.contains("概率 80%") && t.contains("0mm"));
        WeatherRisk byMm = weather(15, 15, 0, 0, 0.0, 2.0);
        assertThat(OutfitReasoner.templateReasons(byMm, OutfitAdvisor.advise(byMm), null, null))
                .anyMatch(t -> t.contains("概率 0%") && t.contains("2mm"));
    }

    @Test
    public void joinTemplatesEndsWithPeriod() {
        assertThat(OutfitReasoner.joinTemplates(List.of())).isEmpty();
        assertThat(OutfitReasoner.joinTemplates(List.of("体感 3℃，单层会被冷透", "风力 5 级")))
                .isEqualTo("体感 3℃，单层会被冷透；风力 5 级。");
        assertThat(OutfitReasoner.joinTemplates(List.of("已经带句号。"))).isEqualTo("已经带句号。");
    }
}
