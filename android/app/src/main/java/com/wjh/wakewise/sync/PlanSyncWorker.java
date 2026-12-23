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

import com.wjh.wakewise.alarm.AlarmDiagnostics;
import com.wjh.wakewise.alarm.AlarmScheduler;
import com.wjh.wakewise.core.alarm.ChinaHolidayCalendar;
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
import java.util.Comparator;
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
        AlarmDiagnostics.record(context, "plan_sync", null, null,
                -1, System.currentTimeMillis(), "start", "workId=" + getId());
        try {
            // 先清理死计划：陈旧 DISPATCHING 会被 rearmPendingPlans 当待布防处理
            //（过去时刻 → setExact 立即触发），必须在布防之前作废
            applyAllScheduling(context);
            scheduleFixedAlarms(context);
            rearmPendingPlans(context);
            scheduleBaselineFallback(context);
            disarmEndedPlans(context);
            AlarmDiagnostics.record(context, "plan_sync", null, null,
                    -1, System.currentTimeMillis(), "success", "workId=" + getId());
            return Result.success();
        } catch (Exception e) {
            AlarmDiagnostics.record(context, "plan_sync", null, null,
                    -1, System.currentTimeMillis(), "retry",
                    "workId=" + getId() + " " + AlarmDiagnostics.exceptionSummary(e));
            return Result.retry();
        }
    }

    /**
     * 全量重排入口（夜间评估后也必须调用——否则新 PROPOSED 计划的基线兜底
     * 永远不会替换旧布防，用户看到的新计划时间与实际响铃时间不一致）。
     * 顺序：清死计划 → WAKE_AT 固定 → DISPATCHING 补布防 → PROPOSED 基线兜底。
     */
    public static synchronized void applyAllScheduling(Context context) {
        AlarmDiagnostics.record(context, "apply_all_scheduling", null, null,
                -1, System.currentTimeMillis(), "start", "PlanSyncWorker.applyAllScheduling");
        expireStalePlans(context);
        disarmEndedPlans(context); // 终结计划残留布防（已关闭又响的根因）优先撤
        scheduleFixedAlarms(context);
        rearmPendingPlans(context);
        scheduleBaselineFallback(context);
        // 布防成功后记录基线时刻：供下次打开 App 识别"布防后被系统强停"
        com.wjh.wakewise.alarm.AlarmGuard.markArmedIfScheduled(context);
        AlarmDiagnostics.record(context, "apply_all_scheduling", null, null,
                -1, System.currentTimeMillis(), "complete", "scheduling passes returned");
    }

    /** 目标时刻已过的活跃计划 → SUPERSEDED，并移除其缓存布防行。 */
    static void expireStalePlans(Context context) {
        Wiring wiring = Wiring.get(context);
        LocalAlarmStore store = LocalAlarmStore.get(context);
        long now = System.currentTimeMillis();
        for (AlarmEntity entity : store.alarmDao().listAll()) {
            List<OfflineDecisionOrchestrator.PlanRow> active =
                    wiring.store.findActivePlansByAlarmId(entity.id);
            for (String planId : stalePlanIds(active, now)) {
                OfflineDecisionOrchestrator.PlanRow stale = active.stream()
                        .filter(plan -> plan.planId().equals(planId))
                        .findFirst().orElse(null);
                AlarmDiagnostics.record(context, "plan_expire", planId, entity.id,
                        stale == null ? -1 : stale.recommendedAt().toEpochMilli(), now,
                        "attempt", "status=" + (stale == null ? "unknown" : stale.status())
                                + " targetAt=" + (stale == null ? -1 : stale.targetAt().toEpochMilli()));
                wiring.store.updatePlanStatus(planId, "SUPERSEDED", Instant.ofEpochMilli(now));
                ScheduledAlarm cached = store.scheduledAlarmDao().findByPlanId(planId);
                if (cached != null) {
                    AlarmScheduler.cancel(context, cached);
                    store.scheduledAlarmDao().delete(cached);
                }
                AlarmDiagnostics.record(context, "plan_expire", planId, entity.id,
                        stale == null ? -1 : stale.recommendedAt().toEpochMilli(),
                        System.currentTimeMillis(), "complete",
                        cached == null ? "cache row absent" : "cache row deleted");
            }
        }
    }

    /** WAKE_AT 固定闹钟本地调度（不依赖服务端计划）。 */
    static void scheduleFixedAlarms(Context context) {
        LocalAlarmStore store = LocalAlarmStore.get(context);
        for (AlarmEntity entity : store.alarmDao().listAll()) {
            if (!entity.enabled || !"WAKE_AT".equals(entity.targetType) || entity.baselineTime == null) {
                continue;
            }
            Alarm alarm = CoreMappers.toCore(entity);
            long next = nextOccurrenceMillis(alarm, loadHolidayOverrides(store.holidayCacheDao()));
            String syntheticId = "baseline-" + alarm.getId();
            ScheduledAlarm existing = store.scheduledAlarmDao().findByPlanId(syntheticId);
            if (existing != null && existing.wakeAtMillis == next) {
                // 缓存命中不等于系统侧仍在布防（升级/force-stop 会清空 AlarmManager）：
                // 重排一次自愈。setExact 对同一 PendingIntent 是替换语义，重复调用无害
                AlarmScheduler.schedule(context, existing);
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

    /**
     * PROPOSED 计划的基线兜底布防（幂等，落在 rearmPendingPlans 之后）：
     * ARRIVE_BY + 自动化等级 < 2 时计划停在 PROPOSED，等用户确认才 DISPATCHING；
     * 但"AI 可以失败，闹钟不能"——没人确认也要按基线时间响。
     * 用真实 planId（响铃/关闭事件正常落到该计划，贪睡查找天然工作）；
     * 用户确认后 rearmPendingPlans 下轮用推荐时间替换本兜底行。
     */
    static void scheduleBaselineFallback(Context context) {
        Wiring wiring = Wiring.get(context);
        LocalAlarmStore store = LocalAlarmStore.get(context);
        for (AlarmEntity entity : store.alarmDao().listAll()) {
            if (!entity.enabled || !"ARRIVE_BY".equals(entity.targetType)) {
                continue;
            }
            List<OfflineDecisionOrchestrator.PlanRow> active =
                    new java.util.ArrayList<>(wiring.store.findActivePlansByAlarmId(entity.id));
            BaselineFallback fallback = baselineFallbackFor(active, System.currentTimeMillis());
            ScheduledAlarm existing = fallback == null ? null
                    : store.scheduledAlarmDao().findByPlanId(fallback.planId());
            if (fallback == null) {
                continue;
            }
            if (existing != null && existing.wakeAtMillis == fallback.wakeAtMillis()) {
                // 同 scheduleFixedAlarms：缓存命中仍重排一次，自愈系统侧布防丢失
                AlarmScheduler.schedule(context, existing);
                continue;
            }
            if (existing != null) {
                AlarmScheduler.cancel(context, existing);
                store.scheduledAlarmDao().delete(existing);
            }
            ScheduledAlarm scheduled = new ScheduledAlarm(fallback.planId(), entity.id,
                    entity.name == null ? "计划唤醒" : entity.name,
                    fallback.wakeAtMillis(), fallback.targetAtMillis(), ScheduledAlarm.KIND_PLAN, false);
            store.scheduledAlarmDao().upsert(scheduled);
            AlarmScheduler.schedule(context, scheduled);
            cancelSiblingArms(context, scheduled.planId, entity.id);
        }
    }

    /** 基线兜底决策（纯函数，可测）：取该闹钟最新 PROPOSED 的基线时刻；有已布防计划则不兜底。 */
    static BaselineFallback baselineFallbackFor(List<OfflineDecisionOrchestrator.PlanRow> activePlans,
                                                 long nowMillis) {
        OfflineDecisionOrchestrator.PlanRow latest = activePlans.stream()
                .filter(p -> "PROPOSED".equals(p.status()))
                .max(Comparator.comparing(OfflineDecisionOrchestrator.PlanRow::createdAt))
                .orElse(null);
        if (latest == null) {
            return null;
        }
        // 已有"未来"的 DISPATCHING/ARMED：布防链路接管，再兜底会双响；
        // 过期的是前一日死计划（从未执行未被作废），不能压制兜底
        boolean armedExists = activePlans.stream()
                .anyMatch(p -> ("DISPATCHING".equals(p.status()) || "ARMED".equals(p.status()))
                        && p.recommendedAt().toEpochMilli() > nowMillis);
        if (armedExists || latest.baselineAt().toEpochMilli() <= nowMillis) {
            return null;
        }
        return new BaselineFallback(latest.planId(),
                latest.baselineAt().toEpochMilli(), latest.targetAt().toEpochMilli());
    }

    /** 基线兜底决策结果：兜底行写 scheduled_alarms 的三要素。 */
    record BaselineFallback(String planId, long wakeAtMillis, long targetAtMillis) {
    }

    /**
     * 陈旧活跃计划清理（纯函数，可测）：目标时刻已过的 PROPOSED/DISPATCHING/ARMED
     * 判为死计划（设备关机/未布防/没响，从未执行也未被作废）。调用方改 SUPERSEDED
     * （后端词汇表复用，消费方天然兼容）。留着的三宗罪：压制基线兜底、
     * 污染 pending()（rearmPendingPlans 把过去时刻塞给 setExact → 立即触发）、
     * 首页卡片显示过期计划。
     */
    static java.util.List<String> stalePlanIds(List<OfflineDecisionOrchestrator.PlanRow> activePlans,
                                               long nowMillis) {
        return activePlans.stream()
                .filter(p -> p.targetAt().toEpochMilli() < nowMillis)
                .map(OfflineDecisionOrchestrator.PlanRow::planId)
                .toList();
    }

    /**
     * 可补布防的 DISPATCHING 计划（纯函数，可测）：剔除唤醒时刻已过的行。
     * 2026-12-09 真机事故：08:14 评估产出唤醒 08:13（已过）的计划，直接布防过去时刻
     * → setAlarmClock 立即触发秒响。过去时刻一律不进布防（由 expire 链路作废）。
     */
    static java.util.List<String> armablePlan(List<OfflineDecisionOrchestrator.PlanRow> pendingPlans,
                                              long nowMillis) {
        return pendingPlans.stream()
                .filter(p -> p.recommendedAt().toEpochMilli() > nowMillis)
                .map(OfflineDecisionOrchestrator.PlanRow::planId)
                .toList();
    }

    /**
     * 需撤防的计划 planId（纯函数，可测）：状态已终结（EXECUTED/SUPERSEDED/REVERTED）的行。
     * 2026-12-09 真机事故：已关闭（EXECUTED）计划的旧布防 20 分钟后又准时响。
     */
    static java.util.List<String> disposablePlanIds(List<OfflineDecisionOrchestrator.PlanRow> plans) {
        return plans.stream()
                .filter(p -> {
                    String st = p.status();
                    return "EXECUTED".equals(st) || "SUPERSEDED".equals(st) || "REVERTED".equals(st);
                })
                .map(OfflineDecisionOrchestrator.PlanRow::planId)
                .toList();
    }

    /** 终结计划的残留布防清理：删 scheduled_alarms 行 + cancel AlarmManager（近 3 天）。 */
    static void disarmEndedPlans(Context context) {
        Wiring wiring = Wiring.get(context);
        LocalAlarmStore store = LocalAlarmStore.get(context);
        long since = System.currentTimeMillis() - 3L * 24 * 60 * 60 * 1000;
        for (String planId : disposablePlanIds(wiring.store.findRecentlyEndedPlans(since))) {
            ScheduledAlarm cached = store.scheduledAlarmDao().findByPlanId(planId);
            if (cached != null) {
                AlarmScheduler.cancel(context, cached);
                store.scheduledAlarmDao().delete(cached);
            }
        }
    }

    /**
     * 同闹钟排他撤防：撤掉同 alarmId 的其它布防行（旧计划/兜底/多行残留）。
     * 2026-12-09 真机事故：同一闹钟在 scheduled_alarms 留 5 条布防行，
     * 只有部分被 cancel——旧布防到点照样响。
     */
    static void cancelSiblingArms(Context context, String planId, String alarmId) {
        if (alarmId == null) {
            return;
        }
        LocalAlarmStore store = LocalAlarmStore.get(context);
        for (ScheduledAlarm other : store.scheduledAlarmDao().findByAlarmId(alarmId)) {
            if (other.alarmId != null && other.alarmId.equals(alarmId)
                    && !other.planId.equals(planId)) {
                AlarmScheduler.cancel(context, other);
                store.scheduledAlarmDao().delete(other);
            }
        }
    }

    /** DISPATCHING 计划兜底补布防（幂等：时刻一致也重排一次自愈，理由同 scheduleFixedAlarms）。 */
    static void rearmPendingPlans(Context context) {
        Wiring wiring = Wiring.get(context);
        LocalAlarmStore store = LocalAlarmStore.get(context);
        java.util.Set<String> armable = new java.util.HashSet<>(
                armablePlan(wiring.pending(), System.currentTimeMillis()));
        for (OfflineDecisionOrchestrator.PlanRow row : wiring.pending()) {
            long wakeAt = row.recommendedAt().toEpochMilli();
            if (!armable.contains(row.planId())) {
                continue; // 唤醒时刻已过：不布防（布防过去时刻 = setAlarmClock 立即触发）
            }
            ScheduledAlarm existing = store.scheduledAlarmDao().findByPlanId(row.planId());
            if (existing != null && existing.wakeAtMillis == wakeAt) {
                AlarmScheduler.schedule(context, existing);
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
            cancelSiblingArms(context, scheduled.planId, scheduled.alarmId);
        }
    }

    /** 在设备本地时区计算 WAKE_AT 的下一次响铃时刻（core Recurrence 纯函数）。 */
    static long nextOccurrenceMillis(Alarm alarm) {
        return nextOccurrenceMillis(alarm, null);
    }

    /** 节假日感知版：overrides 来自 holiday_cache 缓存表（在线刷新写入，空表 = null 只用内置）。 */
    static long nextOccurrenceMillis(Alarm alarm,
                                     java.util.Map<java.time.LocalDate, ChinaHolidayCalendar.DayType> overrides) {
        ZoneId zone = ZoneId.of(alarmTimezoneFallback());
        return Recurrence.nextOccurrence(
                Recurrence.parse(alarm.getRecurrence()), alarm.getHolidayAware(),
                alarm.getBaselineTime(), zone, Instant.now(), overrides).toEpochMilli();
    }

    /** 缓存表 → overrides Map（date 字符串转 LocalDate；空表返回 null 只用内置表）。
     * public：Wiring（domain 包）的生产注入也走这里，单一转换口径。 */
    public static java.util.Map<java.time.LocalDate, ChinaHolidayCalendar.DayType> loadHolidayOverrides(
            com.wjh.wakewise.data.local.HolidayCacheDao dao) {
        java.util.List<com.wjh.wakewise.data.local.HolidayCacheEntity> rows = dao.listAll();
        if (rows.isEmpty()) {
            return null;
        }
        java.util.Map<java.time.LocalDate, ChinaHolidayCalendar.DayType> map = new java.util.HashMap<>();
        for (com.wjh.wakewise.data.local.HolidayCacheEntity row : rows) {
            try {
                map.put(java.time.LocalDate.parse(row.date),
                        ChinaHolidayCalendar.DayType.valueOf(row.dayType));
            } catch (Exception ignored) {
                // 坏行跳过：增强链路纪律，单行脏数据不让排程失败
            }
        }
        return map.isEmpty() ? null : map;
    }

    private static String alarmTimezoneFallback() {
        return ZoneId.systemDefault().getId();
    }
}
