package com.wjh.wakewise.core.travel;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

public class MapSdkKeyTest {

    @Test
    public void blankKeyIsNotUsable() {
        assertThat(MapSdkKey.isUsable(null)).isFalse();
        assertThat(MapSdkKey.isUsable("")).isFalse();
        assertThat(MapSdkKey.isUsable("   ")).isFalse();
    }

    @Test
    public void nonBlankKeyIsUsable() {
        assertThat(MapSdkKey.isUsable("abc123")).isTrue();
    }
}
