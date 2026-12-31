package com.wjh.wakewise.alarm;

import android.content.Context;

/**
 * 出门检测服务的粘性重建状态（SharedPreferences）。
 *
 * <p>背景（2026-12-25 真机实证 + 2026-12-29~31 连续复现）：ColorOS 的 o-kill
 * 会在到达窗口内收走进程；{@code START_STICKY} 重建时系统以 null intent 调
 * {@code onStartCommand}，而新进程里成员字段 {@code planId} 已丢失——原实现直接
 * {@code stopSelf()}，到达检测永远等不到公司网 onAvailable。把 planId 落盘，
 * 重建时据此恢复（正常收摊时清除，避免陈旧重建）。</p>
 */
public final class DeparturePrefs {

    private static final String PREFS = "wakewise_departure";
    private static final String KEY_PLAN_ID = "planId";

    private DeparturePrefs() {
    }

    /** 当前进行中的检测计划 id；无则 null。 */
    public static String getPlanId(Context context) {
        String value = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_PLAN_ID, null);
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static void setPlanId(Context context, String planId) {
        context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PLAN_ID, planId)
                .apply();
    }

    public static void clearPlanId(Context context) {
        context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PLAN_ID)
                .apply();
    }
}
