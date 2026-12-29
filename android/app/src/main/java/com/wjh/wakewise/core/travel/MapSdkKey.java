package com.wjh.wakewise.core.travel;

/**
 * 高德 Android 地图 SDK key 的纯判断（不依赖 Android，便于单测）：
 * 空白视为未配置——调用方回落文字搜索，绝不让选点功能不可用。
 */
public final class MapSdkKey {

    private MapSdkKey() {
    }

    public static boolean isUsable(String key) {
        return key != null && !key.trim().isEmpty();
    }
}
