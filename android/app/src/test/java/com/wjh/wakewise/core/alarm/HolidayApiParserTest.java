package com.wjh.wakewise.core.alarm;

import org.junit.Test;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** 节假日 API 解析纯函数测试（口径：NateScarlet/holiday-cn，isOffDay=false 即调休补班）。 */
public class HolidayApiParserTest {

    private static String body(String... dayEntries) {
        return "{\"year\":2026,\"days\":[" + String.join(",", dayEntries) + "]}";
    }

    private static String day(String name, String date, boolean off) {
        return "{\"name\":\"" + name + "\",\"date\":\"" + date + "\",\"isOffDay\":" + off + "}";
    }

    @Test
    public void 正常数据解析出放假与补班两类() {
        String json = body(
                day("春节", "2026-02-14", false),
                day("春节", "2026-02-17", true),
                day("国庆", "2026-10-10", false));
        Optional<HolidayApiParser.YearData> result = HolidayApiParser.parse(json, 2026);
        assertThat(result).isPresent();
        var days = result.get().days();
        assertThat(days.get(LocalDate.of(2026, 2, 14)))
                .isEqualTo(ChinaHolidayCalendar.DayType.SWAPPED_WORKDAY);
        assertThat(days.get(LocalDate.of(2026, 2, 17)))
                .isEqualTo(ChinaHolidayCalendar.DayType.HOLIDAY);
        assertThat(days.get(LocalDate.of(2026, 10, 10)))
                .isEqualTo(ChinaHolidayCalendar.DayType.SWAPPED_WORKDAY);
    }

    @Test
    public void days字段缺失整年拒绝() {
        assertThat(HolidayApiParser.parse("{\"year\":2026}", 2026)).isEmpty();
        assertThat(HolidayApiParser.parse("{\"year\":2026,\"days\":null}", 2026)).isEmpty();
        assertThat(HolidayApiParser.parse("{\"year\":2026,\"days\":{}}", 2026)).isEmpty();
    }

    @Test
    public void days空数组整年拒绝() {
        assertThat(HolidayApiParser.parse("{\"year\":2026,\"days\":[]}", 2026)).isEmpty();
    }

    @Test
    public void 缺isOffDay整年拒绝_半张表不接收() {
        String json = body(
                day("春节", "2026-02-17", true),
                "{\"name\":\"春节\",\"date\":\"2026-02-14\"}");
        assertThat(HolidayApiParser.parse(json, 2026)).isEmpty();
    }

    @Test
    public void 非法日期整年拒绝() {
        assertThat(HolidayApiParser.parse(body(day("春节", "2026-13-45", true)), 2026)).isEmpty();
    }

    @Test
    public void 同日重复矛盾整年拒绝() {
        String json = body(
                day("春节", "2026-02-14", true),
                day("春节", "2026-02-14", false));
        assertThat(HolidayApiParser.parse(json, 2026)).isEmpty();
    }

    @Test
    public void 坏JSON不抛返回空() {
        assertThat(HolidayApiParser.parse("not json", 2026)).isEmpty();
        assertThat(HolidayApiParser.parse("", 2026)).isEmpty();
        assertThat(HolidayApiParser.parse(null, 2026)).isEmpty();
        assertThat(HolidayApiParser.parse("[1,2,3]", 2026)).isEmpty();
    }

    @Test
    public void 其它年份行被跳过不污染本年() {
        String json = body(
                day("春节", "2026-02-17", true),
                day("春节", "2026-02-14", false),
                day("春节", "2027-02-05", true));
        var result = HolidayApiParser.parse(json, 2026);
        assertThat(result).isPresent();
        assertThat(result.get().days()).containsKey(LocalDate.of(2026, 2, 17));
        assertThat(result.get().days()).doesNotContainKey(LocalDate.of(2027, 2, 5));
    }

    @Test
    public void 多余未知字段被忽略() {
        String json = "{\"year\":2026,\"$schema\":\"x\",\"days\":["
                + "{\"name\":\"春节\",\"date\":\"2026-02-17\",\"isOffDay\":true,\"extra\":123},"
                + "{\"name\":\"春节\",\"date\":\"2026-02-14\",\"isOffDay\":false}]}";
        assertThat(HolidayApiParser.parse(json, 2026)).isPresent();
    }

    // ------------------------------------------------ 整年完整性（Final review Important #2）

    @Test
    public void 全年只有放假日无补班日_整年拒绝() {
        // 截断/半张表口径：官方每一年都有调休补班日；全 true 的数据说明缺补班字段，
        // 落缓存会让 2028+ 的补班周六漏响——宁可拒绝回落内置表
        String json = body(
                day("春节", "2028-02-01", true),
                day("春节", "2028-02-02", true),
                day("国庆", "2028-10-01", true));
        assertThat(HolidayApiParser.parse(json, 2028)).isEmpty();
    }

    @Test
    public void 全年只有补班日无放假日_整年拒绝() {
        String json = body(
                day("春节", "2028-01-29", false),
                day("国庆", "2028-09-30", false));
        assertThat(HolidayApiParser.parse(json, 2028)).isEmpty();
    }
}
