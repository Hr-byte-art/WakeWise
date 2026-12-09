package com.wjh.wakewise.alarm;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;

/**
 * 读"当前连的 WiFi 名"（SSID）的薄探针，供出门/到达判定匹配家 SSID 用。
 * 任何失败（无权限 / 未连 WiFi / ROM 异常）一律返回 null 不抛（AI 可以失败，闹钟不能）。
 *
 * <p>API 分层：
 * <ul>
 *   <li>API ≥ 31：{@code ConnectivityManager.getActiveNetwork()} +
 *       {@code NetworkCapabilities.getTransportInfo()} 判 {@link WifiInfo} 后调
 *       {@code getSSID()}；拿不到（非 WiFi / SSID 被遮蔽）时回落 {@code WifiManager}
 *       老读法。<b>2026-12-09 一加 Android 16 实测</b>：getTransportInfo 返回
 *       {@code <unknown ssid>}（被系统遮蔽），有 FINE 权限时 getConnectionInfo() 才拿得到
 *       真实 SSID——故门口/到达判定若要可靠匹配，必须持有 FINE 权限。</li>
 *   <li>API &lt; 31：{@code WifiManager.getConnectionInfo().getSSID()}（该路径需要定位
 *       权限，无权限时通常返回 "&lt;unknown ssid>"，剥完即 null）。</li>
 * </ul>
 *
 * <p>SSID 历史怪癖：各版本普遍带首尾引号（如 {@code "\"MyWifi\""}），故统一去引号去前缀，
 * 剥完为空 / "&lt;unknown ssid>" 归 null，调用方只看裸名。
 */
public final class CurrentSsidProbe {

    /** 未连接 WiFi 时各版本返回的占位串（不区分大小写归一）。 */
    private static final String UNKNOWN_SSID = "<unknown ssid>";

    private CurrentSsidProbe() {
    }

    /**
     * 当前连接 WiFi 的 SSID（裸名，无引号）。
     *
     * @return SSID 裸名；不可得（无定位权限 / 未连 WiFi / 异常）返回 null
     */
    @SuppressLint("MissingPermission")
    public static String currentSsid(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // API ≥ 31：走 ConnectivityManager 的 TransportInfo 读法（无需定位权限的说法待真机核实）
                ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
                if (cm == null) {
                    return null;
                }
                Network network = cm.getActiveNetwork();
                if (network == null) {
                    return null;
                }
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                if (caps != null && caps.getTransportInfo() instanceof WifiInfo) {
                    String stripped = strip(((WifiInfo) caps.getTransportInfo()).getSSID());
                    if (stripped != null) {
                        return stripped;
                    }
                }
                // 回落：主动网络此刻不是 WiFi，或 API 36 上 getTransportInfo 的 SSID 被
                // 遮蔽成 <unknown ssid>（2026-12-09 一加 Android 16 实测）。有 FINE 权限时
                // WifiManager.getConnectionInfo() 老读法能拿到真实 SSID。
                WifiManager wm = context.getSystemService(WifiManager.class);
                return wm == null || wm.getConnectionInfo() == null
                        ? null : strip(wm.getConnectionInfo().getSSID());
            }
            // API < 31：走 WifiManager 老读法
            WifiManager wm = context.getSystemService(WifiManager.class);
            if (wm == null) {
                return null;
            }
            return strip(wm.getConnectionInfo().getSSID());
        } catch (Exception ignored) {
            // 探针尽力而为：缺权限 / ROM 差异等任何异常都不影响闹钟主链路
            return null;
        }
    }

    /** 去引号去前缀：剥首尾引号；null / "&lt;unknown ssid>" / 剥完为空一律归 null。 */
    private static String strip(String ssid) {
        if (ssid == null) {
            return null;
        }
        String s = ssid.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        // 占位判断放在剥引号之后：部分 ROM 无权限时返回带引号的 "\"<unknown ssid>\""
        if (s.isEmpty() || UNKNOWN_SSID.equalsIgnoreCase(s)) {
            return null;
        }
        return s;
    }
}
