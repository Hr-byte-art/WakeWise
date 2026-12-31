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
import com.wjh.wakewise.core.attendance.DingtalkAttendanceClient;
import com.wjh.wakewise.core.attendance.DingtalkCredential;
import com.wjh.wakewise.core.attendance.FeishuAttendanceClient;
import com.wjh.wakewise.core.attendance.FeishuCredential;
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
            LocalDate today = LocalDate.now(ZoneId.systemDefault());
            // 三源按配置依次尝试（企微 → 钉钉 → 飞书）：同一人只会配一个平台，
            // 谁配置完整就拉谁；都未配置安静返回（不重试）
            Optional<LocalDateTime> checkin = earliestCheckin(wiring, today);
            if (checkin.isEmpty()) {
                return Result.success();
            }
            LocalDateTime arrived = checkin.get();
            int applied = applyArrivalForDate(context, wiring, today, arrived);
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

    /** 按已配置平台拉当日最早上班打卡：企微 → 钉钉 → 飞书，首个成功结果胜出。 */
    static Optional<LocalDateTime> earliestCheckin(Wiring wiring, LocalDate today) {
        ZoneId zone = ZoneId.systemDefault();
        WecomCredential wecom = wiring.byok.wecomCredential();
        if (wecom.complete()) {
            Optional<LocalDateTime> r = new WecomAttendanceClient().earliestCheckin(
                    wecom.corpid(), wecom.secret(), wecom.userid(), today);
            if (r.isPresent()) {
                return r;
            }
        }
        DingtalkCredential dingtalk = wiring.byok.dingtalkCredential();
        if (dingtalk.complete()) {
            Optional<LocalDateTime> r = new DingtalkAttendanceClient().earliestCheckin(
                    dingtalk.appKey(), dingtalk.appSecret(), dingtalk.userid(), today, zone);
            if (r.isPresent()) {
                return r;
            }
        }
        FeishuCredential feishu = wiring.byok.feishuCredential();
        if (feishu.complete()) {
            return new FeishuAttendanceClient().earliestCheckin(
                    feishu.appId(), feishu.appSecret(), feishu.userId(), today, zone);
        }
        return Optional.empty();
    }

    /**
     * 把某天的打卡时间补到该天「已执行、arrivedAt 仍为空」的计划上（每闹钟最多一条）。
     * 映射规则：同日 EXECUTED 计划 + 未记到达（WiFi 先到则跳过）+ 打卡不早于唤醒时刻。
     * 供自动同步（当日）与手动导入（任意历史日期）共用。
     */
    public static int applyArrivalForDate(Context context, Wiring wiring,
                                          LocalDate date, LocalDateTime arrived) {
        ZoneId zone = ZoneId.systemDefault();
        Instant arrivedInstant = arrived.atZone(zone).toInstant();
        long sinceMillis = date.atStartOfDay(zone).toInstant().toEpochMilli()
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
            if (!wakeDate.equals(date)) {
                continue; // 非同日计划：打卡日期对不上，不映射
            }
            var history = wiring.store.findWakeHistoryByPlanId(row.planId());
            if (history == null || history.getArrivedAt() != null) {
                continue; // 没有晨间记录或已记到达（WiFi 先到）：跳过
            }
            if (arrivedInstant.isBefore(recommended)) {
                continue; // 打卡早于唤醒时刻（外勤/前夜值班）：不合理样本，跳过
            }
            LocalEventReporter.report(context, row.planId(), "USER_ARRIVED", arrivedInstant);
            applied++;
        }
        return applied;
    }
}
