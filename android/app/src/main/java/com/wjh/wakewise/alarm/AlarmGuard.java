package com.wjh.wakewise.alarm;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.sync.PlanSyncWorker;

import java.util.ArrayList;
import java.util.List;

/**
 * 闹钟布防守护：打开 App 时①识别期间是否被系统强停（o-stop / force-stop），
 * ②立刻同步重排一次布防（不依赖 WorkManager 调度时延），③记录"上次成功布防时刻"。
 *
 * <p>背景（2026-12-15 真机取证）：ColorOS 后台清理会对应用执行 o-stop，置包
 * stopped 并清空 AlarmManager 布防；之后隐式广播（含开机广播）不投递、
 * WorkManager 不调度——应用侧无法在被强停后自行醒来，唯一机会是用户下次
 * 打开 App 时把布防补回来，并用退出记录告诉用户"系统强停过，请去设置放行"。
 */
public final class AlarmGuard {

    private static final String PREFS = "wakewise_alarm_guard";
    private static final String KEY_LAST_ARMED_AT = "lastArmedAt";
    private static final String KEY_PENDING_FORCE_STOP_AT = "pendingForceStopAt";
    private static final String KEY_DISMISSED_FORCE_STOP_AT = "dismissedForceStopAt";
    /** 最多读取 20 条退出记录（强停识别只需近期记录）。 */
    private static final int EXIT_EVENT_LIMIT = 20;

    private AlarmGuard() {
    }

    /**
     * App 启动入口：同步做一次强停识别（只读 ActivityManager + SharedPreferences，
     * 无 Room，主线程开销可忽略），随后在后台线程立刻重排布防并记录布防时刻。
     */
    public static void onAppOpen(Context context) {
        Context app = context.getApplicationContext();
        try {
            detectAndStore(app);
        } catch (Exception ignored) {
            // 检测失败不影响布防恢复（增强链路纪律）
        }
        Async.run(() -> {
            try {
                AlarmScheduler.rescheduleAllFromCache(app);
                PlanSyncWorker.applyAllScheduling(app);
            } catch (Exception ignored) {
                // 重排失败不崩：WorkManager 周期任务仍会兜底
            }
        });
    }

    /**
     * 任何一次布防成功后调用：缓存里有布防行就记录"上次成功布防时刻"
     * （强停检测的基线）。失败静默——增强链路不影响闹钟主链路。
     */
    public static void markArmedIfScheduled(Context context) {
        try {
            Context app = context.getApplicationContext();
            if (!LocalAlarmStore.get(app).scheduledAlarmDao().getAll().isEmpty()) {
                markArmed(app, System.currentTimeMillis());
            }
        } catch (Exception ignored) {
            // 静默
        }
    }

    /**
     * 读取系统退出记录，若上次成功布防之后发生过强停，就把该次强停记入
     * pending（供首页/"我的"页展示警示）。
     */
    static void detectAndStore(Context context) {
        SharedPreferences prefs = prefs(context);
        long lastArmed = prefs.getLong(KEY_LAST_ARMED_AT, 0L);
        long dismissed = prefs.getLong(KEY_DISMISSED_FORCE_STOP_AT, 0L);
        long existing = prefs.getLong(KEY_PENDING_FORCE_STOP_AT, 0L);
        long pending = ForceStopPolicy.nextPendingAfterScan(
                existing, lastArmed, dismissed, readExitEvents(context));
        if (pending != existing) {
            prefs.edit().putLong(KEY_PENDING_FORCE_STOP_AT, pending).apply();
        }
    }

    /** 读取本进程的历史退出记录（API 30+；低版本返回空 → 不提示）。 */
    static List<ForceStopPolicy.ExitEvent> readExitEvents(Context context) {
        List<ForceStopPolicy.ExitEvent> events = new ArrayList<>();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return events;
        }
        try {
            ActivityManager am = (ActivityManager) context
                    .getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                return events;
            }
            List<android.app.ApplicationExitInfo> infos =
                    am.getHistoricalProcessExitReasons(context.getPackageName(), 0, EXIT_EVENT_LIMIT);
            if (infos == null) {
                return events;
            }
            for (android.app.ApplicationExitInfo info : infos) {
                events.add(new ForceStopPolicy.ExitEvent(
                        info.getTimestamp(), info.getReason(), info.getDescription()));
            }
        } catch (Exception ignored) {
            // 部分 OEM 可能禁读退出记录：返回空列表即不提示
        }
        return events;
    }

    /** 待展示的强停时间戳（0 表示无需提示）。 */
    public static long pendingWarningAt(Context context) {
        return prefs(context).getLong(KEY_PENDING_FORCE_STOP_AT, 0L);
    }

    /** 用户点"知道了"：清除待展示警示（记录已读位置，避免重复提示同一事件）。 */
    public static void dismissWarning(Context context) {
        long at = pendingWarningAt(context);
        if (at > 0) {
            prefs(context).edit()
                    .putLong(KEY_DISMISSED_FORCE_STOP_AT, at)
                    .remove(KEY_PENDING_FORCE_STOP_AT)
                    .apply();
        }
    }

    /** 记录一次成功布防时刻（强停检测的基线）。 */
    static void markArmed(Context context, long nowMillis) {
        prefs(context).edit().putLong(KEY_LAST_ARMED_AT, nowMillis).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
