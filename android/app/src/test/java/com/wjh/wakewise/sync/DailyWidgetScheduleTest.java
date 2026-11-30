package com.wjh.wakewise.sync;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 每日组件刷新时延计算：断言下一次 04:57 的延迟落在合理区间。
 * 不 mock 系统时钟（方法用 ZonedDateTime.now()），因此只做区间断言：
 * 延迟必须 > 0 且 ≤ 24 小时。
 */
public class DailyWidgetScheduleTest {

    @Test
    public void delayIsWithinOneDayAndPositive() {
        long delay = NightlyPlanWorker.millisUntilNextDailyHour();
        assertThat(delay).isPositive();
        assertThat(delay).isLessThanOrEqualTo(24L * 60 * 60 * 1000);
    }

    @Test
    public void delayPointsAtEarlyMorningWindow() {
        // 距 04:57 的延迟换算成"当前+延迟"后，时刻应落在 04:56~04:57
        // （方法内部取的 now 早于此处取的 now，毫秒截断会带来最多一整秒的偏差）
        java.time.ZonedDateTime now = java.time.ZonedDateTime.now();
        java.time.ZonedDateTime target = now.plusNanos(
                NightlyPlanWorker.millisUntilNextDailyHour() * 1_000_000L);
        assertThat(target.getHour()).isEqualTo(4);
        assertThat(target.getMinute()).isIn(56, 57);
        assertThat(target.isAfter(now)).isTrue();
    }
}
