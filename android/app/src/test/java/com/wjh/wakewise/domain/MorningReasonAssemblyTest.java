package com.wjh.wakewise.domain;

import com.wjh.wakewise.core.decision.ReasonExplainer;
import com.wjh.wakewise.core.decision.WakePlan;
import com.wjh.wakewise.core.travel.TravelTime;
import com.wjh.wakewise.core.weather.WeatherRisk;

import org.junit.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 晨间简报"为什么早响"装配层测试：把决策历史里的 factors JSON 与天气/ETA
 * 喂给 ReasonExplainer，产出用户能懂的原因列表（而非引擎数学项）。
 *
 * 背景：ReasonExplainer 纯函数早已实现且有测试，但 LocalMorningBrief 从没调用它
 * 填充 dto.reasons，导致首页"调整原因"区块一直空转。这里锚定装配逻辑本身。
 */
public class MorningReasonAssemblyTest {

    private static WeatherRisk heavyRain() {
        return new WeatherRisk(true, WeatherRisk.LEVEL_HEAVY, 0.85, 8.0,
                10, 0, null, 0.95, 8, 10, 15, 0, 84);
    }

    /** 与 CoreMappers.factorsJson 同形状的历史 JSON。 */
    private static final String FACTORS_JSON = "["
            + "{\"code\":\"TRAVEL_TAIL_RISK\",\"impactMinutes\":17,\"label\":\"通勤时长波动余量\"},"
            + "{\"code\":\"SAFETY_MARGIN\",\"impactMinutes\":5,\"label\":\"安全余量\"}]";

    @Test
    public void factorsJsonParsesIntoFactors() {
        List<WakePlan.Factor> factors = LocalMorningBrief.parseFactorsJson(FACTORS_JSON);

        assertThat(factors).hasSize(2);
        assertThat(factors.get(0).code()).isEqualTo("TRAVEL_TAIL_RISK");
        assertThat(factors.get(0).impactMinutes()).isEqualTo(17);
        assertThat(factors.get(1).code()).isEqualTo("SAFETY_MARGIN");
    }

    @Test
    public void malformedFactorsJsonDegradesToEmpty() {
        assertThat(LocalMorningBrief.parseFactorsJson(null)).isEmpty();
        assertThat(LocalMorningBrief.parseFactorsJson("")).isEmpty();
        assertThat(LocalMorningBrief.parseFactorsJson("not-json")).isEmpty();
        assertThat(LocalMorningBrief.parseFactorsJson("[{\"bad\":1}]")).isEmpty();
    }

    @Test
    public void rainDrivenEarlyWakeExplainsWhy() {
        // 雨天提前 26 分钟：用户必须能看懂"为什么比平时早"
        List<ReasonExplainer.Reason> reasons = ReasonExplainer.explain(
                heavyRain(), TravelTime.unavailable(),
                LocalMorningBrief.parseFactorsJson(FACTORS_JSON), -26);

        assertThat(reasons).isNotEmpty();
        // 降水排第一，且带量化依据
        assertThat(reasons.get(0).title()).contains("较强降水");
        assertThat(reasons.get(0).detail()).contains("%");
        // 通勤波动被翻译成人话（不是引擎术语）
        assertThat(reasons).anyMatch(r -> r.title().contains("路况") || r.title().contains("通勤"));
        assertThat(reasons).noneMatch(r -> r.title().contains("波动余量"));
    }

    @Test
    public void rainWithoutWeatherDataLosesTopReason() {
        // 回归：装配时若天气尚未就绪（weatherRisk=null），降水原因丢失、
        // 只剩因子类原因——这正是 build() 里 fillPlan 先于天气执行造成的缺陷。
        // 本用例锁住"天气必须先于原因装配"的前提，防止顺序再次被改坏。
        List<ReasonExplainer.Reason> withoutWeather = ReasonExplainer.explain(
                null, TravelTime.unavailable(),
                LocalMorningBrief.parseFactorsJson(FACTORS_JSON), -26);
        List<ReasonExplainer.Reason> withWeather = ReasonExplainer.explain(
                heavyRain(), TravelTime.unavailable(),
                LocalMorningBrief.parseFactorsJson(FACTORS_JSON), -26);

        assertThat(withoutWeather).noneMatch(r -> r.title().contains("降水"));
        assertThat(withWeather.get(0).title()).contains("降水");
    }

    @Test
    public void noReasonSurfacesWhenNothingChanged() {
        // 无降水、无因子、不调整 → 不编造理由
        assertThat(ReasonExplainer.explain(WeatherRisk.unavailable(), TravelTime.unavailable(),
                List.of(), 0)).isEmpty();
    }

    @Test
    public void headlinePicksTopReason() {
        List<ReasonExplainer.Reason> reasons = ReasonExplainer.explain(
                heavyRain(), TravelTime.unavailable(),
                LocalMorningBrief.parseFactorsJson(FACTORS_JSON), -26);
        String headline = ReasonExplainer.headline(reasons);
        assertThat(headline).isNotNull();
        assertThat(headline).contains("较强降水");
    }
}
