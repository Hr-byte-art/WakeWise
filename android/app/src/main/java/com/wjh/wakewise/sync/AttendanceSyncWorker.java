package com.wjh.wakewise.sync;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.wjh.wakewise.alarm.AlarmDiagnostics;
import com.wjh.wakewise.alarm.LocalEventReporter;
import com.wjh.wakewise.core.attendance.WecomAttendanceClient;
import com.wjh.wakewise.core.attendance.WecomCredential;
import com.wjh.wakewise.domain.OfflineDecisionOrchestrator;
import com.wjh.wakewise.domain.Wiring;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * 考勤打卡同步（企业微信一期；钉钉/飞书走 AttendanceEndpoint 预留口）：
 * 周期任务（每 3 小时）拉「今天」的上班打卡 → 映射为当天计划的 USER_ARRIVED 事件
 * → 通勤时长校准（COMMUTE_SHRINK_V1）。
 *
 * 设计要点：
 * - 只补 arrivedAt 为空的行：WiFi 检测先到就用 WiFi 的（谁先来用谁），企微只是兜底源；
 * - 幂等：eventId 含日期，重复拉取由 device_events 唯一索引天然去重；
 * - 凭据未配置/网络失败/无打卡记录：安静返回（增强链路，绝不影响闹钟主链路）；
 * - occurredAt 用打卡原始时刻（消毒链路会夹进计划窗口内，历史计划匹配靠同日判定）。
 */
public class AttendanceSyncWorker extends Worker {

    private static final String PERIODIC_WORK = "wakewise-attendance-sync";

    public AttendanceSyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void enqueue(Context context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                new PeriodicWorkRequest.Builder(AttendanceSyncWorker.class, 3, TimeUnit.HOURS)
                        .setConstraints(new androidx.work.Constraints.Builder()
                                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                                .build())
                        .build());
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        try {
            Wiring wiring = Wiring.get(context);
            WecomCredential credential = wiring.byok.wecomCredential();
            if (!credential.complete()) {
                return Result.success(); // 未配置：安静返回，不重试
            }
            WecomAttendanceClient client = new WecomAttendanceClient();
            LocalDate today = LocalDate.now(ZoneId.systemDefault());
            Optional<LocalDateTime> checkin = client.earliestCheckin(
                    credential.corpid(), credential.secret(), credential.userid(), today);
            if (checkin.isEmpty()) {
                // 今天还没打卡或拉取失败：成功返回（周期任务下轮再来），不重试浪费配额
                return Result.success();
            }
            LocalDateTime arrived = checkin.get();
            int applied = applyArrivalToTodayPlans(context, wiring, today, arrived);
            AlarmDiagnostics.record(context, "attendance_sync", null, null,
                    -1, System.currentTimeMillis(), "complete",
                    "arrivedAt=" + arrived + " applied=" + applied);
            return Result.success();
        } catch (Exception e) {
            AlarmDiagnostics.record(context, "attendance_sync", null, null,
                    -1, System.currentTimeMillis(), "failed",
                    AlarmDiagnostics.exceptionSummary(e));
            return Result.success(); // 失败也 success：下轮周期再试，不进 WorkManager 重试队列
        }
    }

    /**
     * 把打卡时间补到「今天已执行、arrivedAt 仍为空」的计划上（每闹钟最多一条）。
     * 纯逻辑拆出便于单测（映射规则：同日 EXECUTED 计划 + 未记到达）。
     */
    static int applyArrivalToTodayPlans(Context context, Wiring wiring,
                                        LocalDate today, LocalDateTime arrived) {
        ZoneId zone = ZoneId.systemDefault();
        Instant arrivedInstant = arrived.atZone(zone).toInstant();
        long sinceMillis = today.atStartOfDay(zone).toInstant().toEpochMilli()
                - TimeUnit.HOURS.toMillis(2);

        List<OfflineDecisionOrchestrator.PlanRow> ended =
                wiring.store.findRecentlyEndedPlans(sinceMillis);
        int applied = 0;
        for (OfflineDecisionOrchestrator.PlanRow row : ended) {
            Instant recommended = row.recommendedAt();
            if (recommended == null) {
                continue;
            }
            LocalDate wakeDate = LocalDate.ofInstant(recommended, zone);
            if (!wakeDate.equals(today)) {
                continue; // 昨天的计划：打卡是今天的，不映射（跨天数据留日任务扩展）
            }
            var history = wiring.store.findWakeHistoryByPlanId(row.planId());
            if (history == null || history.getArrivedAt() != null) {
                continue; // 没有晨间记录或已记到达（WiFi 先到）：跳过
            }
            if (arrivedInstant.isBefore(recommended)) {
                continue; // 打卡早于唤醒时刻（外勤/前夜值班）：不合理样本，跳过
            }
            String eventId = "wecom-checkin-" + today + "-" + row.planId();
            LocalEventReporter.report(context, row.planId(), "USER_ARRIVED", arrivedInstant);
            applied++;
        }
        return applied;
    }
}
