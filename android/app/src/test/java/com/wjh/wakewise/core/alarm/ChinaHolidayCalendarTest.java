package com.wjh.wakewise.core.alarm;

import org.junit.Test;

import java.time.LocalDate;
import java.util.Map;
import java.util.OptionalInt;

import static org.assertj.core.api.Assertions.assertThat;

/** 中国法定节假日日历纯函数测试（数据来自国务院办公厅 2026〔2025〕7号 / 2027〔2026〕10号 通知原文核对）。 */
public class ChinaHolidayCalendarTest {

    // -------------------------------------------------------------- 2026 已知日

    @Test
    public void 春节假期中段是节假日_2026() {
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2026, 2, 17)))
                .isEqualTo(ChinaHolidayCalendar.DayType.HOLIDAY);
    }

    @Test
    public void 春节调休补班周六_2026() {
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2026, 2, 14)))
                .isEqualTo(ChinaHolidayCalendar.DayType.SWAPPED_WORKDAY);
    }

    @Test
    public void 假期中的周一也是节假日_2026() {
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2026, 2, 16)))
                .isEqualTo(ChinaHolidayCalendar.DayType.HOLIDAY);
    }

    @Test
    public void 普通周一_2026() {
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2026, 3, 2)))
                .isEqualTo(ChinaHolidayCalendar.DayType.NORMAL);
    }

    // -------------------------------------------------------------- 2027 已知日

    @Test
    public void 春节假期中段是节假日_2027() {
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2027, 2, 8)))
                .isEqualTo(ChinaHolidayCalendar.DayType.HOLIDAY);
    }

    @Test
    public void 春节调休补班周日_2027() {
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2027, 1, 31)))
                .isEqualTo(ChinaHolidayCalendar.DayType.SWAPPED_WORKDAY);
    }

    @Test
    public void 中秋节_2027() {
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2027, 9, 15)))
                .isEqualTo(ChinaHolidayCalendar.DayType.HOLIDAY);
    }

    @Test
    public void 国庆调休补班周六_2027() {
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2027, 10, 9)))
                .isEqualTo(ChinaHolidayCalendar.DayType.SWAPPED_WORKDAY);
    }

    // -------------------------------------------------------------- 覆盖范围

    @Test
    public void 覆盖范围外日期按普通日处理() {
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2028, 5, 1)))
                .isEqualTo(ChinaHolidayCalendar.DayType.NORMAL);
        assertThat(ChinaHolidayCalendar.covers(LocalDate.of(2028, 1, 1))).isFalse();
    }

    @Test
    public void 覆盖范围内的日期covers为真() {
        assertThat(ChinaHolidayCalendar.covers(LocalDate.of(2026, 2, 17))).isTrue();
        assertThat(ChinaHolidayCalendar.covers(LocalDate.of(2027, 12, 31))).isTrue();
    }

    @Test
    public void 内置表覆盖至2027年() {
        assertThat(ChinaHolidayCalendar.coveredThroughYear()).isEqualTo(OptionalInt.of(2027));
    }

    // -------------------------------------------------------------- overrides 注入

    @Test
    public void 缓存overrides优先于内置表() {
        Map<LocalDate, ChinaHolidayCalendar.DayType> overrides =
                Map.of(LocalDate.of(2028, 1, 1), ChinaHolidayCalendar.DayType.HOLIDAY);
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2028, 1, 1), overrides))
                .isEqualTo(ChinaHolidayCalendar.DayType.HOLIDAY);
        // overrides 只覆盖自己有的日期，内置 2026 数据不受影响
        assertThat(ChinaHolidayCalendar.typeOf(LocalDate.of(2026, 2, 17), overrides))
                .isEqualTo(ChinaHolidayCalendar.DayType.HOLIDAY);
    }

    @Test
    public void overrides为null与空map行为一致() {
        LocalDate d = LocalDate.of(2026, 10, 1);
        assertThat(ChinaHolidayCalendar.typeOf(d, null))
                .isEqualTo(ChinaHolidayCalendar.typeOf(d, Map.of()))
                .isEqualTo(ChinaHolidayCalendar.typeOf(d));
    }

    // -------------------------------------------------------------- knownDates

    @Test
    public void knownDates含已知边界日() {
        var dates = ChinaHolidayCalendar.knownDates();
        assertThat(dates).contains(LocalDate.of(2026, 1, 1));
        assertThat(dates).contains(LocalDate.of(2026, 2, 23));
        assertThat(dates).contains(LocalDate.of(2027, 10, 7)); // 2027 最后一段假期
        assertThat(dates).doesNotContain(LocalDate.of(2028, 1, 1));
    }
}
