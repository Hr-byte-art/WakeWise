package com.wjh.wakewise.core.weather;

import org.junit.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 穿搭建议器：纯函数，按体感分档 + 风力/降水叠加的行为断言。 */
public class OutfitAdvisorTest {

    private WeatherRisk weather(double tempC, double apparentC, double windKmh, double gustKmh,
                                double precipProb, double precipMm) {
        String level = precipProb >= 0.60 || precipMm >= 5.0 ? WeatherRisk.LEVEL_HEAVY
                : precipProb >= 0.30 || precipMm >= 1.5 ? WeatherRisk.LEVEL_MODERATE
                : precipProb >= 0.05 || precipMm >= 0.2 ? WeatherRisk.LEVEL_LIGHT
                : WeatherRisk.LEVEL_NONE;
        return new WeatherRisk(true, level, precipProb, precipMm, tempC, 0, null, 0.95,
                apparentC, windKmh, gustKmh);
    }

    private List<String> texts(OutfitAdvisor.Result result) {
        return result.items().stream().map(OutfitAdvisor.Advice::text).toList();
    }

    @Test
    public void unavailableWeatherYieldsNoAdvice() {
        assertThat(OutfitAdvisor.advise(null).available()).isFalse();
        assertThat(OutfitAdvisor.advise(WeatherRisk.unavailable()).available()).isFalse();
        assertThat(OutfitAdvisor.advise(WeatherRisk.unavailable()).items()).isEmpty();
    }

    @Test
    public void clothingTiersFollowApparentTemperature() {
        // 体感优先于气温：气温 20 但体感 5 → "冷"档（[0,8)，羽绒服）
        OutfitAdvisor.Result cold = OutfitAdvisor.advise(weather(20, 5, 0, 0, 0, 0));
        assertThat(cold.title()).contains("冷");
        assertThat(texts(cold).get(0)).contains("厚外套");

        // 12℃ → "较冷"（[8,14)，夹克/风衣）
        OutfitAdvisor.Result cool = OutfitAdvisor.advise(weather(12, 12, 0, 0, 0, 0));
        assertThat(cool.title()).contains("较冷");

        // 15℃ → "较舒适"（[14,19)，薄外套）
        OutfitAdvisor.Result mildCool = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0, 0));
        assertThat(mildCool.title()).contains("较舒适");

        // 22℃ → "舒适"（[19,24)，单层）
        OutfitAdvisor.Result mild = OutfitAdvisor.advise(weather(22, 22, 0, 0, 0, 0));
        assertThat(mild.title()).contains("舒适");

        // 34℃ → "炎热"
        OutfitAdvisor.Result hot = OutfitAdvisor.advise(weather(32, 34, 0, 0, 0, 0));
        assertThat(hot.title()).contains("炎热");
        assertThat(texts(hot)).anyMatch(t -> t.contains("防晒"));
    }

    @Test
    public void officialEightTierBoundaries() {
        // 边界：29/24/19/14/8/0/-5 应落到"更高一级"
        assertThat(OutfitAdvisor.advise(weather(29, 29, 0, 0, 0, 0)).title()).contains("炎热");
        assertThat(OutfitAdvisor.advise(weather(24, 24, 0, 0, 0, 0)).title()).contains("热");
        assertThat(OutfitAdvisor.advise(weather(19, 19, 0, 0, 0, 0)).title()).contains("舒适");
        assertThat(OutfitAdvisor.advise(weather(14, 14, 0, 0, 0, 0)).title()).contains("较舒适");
        assertThat(OutfitAdvisor.advise(weather(8, 8, 0, 0, 0, 0)).title()).contains("较冷");
        assertThat(OutfitAdvisor.advise(weather(0, 0, 0, 0, 0, 0)).title()).contains("冷");
        assertThat(OutfitAdvisor.advise(weather(-5, -5, 0, 0, 0, 0)).title()).contains("寒冷");
        assertThat(OutfitAdvisor.advise(weather(-6, -6, 0, 0, 0, 0)).title()).contains("严寒");
    }

    @Test
    public void colorSuggestionAppendedAsLastAdvice() {
        OutfitAdvisor.Result r = OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0), null, "藏青");
        assertThat(r.items()).anyMatch(a -> OutfitAdvisor.KIND_COLOR.equals(a.kind())
                && a.text().contains("藏青") && a.text().contains("白"));
        // COLOR 必须是最后一项（不抢小组件/首页的首条非衣着位）
        assertThat(r.items().get(r.items().size() - 1).kind()).isEqualTo(OutfitAdvisor.KIND_COLOR);
    }

    @Test
    public void unknownOrNullColorOmitsColorAdvice() {
        assertThat(OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0), null, null).items())
                .noneMatch(a -> OutfitAdvisor.KIND_COLOR.equals(a.kind()));
        assertThat(OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0), null, "荧光紫").items())
                .noneMatch(a -> OutfitAdvisor.KIND_COLOR.equals(a.kind()));
        assertThat(OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0), null, " ").items())
                .noneMatch(a -> OutfitAdvisor.KIND_COLOR.equals(a.kind()));
        // 旧两参重载零回归（不带色时行为与改造前一致）
        assertThat(OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0), null).items())
                .noneMatch(a -> OutfitAdvisor.KIND_COLOR.equals(a.kind()));
    }

    @Test
    public void colorAdviceDoesNotReorderExistingKinds() {
        OutfitAdvisor.Result with = OutfitAdvisor.advise(weather(3, 3, 30, 55, 0.4, 2), null, "藏青");
        List<String> kinds = with.items().stream().map(OutfitAdvisor.Advice::kind).toList();
        // 风→雨→层的相对顺序保持（先断言存在，防 indexOf=-1 假绿）
        assertThat(kinds).contains(OutfitAdvisor.KIND_WIND, OutfitAdvisor.KIND_RAIN,
                OutfitAdvisor.KIND_LAYER);
        assertThat(kinds.indexOf(OutfitAdvisor.KIND_WIND)).isLessThan(kinds.indexOf(OutfitAdvisor.KIND_RAIN));
        assertThat(kinds.indexOf(OutfitAdvisor.KIND_RAIN)).isLessThan(kinds.indexOf(OutfitAdvisor.KIND_LAYER));
    }

    @Test
    public void sportOccasionSwapsShoesAndTips() {
        OutfitAdvisor.Result r = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0, 0), null, null, "SPORT");
        assertThat(r.summary().split(" · ")).hasSize(3);
        assertThat(r.summary()).endsWith("运动鞋");
        assertThat(texts(r)).anyMatch(t -> t.contains("运动场合"));
    }

    @Test
    public void commuteOccasionAddsTipAndUnknownIsNoop() {
        OutfitAdvisor.Result commute = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0, 0), null, null, "COMMUTE");
        assertThat(texts(commute)).anyMatch(t -> t.contains("通勤场合"));

        OutfitAdvisor.Result unknown = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0, 0), null, null, "PARTY");
        OutfitAdvisor.Result plain = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0, 0));
        assertThat(unknown.summary()).isEqualTo(plain.summary());
        assertThat(unknown.items()).containsExactlyElementsOf(plain.items());
    }

    @Test
    public void ownedShoesCustomizeSummarySegment() {
        OutfitAdvisor.Result r = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0, 0), null, null, null,
                List.of(new OutfitAdvisor.OwnedItem("SHOES", "白")));
        assertThat(r.summary()).endsWith("白色鞋");

        // 运动场合优先于衣橱鞋
        OutfitAdvisor.Result sport = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0, 0), null, null, "SPORT",
                List.of(new OutfitAdvisor.OwnedItem("SHOES", "白")));
        assertThat(sport.summary()).endsWith("运动鞋");

        // 空衣橱 = 旧行为零回归
        assertThat(OutfitAdvisor.advise(weather(15, 15, 0, 0, 0, 0), null, null, null, List.of()).summary())
                .isEqualTo(OutfitAdvisor.advise(weather(15, 15, 0, 0, 0, 0)).summary());
    }

    @Test
    public void ownedMatchingColorMakesColorAdviceConcrete() {
        OutfitAdvisor.Result r = OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0), null, "藏青", null,
                List.of(new OutfitAdvisor.OwnedItem("BOTTOM", "白")));
        assertThat(texts(r)).anyMatch(t -> t.contains("衣橱") && t.contains("白") && t.contains("下装"));
    }

    @Test
    public void missingOuterInWardrobeAddsGapTip() {
        OutfitAdvisor.Result r = OutfitAdvisor.advise(weather(12, 12, 0, 0, 0, 0), null, null, null,
                List.of(new OutfitAdvisor.OwnedItem("TOP", "灰")));
        assertThat(texts(r)).anyMatch(t -> t.contains("还没有外套"));
    }

    @Test
    public void comparesWithYesterdayBeyondTwoDegrees() {
        // 今天体感 12，昨天 16 → 冷 4℃
        OutfitAdvisor.Result colder = OutfitAdvisor.advise(weather(15, 12, 0, 0, 0, 0), 16.0);
        assertThat(texts(colder)).anyMatch(t -> t.contains("比昨天冷 4℃"));

        // 今天体感 12，昨天 10 → 暖 2℃（阈值含等号）
        OutfitAdvisor.Result warmer = OutfitAdvisor.advise(weather(15, 12, 0, 0, 0, 0), 10.0);
        assertThat(texts(warmer)).anyMatch(t -> t.contains("比昨天暖 2℃"));

        // 差 1℃ 不提示
        OutfitAdvisor.Result none = OutfitAdvisor.advise(weather(15, 12, 0, 0, 0, 0), 13.0);
        assertThat(texts(none)).noneMatch(t -> t.contains("比昨天"));

        // 无历史：不提示且不崩
        assertThat(texts(OutfitAdvisor.advise(weather(15, 12, 0, 0, 0, 0), null)))
                .noneMatch(t -> t.contains("比昨天"));
    }

    private WeatherRisk dayProfile(double feels, double dayMax, double dayMin, double evening) {
        return new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0, 0, feels, 0, null, 0.95,
                feels, 0, 0, 0, 0, dayMax, dayMin, evening);
    }

    @Test
    public void largeDaySwingWithLayersSuggestsSheddingAtNoon() {
        // 晨间体感 12（有外套层）+ 白天最高 26 → 温差 14℃ 提示中午脱外套
        OutfitAdvisor.Result r = OutfitAdvisor.advise(dayProfile(12, 26, 12, 16));
        assertThat(texts(r)).anyMatch(t -> t.contains("中午可脱外套"));
    }

    @Test
    public void eveningDropSuggestsEveningJacket() {
        // 白天最高 25、晚间 17（降 8℃ 且 <19）→ 晚归带外套
        OutfitAdvisor.Result r = OutfitAdvisor.advise(dayProfile(22, 25, 14, 17));
        assertThat(texts(r)).anyMatch(t -> t.contains("晚归"));
    }

    @Test
    public void smallSwingAndWarmEveningGiveNoDayTips() {
        OutfitAdvisor.Result r = OutfitAdvisor.advise(dayProfile(22, 24, 18, 21));
        assertThat(texts(r)).noneMatch(t -> t.contains("中午可脱外套") || t.contains("晚归"));
        // 无全天画像（旧构造）不产生这两条
        assertThat(texts(OutfitAdvisor.advise(weather(12, 12, 0, 0, 0, 0))))
                .noneMatch(t -> t.contains("中午可脱外套") || t.contains("晚归"));
    }

    @Test
    public void unavailableWeatherWithHistoryStillUnavailable() {
        assertThat(OutfitAdvisor.advise(WeatherRisk.unavailable(), 15.0).available()).isFalse();
        assertThat(OutfitAdvisor.advise(null, 15.0).available()).isFalse();
    }

    @Test
    public void summaryIsACompleteOutfitLine() {
        OutfitAdvisor.Result r = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0, 0));
        assertThat(r.summary()).contains(" · ").contains("裤").contains("鞋");
        assertThat(r.summary().split(" · ")).hasSize(3);

        // 每档都应是三段成套（上装 · 下装 · 鞋）
        assertThat(OutfitAdvisor.advise(weather(33, 33, 0, 0, 0, 0)).summary().split(" · ")).hasSize(3);
        assertThat(OutfitAdvisor.advise(weather(-8, -8, 0, 0, 0, 0)).summary().split(" · ")).hasSize(3);
    }

    @Test
    public void coldTierEmitsLayeredAdviceAfterRain() {
        // 3℃ 属"冷·厚外套"，应有贴身层 + 外层（可能还有中间层）
        OutfitAdvisor.Result cold = OutfitAdvisor.advise(weather(3, 3, 0, 0, 0, 0));
        List<String> layers = cold.items().stream()
                .filter(a -> OutfitAdvisor.KIND_LAYER.equals(a.kind()))
                .map(OutfitAdvisor.Advice::text).toList();
        assertThat(layers).anyMatch(t -> t.contains("贴身层"))
                .anyMatch(t -> t.contains("外层"));

        // 分层项必须排在降水之后，保证小组件"第一条非衣着项"仍是风力/降水
        List<String> kinds = cold.items().stream().map(OutfitAdvisor.Advice::kind).toList();
        assertThat(kinds.indexOf(OutfitAdvisor.KIND_LAYER))
                .isGreaterThan(kinds.lastIndexOf(OutfitAdvisor.KIND_RAIN));

        // 炎热档无分层
        OutfitAdvisor.Result hot = OutfitAdvisor.advise(weather(33, 33, 0, 0, 0, 0));
        assertThat(hot.items()).noneMatch(a -> OutfitAdvisor.KIND_LAYER.equals(a.kind()));
    }

    @Test
    public void severeColdAddsWarmthTip() {
        OutfitAdvisor.Result freezing = OutfitAdvisor.advise(weather(-5, -8, 0, 0, 0, 0));
        assertThat(freezing.title()).contains("严寒");
        assertThat(texts(freezing)).anyMatch(t -> t.contains("冰点"));
    }

    @Test
    public void strongWindAddsWindAdvice() {
        // 阵风 55 km/h → 6 级
        OutfitAdvisor.Result windy = OutfitAdvisor.advise(weather(15, 15, 30, 55, 0, 0));
        assertThat(texts(windy)).anyMatch(t -> t.contains("风力 6 级") && t.contains("防风外套"));

        // 微风：2 级
        OutfitAdvisor.Result breeze = OutfitAdvisor.advise(weather(15, 15, 14, 0, 0, 0));
        assertThat(texts(breeze)).anyMatch(t -> t.contains("微风"));
    }

    @Test
    public void rainAdviceScalesWithLevel() {
        OutfitAdvisor.Result heavy = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0.8, 8));
        assertThat(texts(heavy)).anyMatch(t -> t.contains("防泼水") && t.contains("雨伞"));

        OutfitAdvisor.Result moderate = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0.4, 2));
        assertThat(texts(moderate)).anyMatch(t -> t.contains("带伞"));

        OutfitAdvisor.Result light = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0.1, 0.3));
        assertThat(texts(light)).anyMatch(t -> t.contains("折叠伞"));

        OutfitAdvisor.Result clear = OutfitAdvisor.advise(weather(15, 15, 0, 0, 0.0, 0));
        assertThat(texts(clear)).noneMatch(t -> t.contains("伞"));
    }

    @Test
    public void windLevelBoundaries() {
        // 蒲福风级简化阈值：6/12/20/29/39/50/62 km/h
        assertThat(weather(15, 15, 0, 0, 0, 0).windLevel()).isZero();
        assertThat(weather(15, 15, 6, 0, 0, 0).windLevel()).isEqualTo(1);
        assertThat(weather(15, 15, 12, 0, 0, 0).windLevel()).isEqualTo(2);
        assertThat(weather(15, 15, 20, 0, 0, 0).windLevel()).isEqualTo(3);
        assertThat(weather(15, 15, 29, 0, 0, 0).windLevel()).isEqualTo(4);
        assertThat(weather(15, 15, 39, 0, 0, 0).windLevel()).isEqualTo(5);
        assertThat(weather(15, 15, 50, 0, 0, 0).windLevel()).isEqualTo(6);
        assertThat(weather(15, 15, 62, 0, 0, 0).windLevel()).isEqualTo(7);
        // 取风速与阵风较大值
        assertThat(weather(15, 15, 10, 40, 0, 0).windLevel()).isEqualTo(5);
    }

    @Test
    public void missingApparentFallsBackToTemperature() {
        // 旧八参构造：体感缺省 = 气温
        WeatherRisk legacy = new WeatherRisk(true, WeatherRisk.LEVEL_NONE, 0, 0, 30, 0, null, 0.95);
        assertThat(legacy.apparentTemperatureC()).isEqualTo(30);
        assertThat(texts(OutfitAdvisor.advise(legacy)).get(0)).contains("体感 30");
    }
}
