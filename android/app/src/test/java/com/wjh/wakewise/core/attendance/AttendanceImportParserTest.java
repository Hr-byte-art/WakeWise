package com.wjh.wakewise.core.attendance;

import org.junit.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 考勤打卡导入解析测试：一列「打卡时间」（含年月日时分）→ 每天最早一条；
 * 表头/空行/杂列/多种日期写法容错；GBK 编码回落。
 */
public class AttendanceImportParserTest {

    @Test
    public void parsesSingleColumnWithHeaderAndPicksEarliestPerDay() {
        String csv = "\uFEFF打卡时间\n"
                + "2026-12-30 09:12:40\n"
                + "2026-12-31 08:41:30\n"
                + "2026-12-31 08:39:05\n"
                + "2026-12-31 18:30:00\n";
        List<AttendanceImportParser.DayCheckin> days = AttendanceImportParser.parse(csv);
        assertThat(days).hasSize(2);
        assertThat(days.get(0))
                .isEqualTo(new AttendanceImportParser.DayCheckin(
                        LocalDate.of(2026, 12, 30), LocalDateTime.of(2026, 12, 30, 9, 12, 40)));
        assertThat(days.get(1))
                .isEqualTo(new AttendanceImportParser.DayCheckin(
                        LocalDate.of(2026, 12, 31), LocalDateTime.of(2026, 12, 31, 8, 39, 5)));
    }

    @Test
    public void toleratesDifferentDateFormatStylesAndExtraColumns() {
        String text = "日期,姓名,打卡时间,结果\n"
                + "\"2026/1/5\",\"张三\",\"2026/1/5 8:05\",正常\n"
                + "2026年12月1日 08:03\n"
                + "2026-12-02 08:04:59\n"
                + "2026-12-02\n"; // 无时刻：跳过
        List<AttendanceImportParser.DayCheckin> days = AttendanceImportParser.parse(text);
        assertThat(days).extracting(AttendanceImportParser.DayCheckin::date)
                .containsExactly(LocalDate.of(2026, 1, 5), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2));
        assertThat(days.get(0).earliestTime()).isEqualTo(LocalDateTime.of(2026, 1, 5, 8, 5, 0));
        assertThat(days.get(1).earliestTime()).isEqualTo(LocalDateTime.of(2026, 12, 1, 8, 3, 0));
        assertThat(days.get(2).earliestTime()).isEqualTo(LocalDateTime.of(2026, 12, 2, 8, 4, 59));
    }

    @Test
    public void invalidDatesAreSkipped() {
        String text = "2026-13-40 08:00\n2026-02-30 08:00\n2026-12-03 25:00\n2026-12-03 08:00\n";
        List<AttendanceImportParser.DayCheckin> days = AttendanceImportParser.parse(text);
        assertThat(days).hasSize(1);
        assertThat(days.get(0).earliestTime()).isEqualTo(LocalDateTime.of(2026, 12, 3, 8, 0, 0));
    }

    @Test
    public void emptyOrNullInputReturnsEmpty() {
        assertThat(AttendanceImportParser.parse(null)).isEmpty();
        assertThat(AttendanceImportParser.parse("  \n\n")).isEmpty();
        assertThat(AttendanceImportParser.parse("姓名 部门\n张三 研发")).isEmpty();
    }

    @Test
    public void decodeHandlesUtf8AndGbk() {
        String sample = "打卡时间\n2026-12-31 08:41:30\n";
        assertThat(AttendanceImportParser.decode(sample.getBytes(StandardCharsets.UTF_8)))
                .contains("打卡时间").contains("2026-12-31 08:41:30");
        byte[] gbk = sample.getBytes(Charset.forName("GBK"));
        assertThat(AttendanceImportParser.decode(gbk))
                .contains("打卡时间").contains("2026-12-31 08:41:30");
    }
}
