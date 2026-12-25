package com.wjh.wakewise.alarm;

/**
 * 到达判定（SSID 探针比对，纯函数，可测）。
 *
 * <p>背景（2026-12-25 真机实证）：到达侧原用 {@code WifiNetworkSpecifier} 按
 * SSID 请求网络，但对"启动时已连目标网"的设备不补发 {@code onAvailable}
 * （specifier 语义是请求新网络，不是监听存量网络），且注册链路长、OEM 行为
 * 不可测——真实上班晨 {@code USER_ARRIVED} 未触发。改为与出门侧同一模式：
 * 泛 WiFi 回调触发时探当前 SSID 比对目的地，匹配即到达。</p>
 *
 * <p>护栏：目的地与家 SSID 相同（居家办公）不判到达——人在家连"公司网"
 * 会误报到达，样本失真；宁可超时收摊不产生脏样本。</p>
 */
public final class ArrivalSsidPolicy {

    /** 探针读不到 SSID 时系统返回的占位串（CurrentSsidProbe 同款口径）。 */
    private static final String UNKNOWN_SSID = "<unknown ssid>";

    private ArrivalSsidPolicy() {
        // 纯静态工具类，不实例化
    }

    /**
     * 当前连接是否为目的地（公司）网络。
     *
     * @param currentSsid 探针读到的当前 SSID（null/空/占位串均视为探不到）
     * @param destSsid    闹钟配置的目的地 SSID（null/空白视为未配置）
     * @param homeSsid    家 SSID（与目的地相同即禁用到达判定）
     */
    public static boolean isArrived(String currentSsid, String destSsid, String homeSsid) {
        String current = normalize(currentSsid);
        String dest = normalize(destSsid);
        if (current == null || dest == null) {
            return false;
        }
        String home = normalize(homeSsid);
        if (dest.equals(home)) {
            // 家=公司同一 WiFi：判到达会把"人在家"记成到达，直接禁用
            return false;
        }
        return current.equals(dest);
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || UNKNOWN_SSID.equalsIgnoreCase(trimmed)) {
            return null;
        }
        return trimmed;
    }
}
