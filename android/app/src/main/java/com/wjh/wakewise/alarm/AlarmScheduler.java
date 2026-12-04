package com.wjh.wakewise.alarm;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.ScheduledAlarm;

import java.util.List;

/** 精确闹钟调度：setAlarmClock（用户可见闹钟语义，OEM 省电策略放行，无需精确闹钟权限）。 */
public final class AlarmScheduler {

    private AlarmScheduler() {
    }

    public static void schedule(Context context, ScheduledAlarm alarm) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        PendingIntent pi = firePendingIntent(context, alarm);
        // setAlarmClock：用户可见的"系统闹钟"语义（状态栏出图标，OEM 省电策略放行）。
        // 真机教训：setExactAndAllowWhileIdle 在 ColorOS 上被降级为 1 小时窗口的
        // 非精确闹钟并推迟到设备活跃才投递（布防 08:21 → 用户亮屏 08:57:39 后才响），
        // 唤醒类应用在 OEM ROM 上只有这条 API 可靠
        AlarmManager.AlarmClockInfo info = new AlarmManager.AlarmClockInfo(alarm.wakeAtMillis, pi);
        am.setAlarmClock(info, pi);
        alarm.exact = true;
    }

    public static void cancel(Context context, ScheduledAlarm alarm) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            am.cancel(firePendingIntent(context, alarm));
        }
    }

    /** 开机/重启后从 Room 缓存恢复全部未触发的闹钟（离线兜底：不依赖网络）。 */
    public static void rescheduleAllFromCache(Context context) {
        List<ScheduledAlarm> all = LocalAlarmStore.get(context).scheduledAlarmDao().getAll();
        long now = System.currentTimeMillis();
        for (ScheduledAlarm alarm : all) {
            if (alarm.wakeAtMillis > now) {
                schedule(context, alarm);
            }
        }
    }

    private static PendingIntent firePendingIntent(Context context, ScheduledAlarm alarm) {
        Intent intent = new Intent(context, AlarmReceiver.class);
        intent.setAction(AlarmReceiver.ACTION_FIRE);
        intent.putExtra(AlarmReceiver.EXTRA_PLAN_ID, alarm.planId);
        intent.putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarm.alarmId);
        intent.putExtra(AlarmReceiver.EXTRA_LABEL, alarm.label == null ? "" : alarm.label);
        intent.putExtra(AlarmReceiver.EXTRA_TARGET_AT, alarm.targetAtMillis);
        return PendingIntent.getBroadcast(context, alarm.planId.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
