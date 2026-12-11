package com.wjh.wakewise.core.alarm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 节假日在线数据解析（纯函数、确定性）。
 *
 * 数据源口径：NateScarlet/holiday-cn（每日自动抓取国务院公告生成 JSON），
 * 形状 { "year": 2026, "days": [ { "name": "春节", "date": "2026-02-14", "isOffDay": false } ] }
 * —— isOffDay=true → 放假（HOLIDAY），false → 调休补班（SWAPPED_WORKDAY）。
 * 该源已与官方通知逐日核对零差异（2026 国办发明电〔2025〕7号、2027〔2026〕10号）。
 *
 * 口径校验（按 spec 纪律：宁可不写缓存也不录错数据）：
 * - days 缺失/空/非数组 → 整年拒绝（Optional.empty，不抛）
 * - 任何一条 date 非法或缺 isOffDay → 整年拒绝
 * - 解析异常 → Optional.empty（不抛）
 */
public final class HolidayApiParser {

    private HolidayApiParser() {
    }

    /** 解析结果：一年的日期 → 类型映射。 */
    public record YearData(int year, Map<LocalDate, ChinaHolidayCalendar.DayType> days) {
    }

    public static Optional<YearData> parse(String json, int year) {
        try {
            if (json == null || json.isBlank()) {
                return Optional.empty();
            }
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (root == null) {
                return Optional.empty();
            }
            JsonElement daysEl = root.get("days");
            if (daysEl == null || !daysEl.isJsonArray()) {
                return Optional.empty();
            }
            JsonArray days = daysEl.getAsJsonArray();
            if (days.isEmpty()) {
                return Optional.empty();
            }
            Map<LocalDate, ChinaHolidayCalendar.DayType> map = new HashMap<>();
            Set<LocalDate> seen = new HashSet<>();
            for (JsonElement el : days) {
                if (el == null || !el.isJsonObject()) {
                    return Optional.empty();
                }
                JsonObject day = el.getAsJsonObject();
                JsonElement dateEl = day.get("date");
                JsonElement offEl = day.get("isOffDay");
                if (dateEl == null || dateEl.isJsonNull() || offEl == null || offEl.isJsonNull()) {
                    return Optional.empty();
                }
                LocalDate date;
                try {
                    date = LocalDate.parse(dateEl.getAsString());
                } catch (Exception e) {
                    return Optional.empty();
                }
                if (date.getYear() != year) {
                    continue; // 混入其它年份的行：跳过不污染本年
                }
                if (!seen.add(date)) {
                    return Optional.empty(); // 同一天两条互相矛盾的数据：整年拒绝
                }
                var type = offEl.getAsBoolean()
                        ? ChinaHolidayCalendar.DayType.HOLIDAY
                        : ChinaHolidayCalendar.DayType.SWAPPED_WORKDAY;
                map.put(date, type);
            }
            if (map.isEmpty()) {
                return Optional.empty();
            }
            // 整年完整性：官方每一年都同时有放假日与调休补班日。
            // 只出现一类说明数据被截断/口径错位——落缓存会让该年成为唯一来源后
            // 漏响补班周六或假期误响，宁可整年拒绝、回落内置表（Final review Important #2）。
            boolean hasHoliday = false;
            boolean hasSwapped = false;
            for (ChinaHolidayCalendar.DayType t : map.values()) {
                hasHoliday |= t == ChinaHolidayCalendar.DayType.HOLIDAY;
                hasSwapped |= t == ChinaHolidayCalendar.DayType.SWAPPED_WORKDAY;
            }
            if (!hasHoliday || !hasSwapped) {
                return Optional.empty();
            }
            return Optional.of(new YearData(year, Map.copyOf(map)));
        } catch (Exception e) {
            // 增强链路：任何异常都视为源不可用，不抛
            return Optional.empty();
        }
    }
}
