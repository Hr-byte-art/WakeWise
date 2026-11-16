package com.wjh.wakewise.core.travel;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Optional;

/**
 * 高德 Web 服务响应解析（自 backend/domain/travel 移植，纯函数、确定性）：
 * 只做形状提取与防御，不做任何业务判断。
 *
 * v3（geocode/walking/driving/transit）成功标志 status=="1"；
 * v4（bicycling）成功标志 errcode==0，路径在 data.paths 下。
 */
public final class AmapResponseParser {

    private AmapResponseParser() {
    }

    /** 地理编码：取首个 geocodes[].location（"lng,lat" 文本）。 */
    public static Optional<String> extractGeocode(JsonObject root) {
        if (root == null || !"1".equals(text(root, "status"))) {
            return Optional.empty();
        }
        String location = textAt(root, "geocodes", 0, "location");
        return location.isBlank() ? Optional.empty() : Optional.of(location);
    }

    /** 逆地理编码：取 regeocode.formatted_address（结构化地址文本）。 */
    public static Optional<String> extractRegeocode(JsonObject root) {
        if (root == null || !"1".equals(text(root, "status"))) {
            return Optional.empty();
        }
        JsonObject regeocode = optObject(root, "regeocode");
        String address = regeocode == null ? "" : text(regeocode, "formatted_address");
        return address.isBlank() ? Optional.empty() : Optional.of(address);
    }

    /** v3 步行/驾车：route.paths[0].duration（秒）。 */
    public static Optional<Integer> extractPathsDuration(JsonObject root) {
        if (root == null || !"1".equals(text(root, "status"))) {
            return Optional.empty();
        }
        JsonObject route = optObject(root, "route");
        return positiveInt(arrayElement(route, "paths", 0) == null
                ? null : text(arrayElement(route, "paths", 0), "duration"));
    }

    /** v3 公交：route.transits[0].duration（秒）。 */
    public static Optional<Integer> extractTransitDuration(JsonObject root) {
        if (root == null || !"1".equals(text(root, "status"))) {
            return Optional.empty();
        }
        JsonObject route = optObject(root, "route");
        return positiveInt(arrayElement(route, "transits", 0) == null
                ? null : text(arrayElement(route, "transits", 0), "duration"));
    }

    /** v4 骑行：data.paths[0].duration（秒），errcode==0 为成功。 */
    public static Optional<Integer> extractBicyclingDuration(JsonObject root) {
        if (root == null || !root.has("errcode") || intOf(root.get("errcode"), -1) != 0) {
            return Optional.empty();
        }
        JsonObject data = optObject(root, "data");
        return positiveInt(arrayElement(data, "paths", 0) == null
                ? null : text(arrayElement(data, "paths", 0), "duration"));
    }

    // ------------------------------------------------------------------ Gson 防御取值

    private static String text(JsonObject obj, String member) {
        if (obj == null) {
            return "";
        }
        JsonElement node = obj.get(member);
        return node == null || node.isJsonNull() ? "" : node.getAsString();
    }

    private static JsonObject optObject(JsonObject obj, String member) {
        JsonElement node = obj == null ? null : obj.get(member);
        return node != null && node.isJsonObject() ? node.getAsJsonObject() : null;
    }

    private static JsonObject arrayElement(JsonObject obj, String member, int index) {
        if (obj == null) {
            return null;
        }
        JsonElement array = obj.get(member);
        if (array == null || !array.isJsonArray() || array.getAsJsonArray().size() <= index) {
            return null;
        }
        JsonElement element = array.getAsJsonArray().get(index);
        return element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    private static String textAt(JsonObject obj, String arrayMember, int index, String member) {
        JsonObject element = arrayElement(obj, arrayMember, index);
        return element == null ? "" : text(element, member);
    }

    private static int intOf(JsonElement node, int defaultValue) {
        try {
            return node.getAsInt();
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private static Optional<Integer> positiveInt(String durationText) {
        if (durationText == null || durationText.isBlank()) {
            return Optional.empty();
        }
        // 高德真实响应里 duration 等字段是字符串数字（"1343"），Gson getAsString
        // 对数字节点同样返回其文本形式——两种形状天然都接（后端曾因只认数值节点翻过车）
        try {
            int value = Integer.parseInt(durationText.trim());
            return value > 0 ? Optional.of(value) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
