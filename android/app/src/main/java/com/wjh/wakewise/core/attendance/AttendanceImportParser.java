package com.wjh.wakewise.core.attendance;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 考勤打卡导入解析（纯函数，无 Android 依赖）：
 * 输入是用户导出的打卡表/文本（每人一行"打卡时间"列，含年月日时分秒），
 * 容错：带表头、CSV 逗号/引号/引号内换行以外的杂列、Tab 分隔、BOM、
 * 多种日期时间写法（2026-12-31 08:41[:30]、2026/12/31 08:41、2026年12月31日 08:41）。
 * 同一天多次打卡取最早一条（= 到达时间）。
 */
public final class AttendanceImportParser {

    private AttendanceImportParser() {
    }

    /** 一天的最早打卡时间。 */
    public record DayCheckin(LocalDate date, LocalDateTime earliestTime) {
    }

    /** 正则：年[-/./年]月[-/./月]日 时[:时]分(:分秒)?，分隔符宽容（空格/T/全角冒号）。 */
    private static final Pattern DATETIME = Pattern.compile(
            "(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?"
                    + "\\s*[T\\s]+\\s*(\\d{1,2})\\s*[:：时]\\s*(\\d{2})"
                    + "(?:\\s*[:：分]\\s*(\\d{2}))?");

    /**
     * 解析文本为「每天最早打卡时间」列表（按日期升序）。无法识别的行静默跳过（表头等）。
     */
    public static List<DayCheckin> parse(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        Map<LocalDate, LocalDateTime> earliest = new TreeMap<>();
        for (String rawLine : text.split("\\R")) {
            String line = rawLine.replace("\uFEFF", "");
            if (line.isBlank()) {
                continue;
            }
            Matcher m = DATETIME.matcher(line);
            if (!m.find()) {
                continue; // 表头/空行/无关列
            }
            try {
                LocalDate date = LocalDate.of(
                        Integer.parseInt(m.group(1)),
                        Integer.parseInt(m.group(2)),
                        Integer.parseInt(m.group(3)));
                int hour = Integer.parseInt(m.group(4));
                int minute = Integer.parseInt(m.group(5));
                int second = m.group(6) == null ? 0 : Integer.parseInt(m.group(6));
                LocalDateTime time = LocalDateTime.of(date, LocalTime.of(hour, minute, second));
                LocalDateTime prev = earliest.get(date);
                if (prev == null || time.isBefore(prev)) {
                    earliest.put(date, time);
                }
            } catch (Exception ignored) {
                // 非法日期/时刻（如 2026-13-40）：跳过该行
            }
        }
        List<DayCheckin> result = new ArrayList<>(earliest.size());
        for (Map.Entry<LocalDate, LocalDateTime> e : earliest.entrySet()) {
            result.add(new DayCheckin(e.getKey(), e.getValue()));
        }
        return result;
    }

    /**
     * 字节流解码：优先严格 UTF-8；失败回落 GBK（Windows Excel 导出的中文 CSV 常见）。
     */
    public static String decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            try {
                return new String(bytes, Charset.forName("GBK"));
            } catch (Exception ignored) {
                return new String(bytes, StandardCharsets.UTF_8);
            }
        }
    }
}
