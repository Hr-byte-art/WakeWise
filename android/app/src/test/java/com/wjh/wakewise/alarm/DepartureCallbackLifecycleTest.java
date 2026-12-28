package com.wjh.wakewise.alarm;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 出门后监听保留策略（纯函数）。
 * 2026-12-28 真机实证：出门侧与到达侧共用同一个泛 WiFi 回调后，
 * 判出门时无差别撤回调把到达判定一起带走——出门 09:06 报完后，
 * 到公司连上网再无 onAvailable，USER_ARRIVED 永远等不到。
 * 修复语义：出门后回调是否保留取决于到达侧是否启用。
 */
public class DepartureCallbackLifecycleTest {

    @Test
    public void 到达启用时_出门后保留回调() {
        // 公司 SSID 已配：出门后回调是到达判定的唯一信号源，必须保留
        assertThat(DepartureCallbackLifecycle.keepCallbackAfterLeftHome(true)).isTrue();
    }

    @Test
    public void 到达未启用时_出门后撤回调省电() {
        // 未配目的地：出门已是终态，回调留着只会耗电
        assertThat(DepartureCallbackLifecycle.keepCallbackAfterLeftHome(false)).isFalse();
    }
}
