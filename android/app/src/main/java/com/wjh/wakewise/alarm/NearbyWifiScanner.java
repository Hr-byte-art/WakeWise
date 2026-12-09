package com.wjh.wakewise.alarm;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;

import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

/**
 * 附近 WiFi 扫描（仅用于「我的」页 SSID 选择器，不进出门判定链路）。
 *
 * 权限事实（2026-12-09 核实官方文档）：{@code getScanResults()}/{@code startScan()} 即使
 * targetSdk ≥ 33 也仍要求 {@code ACCESS_FINE_LOCATION}，NEARBY_WIFI_DEVICES 不覆盖它们。
 * 系统定位总开关关闭时扫描结果必为空（Android 10+ 硬性要求）。
 *
 * 一切失败静默归空列表——调用方据此提示手填，绝不阻塞。
 */
public final class NearbyWifiScanner {

    private NearbyWifiScanner() {
    }

    /** 前置条件齐备（有 FINE 权限且系统定位开启）才值得扫描。 */
    public static boolean canScan(Context context) {
        try {
            boolean granted = ContextCompat.checkSelfPermission(context,
                    Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                return false;
            }
            LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            return lm != null && lm.isLocationEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 扫描并返回去重排序后的 SSID 列表（信号强的在前）。
     * 先读最近一次扫描缓存（快），为空时触发一次主动扫描再读。
     */
    public static List<String> scan(Context context) {
        List<String> empty = new ArrayList<>();
        if (!canScan(context)) {
            return empty;
        }
        try {
            WifiManager wm = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) {
                return empty;
            }
            List<WifiScanFilter.Ap> aps = toAps(wm.getScanResults());
            if (aps.isEmpty()) {
                try {
                    wm.startScan();
                } catch (Exception ignored) {
                    // 部分 ROM/新版本禁用主动扫描：仍可返回既有缓存
                }
                aps = toAps(wm.getScanResults());
            }
            return WifiScanFilter.filterAndSort(aps);
        } catch (SecurityException e) {
            return empty; // 权限竞态：静默降级
        } catch (Exception e) {
            return empty;
        }
    }

    private static List<WifiScanFilter.Ap> toAps(List<ScanResult> results) {
        List<WifiScanFilter.Ap> aps = new ArrayList<>();
        if (results == null) {
            return aps;
        }
        for (ScanResult r : results) {
            if (r == null) {
                continue;
            }
            aps.add(new WifiScanFilter.Ap(r.SSID, r.level));
        }
        return aps;
    }
}
