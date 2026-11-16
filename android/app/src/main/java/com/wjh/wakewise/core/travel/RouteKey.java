package com.wjh.wakewise.core.travel;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 路径缓存键（自 backend TravelEtaService 抽出的纯函数）：
 * "o&lt;lng,lat 4dp&gt;|d&lt;...&gt;|MODE"，恒 ≤ 64 字符（Room 列宽同限）。
 */
public final class RouteKey {

    private RouteKey() {
    }

    public static String of(String origin, String destination, String mode) {
        return "o" + compact(origin) + "|d" + compact(destination) + "|m" + mode;
    }

    private static String compact(String lngLat) {
        String[] parts = lngLat.split(",");
        if (parts.length != 2) {
            return lngLat;
        }
        return new BigDecimal(parts[0].trim()).setScale(4, RoundingMode.HALF_UP) + ","
                + new BigDecimal(parts[1].trim()).setScale(4, RoundingMode.HALF_UP);
    }
}
