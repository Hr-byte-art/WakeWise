package com.wjh.wakewise.core.history;

import org.junit.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 设备事件状态迁移测试（自 backend WakeHistoryTest 原样回放）：
 * 字段级幂等行为断言。
 */
public class WakeHistoryTest {

    private static final Instant T0 = Instant.parse("2026-10-27T22:45:00Z");
    private static final Instant TARGET = Instant.parse("2026-10-28T00:45:00Z");

    @Test
    public void alarmFiredKeepsFirstTriggerAcrossSnoozeRefires() {
        // 贪睡后同 planId 会再响再报 FIRED：triggeredAt 必须保首次，
        // 否则校准样本 latency = dismissedAt − 末次响铃，贪睡时间被整段挤掉
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("ALARM_FIRED", T0, TARGET);
        h.applyDeviceEvent("ALARM_SNOOZED", T0.plusSeconds(300), TARGET);
        h.applyDeviceEvent("ALARM_FIRED", T0.plusSeconds(300), TARGET);
        h.applyDeviceEvent("ALARM_DISMISSED", T0.plusSeconds(720), TARGET);

        assertThat(h.getTriggeredAt()).isEqualTo(T0);
        assertThat(h.getDismissedAt()).isEqualTo(T0.plusSeconds(720));
        // 校准样本语义：从首次响铃到真正起床，贪睡 5 分钟计入延迟
        assertThat(h.getDismissedAt().toEpochMilli() - h.getTriggeredAt().toEpochMilli())
                .isEqualTo(12 * 60_000L);
        assertThat(h.getSnoozeCount()).isEqualTo(1);
    }

    @Test
    public void dismissedFillsTriggerWhenMissing() {
        // 客户端漏报 FIRED 时 DISMISSED 兜底补 triggeredAt，样本仍可用
        WakeHistory h = new WakeHistory();
        Instant dismissed = T0.plusSeconds(300);
        h.applyDeviceEvent("ALARM_DISMISSED", dismissed, TARGET);
        assertThat(h.getTriggeredAt()).isEqualTo(dismissed);
        assertThat(h.getOutcome()).isEqualTo("SUCCESS");
    }

    @Test
    public void outcomeMarksLateOnlyAfterTarget() {
        WakeHistory onTime = new WakeHistory();
        onTime.applyDeviceEvent("ALARM_DISMISSED", TARGET, TARGET);
        WakeHistory late = new WakeHistory();
        late.applyDeviceEvent("ALARM_DISMISSED", TARGET.plusSeconds(1), TARGET);
        assertThat(onTime.getOutcome()).isEqualTo("SUCCESS");
        assertThat(late.getOutcome()).isEqualTo("LATE");
    }

    @Test
    public void leftHomeKeepsFirstOccurrence() {
        // 重放/重复上报只记第一次出门时刻
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("USER_LEFT_HOME", T0.plusSeconds(1800), TARGET);
        h.applyDeviceEvent("USER_LEFT_HOME", T0.plusSeconds(3600), TARGET);
        assertThat(h.getLeftHomeAt()).isEqualTo(T0.plusSeconds(1800));
    }

    @Test
    public void alarmAckedRecordsConfirmTimeAndKeepsFirst() {
        // 唤醒确认挑战：ACKED 只在 DISMISSED 之前合法；重报保首次（真醒时刻）
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("ALARM_FIRED", T0, TARGET);
        h.applyDeviceEvent("ALARM_ACKED", T0.plusSeconds(45), TARGET);
        h.applyDeviceEvent("ALARM_ACKED", T0.plusSeconds(90), TARGET); // 重复上报
        h.applyDeviceEvent("ALARM_DISMISSED", T0.plusSeconds(120), TARGET);

        assertThat(h.getAckedAt()).isEqualTo(T0.plusSeconds(45));
        // ackLatency = ackedAt − triggeredAt：挑战耗时也是睡意程度的代理变量
        assertThat(h.getAckedAt().toEpochMilli() - h.getTriggeredAt().toEpochMilli())
                .isEqualTo(45_000L);
        assertThat(h.getAckedAt().isBefore(h.getDismissedAt())).isTrue();
    }

    @Test
    public void alarmAckedFillsTriggerWhenMissing() {
        // 客户端漏报 FIRED 时 ACKED 同样兜底补 triggeredAt（与 DISMISSED 同语义）
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("ALARM_ACKED", T0.plusSeconds(30), TARGET);
        assertThat(h.getTriggeredAt()).isEqualTo(T0.plusSeconds(30));
        assertThat(h.getAckedAt()).isEqualTo(T0.plusSeconds(30));
    }

    @Test
    public void dismissedWithoutAckKeepsAckedAtNull() {
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("ALARM_FIRED", T0, TARGET);
        h.applyDeviceEvent("ALARM_DISMISSED", T0.plusSeconds(300), TARGET);
        assertThat(h.getAckedAt()).isNull();
    }

    @Test
    public void unknownEventLeavesStateUntouched() {
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("SOMETHING_ELSE", T0, TARGET);
        assertThat(h.getTriggeredAt()).isNull();
        assertThat(h.getDismissedAt()).isNull();
        assertThat(h.getLeftHomeAt()).isNull();
        assertThat(h.getSnoozeCount()).isZero();
        assertThat(h.getOutcome()).isEqualTo("UNKNOWN");
    }

    @Test
    public void arrivedKeepsFirstWriteOnReplay() {
        // 重放/重复上报只记第一次到达时刻（同 USER_LEFT_HOME 的字段级幂等语义）
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("USER_ARRIVED", T0.plusSeconds(2400), TARGET);
        h.applyDeviceEvent("USER_ARRIVED", T0.plusSeconds(3000), TARGET);
        assertThat(h.getArrivedAt()).isEqualTo(T0.plusSeconds(2400));
    }

    @Test
    public void arrivedBeforeLeftHomeStillRecorded() {
        // 极端乱序：WiFi 连上先于断连判定，两个事件各自保首次，互不覆盖
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("USER_ARRIVED", T0.plusSeconds(2400), TARGET);
        h.applyDeviceEvent("USER_LEFT_HOME", T0.plusSeconds(1800), TARGET);
        assertThat(h.getArrivedAt()).isEqualTo(T0.plusSeconds(2400));
        assertThat(h.getLeftHomeAt()).isEqualTo(T0.plusSeconds(1800));
    }

    @Test
    public void unknownEventTypeLeavesArrivedNull() {
        // 未知事件不动状态，arrivedAt 不得被误写
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("SOMETHING_ELSE", T0.plusSeconds(2400), TARGET);
        assertThat(h.getArrivedAt()).isNull();
    }

    @Test
    public void arrivedAfterDismissedNormalOrder() {
        // 正常序：响铃→关闭→出门→到达，四字段齐备
        WakeHistory h = new WakeHistory();
        h.applyDeviceEvent("ALARM_FIRED", T0, TARGET);
        h.applyDeviceEvent("ALARM_DISMISSED", T0.plusSeconds(600), TARGET);
        h.applyDeviceEvent("USER_LEFT_HOME", T0.plusSeconds(1800), TARGET);
        h.applyDeviceEvent("USER_ARRIVED", T0.plusSeconds(2400), TARGET);
        assertThat(h.getTriggeredAt()).isEqualTo(T0);
        assertThat(h.getDismissedAt()).isEqualTo(T0.plusSeconds(600));
        assertThat(h.getLeftHomeAt()).isEqualTo(T0.plusSeconds(1800));
        assertThat(h.getArrivedAt()).isEqualTo(T0.plusSeconds(2400));
    }
}
