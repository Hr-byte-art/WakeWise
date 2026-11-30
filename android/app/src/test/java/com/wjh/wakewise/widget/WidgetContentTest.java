package com.wjh.wakewise.widget;

import com.wjh.wakewise.core.weather.WeatherRisk;

import org.junit.Test;

import java.lang.reflect.Method;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 小组件内容构建测试：buildContent 是纯逻辑（RemoteViews 渲染在 Provider 里），
 * 直接断言文案，覆盖有数据/无数据/风力三态。
 */
public class WidgetContentTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private OutfitWidgetProvider.WidgetContent content(WeatherRisk risk) throws Exception {
        Method method = WidgetRefreshWorker.class.getDeclaredMethod(
                "buildContent", WeatherRisk.class, LocalDate.class, ZoneId.class);
        method.setAccessible(true);
        return (OutfitWidgetProvider.WidgetContent) method.invoke(null,
                risk, LocalDate.of(2026, 12, 1), ZONE);
    }

    private WeatherRisk weather(double temp, double apparent, double wind, double gust,
                                double precipProb, double precipMm) {
        String level = precipProb >= 0.60 || precipMm >= 5.0 ? WeatherRisk.LEVEL_HEAVY
                : precipProb >= 0.30 || precipMm >= 1.5 ? WeatherRisk.LEVEL_MODERATE
                : precipProb >= 0.05 || precipMm >= 0.2 ? WeatherRisk.LEVEL_LIGHT
                : WeatherRisk.LEVEL_NONE;
        return new WeatherRisk(true, level, precipProb, precipMm, temp, 1, null, 0.95,
                apparent, wind, gust);
    }

    @Test
    public void unavailableShowsNeutralPlaceholder() throws Exception {
        OutfitWidgetProvider.WidgetContent content = content(WeatherRisk.unavailable());
        assertThat(content.title).isEqualTo("暂无天气数据");
        assertThat(content.detail).contains("刷新");
    }

    @Test
    public void coldWindyDayShowsClothingAndWind() throws Exception {
        OutfitWidgetProvider.WidgetContent content = content(weather(4, 1, 20, 42, 0, 0));

        assertThat(content.label).contains("12月1日").contains("穿搭");
        assertThat(content.title).contains("寒冷");
        assertThat(content.detail).contains("羽绒服");
        // 第二条提示优先展示风力（阵风 42 km/h → 5 级）
        assertThat(content.detail).contains("风力 5 级");
        assertThat(content.footer).contains("明早 4°C").contains("体感 1°C").contains("风力 5 级");
    }

    @Test
    public void rainyDayShowsUmbrellaHint() throws Exception {
        OutfitWidgetProvider.WidgetContent content = content(weather(16, 16, 5, 9, 0.7, 6));
        assertThat(content.detail).contains("防泼水");
    }

    @Test
    public void calmMildDayOmitsWindFooter() throws Exception {
        OutfitWidgetProvider.WidgetContent content = content(weather(22, 22, 8, 10, 0, 0));
        assertThat(content.title).contains("单层");
        // 风力 1 级 < 2：footer 不含风力
        assertThat(content.footer).doesNotContain("风力");
    }
}
