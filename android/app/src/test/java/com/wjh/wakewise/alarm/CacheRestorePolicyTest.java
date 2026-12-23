package com.wjh.wakewise.alarm;

import com.wjh.wakewise.data.ScheduledAlarm;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 缓存恢复布防的资格判定（纯函数）。
 * 真机事故（2026-12-23 一加 NE2210）：ABTEST 两条闹钟已真删除，但
 * scheduled_alarms 残留行被 rescheduleAllFromCache 原样恢复布防——
 * 删除/停用的闹钟照响。缓存行 ≠ 可恢复的闹钟，必须按 alarms 表校验：
 * ①闹钟仍存在；②enabled；③唤醒时刻在未来。
 */
public class CacheRestorePolicyTest {

    private static final long NOW = 1797990000000L;
    private static final long FUTURE = NOW + 3600_000L;
    private static final long PAST = NOW - 3600_000L;

    private ScheduledAlarm row(String planId, String alarmId, long wakeAt) {
        return new ScheduledAlarm(planId, alarmId, "标签", wakeAt,
                wakeAt + 3600_000L, ScheduledAlarm.KIND_PLAN, false);
    }

    // ------------------------------------------------------------------ 恢复资格

    @Test
    public void 启用闹钟未来时刻_照常恢复() {
        ScheduledAlarm active = row("plan-1", "alarm-1", FUTURE);
        CacheRestorePolicy.Verdict v = CacheRestorePolicy.partition(
                List.of(active), Map.of("alarm-1", true), NOW);
        assertThat(v.toSchedule()).containsExactly(active);
        assertThat(v.toDrop()).isEmpty();
        assertThat(v.skippedPast()).isZero();
    }

    @Test
    public void 已删除闹钟的残留行_不得恢复且列入撤防() {
        // 事故场景：ABTEST_KEEP 已从 alarms 表真删除，缓存行仍指向它
        ScheduledAlarm orphan = row("plan-abtest", "alarm-gone", FUTURE);
        CacheRestorePolicy.Verdict v = CacheRestorePolicy.partition(
                List.of(orphan), Map.of("alarm-work", true), NOW);
        assertThat(v.toSchedule()).isEmpty();
        assertThat(v.toDrop()).containsExactly(orphan);
    }

    @Test
    public void 停用闹钟的行_不得恢复且列入撤防() {
        // 停用开关只置 enabled=0；布防行若残留同样不得复活（停用语义 = 不响）
        ScheduledAlarm disabled = row("plan-2", "alarm-2", FUTURE);
        CacheRestorePolicy.Verdict v = CacheRestorePolicy.partition(
                List.of(disabled), Map.of("alarm-2", false), NOW);
        assertThat(v.toSchedule()).isEmpty();
        assertThat(v.toDrop()).containsExactly(disabled);
    }

    @Test
    public void 启用闹钟但时刻已过_跳过布防_不删行() {
        // 过期行由 expireStalePlans 链路作废（保留给事件回写），缓存恢复只跳过
        ScheduledAlarm past = row("plan-3", "alarm-3", PAST);
        CacheRestorePolicy.Verdict v = CacheRestorePolicy.partition(
                List.of(past), Map.of("alarm-3", true), NOW);
        assertThat(v.toSchedule()).isEmpty();
        assertThat(v.toDrop()).isEmpty();
        assertThat(v.skippedPast()).isEqualTo(1);
    }

    @Test
    public void 无闹钟关联的行_null_alarmId_列入撤防() {
        ScheduledAlarm noAlarm = row("plan-4", null, FUTURE);
        CacheRestorePolicy.Verdict v = CacheRestorePolicy.partition(
                List.of(noAlarm), Map.of("alarm-4", true), NOW);
        assertThat(v.toSchedule()).isEmpty();
        assertThat(v.toDrop()).containsExactly(noAlarm);
    }

    @Test
    public void 混合列表_三类行各自归位() {
        ScheduledAlarm active = row("plan-live", "alarm-live", FUTURE);
        ScheduledAlarm orphan = row("plan-dead", "alarm-dead", FUTURE);
        ScheduledAlarm disabled = row("plan-off", "alarm-off", PAST);
        CacheRestorePolicy.Verdict v = CacheRestorePolicy.partition(
                List.of(active, orphan, disabled),
                Map.of("alarm-live", true, "alarm-off", false), NOW);
        assertThat(v.toSchedule()).containsExactly(active);
        assertThat(v.toDrop()).containsExactlyInAnyOrder(orphan, disabled);
        assertThat(v.skippedPast()).isZero();
    }
}
