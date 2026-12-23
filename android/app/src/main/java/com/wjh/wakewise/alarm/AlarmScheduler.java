package com.wjh.wakewise.alarm;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.ScheduledAlarm;
import com.wjh.wakewise.data.local.AlarmEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 精确闹钟调度：setAlarmClock（用户可见闹钟语义，OEM 省电策略放行，无需精确闹钟权限）。 */
public final class AlarmScheduler {

    private AlarmScheduler() {
    }

    public static void schedule(Context context, ScheduledAlarm alarm) {
        long now = System.currentTimeMillis();
        AlarmDiagnostics.record(context, "alarm_schedule", alarm.planId, alarm.alarmId,
                alarm.wakeAtMillis, now, "attempt", "kind=" + alarm.kind);
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            AlarmDiagnostics.record(context, "alarm_schedule", alarm.planId, alarm.alarmId,
                    alarm.wakeAtMillis, System.currentTimeMillis(), "failed", "AlarmManager unavailable");
            return;
        }
        try {
            PendingIntent pi = firePendingIntent(context, alarm);
            // setAlarmClock：用户可见的"系统闹钟"语义（状态栏出图标，OEM 省电策略放行）。
            // 真机教训：setExactAndAllowWhileIdle 在 ColorOS 上被降级为 1 小时窗口的
            // 非精确闹钟并推迟到设备活跃才投递（布防 08:21 → 用户亮屏 08:57:39 后才响），
            // 唤醒类应用在 OEM ROM 上只有这条 API 可靠
            AlarmManager.AlarmClockInfo info = new AlarmManager.AlarmClockInfo(alarm.wakeAtMillis, pi);
            am.setAlarmClock(info, pi);
            alarm.exact = true;
            AlarmDiagnostics.record(context, "alarm_schedule", alarm.planId, alarm.alarmId,
                    alarm.wakeAtMillis, System.currentTimeMillis(), "complete", "setAlarmClock returned");
        } catch (RuntimeException | Error error) {
            AlarmDiagnostics.record(context, "alarm_schedule", alarm.planId, alarm.alarmId,
                    alarm.wakeAtMillis, System.currentTimeMillis(), "failed",
                    AlarmDiagnostics.exceptionSummary(error));
            throw error;
        }
    }

    public static void cancel(Context context, ScheduledAlarm alarm) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            AlarmDiagnostics.record(context, "alarm_cancel", alarm.planId, alarm.alarmId,
                    alarm.wakeAtMillis, System.currentTimeMillis(), "failed", "AlarmManager unavailable");
            return;
        }
        try {
            am.cancel(firePendingIntent(context, alarm));
            AlarmDiagnostics.record(context, "alarm_cancel", alarm.planId, alarm.alarmId,
                    alarm.wakeAtMillis, System.currentTimeMillis(), "complete", "cancel returned");
        } catch (RuntimeException | Error error) {
            AlarmDiagnostics.record(context, "alarm_cancel", alarm.planId, alarm.alarmId,
                    alarm.wakeAtMillis, System.currentTimeMillis(), "failed",
                    AlarmDiagnostics.exceptionSummary(error));
            throw error;
        }
    }

    /**
     * 开机/重启后从 Room 缓存恢复全部未触发的闹钟（离线兜底：不依赖网络）。
     *
     * <p>2026-12-23 真机事故修复：缓存行不等于可恢复的闹钟——删除/停用闹钟的
     * 残留行曾在这里被原样恢复布防（已删的测试闹钟每次开 App 复活照响）。
     * 现按 {@link CacheRestorePolicy} 校验 alarms 表：无效行不再布防，
     * 并主动撤防清理（删缓存行 + cancel），与全量排程的清理口径一致。
     */
    public static void rescheduleAllFromCache(Context context) {
        int scheduled = 0;
        int skipped = 0;
        int dropped = 0;
        try {
            List<ScheduledAlarm> all = LocalAlarmStore.get(context).scheduledAlarmDao().getAll();
            Map<String, Boolean> enabledById = new HashMap<>();
            for (AlarmEntity entity : LocalAlarmStore.get(context).alarmDao().listAll()) {
                enabledById.put(entity.id, entity.enabled);
            }
            CacheRestorePolicy.Verdict verdict = CacheRestorePolicy.partition(
                    all, enabledById, System.currentTimeMillis());
            for (ScheduledAlarm alarm : verdict.toSchedule()) {
                schedule(context, alarm);
                scheduled++;
            }
            for (ScheduledAlarm stale : verdict.toDrop()) {
                cancel(context, stale);
                LocalAlarmStore.get(context).scheduledAlarmDao().delete(stale);
                dropped++;
                AlarmDiagnostics.record(context, "alarm_cache_restore_drop", stale.planId,
                        stale.alarmId, stale.wakeAtMillis, System.currentTimeMillis(),
                        "complete", "alarm deleted or disabled, cache row dropped");
            }
            skipped = verdict.skippedPast();
            AlarmDiagnostics.record(context, "alarm_cache_restore", null, null,
                    -1, System.currentTimeMillis(), "complete",
                    "cached=" + all.size() + " scheduled=" + scheduled
                            + " skippedPast=" + skipped + " dropped=" + dropped);
        } catch (RuntimeException | Error error) {
            AlarmDiagnostics.record(context, "alarm_cache_restore", null, null,
                    -1, System.currentTimeMillis(), "failed",
                    "scheduled=" + scheduled + " skippedPast=" + skipped
                            + " dropped=" + dropped + " "
                            + AlarmDiagnostics.exceptionSummary(error));
            throw error;
        }
    }

    private static PendingIntent firePendingIntent(Context context, ScheduledAlarm alarm) {
        Intent intent = new Intent(context, AlarmReceiver.class);
        intent.setAction(AlarmReceiver.ACTION_FIRE);
        intent.putExtra(AlarmReceiver.EXTRA_PLAN_ID, alarm.planId);
        intent.putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarm.alarmId);
        intent.putExtra(AlarmReceiver.EXTRA_LABEL, alarm.label == null ? "" : alarm.label);
        intent.putExtra(AlarmReceiver.EXTRA_TARGET_AT, alarm.targetAtMillis);
        intent.putExtra(AlarmReceiver.EXTRA_WAKE_AT, alarm.wakeAtMillis);
        return PendingIntent.getBroadcast(context, alarm.planId.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
