package com.wjh.wakewise.core.alarm;

import org.junit.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Recurrence 工作日语义（holidayAware）测试：假期跳过、调休补班照响、跨覆盖边界降级。 */
public class RecurrenceWorkdayTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalTime TIME = LocalTime.of(7, 30);
    private static final EnumSet<DayOfWeek> DAYS_MO_FR =
            EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                    DayOfWeek.THURSDAY, DayOfWeek.FRIDAY);

    private static Instant at(int y, int m, int d, int hour) {
        return LocalDate.of(y, m, d).atTime(hour, 0).atZone(ZONE).toInstant();
    }

    // a) 假期跳过 + 补班周六优先：2026-02-13（周五）晚建闹钟，下一响 = 2/14 补班周六 07:30
    @Test
    public void 春节假期前夜_补班周六优先命中() {
        Instant result = Recurrence.nextOccurrence(
                DAYS_MO_FR, Boolean.TRUE, TIME, ZONE, at(2026, 2, 13, 18), null);
        assertThat(result).isEqualTo(LocalDate.of(2026, 2, 14).atTime(TIME).atZone(ZONE).toInstant());
    }

    // a2) 补班日之后跨整个春节假期：2/14 晚建 → 下一响 = 2/24（周二，2/23 假期最后一天）
    @Test
    public void 跨春节连休后首个工作日() {
        Instant result = Recurrence.nextOccurrence(
                DAYS_MO_FR, Boolean.TRUE, TIME, ZONE, at(2026, 2, 14, 18), null);
        assertThat(result).isEqualTo(LocalDate.of(2026, 2, 24).atTime(TIME).atZone(ZONE).toInstant());
    }

    // b) 字面回归：flag 关闭时假期中的周一照常响
    @Test
    public void 字面语义_假期中的周一照常() {
        Instant result = Recurrence.nextOccurrence(
                DAYS_MO_FR, null, TIME, ZONE, at(2026, 2, 13, 18), null);
        assertThat(result).isEqualTo(LocalDate.of(2026, 2, 16).atTime(TIME).atZone(ZONE).toInstant());
    }

    // c) 补班日触发：周日补班（2026-09-20）即使 days 不含周日也命中
    @Test
    public void 周日补班日照响() {
        Instant result = Recurrence.nextOccurrence(
                DAYS_MO_FR, Boolean.TRUE, TIME, ZONE, at(2026, 9, 18, 18), null);
        assertThat(result).isEqualTo(LocalDate.of(2026, 9, 20).atTime(TIME).atZone(ZONE).toInstant());
    }

    // d) 跨覆盖边界：2027-12-29 → 12-30（覆盖内普通周四）；2027-12-31 → 2028-01-03（表外降级字面周一）
    @Test
    public void 覆盖边界内照常_边界外降级字面() {
        Instant in = Recurrence.nextOccurrence(
                DAYS_MO_FR, Boolean.TRUE, TIME, ZONE, at(2027, 12, 29, 18), null);
        assertThat(in).isEqualTo(LocalDate.of(2027, 12, 30).atTime(TIME).atZone(ZONE).toInstant());

        Instant out = Recurrence.nextOccurrence(
                DAYS_MO_FR, Boolean.TRUE, TIME, ZONE, at(2027, 12, 31, 18), null);
        assertThat(out).isEqualTo(LocalDate.of(2028, 1, 3).atTime(TIME).atZone(ZONE).toInstant());
    }

    // e) flag 全等：holidayAware=false/null 且 days 非空，结果与旧逻辑（旧签名）逐位一致
    @Test
    public void flag关闭时与旧签名行为恒等() {
        Object[][] cases = {
                {DAYS_MO_FR, at(2026, 1, 30, 12)},
                {DAYS_MO_FR, at(2026, 2, 13, 18)},
                {EnumSet.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), at(2026, 3, 2, 9)},
                {EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), at(2027, 6, 1, 23)},
                {EnumSet.allOf(DayOfWeek.class), at(2027, 12, 31, 0)},
        };
        for (Object[] c : cases) {
            @SuppressWarnings("unchecked")
            EnumSet<DayOfWeek> days = (EnumSet<DayOfWeek>) c[0];
            Instant after = (Instant) c[1];
            Instant legacy = Recurrence.nextOccurrence(days, TIME, ZONE, after);
            Instant nullFlag = Recurrence.nextOccurrence(days, null, TIME, ZONE, after, null);
            Instant falseFlag = Recurrence.nextOccurrence(days, Boolean.FALSE, TIME, ZONE, after, null);
            assertThat(nullFlag).as("null flag vs legacy @%s", after).isEqualTo(legacy);
            assertThat(falseFlag).as("false flag vs legacy @%s", after).isEqualTo(legacy);
        }
    }

    // f) overrides 注入：2028-01-01 被缓存标为假期时，从 2027-12-31 出发跳到 01-04
    @Test
    public void 缓存overrides参与判定() {
        Map<LocalDate, ChinaHolidayCalendar.DayType> overrides =
                Map.of(LocalDate.of(2028, 1, 1), ChinaHolidayCalendar.DayType.HOLIDAY,
                        LocalDate.of(2028, 1, 3), ChinaHolidayCalendar.DayType.HOLIDAY);
        Instant result = Recurrence.nextOccurrence(
                DAYS_MO_FR, Boolean.TRUE, TIME, ZONE, at(2027, 12, 31, 18), overrides);
        assertThat(result).isEqualTo(LocalDate.of(2028, 1, 4).atTime(TIME).atZone(ZONE).toInstant());
    }

    // g) 异常保留：空 days + holidayAware=true → 仍抛 IllegalArgumentException
    @Test
    public void 空days集合仍抛异常() {
        assertThatThrownBy(() -> Recurrence.nextOccurrence(
                EnumSet.noneOf(DayOfWeek.class), Boolean.TRUE, TIME, ZONE,
                at(2026, 1, 1, 0), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无法计算下一次触发时间");
    }
}
