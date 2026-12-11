package com.wjh.wakewise.ui;

import org.junit.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** 重复日快捷 Chip 交互纯函数测试（镜像 WifiScanFilter 模式）。 */
public class RepeatChipLogicTest {

    @Test
    public void 工作日快捷_周一到周五且节假日感知() {
        RepeatChipLogic.State s = RepeatChipLogic.apply(RepeatChipLogic.Quick.WORKDAY);
        assertThat(s.days()).containsExactly(
                DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY, DayOfWeek.FRIDAY);
        assertThat(s.holidayAware()).isTrue();
    }

    @Test
    public void 周末快捷_周六日且字面语义() {
        RepeatChipLogic.State s = RepeatChipLogic.apply(RepeatChipLogic.Quick.WEEKEND);
        assertThat(s.days()).containsExactly(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY);
        assertThat(s.holidayAware()).isNotEqualTo(Boolean.TRUE);
    }

    @Test
    public void 每天快捷_全周且字面语义() {
        RepeatChipLogic.State s = RepeatChipLogic.apply(RepeatChipLogic.Quick.EVERYDAY);
        assertThat(s.days()).isEqualTo(EnumSet.allOf(DayOfWeek.class));
        assertThat(s.holidayAware()).isNotEqualTo(Boolean.TRUE);
    }

    @Test
    public void 手动改周几_节假日感知被清除且days不变() {
        RepeatChipLogic.State workday = RepeatChipLogic.apply(RepeatChipLogic.Quick.WORKDAY);
        RepeatChipLogic.State after = RepeatChipLogic.onManualDayToggle(workday);
        assertThat(after.holidayAware()).isNotEqualTo(Boolean.TRUE);
        assertThat(after.days()).isEqualTo(workday.days());
    }

    @Test
    public void 回填识别工作日() {
        RepeatChipLogic.State s = RepeatChipLogic.apply(RepeatChipLogic.Quick.WORKDAY);
        assertThat(RepeatChipLogic.detect(s)).contains(RepeatChipLogic.Quick.WORKDAY);
    }

    @Test
    public void 字面周一到周五不算工作日快捷() {
        RepeatChipLogic.State literal = new RepeatChipLogic.State(
                EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), false);
        assertThat(RepeatChipLogic.detect(literal)).isEmpty();
    }

    @Test
    public void 回填识别周末与每天() {
        assertThat(RepeatChipLogic.detect(new RepeatChipLogic.State(
                EnumSet.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), null)))
                .contains(RepeatChipLogic.Quick.WEEKEND);
        assertThat(RepeatChipLogic.detect(new RepeatChipLogic.State(
                EnumSet.allOf(DayOfWeek.class), false)))
                .contains(RepeatChipLogic.Quick.EVERYDAY);
    }

    @Test
    public void 自定义组合不识别为快捷() {
        assertThat(RepeatChipLogic.detect(new RepeatChipLogic.State(
                EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), false))).isEmpty();
    }

    @Test
    public void 覆盖提示_窗口内全覆盖不提示() {
        RepeatChipLogic.State s = RepeatChipLogic.apply(RepeatChipLogic.Quick.WORKDAY);
        assertThat(RepeatChipLogic.needsCoverageHint(s, LocalDate.of(2026, 12, 11),
                Set.of(2026, 2027))).isFalse();
    }

    @Test
    public void 覆盖提示_窗口进入未覆盖年份要提示() {
        RepeatChipLogic.State s = RepeatChipLogic.apply(RepeatChipLogic.Quick.WORKDAY);
        assertThat(RepeatChipLogic.needsCoverageHint(s, LocalDate.of(2027, 12, 15),
                Set.of(2026, 2027))).isTrue();
    }

    @Test
    public void 非节假日感知不需要覆盖提示() {
        RepeatChipLogic.State s = RepeatChipLogic.apply(RepeatChipLogic.Quick.WEEKEND);
        assertThat(RepeatChipLogic.needsCoverageHint(s, LocalDate.of(2035, 1, 1),
                Set.of(2026, 2027))).isFalse();
    }

    @Test
    public void 提示最大覆盖年取合并集合() {
        assertThat(RepeatChipLogic.maxCoveredYear(Set.of(2026, 2027, 2028))).isEqualTo(2028);
    }

    @Test
    public void 空集合回退内置覆盖年() {
        assertThat(RepeatChipLogic.maxCoveredYear(Set.of())).isEqualTo(2027);
    }

    // ------------------------------------------------ 缓存行 → 年份集合（Final review Important #1）

    @Test
    public void 缓存行转年份集合() {
        var rows = java.util.List.of(
                new com.wjh.wakewise.data.local.HolidayCacheEntity("2028-01-01", "HOLIDAY"),
                new com.wjh.wakewise.data.local.HolidayCacheEntity("2028-10-01", "HOLIDAY"),
                new com.wjh.wakewise.data.local.HolidayCacheEntity("2029-02-05", "SWAPPED_WORKDAY"));
        assertThat(RepeatChipLogic.yearsOf(rows)).containsExactlyInAnyOrder(2028, 2029);
    }

    @Test
    public void 缓存坏行跳过不炸() {
        var rows = java.util.List.of(
                new com.wjh.wakewise.data.local.HolidayCacheEntity("not-a-date", "HOLIDAY"),
                new com.wjh.wakewise.data.local.HolidayCacheEntity("2028-01-01", "HOLIDAY"));
        assertThat(RepeatChipLogic.yearsOf(rows)).containsExactly(2028);
        assertThat(RepeatChipLogic.yearsOf(null)).isEmpty();
    }
}
