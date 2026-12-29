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

    /**
     * 逆地理编码 → 城市名（regeocode.addressComponent：city 为空时回落 province，
     * 如直辖市 / 省直辖县级市；空串也视为缺失）。失败或空返回 empty。
     */
    public static Optional<String> extractRegeocodeCity(JsonObject root) {
        if (root == null || !"1".equals(text(root, "status"))) {
            return Optional.empty();
        }
        JsonObject regeocode = optObject(root, "regeocode");
        JsonObject component = optObject(regeocode, "addressComponent");
        if (component == null) {
            return Optional.empty();
        }
        // 高德在直辖市/省直辖县的 city 字段返回空数组 []（不是空串），
        // 不能直接 getAsString（Gson 会抛 IllegalStateException）
        String city = scalarText(component, "city").trim();
        if (city.isEmpty()) {
            city = scalarText(component, "province").trim();
        }
        return city.isEmpty() ? Optional.empty() : Optional.of(city);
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

    /** 地理编码：取首个 geocodes[].adcode（行政区划代码，天气接口按此查询）。 */
    public static Optional<String> extractAdcode(JsonObject root) {
        if (root == null || !"1".equals(text(root, "status"))) {
            return Optional.empty();
        }
        String adcode = textAt(root, "geocodes", 0, "adcode");
        return adcode.isBlank() ? Optional.empty() : Optional.of(adcode);
    }

    /**
     * v3 实况天气：lives[0] → LiveWeather。
     *
     * 五个核心字段（weather/temperature/humidity/winddirection/windpower）
     * 任一缺失或空白即视为无效响应返回 empty；reporttime 缺失容忍为 null。
     */
    public static Optional<LiveWeather> parseLiveWeather(JsonObject root) {
        if (root == null || !"1".equals(text(root, "status"))) {
            return Optional.empty();
        }
        JsonObject live = arrayElement(root, "lives", 0);
        if (live == null) {
            return Optional.empty();
        }
        Optional<String> weather = textField(live, "weather");
        Optional<String> temperature = textField(live, "temperature");
        Optional<String> humidity = textField(live, "humidity");
        Optional<String> windDirection = textField(live, "winddirection");
        Optional<String> windPower = textField(live, "windpower");
        if (weather.isEmpty() || temperature.isEmpty() || humidity.isEmpty()
                || windDirection.isEmpty() || windPower.isEmpty()) {
            return Optional.empty();
        }
        String reportTime = textField(live, "reporttime").orElse(null);
        LiveWeather snapshot = new LiveWeather();
        snapshot.temperatureC = temperature.get();
        snapshot.weather = weather.get();
        snapshot.humidity = humidity.get();
        snapshot.windDirection = windDirection.get();
        snapshot.windPower = windPower.get();
        snapshot.reportTime = reportTime;
        return Optional.of(snapshot);
    }

    /** 实况天气快照：高德原样字符串（展示层直接用，不做数值转换）。 */
    public static final class LiveWeather {
        public String temperatureC;
        public String weather;
        public String humidity;
        public String windDirection;
        public String windPower;
        /** 缓存命中路径无原值，容忍为 null。 */
        public String reportTime;
    }

    // ------------------------------------------------------------------ Gson 防御取值

    /** 文本字段：缺失/JSON null/空白 → empty；getAsString 天然兼容字符串与数字节点。 */
    private static Optional<String> textField(JsonObject parent, String name) {
        if (parent == null) {
            return Optional.empty();
        }
        JsonElement node = parent.get(name);
        if (node == null || node.isJsonNull()) {
            return Optional.empty();
        }
        // 高德真实响应里 temperature/humidity 等是字符串（"5"），但也兼容数字型 fixture
        String value = node.getAsString();
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
    }

    /** 只接受标量节点（字符串/数字）；数组（如高德 city: []）与对象视为缺失。 */
    private static String scalarText(JsonObject obj, String member) {
        if (obj == null) {
            return "";
        }
        JsonElement node = obj.get(member);
        if (node == null || node.isJsonNull() || !node.isJsonPrimitive()) {
            return "";
        }
        return node.getAsString();
    }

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
