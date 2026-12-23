package com.wjh.wakewise.alarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 闹钟触发入口：上报响铃事件并启动前台响铃服务（铃声 + 振动 + 全屏通知）。
 * 触发前校验计划仍活跃（对照 AOSP DeskClock 响铃前校验闹钟启用状态）：
 * 布防/作废竞态会让已作废（REVERTED/SUPERSEDED/EXECUTED）计划的 PendingIntent
 * 仍被触发，此时必须静默吞掉，否则用户会被已撤销的闹钟叫醒。
 */
public class AlarmReceiver extends BroadcastReceiver {

    public static final String ACTION_FIRE = "com.wjh.wakewise.action.FIRE";
    public static final String EXTRA_PLAN_ID = "planId";
    public static final String EXTRA_ALARM_ID = "alarmId";
    public static final String EXTRA_LABEL = "label";
    public static final String EXTRA_TARGET_AT = "targetAt";
    public static final String EXTRA_WAKE_AT = "wakeAt";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!ACTION_FIRE.equals(intent.getAction())) {
            AlarmDiagnostics.record(context, "receiver_ignored", null, null,
                    -1, System.currentTimeMillis(), "ignored",
                    "action=" + intent.getAction());
            return;
        }
        String planId = intent.getStringExtra(EXTRA_PLAN_ID);
        String alarmId = intent.getStringExtra(EXTRA_ALARM_ID);
        long scheduledAt = intent.getLongExtra(EXTRA_WAKE_AT, -1);
        long actualAt = System.currentTimeMillis();
        AlarmDiagnostics.record(context, "receiver_entry", planId, alarmId,
                scheduledAt, actualAt, "entered",
                "latenessMs=" + (scheduledAt < 0 ? -1 : actualAt - scheduledAt));
        if (!planStillActive(context, planId)) {
            AlarmDiagnostics.record(context, "receiver_validation", planId, alarmId,
                    scheduledAt, System.currentTimeMillis(), "dropped", "inactive plan");
            return; // 已作废计划的迟到触发：静默吞掉（闹钟已撤销，不该再响）
        }
        AlarmDiagnostics.record(context, "receiver_validation", planId, alarmId,
                scheduledAt, System.currentTimeMillis(), "allowed", "active or fail-open");
        LocalEventReporter.report(context, planId, "ALARM_FIRED");

        // 亮屏且未锁时 FSI 只显示 heads-up 横幅（不会拉起页面），由这里直接跳响铃页。
        // 系统 AlarmManager 投递的广播在接收窗口内享有临时后台启动豁免，startActivity 不会被 BAL 拦截。
        if (RingLaunchPolicy.shouldLaunchNow(context)) {
            Intent ring = new Intent(context, com.wjh.wakewise.ui.AlarmRingActivity.class);
            ring.putExtras(intent);
            ring.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(ring);
                AlarmDiagnostics.record(context, "ring_activity_start", planId, alarmId,
                        scheduledAt, System.currentTimeMillis(), "complete", "startActivity returned");
            } catch (RuntimeException | Error error) {
                AlarmDiagnostics.record(context, "ring_activity_start", planId, alarmId,
                        scheduledAt, System.currentTimeMillis(), "failed",
                        AlarmDiagnostics.exceptionSummary(error));
                throw error;
            }
        } else {
            AlarmDiagnostics.record(context, "ring_activity_start", planId, alarmId,
                    scheduledAt, System.currentTimeMillis(), "skipped", "RingLaunchPolicy false");
        }

        Intent service = new Intent(context, RingtoneService.class);
        service.putExtras(intent);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
            AlarmDiagnostics.record(context, "ring_service_start", planId, alarmId,
                    scheduledAt, System.currentTimeMillis(), "complete", "start service returned");
        } catch (RuntimeException | Error error) {
            AlarmDiagnostics.record(context, "ring_service_start", planId, alarmId,
                    scheduledAt, System.currentTimeMillis(), "failed",
                    AlarmDiagnostics.exceptionSummary(error));
            throw error;
        }
    }

    /**
     * 校验该 planId 在决策历史里仍处于活跃状态（PROPOSED/DISPATCHING/ARMED）。
     * 本地兜底闹钟（无 planId）与查不到计划（Room 异常等）一律放行：
     * 校验只是防竞态的闸门，绝不能变成"该响的闹钟不响"的新故障源。
     */
    private boolean planStillActive(Context context, String planId) {
        if (planId == null || planId.isEmpty()) {
            AlarmDiagnostics.record(context, "receiver_plan_check", planId, null,
                    -1, System.currentTimeMillis(), "allowed", "no planId");
            return true;
        }
        try {
            com.wjh.wakewise.data.local.DecisionHistoryEntity plan =
                    com.wjh.wakewise.data.LocalAlarmStore.get(context)
                            .decisionHistoryDao().findByPlanId(planId);
            if (plan == null) {
                AlarmDiagnostics.record(context, "receiver_plan_check", planId, null,
                        -1, System.currentTimeMillis(), "allowed", "plan missing; fail-open");
                return true; // 计划不在库（如清库后残留布防）：放行，宁可多响不可不响
            }
            String status = plan.status;
            boolean active = "PROPOSED".equals(status) || "DISPATCHING".equals(status)
                    || "ARMED".equals(status);
            AlarmDiagnostics.record(context, "receiver_plan_check", planId, null,
                    -1, System.currentTimeMillis(), active ? "active" : "inactive",
                    "status=" + status);
            return active;
        } catch (Exception e) {
            AlarmDiagnostics.record(context, "receiver_plan_check", planId, null,
                    -1, System.currentTimeMillis(), "allowed", "check failed; fail-open: "
                            + AlarmDiagnostics.exceptionSummary(e));
            return true; // 校验链路自身失败：放行（闸门失效优于闹钟不响）
        }
    }
}
