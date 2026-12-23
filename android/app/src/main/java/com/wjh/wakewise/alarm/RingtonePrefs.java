package com.wjh.wakewise.alarm;

import android.content.Context;

/**
 * 闹钟铃声本地偏好（SharedPreferences，单机版无服务端）。
 *
 * <p>设计红线："闹钟不能"——{@link RingtoneService} 播放时自定义 URI
 * 任何环节失败（未选/空串/被系统清/文件缺失）一律回落系统默认
 * TYPE_ALARM，绝不让闹钟静默不响；本类只负责 URI 的存取与净化。
 *
 * <p>URI 来自系统铃声选择器（{@code RingtoneManager.ACTION_RINGTONE_PICKER}，
 * ColorOS 弹的是系统自带选铃声界面）。选择器的"无声"约定值（返回空 Uri）
 * 按未选处理（闹钟应用不允许静音）。
 */
public final class RingtonePrefs {

    private static final String PREFS = "wakewise_ringtone";
    private static final String KEY_ALARM_URI = "alarmUri";

    /** 状态行文案键：未自定义，用系统默认闹钟铃声。 */
    public static final int DISPLAY_DEFAULT = 0;
    /** 状态行文案键：已自定义。 */
    public static final int DISPLAY_CUSTOM = 1;

    private RingtonePrefs() {
        // 纯静态工具类，不实例化
    }

    /** 当前自定义闹钟铃声 URI；未选（含空串/纯空白/静音哨兵）返回 null。 */
    public static String getAlarmUri(Context context) {
        return resolveCustomUri(context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ALARM_URI, null));
    }

    /** 写自定义闹钟铃声 URI；传 null/空白/静音哨兵即恢复系统默认。 */
    public static void setAlarmUri(Context context, String uri) {
        context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ALARM_URI, resolveCustomUri(uri))
                .apply();
    }

    /** 状态行文案键（纯函数，可测）：null=系统默认，否则=自定义。 */
    public static int displayKey(String uri) {
        return resolveCustomUri(uri) == null ? DISPLAY_DEFAULT : DISPLAY_CUSTOM;
    }

    /**
     * URI 净化（纯函数，可测）：null/空白全归 null（= 未自定义，走系统
     * 默认），其余原样返回。不碰 android.net.Uri——纯 JVM 测试里框架类
     * 是桩；选择器"无声"选项返回 null/空串由调用方在此归一化。
     */
    static String resolveCustomUri(String uri) {
        if (uri == null) {
            return null;
        }
        String trimmed = uri.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
