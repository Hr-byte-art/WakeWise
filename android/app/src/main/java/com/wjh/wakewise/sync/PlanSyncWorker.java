package com.wjh.wakewise.sync;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.wjh.wakewise.alarm.AlarmScheduler;
import com.wjh.wakewise.core.alarm.Recurrence;
import com.wjh.wakewise.core.model.Alarm;
import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.ScheduledAlarm;
import com.wjh.wakewise.data.local.AlarmEntity;
import com.wjh.wakewise.data.local.CoreMappers;
import com.wjh.wakewise.domain.OfflineDecisionOrchestrator;
import com.wjh.wakewise.domain.Wiring;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 本地排程维护（单机版：原服务端同步 Worker 改造为纯本地）。
 * 1. WAKE_AT 固定闹钟：按重复规则算下次触发 → 本地精确调度；
 * 2. DISPATCHING 计划兜底补布防（重启恢复 / 错过 ACK）；
 * 3. 顺带触发一次夜间评估（与 NightlyPlanWorker 幂等共存）。
 * 无网络、无登录、无 outbox——单机版事件直接写本地库。
 */
public class PlanSyncWorker extends Worker {

    private static final String ONE_TIME_WORK = "wakewise-plan-sync";
    private static final String PERIODIC_WORK = "wakewise-plan-sync-periodic";

    public PlanSyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void enqueue(Context context) {
        WorkManager.getInstance(context).enqueueUniqueWork(ONE_TIME_WORK, ExistingWorkPolicy.REPLACE,
                new OneTimeWorkRequest.Builder(PlanSyncWorker.class).build());
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                new PeriodicWorkRequest.Builder(PlanSyncWorker.class, 6, TimeUnit.HOURS).build());
        NightlyPlanWorker.enqueue(context);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        try {
            scheduleFixedAlarms(context);
            rearmPendingPlans(context);
            return Result.success();
        } catch (Exception e) {
            return Result.retry();
        }
    }

    /** WAKE_AT 固定闹钟本地调度（不依赖服务端计划）。 */
    private void scheduleFixedAlarms(Context context) {
        LocalAlarmStore store = LocalAlarmStore.get(context);
        for (AlarmEntity entity : store.alarmDao().listAll()) {
            if (!entity.enabled || !"WAKE_AT".equals(entity.targetType) || entity.baselineTime == null) {
                continue;
            }
            Alarm alarm = CoreMappers.toCore(entity);
            long next = nextOccurrenceMillis(alarm);
            String syntheticId = "baseline-" + alarm.getId();
            ScheduledAlarm existing = store.scheduledAlarmDao().findByPlanId(syntheticId);
            if (existing != null && existing.wakeAtMillis == next) {
                continue;
            }
            if (existing != null) {
                AlarmScheduler.cancel(context, existing);
                store.scheduledAlarmDao().delete(existing);
            }
            ScheduledAlarm scheduled = new ScheduledAlarm(syntheticId, alarm.getId(), alarm.getName(),
                    next, 0, ScheduledAlarm.KIND_BASELINE, false);
            store.scheduledAlarmDao().upsert(scheduled);
            AlarmScheduler.schedule(context, scheduled);
        }
    }

    /** DISPATCHING 计划兜底补布防（幂等：已布防且时刻一致则跳过）。 */
    private void rearmPendingPlans(Context context) {
        Wiring wiring = Wiring.get(context);
        LocalAlarmStore store = LocalAlarmStore.get(context);
        for (OfflineDecisionOrchestrator.PlanRow row : wiring.pending()) {
            long wakeAt = row.recommendedAt().toEpochMilli();
            ScheduledAlarm existing = store.scheduledAlarmDao().findByPlanId(row.planId());
            if (existing != null && existing.wakeAtMillis == wakeAt) {
                continue;
            }
            if (existing != null) {
                AlarmScheduler.cancel(context, existing);
                store.scheduledAlarmDao().delete(existing);
            }
            ScheduledAlarm scheduled = new ScheduledAlarm(row.planId(), row.alarmId(),
                    "计划唤醒", wakeAt, row.targetAt().toEpochMilli(), ScheduledAlarm.KIND_PLAN, false);
            store.scheduledAlarmDao().upsert(scheduled);
            AlarmScheduler.schedule(context, scheduled);
        }
    }

    /** 在设备本地时区计算 WAKE_AT 的下一次响铃时刻（core Recurrence 纯函数）。 */
    static long nextOccurrenceMillis(Alarm alarm) {
        ZoneId zone = ZoneId.of(alarmTimezoneFallback());
        return Recurrence.nextOccurrence(
                Recurrence.parse(alarm.getRecurrence()),
                alarm.getBaselineTime(), zone, Instant.now()).toEpochMilli();
    }

    private static String alarmTimezoneFallback() {
        return ZoneId.systemDefault().getId();
    }
}
