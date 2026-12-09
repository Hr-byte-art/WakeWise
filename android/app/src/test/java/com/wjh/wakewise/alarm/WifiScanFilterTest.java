package com.wjh.wakewise.alarm;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.Test;

import java.util.List;

/**
 * 附近 WiFi 列表过滤/排序纯函数测试（不依赖 Android ScanResult）。
 */
public class WifiScanFilterTest {

    @Test
    public void deduplicatesSameSsidAndKeepsStrongest() {
        List<String> out = WifiScanFilter.filterAndSort(List.of(
                new WifiScanFilter.Ap("大铁牛", -80),
                new WifiScanFilter.Ap("大铁牛", -40),
                new WifiScanFilter.Ap("1004", -60)
        ));
        // 同名只留一条，且留下的是信号更强的 -40 那条；按强度降序：大铁牛(-40) 在 1004(-60) 前
        assertThat(out).containsExactly("大铁牛", "1004");
    }

    @Test
    public void sortsBySignalDescending() {
        List<String> out = WifiScanFilter.filterAndSort(List.of(
                new WifiScanFilter.Ap("弱", -85),
                new WifiScanFilter.Ap("强", -35),
                new WifiScanFilter.Ap("中", -60)
        ));
        assertThat(out).containsExactly("强", "中", "弱");
    }

    @Test
    public void dropsUnknownAndEmptySsid() {
        List<String> out = WifiScanFilter.filterAndSort(List.of(
                new WifiScanFilter.Ap("", -50),
                new WifiScanFilter.Ap("<unknown ssid>", -50),
                new WifiScanFilter.Ap("  ", -50),
                new WifiScanFilter.Ap("正常", -50)
        ));
        assertThat(out).containsExactly("正常");
    }

    @Test
    public void quotesWrappedSsidStillDeduplicatedAndShown() {
        // 部分 ROM 返回带引号的 SSID：应剥引号后去重与展示
        List<String> out = WifiScanFilter.filterAndSort(List.of(
                new WifiScanFilter.Ap("\"家\"", -50),
                new WifiScanFilter.Ap("家", -55)
        ));
        assertThat(out).containsExactly("家");
    }

    @Test
    public void emptyInputReturnsEmptyList() {
        assertThat(WifiScanFilter.filterAndSort(List.of())).isEmpty();
        assertThat(WifiScanFilter.filterAndSort(null)).isEmpty();
    }

    @Test
    public void stableOrderForEqualSignal() {
        // 同强度时保持首次出现顺序（去重后），排序必须稳定
        List<String> out = WifiScanFilter.filterAndSort(List.of(
                new WifiScanFilter.Ap("甲", -50),
                new WifiScanFilter.Ap("乙", -50)
        ));
        assertThat(out).containsExactly("甲", "乙");
    }
}
