package com.wjh.wakewise.core.alarm;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 重复规则（自 backend/domain/alarm 移植）。单机版差异：BusinessException
 * 换 IllegalArgumentException（无服务端错误码体系）。
 */
public final class Recurrence {

    private static final Map<String, DayOfWeek> BY_CODE = Map.of(
            "MO", DayOfWeek.MONDAY,
            "TU", DayOfWeek.TUESDAY,
            "WE", DayOfWeek.WEDNESDAY,
            "TH", DayOfWeek.THURSDAY,
            "FR", DayOfWeek.FRIDAY,
            "SA", DayOfWeek.SATURDAY,
            "SU", DayOfWeek.SUNDAY);

    private Recurrence() {
    }

    public static EnumSet<DayOfWeek> parse(String csv) {
        if (csv == null || csv.isBlank()) {
            return EnumSet.allOf(DayOfWeek.class);
        }
        EnumSet<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        for (String token : csv.split(",")) {
            DayOfWeek day = BY_CODE.get(token.trim().toUpperCase());
            if (day == null) {
                throw new IllegalArgumentException("无效的周期表达式: " + token);
            }
            days.add(day);
        }
        return days;
    }

    /** 计算 after 之后（不含 after）的下一次发生时刻；days 为空表示每天。 */
    public static Instant nextOccurrence(Set<DayOfWeek> days, LocalTime time, ZoneId zone, Instant after) {
        return nextOccurrence(days, null, time, zone, after, null);
    }

    /**
     * 工作日语义重载：holidayAware=true 时按中国法定节假日日历判定——
     * 法定假期当天跳过；调休补班日（周末上班）视为工作日，即使周几不在 days 集合内也触发。
     * holidayOverrides 来自 Room 缓存表（在线刷新写入），null = 只用内置表；
     * holidayAware=null/false 时与旧逻辑逐位一致（非空 days 8 天内必中，30 天窗口行为恒等）。
     * 窗口取 30 天：足够跨最长春节连休（9 天）+ 降级安全余量。
     */
    public static Instant nextOccurrence(Set<DayOfWeek> days, Boolean holidayAware,
                                         LocalTime time, ZoneId zone, Instant after,
                                         Map<LocalDate, ChinaHolidayCalendar.DayType> holidayOverrides) {
        // 空集合是无效输入（parse 对空 CSV 返回 allOf，UI 校验至少一天）：
        // 显式抛错兜底，防止 holidayAware=true 时补班日命中规则给"无重复日"闹钟排程
        if (days == null || days.isEmpty()) {
            throw new IllegalArgumentException("无法计算下一次触发时间");
        }
        LocalDate today = LocalDate.ofInstant(after, zone);
        boolean aware = Boolean.TRUE.equals(holidayAware);
        for (int i = 0; i <= 30; i++) {
            LocalDate date = today.plusDays(i);
            ChinaHolidayCalendar.DayType type =
                    aware ? ChinaHolidayCalendar.typeOf(date, holidayOverrides) : null;
            boolean hit = (days.contains(date.getDayOfWeek()) && type != ChinaHolidayCalendar.DayType.HOLIDAY)
                    || (aware && type == ChinaHolidayCalendar.DayType.SWAPPED_WORKDAY);
            if (!hit) {
                continue;
            }
            Instant candidate = date.atTime(time).atZone(zone).toInstant();
            if (candidate.isAfter(after)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("无法计算下一次触发时间");
    }
}
