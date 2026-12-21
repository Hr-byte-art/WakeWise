package com.wjh.wakewise.domain;

import com.wjh.wakewise.data.LocalAlarmStore;
import com.wjh.wakewise.data.local.DecisionHistoryEntity;
import com.wjh.wakewise.data.local.WakeHistoryEntity;
import com.wjh.wakewise.data.LocalDtos.WeeklyStatsDto;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 本地周统计（自 backend StatisticsService 移植的流式聚合）：
 * 准时率 = SUCCESS / (SUCCESS+LATE)；平均调整 = 本周计划 |delta| 均值；
 * 采纳率 = 用户确认或自动执行的占比；风险来源取 reasonCode 中文标签计数 Top3。
 */
public final class LocalStats {

    private LocalStats() {
    }

    public static WeeklyStatsDto week(LocalAlarmStore db) {
        WeeklyStatsDto stats = new WeeklyStatsDto();
        ZoneId zone = ZoneId.systemDefault();
        long since = Instant.now().atZone(zone)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli();

        // 准时率：本周有结果记录的清晨
        List<WakeHistoryEntity> mornings = db.wakeHistoryDao().since(since);
        int success = 0;
        int late = 0;
        int wakeSamples = 0;
        long wakeMillis = 0;
        int prepSamples = 0;
        long prepMillis = 0;
        int commuteSamples = 0;
        long commuteMillis = 0;
        int totalSnoozes = 0;
        for (WakeHistoryEntity h : mornings) {
            if ("SUCCESS".equals(h.outcome)) {
                success++;
            } else if ("LATE".equals(h.outcome)) {
                late++;
            }
            totalSnoozes += Math.max(0, h.snoozeCount);
            if (h.triggeredAt != null && h.dismissedAt != null
                    && h.dismissedAt >= h.triggeredAt) {
                wakeMillis += h.dismissedAt - h.triggeredAt;
                wakeSamples++;
            }
            if (h.dismissedAt != null && h.leftHomeAt != null
                    && h.leftHomeAt >= h.dismissedAt) {
                prepMillis += h.leftHomeAt - h.dismissedAt;
                prepSamples++;
            }
            if (h.leftHomeAt != null && h.arrivedAt != null
                    && h.arrivedAt >= h.leftHomeAt) {
                commuteMillis += h.arrivedAt - h.leftHomeAt;
                commuteSamples++;
            }
        }
        int tracked = success + late;
        stats.trackedMornings = tracked;
        stats.onTimeRate = tracked == 0 ? 0.0 : (double) success / tracked;
        stats.totalSnoozes = totalSnoozes;
        stats.wakeSamples = wakeSamples;
        stats.averageWakeMinutes = averageMinutes(wakeMillis, wakeSamples);
        stats.prepSamples = prepSamples;
        stats.averagePrepMinutes = averageMinutes(prepMillis, prepSamples);
        stats.commuteSamples = commuteSamples;
        stats.averageCommuteMinutes = averageMinutes(commuteMillis, commuteSamples);

        // 平均调整与采纳率：本周决策历史
        List<DecisionHistoryEntity> plans = db.decisionHistoryDao().since(since);
        double absDeltaSum = 0;
        int adjusted = 0;
        int accepted = 0;
        Map<String, Integer> reasonCounts = new HashMap<>();
        for (DecisionHistoryEntity plan : plans) {
            if (plan.deltaMinutes != 0) {
                absDeltaSum += Math.abs(plan.deltaMinutes);
                adjusted++;
            }
            if ("ARMED".equals(plan.status) || "EXECUTED".equals(plan.status)
                    || "DISPATCHING".equals(plan.status)) {
                accepted++;
            }
            String reason = plan.reasonCode == null ? "" : plan.reasonCode;
            if (!reason.isEmpty() && !"KEEP_BASELINE".equals(reason) && !"USER_REVERT".equals(reason)) {
                reasonCounts.merge(reason, 1, Integer::sum);
            }
        }
        stats.averageAdjustmentMinutes = adjusted == 0 ? 0.0 : absDeltaSum / adjusted;
        stats.adjustmentSamples = adjusted;
        stats.recommendationAcceptanceRate = plans.isEmpty() ? 0.0 : (double) accepted / plans.size();
        stats.decisionSamples = plans.size();

        // 风险来源中文化（与后端 reasonCode 中文标签同源）：
        // 单机 core 的直接映射表在 DecisionEngine.REASON_LABELS
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(reasonCounts.entrySet());
        sorted.sort((a, b) -> b.getValue() - a.getValue());
        List<String> top = new ArrayList<>();
        for (int i = 0; i < Math.min(3, sorted.size()); i++) {
            String code = sorted.get(i).getKey();
            String label = com.wjh.wakewise.core.decision.DecisionEngine.REASON_LABELS.get(code);
            top.add(label == null ? code : label);
        }
        stats.topRiskFactors = top;
        return stats;
    }

    private static double averageMinutes(long totalMillis, int samples) {
        return samples == 0 ? 0.0 : totalMillis / (double) samples / 60_000.0;
    }
}
