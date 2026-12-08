package com.wjh.wakewise.core.weather;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 配色协调规则：万能色优先、对称登记、无冷暖对撞——纯函数行为断言。 */
public class ColorHarmonyTest {

    @Test
    public void suggestNavyFavorsUniversals() {
        assertThat(ColorHarmony.suggest("藏青")).contains("白", "米");
        assertThat(ColorHarmony.suggest("藏青")).hasSizeLessThanOrEqualTo(3);
    }

    @Test
    public void unknownColorYieldsEmpty() {
        assertThat(ColorHarmony.suggest(null)).isEmpty();
        assertThat(ColorHarmony.suggest("荧光紫")).isEmpty();
        assertThat(ColorHarmony.known("荧光紫")).isFalse();
        assertThat(ColorHarmony.known("藏青")).isTrue();
        assertThat(ColorHarmony.known(null)).isFalse();
        assertThat(ColorHarmony.known("  ")).isFalse();
    }

    @Test
    public void harmonyTableIsSymmetric() {
        // 对每个已登记对 (a→b)，断言 b→a 也在表中：shimmer-strip 的方向性 bug 不许复现
        for (String a : ColorHarmony.palette()) {
            for (String b : ColorHarmony.suggestAll(a)) {
                assertThat(ColorHarmony.suggestAll(b)).contains(a);
            }
        }
    }

    @Test
    public void noClashPairAnywhereInPalette() {
        // 全调色板扫描经典冷暖对撞对（双向都不能出现）
        String[][] clashes = {{"红", "绿"}, {"红", "紫"}, {"黄", "绿"}, {"黄", "紫"}, {"绿", "紫"}, {"绿", "粉"}};
        for (String[] pair : clashes) {
            assertThat(ColorHarmony.suggestAll(pair[0])).doesNotContain(pair[1]);
            assertThat(ColorHarmony.suggestAll(pair[1])).doesNotContain(pair[0]);
        }
    }

    @Test
    public void suggestionsNeverCrossWarmColdClash() {
        assertThat(ColorHarmony.suggestAll("红")).doesNotContain("绿", "紫");
        assertThat(ColorHarmony.suggestAll("黄")).doesNotContain("紫", "绿");
        assertThat(ColorHarmony.suggestAll("绿")).doesNotContain("紫", "粉");
        assertThat(ColorHarmony.suggestAll("紫")).doesNotContain("黄", "红");
    }
}
