package com.wjh.wakewise.alarm;

import com.wjh.wakewise.data.ScheduledAlarm;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 缓存恢复布防的资格判定（纯函数，可测）。
 *
 * <p>背景（2026-12-23 真机事故）：删除/停用闹钟后 {@code scheduled_alarms}
 * 残留行仍被 {@code rescheduleAllFromCache} 原样恢复布防——已删的测试闹钟
 * 每次打开 App 都"复活"照响。缓存行 ≠ 可恢复的闹钟，必须按 alarms 表校验。
 *
 * <p>判定：①闹钟存在且 enabled → 时刻在未来才布防，已过只跳过
 * （过期行留给 expire 链路作废，保留给事件回写）；②闹钟不存在 / 停用 /
 * alarmId 为 null → 不布防且列入撤防（删缓存行 + cancel AlarmManager）。
 */
public final class CacheRestorePolicy {

    private CacheRestorePolicy() {
    }

    /** 分区结果：toSchedule 恢复布防、toDrop 撤防清理、skippedPast 已过仅跳过。 */
    public record Verdict(List<ScheduledAlarm> toSchedule,
                          List<ScheduledAlarm> toDrop,
                          int skippedPast) {
    }

    /**
     * 按闹钟有效性给缓存行分区。
     *
     * @param rows        scheduled_alarms 全部缓存行
     * @param enabledById alarms 表的 id → enabled 快照（键缺失 = 闹钟已删除）
     * @param nowMillis   当前时刻
     */
    public static Verdict partition(List<ScheduledAlarm> rows,
                                    Map<String, Boolean> enabledById,
                                    long nowMillis) {
        List<ScheduledAlarm> toSchedule = new ArrayList<>();
        List<ScheduledAlarm> toDrop = new ArrayList<>();
        int skippedPast = 0;
        for (ScheduledAlarm row : rows) {
            boolean alarmEnabled = row.alarmId != null
                    && Boolean.TRUE.equals(enabledById.get(row.alarmId));
            if (!alarmEnabled) {
                toDrop.add(row);
            } else if (row.wakeAtMillis > nowMillis) {
                toSchedule.add(row);
            } else {
                skippedPast++;
            }
        }
        return new Verdict(List.copyOf(toSchedule), List.copyOf(toDrop), skippedPast);
    }
}
