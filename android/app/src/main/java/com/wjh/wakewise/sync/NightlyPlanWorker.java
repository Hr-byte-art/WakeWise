package com.wjh.wakewise.sync;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.wjh.wakewise.alarm.AlarmScheduler;
import com.wjh.wakewise.core.decision.WakePlan;
import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.ScheduledAlarm;
import com.wjh.wakewise.data.local.CoreMappers;
import com.wjh.wakewise.domain.OfflineDecisionOrchestrator;
import com.wjh.wakewise.domain.Wiring;
import com.wjh.wakewise.widget.WidgetRefreshWorker;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 夜间计划评估（自 backend NightlyPlanJob/AgentScheduler 移植，Quartz → WorkManager）：
 * 周期任务本地评估所有启用闹钟 → ACK（布防本地精确闹钟）。
 * 后端 cron 默认 22:00；WorkManager 无 cron，用 6 小时周期 + 入口幂等
 * （已评估过的 planId 状态机天然去重）兜住，凌晨前多轮评估结果一致（引擎确定性）。
 */
public class NightlyPlanWorker extends Worker {

    private static final String PERIODIC_WORK = "wakewise-nightly-plan";
    /** 每日定时刷新组件：首个窗口约 04:57（不卡整点，避开系统批量任务高峰）。 */
    private static final int WIDGET_REFRESH_HOUR = 4;
    private static final int WIDGET_REFRESH_MINUTE = 57;

    public NightlyPlanWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void enqueue(Context context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                new PeriodicWorkRequest.Builder(NightlyPlanWorker.class, 6, TimeUnit.HOURS)
                        .build());
        enqueueDailyWidgetRefresh(context);
    }

    /**
     * 每日一次刷新桌面组件：计算到下一个 04:57 的延迟作为 initialDelay，
     * 之后每 24 小时一次。组件数据（体感/风力/穿搭）随清晨预报更新。
     */
    private static void enqueueDailyWidgetRefresh(Context context) {
        long initialDelayMs = millisUntilNextDailyHour();
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("wakewise-widget-daily",
                ExistingPeriodicWorkPolicy.UPDATE,
                new PeriodicWorkRequest.Builder(WidgetRefreshWorker.class, 24, TimeUnit.HOURS)
                        .setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
                        .setConstraints(new androidx.work.Constraints.Builder()
                                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                                .build())
                        .setInputData(new androidx.work.Data.Builder()
                                .putBoolean(WidgetRefreshWorker.KEY_PULL_NETWORK, true)
                                .build())
                        .build());
    }

    /** 距离下一个本地时间 04:57 的毫秒数（今天还没到就是今天，否则明天）。 */
    static long millisUntilNextDailyHour() {
        java.time.ZonedDateTime now = java.time.ZonedDateTime.now();
        java.time.ZonedDateTime target = now.toLocalDate()
                .atTime(WIDGET_REFRESH_HOUR, WIDGET_REFRESH_MINUTE)
                .atZone(now.getZone());
        if (!target.isAfter(now)) {
            target = target.plusDays(1);
        }
        return java.time.Duration.between(now, target).toMillis();
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        try {
            Wiring wiring = Wiring.get(context);
            List<Alarm> alarms = CoreMappers.toCoreList(
                    LocalAlarmStore.get(context).alarmDao().listEnabledScheduled());
            // 实际评估所有启用闹钟（含未排程的：评估会补 nextTriggerAt）
            alarms = CoreMappers.toCoreList(LocalAlarmStore.get(context).alarmDao().listAll());
            for (Alarm alarm : alarms) {
                if (!alarm.isEnabled()) {
                    continue;
                }
                try {
                    // 单闹钟失败不影响其它闹钟（对齐后端 NightlyPlanJob 的逐个 try-catch）
                    WakePlan plan = wiring.evaluateAndPropose(alarm, wiring.loadProfile(context), "NIGHTLY_PLAN");
                    if (plan != null) {
                        armPlan(context, plan);
                    }
                } catch (Exception ignored) {
                    // "AI 可以失败，闹钟不能"：单闹钟评估失败不影响其余
                }
            }
            // DISPATCHING 状态的计划补布防（重启恢复 / 错过 ACK 的兜底）
            for (OfflineDecisionOrchestrator.PlanRow pending : wiring.pending()) {
                armPlanRow(context, pending);
            }
            // 评估产生的新 PROPOSED 计划必须当场重排兜底布防：否则夜间新计划的
            // 基线时刻不会替换旧布防（真机事故：显示新计划 08:06，实际响旧布防 08:23）
            PlanSyncWorker.applyAllScheduling(context);
            // 评估过程可能刚刷新过天气快照，顺带更新桌面组件（无组件时为空操作）
            com.wjh.wakewise.widget.OutfitWidgetProvider.requestUpdate(context, false);
            return Result.success();
        } catch (Exception e) {
            return Result.retry();
        }
    }

    private void armPlan(Context context, WakePlan plan) {
        if (!"DISPATCHING".equals(plan.status())) {
            return; // PROPOSED 待用户确认，不布防（后端语义）
        }
        Wiring.get(context).ack(plan.planId());
        armPlanRow(context, Wiring.get(context).store.findPlanByPlanId(plan.planId()));
    }

    private void armPlanRow(Context context, OfflineDecisionOrchestrator.PlanRow row) {
        if (row == null) {
            return;
        }
        LocalAlarmStore store = LocalAlarmStore.get(context);
        ScheduledAlarm existing = store.scheduledAlarmDao().findByPlanId(row.planId());
        long wakeAt = row.recommendedAt().toEpochMilli();
        long targetAt = row.targetAt().toEpochMilli();
        if (existing == null || existing.wakeAtMillis != wakeAt) {
            ScheduledAlarm scheduled = new ScheduledAlarm(row.planId(), row.alarmId(),
                    "计划唤醒", wakeAt, targetAt, ScheduledAlarm.KIND_PLAN, false);
            store.scheduledAlarmDao().upsert(scheduled);
            AlarmScheduler.schedule(context, scheduled);
        }
        // 先建新后删旧：同闹钟的其它本地计划全部取消
        for (ScheduledAlarm old : store.scheduledAlarmDao().findByAlarmId(row.alarmId())) {
            if (!old.planId.equals(row.planId())) {
                AlarmScheduler.cancel(context, old);
                store.scheduledAlarmDao().delete(old);
            }
        }
    }
}
