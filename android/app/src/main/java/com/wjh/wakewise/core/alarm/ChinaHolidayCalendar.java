package com.wjh.wakewise.core.alarm;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;

/**
 * 中国法定节假日日历（纯函数、静态内置表）。
 *
 * 数据来源：国务院办公厅放假安排通知原文核对——
 * 2026 年（国办发明电〔2025〕7 号）、2027 年（国办发明电〔2026〕10 号）。
 * 覆盖范围外日期一律按 NORMAL 处理（降级为字面周几语义，UI 提示引导刷新）。
 *
 * 缓存覆盖：typeOf(date, overrides) 中 overrides 来自 Room 缓存表（在线刷新写入），
 * 只覆盖自己包含的日期，其余回落内置表——核心类不持有任何 Android/Room 引用，
 * 排程调用保持纯函数、可回放。
 */
public final class ChinaHolidayCalendar {

    /** 日期类型：法定节假日 / 调休补班日（周末上班，视为工作日）/ 普通日。 */
    public enum DayType {
        HOLIDAY, SWAPPED_WORKDAY, NORMAL
    }

    private ChinaHolidayCalendar() {
    }

    // -------------------------------------------------------------- 内置数据（逐年）

    private static void putHoliday(Map<LocalDate, DayType> m, LocalDate from, LocalDate to) {
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            m.put(d, DayType.HOLIDAY);
        }
    }

    private static void putSwapped(Map<LocalDate, DayType> m, LocalDate... dates) {
        for (LocalDate d : dates) {
            m.put(d, DayType.SWAPPED_WORKDAY);
        }
    }

    /** 2026 年（〔2025〕7 号）：元旦 1/1~1/3 + 1/4 补班；春节 2/15~2/23 + 2/14、2/28 补班；清明 4/4~4/6；劳动节 5/1~5/5 + 5/9 补班；端午 6/19~6/21；中秋 9/25~9/27；国庆 10/1~10/7 + 9/20、10/10 补班。 */
    private static Map<LocalDate, DayType> year2026() {
        Map<LocalDate, DayType> m = new HashMap<>();
        putHoliday(m, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 3));
        putHoliday(m, LocalDate.of(2026, 2, 15), LocalDate.of(2026, 2, 23));
        putHoliday(m, LocalDate.of(2026, 4, 4), LocalDate.of(2026, 4, 6));
        putHoliday(m, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 5));
        putHoliday(m, LocalDate.of(2026, 6, 19), LocalDate.of(2026, 6, 21));
        putHoliday(m, LocalDate.of(2026, 9, 25), LocalDate.of(2026, 9, 27));
        putHoliday(m, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 7));
        putSwapped(m, LocalDate.of(2026, 1, 4), LocalDate.of(2026, 2, 14),
                LocalDate.of(2026, 2, 28), LocalDate.of(2026, 5, 9),
                LocalDate.of(2026, 9, 20), LocalDate.of(2026, 10, 10));
        return Map.copyOf(m);
    }

    /** 2027 年（〔2026〕10 号）：元旦 1/1~1/3（周末自然连休）；春节 2/5~2/13 + 1/31、2/14 补班；清明 4/3~4/5；劳动节 5/1~5/5 + 5/8 补班；端午 6/9；中秋 9/15；国庆 10/1~10/7 + 9/26、10/9 补班。 */
    private static Map<LocalDate, DayType> year2027() {
        Map<LocalDate, DayType> m = new HashMap<>();
        putHoliday(m, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 3));
        putHoliday(m, LocalDate.of(2027, 2, 5), LocalDate.of(2027, 2, 13));
        putHoliday(m, LocalDate.of(2027, 4, 3), LocalDate.of(2027, 4, 5));
        putHoliday(m, LocalDate.of(2027, 5, 1), LocalDate.of(2027, 5, 5));
        putHoliday(m, LocalDate.of(2027, 6, 9), LocalDate.of(2027, 6, 9));
        putHoliday(m, LocalDate.of(2027, 9, 15), LocalDate.of(2027, 9, 15));
        putHoliday(m, LocalDate.of(2027, 10, 1), LocalDate.of(2027, 10, 7));
        putSwapped(m, LocalDate.of(2027, 1, 31), LocalDate.of(2027, 2, 14),
                LocalDate.of(2027, 5, 8), LocalDate.of(2027, 9, 26),
                LocalDate.of(2027, 10, 9));
        return Map.copyOf(m);
    }

    /** 内置表 = 2026 + 2027 两年合并（不可变）。 */
    private static final Map<LocalDate, DayType> BUILTIN = buildBuiltin();

    private static Map<LocalDate, DayType> buildBuiltin() {
        Map<LocalDate, DayType> m = new HashMap<>();
        m.putAll(year2026());
        m.putAll(year2027());
        return Map.copyOf(m);
    }

    // -------------------------------------------------------------- 查询

    /** 只查内置表。 */
    public static DayType typeOf(LocalDate date) {
        return BUILTIN.getOrDefault(date, DayType.NORMAL);
    }

    /** 缓存覆盖优先：overrides 有的日期用缓存值，其余回落内置表（null/空 = 只查内置）。 */
    public static DayType typeOf(LocalDate date, Map<LocalDate, DayType> overrides) {
        if (overrides != null && overrides.containsKey(date)) {
            return overrides.get(date);
        }
        return BUILTIN.getOrDefault(date, DayType.NORMAL);
    }

    /** 内置表是否覆盖该日期（覆盖 = 该日期属于内置数据年段内的已知节假日/补班日）。 */
    public static boolean covers(LocalDate date) {
        // 覆盖判定按年段：内置表含该日期则明确覆盖；不在任何已知条目 = NORMAL 但仍算覆盖
        // （只要年份在表内——例如 2026-03-02 普通周一也是"覆盖"，节假日判断对它有确定答案）
        int year = date.getYear();
        return year == 2026 || year == 2027;
    }

    /** 内置表覆盖的最大年份（UI 提示文案用）。 */
    public static OptionalInt coveredThroughYear() {
        return OptionalInt.of(2027);
    }

    /** 内置表全部已知日期（测试与覆盖拼接用）。 */
    public static Set<LocalDate> knownDates() {
        return new HashSet<>(BUILTIN.keySet());
    }
}
