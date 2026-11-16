package com.wjh.wakewise.core.alarm;

import org.junit.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 重复规则测试（后端无专属测试，单机版顺手补上基础行为断言；
 * 后端 Recurrence 的行为已被既有集成路径覆盖）。
 */
public class RecurrenceTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Test
    public void blankCsvMeansEveryDay() {
        assertThat(Recurrence.parse(null)).isEqualTo(EnumSet.allOf(DayOfWeek.class));
        assertThat(Recurrence.parse("  ")).isEqualTo(EnumSet.allOf(DayOfWeek.class));
    }

    @Test
    public void parsesCaseInsensitiveWithSpaces() {
        EnumSet<DayOfWeek> days = Recurrence.parse("mo, TU ,we");
        assertThat(days).containsExactly(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY);
    }

    @Test
    public void invalidTokenThrows() {
        assertThatThrownBy(() -> Recurrence.parse("MO,XX"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("XX");
    }

    @Test
    public void nextOccurrenceSkipsToMatchingDay() {
        // 2026-11-16 是周一：从周日 23:00 后找下一个周一 08:45
        Instant after = Instant.parse("2026-11-15T15:00:00Z"); // 周日 23:00 CST
        Instant next = Recurrence.nextOccurrence(
                EnumSet.of(DayOfWeek.MONDAY), LocalTime.of(8, 45), ZONE, after);
        assertThat(next).isEqualTo(Instant.parse("2026-11-16T00:45:00Z")); // 周一 08:45 CST
    }

    @Test
    public void sameDayLaterTimeCounts() {
        // 周一 10:00 之后找周一 08:45 → 应是下周一（不含 after 的语义）
        Instant after = Instant.parse("2026-11-16T02:00:00Z"); // 周一 10:00 CST
        Instant next = Recurrence.nextOccurrence(
                EnumSet.of(DayOfWeek.MONDAY), LocalTime.of(8, 45), ZONE, after);
        assertThat(next).isEqualTo(Instant.parse("2026-11-23T00:45:00Z")); // 下周一 08:45 CST
    }
}
