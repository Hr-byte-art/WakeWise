package com.wjh.wakewise.alarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.wjh.wakewise.common.Async;
import com.wjh.wakewise.sync.PlanSyncWorker;

/**
 * 开机 / 应用升级 / 时区与时间变更广播：先从本地缓存重排闹钟（离线兜底），再异步重排一次。
 * 升级（MY_PACKAGE_REPLACED）也必须恢复：系统会清掉 App 的 AlarmManager 闹钟，
 * 而 Room 缓存仍标记"已布防"——不重排则闹钟静默消失，直到夜间评估生成新计划。
 * 时区切换（TIMEZONE_CHANGED）与系统时间被改（TIME_SET）后闹钟时刻语义漂移：
 * 跨时区飞行回来闹钟按旧时刻响，必须重排（对照 AOSP DeskClock 的处理）。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) {
            return;
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)) {
            PendingResult result = goAsync();
            Context appContext = context.getApplicationContext();
            Async.run(() -> {
                try {
                    AlarmScheduler.rescheduleAllFromCache(appContext);
                    PlanSyncWorker.enqueue(appContext);
                } finally {
                    result.finish();
                }
            });
        }
    }
}
