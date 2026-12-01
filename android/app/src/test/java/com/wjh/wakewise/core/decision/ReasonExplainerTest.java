package com.wjh.wakewise.core.decision;

import com.wjh.wakewise.core.travel.TravelTime;
import com.wjh.wakewise.core.weather.WeatherRisk;

import org.junit.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 调整原因翻译：把引擎数学项（波动余量/安全余量）翻译成用户能懂的
 * 真实原因（下雨/大风/紫外线/路况），并保证优先级正确。
 */
public class ReasonExplainerTest {

    private WeatherRisk weather(String level, double precipProb, double precipMm,
                                double feels, double wind, double gust, double uv, double humidity) {
        return new WeatherRisk(true, level, precipProb, precipMm, feels, 0, null, 0.95,
                feels, wind, gust, uv, humidity);
    }

    private WeatherRisk clear() {
        return weather(WeatherRisk.LEVEL_NONE, 0.0, 0.0, 15, 5, 8, 0, 50);
    }

    private List<WakePlan.Factor> travelFactor(int minutes) {
        return List.of(new WakePlan.Factor("TRAVEL_TAIL_RISK", minutes, "通勤时长波动余量"));
    }

    @Test
    public void noWeatherNoFactorsNoReasonsWhenNoAdjustment() {
        assertThat(ReasonExplainer.explain(WeatherRisk.unavailable(), TravelTime.unavailable(),
                List.of(), 0)).isEmpty();
    }

    @Test
    public void rainIsTopPriorityAndHumanReadable() {
        // 大雨 + 通勤波动 → 降水必须排第一，且只含人话不含引擎术语
        WeatherRisk heavy = weather(WeatherRisk.LEVEL_HEAVY, 0.85, 8.0, 12, 8, 12, 0, 70);
        List<ReasonExplainer.Reason> reasons = ReasonExplainer.explain(
                heavy, TravelTime.unavailable(), travelFactor(20), -15);

        assertThat(reasons).isNotEmpty();
        assertThat(reasons.get(0).title()).contains("较强降水");
        assertThat(reasons.get(0).detail()).contains("85%");
        assertThat(reasons).anyMatch(r -> r.title().contains("通勤") || r.title().contains("路况"));
        // 不得出现引擎内部术语
        assertThat(reasons).noneMatch(r -> r.title().contains("波动余量"));
        assertThat(reasons).noneMatch(r -> r.title().contains("安全余量"));
    }

    @Test
    public void lightRainAndWindAndUvAllAppear() {
        WeatherRisk w = weather(WeatherRisk.LEVEL_LIGHT, 0.1, 0.3, 15, 30, 42, 6.5, 85);
        List<ReasonExplainer.Reason> reasons = ReasonExplainer.explain(w, TravelTime.unavailable(), List.of(), -8);

        assertThat(reasons).anyMatch(r -> r.title().contains("零星小雨"));
        assertThat(reasons).anyMatch(r -> r.title().contains("风力较大"));
        assertThat(reasons).anyMatch(r -> r.title().contains("紫外线"));
        assertThat(reasons).anyMatch(r -> r.title().contains("湿度较高"));
    }

    @Test
    public void severeColdMentionsPreparation() {
        WeatherRisk freezing = weather(WeatherRisk.LEVEL_NONE, 0, 0, -6, 0, 0, 0, 40);
        List<ReasonExplainer.Reason> reasons = ReasonExplainer.explain(
                freezing, TravelTime.unavailable(), List.of(), -5);
        assertThat(reasons).anyMatch(r -> r.title().contains("严寒"));
    }

    @Test
    public void genericFallbackWhenAdjustedWithoutSpecificCause() {
        // 晴天无风、无路况因素，但计划确实调整了 → 兜底"预留安全余量"
        List<ReasonExplainer.Reason> reasons = ReasonExplainer.explain(
                clear(), TravelTime.unavailable(), List.of(), -5);
        assertThat(reasons).hasSize(1);
        assertThat(reasons.get(0).title()).contains("安全余量");
    }

    @Test
    public void realEtaChangesRoadReasonWording() {
        List<ReasonExplainer.Reason> manual = ReasonExplainer.explain(
                clear(), TravelTime.unavailable(), travelFactor(20), -10);
        List<ReasonExplainer.Reason> real = ReasonExplainer.explain(
                clear(), new TravelTime(true, 50, 0.9), travelFactor(20), -10);

        assertThat(manual).anyMatch(r -> r.title().contains("通勤时间留了余量"));
        assertThat(real).anyMatch(r -> r.title().contains("路况可能波动"));
    }

    @Test
    public void headlineUsesFirstReason() {
        WeatherRisk heavy = weather(WeatherRisk.LEVEL_HEAVY, 0.9, 9, 10, 0, 0, 0, 60);
        List<ReasonExplainer.Reason> reasons = ReasonExplainer.explain(
                heavy, TravelTime.unavailable(), List.of(), -12);
        assertThat(ReasonExplainer.headline(reasons)).contains("降水");
    }

    @Test
    public void noHeadlineWhenNoReasons() {
        assertThat(ReasonExplainer.headline(List.of())).isNull();
    }
}
