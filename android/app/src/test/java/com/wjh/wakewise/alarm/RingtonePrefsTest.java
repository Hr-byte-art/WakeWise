package com.wjh.wakewise.alarm;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 闹钟铃声偏好解析（纯函数）。
 * 设计红线："闹钟不能"——自定义铃声任何环节失败（未选/空串/被清）一律
 * 回落系统默认 TYPE_ALARM，绝不让闹钟静默不响。
 */
public class RingtonePrefsTest {


    @Test
    public void 已选铃声_返回自定义URI() {
        assertThat(RingtonePrefs.resolveCustomUri("content://media/external/audio/media/42"))
                .isEqualTo("content://media/external/audio/media/42");
    }

    @Test
    public void 未选或空串_返回null走系统默认() {
        assertThat(RingtonePrefs.resolveCustomUri(null)).isNull();
        assertThat(RingtonePrefs.resolveCustomUri("")).isNull();
        assertThat(RingtonePrefs.resolveCustomUri("   ")).isNull();
    }

    @Test
    public void 系统铃声选择器_无声或取消_视为未选() {
        // 选择器返回 null 对象（取消/无声）或空串时都归 null 走系统默认
        assertThat(RingtonePrefs.resolveCustomUri(null)).isNull();
        assertThat(RingtonePrefs.resolveCustomUri("")).isNull();
    }

    @Test
    public void 显示名_未选时给默认文案键() {
        assertThat(RingtonePrefs.displayKey(null)).isEqualTo(
                RingtonePrefs.DISPLAY_DEFAULT);
    }

    @Test
    public void 显示名_已选时给自定义文案键() {
        assertThat(RingtonePrefs.displayKey("content://media/x"))
                .isEqualTo(RingtonePrefs.DISPLAY_CUSTOM);
    }
}
