package com.wjh.wakewise.domain;

import android.content.Context;

/**
 * 出发地（家）SSID 本地配置（SharedPreferences，单机版无服务端）。
 *
 * <p>目的地 WiFi 是每个闹钟自己的属性（不同闹钟不同目的地），存
 * {@code AlarmEntity.destWifiSsid}，不在此处——本类只放全局唯一的出发地。
 *
 * <p>取值约定：手填优先、自动学习兜底，两者共用同一个 key——
 * 设置页手填即覆盖生效；出发地 SSID 另允许"响铃时连着的就是家"的自动学习兜底，
 * 写入方约定只在当前为 null（未手填）时兜底，不覆盖手填意图。
 * 存取均 trim，空串归 null（视为未配置）。
 */
public final class WifiPrefs {

    private static final String PREFS = "wakewise_wifi";
    private static final String KEY_HOME_SSID = "homeSsid";

    private WifiPrefs() {
        // 纯静态工具类，不实例化
    }

    /** 出发地（家）SSID；未配置（含空串/纯空白）返回 null。 */
    public static String getHomeSsid(Context context) {
        return normalize(context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_HOME_SSID, null));
    }

    /** 写出发地（家）SSID；传 null 或空白串即清除配置。 */
    public static void setHomeSsid(Context context, String ssid) {
        put(context, KEY_HOME_SSID, ssid);
    }

    // ------------------------------------------------------------------ 内部

    /** trim 后空串归 null；null 直接透传。 */
    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 写入（trim 后空串存 null 即清除），与 loadProfile 同款 apply 异步落盘。 */
    private static void put(Context context, String key, String value) {
        context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(key, normalize(value))
                .apply();
    }
}
