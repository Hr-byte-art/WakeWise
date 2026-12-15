package com.wjh.wakewise.core.history;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 设备事件来源语义测试：来源与时间戳成对 first-write-wins，
 * 未知/空来源规范化为 UNKNOWN。
 */
public class EventSourceTest {

    private static final java.time.Instant T0 = java.time.Instant.parse("2026-11-16T12:00:00Z");

    @Test
    public void leftHomeRecordsSourceWithFirstTimestamp() {
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("USER_LEFT_HOME", T0, T0, "MANUAL");

        assertThat(h.getLeftHomeAt()).isEqualTo(T0);
        assertThat(h.getLeftHomeSource()).isEqualTo("MANUAL");
    }

    @Test
    public void repeatedLeftHomeKeepsFirstTimestampAndSourcePair() {
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("USER_LEFT_HOME", T0, T0, "MANUAL");
        // 第二次以不同来源与时刻上报：首次成对保留
        h.applyDeviceEvent("USER_LEFT_HOME", T0.plusSeconds(300), T0.plusSeconds(300), "WIFI_AUTO");

        assertThat(h.getLeftHomeAt()).isEqualTo(T0);
        assertThat(h.getLeftHomeSource()).isEqualTo("MANUAL");
    }

    @Test
    public void nullOrBlankSourceNormalizesToUnknown() {
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("USER_LEFT_HOME", T0, T0, null);
        assertThat(h.getLeftHomeSource()).isEqualTo("UNKNOWN");

        WakeHistory h2 = new WakeHistory();
        h2.applyDeviceEvent("USER_ARRIVED", T0, T0, "  ");
        assertThat(h2.getArrivedSource()).isEqualTo("UNKNOWN");
    }

    @Test
    public void arrivedRecordsSourceWithFirstTimestamp() {
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("USER_ARRIVED", T0, T0, "WIFI_AUTO");

        assertThat(h.getArrivedAt()).isEqualTo(T0);
        assertThat(h.getArrivedSource()).isEqualTo("WIFI_AUTO");
    }
}
