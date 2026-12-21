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

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!ACTION_FIRE.equals(intent.getAction())) {
            return;
        }
        String planId = intent.getStringExtra(EXTRA_PLAN_ID);
        if (!planStillActive(context, planId)) {
            return; // 已作废计划的迟到触发：静默吞掉（闹钟已撤销，不该再响）
        }
        LocalEventReporter.report(context, planId, "ALARM_FIRED");

        // 亮屏且未锁时 FSI 只显示 heads-up 横幅（不会拉起页面），由这里直接跳响铃页。
        // 系统 AlarmManager 投递的广播在接收窗口内享有临时后台启动豁免，startActivity 不会被 BAL 拦截。
        if (RingLaunchPolicy.shouldLaunchNow(context)) {
            Intent ring = new Intent(context, com.wjh.wakewise.ui.AlarmRingActivity.class);
            ring.putExtras(intent);
            ring.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(ring);
        }

        Intent service = new Intent(context, RingtoneService.class);
        service.putExtras(intent);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(service);
        } else {
            context.startService(service);
        }
    }

    /**
     * 校验该 planId 在决策历史里仍处于活跃状态（PROPOSED/DISPATCHING/ARMED）。
     * 本地兜底闹钟（无 planId）与查不到计划（Room 异常等）一律放行：
     * 校验只是防竞态的闸门，绝不能变成"该响的闹钟不响"的新故障源。
     */
    private boolean planStillActive(Context context, String planId) {
        if (planId == null || planId.isEmpty()) {
            return true;
        }
        try {
            com.wjh.wakewise.data.local.DecisionHistoryEntity plan =
                    com.wjh.wakewise.data.LocalAlarmStore.get(context)
                            .decisionHistoryDao().findByPlanId(planId);
            if (plan == null) {
                return true; // 计划不在库（如清库后残留布防）：放行，宁可多响不可不响
            }
            String status = plan.status;
            return "PROPOSED".equals(status) || "DISPATCHING".equals(status) || "ARMED".equals(status);
        } catch (Exception e) {
            return true; // 校验链路自身失败：放行（闸门失效优于闹钟不响）
        }
    }
}
