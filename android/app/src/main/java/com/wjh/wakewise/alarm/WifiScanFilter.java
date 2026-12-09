package com.wjh.wakewise.alarm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 附近 WiFi 扫描结果的过滤与排序（纯函数，无 Android 依赖，可直测）。
 *
 * 规则：剥引号 → 剔除空串 / {@code <unknown ssid>} 占位 → 同名 SSID 只留信号最强的一条
 * → 按信号强度降序（同强度保持首次出现顺序，排序稳定）。
 */
public final class WifiScanFilter {

    /** 从 ScanResult 抽出的最小事实对（SSID + 信号 level），便于纯函数测试。 */
    public record Ap(String ssid, int level) {
    }

    private WifiScanFilter() {
    }

    public static List<String> filterAndSort(List<Ap> aps) {
        List<String> result = new ArrayList<>();
        if (aps == null || aps.isEmpty()) {
            return result;
        }
        // SSID → 最强 level；LinkedHashMap 保首次出现顺序，供同强度稳定排序
        Map<String, Integer> best = new LinkedHashMap<>();
        for (Ap ap : aps) {
            String ssid = normalize(ap.ssid());
            if (ssid == null) {
                continue;
            }
            Integer prev = best.get(ssid);
            if (prev == null || ap.level() > prev) {
                best.put(ssid, ap.level());
            }
        }
        // 稳定排序：List.sort 是稳定排序；同 level 时依赖 Map 的插入顺序
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(best.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        for (Map.Entry<String, Integer> e : entries) {
            result.add(e.getKey());
        }
        return result;
    }

    /** 剥成对引号后判空/占位；不可用返回 null。 */
    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        if (s.isEmpty() || s.equalsIgnoreCase("<unknown ssid>")) {
            return null;
        }
        return s;
    }
}
