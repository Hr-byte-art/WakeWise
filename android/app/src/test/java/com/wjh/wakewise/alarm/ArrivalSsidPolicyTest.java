package com.wjh.wakewise.alarm;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 到达判定（SSID 探针比对，纯函数）。
 * 2026-12-25 真机实证：WifiNetworkSpecifier 对"已连目标网"不补发 onAvailable，
 * 且服务 onStartCommand 主线程读库抛异常导致注册前即静默失败——到达判定改为
 * 泛回调 + CurrentSsidProbe 探针比对（与出门侧同一模式）。
 */
public class ArrivalSsidPolicyTest {

    @Test
    public void 当前SSID等于目的地_判到达() {
        assertThat(ArrivalSsidPolicy.isArrived("chengguo888-5g", "chengguo888-5g", "TP-6-1804-5G")).isTrue();
    }

    @Test
    public void 当前SSID非目的地_不判到达() {
        assertThat(ArrivalSsidPolicy.isArrived("starbucks-wifi", "chengguo888-5g", "TP-6-1804-5G")).isFalse();
    }

    @Test
    public void 目的地未配置_不判到达() {
        assertThat(ArrivalSsidPolicy.isArrived("chengguo888-5g", null, "TP-6-1804-5G")).isFalse();
        assertThat(ArrivalSsidPolicy.isArrived("chengguo888-5g", "  ", "TP-6-1804-5G")).isFalse();
    }

    @Test
    public void 探不到当前SSID_不判到达() {
        assertThat(ArrivalSsidPolicy.isArrived(null, "chengguo888-5g", null)).isFalse();
        assertThat(ArrivalSsidPolicy.isArrived("<unknown ssid>", "chengguo888-5g", null)).isFalse();
        assertThat(ArrivalSsidPolicy.isArrived("", "chengguo888-5g", null)).isFalse();
    }

    @Test
    public void 目的地与家同SSID_不判到达_防在家误报() {
        // 居家办公场景：家与公司同一 WiFi 名。判到达会在家里触发 USER_ARRIVED
        // （人没出门却记到达），样本失真——直接禁用到达判定，靠 90 分钟超时收摊
        assertThat(ArrivalSsidPolicy.isArrived("same-net", "same-net", "same-net")).isFalse();
    }

    @Test
    public void 两侧SSID做trim比对() {
        assertThat(ArrivalSsidPolicy.isArrived(" office-5g ", "office-5g", null)).isTrue();
    }
}
