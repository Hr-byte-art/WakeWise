package com.wjh.wakewise.ui;

import com.wjh.wakewise.core.alarm.ChinaHolidayCalendar;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * 重复日快捷 Chip 交互纯函数（镜像 WifiScanFilter 模式：Fragment 只做接线，
 * 所有判定逻辑可单测）。
 *
 * 语义：
 * - 工作日 = 周一~五 + holidayAware=true（法定假期跳过、调休补班照响）
 * - 周末 = 六日，字面语义；每天 = 全周，字面语义
 * - 用户手动改动任一周几复选框 → holidayAware 清除（变自定义字面语义）
 */
public final class RepeatChipLogic {

    private RepeatChipLogic() {
    }

    /** 交互状态：勾选的天 + 节假日感知标记（null/false = 字面）。 */
    public record State(EnumSet<DayOfWeek> days, Boolean holidayAware) {
    }

    public enum Quick { WORKDAY, WEEKEND, EVERYDAY }

    /** 点快捷 Chip：整批设置天与语义标记。 */
    public static State apply(Quick quick) {
        return switch (quick) {
            case WORKDAY -> new State(
                    EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), Boolean.TRUE);
            case WEEKEND -> new State(
                    EnumSet.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), Boolean.FALSE);
            case EVERYDAY -> new State(EnumSet.allOf(DayOfWeek.class), Boolean.FALSE);
        };
    }

    /**
     * 用户手动点周几复选框：节假日感知清除、天集合由 UI 自行维护。
     * 契约：只在用户点击时调用（Fragment 用 OnClickListener，程序化 setChecked 不回调），
     * 防止 Chip 自己的程序化设置把自己清掉。
     */
    public static State onManualDayToggle(State current) {
        return new State(EnumSet.copyOf(current.days()), Boolean.FALSE);
    }

    /** 回填识别：当前状态对应哪枚快捷 Chip（不匹配 = 自定义，返回 empty）。 */
    public static Optional<Quick> detect(State current) {
        EnumSet<DayOfWeek> days = current.days();
        boolean aware = Boolean.TRUE.equals(current.holidayAware());
        if (aware && days.equals(EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY))) {
            return Optional.of(Quick.WORKDAY);
        }
        if (!aware && days.equals(EnumSet.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))) {
            return Optional.of(Quick.WEEKEND);
        }
        if (!aware && days.equals(EnumSet.allOf(DayOfWeek.class))) {
            return Optional.of(Quick.EVERYDAY);
        }
        return Optional.empty();
    }

    /** 是否需要"覆盖至 X 年"提示：节假日感知 且 [today, today+30] 有未覆盖日期。 */
    public static boolean needsCoverageHint(State current, LocalDate today, Set<Integer> coveredYears) {
        if (!Boolean.TRUE.equals(current.holidayAware())) {
            return false;
        }
        for (int i = 0; i <= 30; i++) {
            LocalDate date = today.plusDays(i);
            if (!coveredYears.contains(date.getYear())
                    && !ChinaHolidayCalendar.covers(date)) {
                return true;
            }
        }
        return false;
    }

    /** 合并覆盖年集合的最大值（缓存年份与内置年段取大者；空集合回退内置表）。 */
    public static int maxCoveredYear(Set<Integer> coveredYears) {
        int max = ChinaHolidayCalendar.coveredThroughYear().orElse(0);
        for (int y : coveredYears) {
            max = Math.max(max, y);
        }
        return max;
    }

    /**
     * 缓存行 → 年份集合（UI 在后台线程读 Room 后调这里，避免主线程查库；
     * 坏行跳过，null/空返回空集合）。
     */
    public static Set<Integer> yearsOf(java.util.List<com.wjh.wakewise.data.local.HolidayCacheEntity> rows) {
        Set<Integer> years = new java.util.HashSet<>();
        if (rows == null) {
            return years;
        }
        for (com.wjh.wakewise.data.local.HolidayCacheEntity row : rows) {
            if (row == null || row.date == null) {
                continue;
            }
            try {
                years.add(LocalDate.parse(row.date).getYear());
            } catch (Exception ignored) {
                // 坏行跳过：增强链路纪律
            }
        }
        return years;
    }
}
