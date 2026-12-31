package com.wjh.wakewise.alarm;

import org.junit.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 出门时刻换算（纯函数）：断连锚点回拨 45 秒。
 * 用户口径：断开 09:01:10 → 记录 09:00:25。
 */
public class LeftHomeTimePolicyTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static long millis(int h, int m, int s) {
        return LocalDateTime.of(2026, 12, 31, h, m, s).atZone(ZONE).toInstant().toEpochMilli();
    }

    @Test
    public void 断连锚点回拨45秒_用户口径示例() {
        long lost = millis(9, 1, 10); // 09:01:10 断开
        long reported = LeftHomeTimePolicy.reportedLeftHomeAt(lost, millis(9, 1, 55));
        assertThat(Instant.ofEpochMilli(reported).atZone(ZONE).toLocalTime().toString())
                .isEqualTo("09:00:25");
    }

    @Test
    public void 没有断连锚点时回落当前时刻() {
        long now = millis(9, 5, 0);
        assertThat(LeftHomeTimePolicy.reportedLeftHomeAt(0L, now)).isEqualTo(now);
    }

    @Test
    public void 与宽限期无关_锚点确定则结果确定() {
        long lost = millis(9, 3, 43);
        assertThat(LeftHomeTimePolicy.reportedLeftHomeAt(lost, 1L))
                .isEqualTo(LeftHomeTimePolicy.reportedLeftHomeAt(lost, 999_999_999L));
    }
}
