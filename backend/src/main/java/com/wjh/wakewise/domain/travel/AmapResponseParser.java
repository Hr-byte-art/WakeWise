package com.wjh.wakewise.domain.travel;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Optional;

/**
 * 高德 Web 服务响应解析（纯函数、确定性）：只做形状提取与防御，不做任何业务判断。
 *
 * v3（geocode/walking/driving/transit）成功标志 status=="1"；
 * v4（bicycling）成功标志 errcode==0，路径在 data.paths 下。
 */
public final class AmapResponseParser {

    private AmapResponseParser() {
    }

    /** 地理编码：取首个 geocodes[].location（"lng,lat" 文本）。 */
    public static Optional<String> extractGeocode(JsonNode root) {
        if (root == null || !"1".equals(root.path("status").asText())) {
            return Optional.empty();
        }
        JsonNode location = root.path("geocodes").path(0).path("location");
        return location.isMissingNode() || location.asText().isBlank()
                ? Optional.empty() : Optional.of(location.asText());
    }

    /** 逆地理编码：取 regeocode.formatted_address（结构化地址文本）。 */
    public static Optional<String> extractRegeocode(JsonNode root) {
        if (root == null || !"1".equals(root.path("status").asText())) {
            return Optional.empty();
        }
        JsonNode address = root.path("regeocode").path("formatted_address");
        return address.isMissingNode() || address.asText().isBlank()
                ? Optional.empty() : Optional.of(address.asText());
    }

    /** v3 步行/驾车：route.paths[0].duration（秒）。 */
    public static Optional<Integer> extractPathsDuration(JsonNode root) {
        if (root == null || !"1".equals(root.path("status").asText())) {
            return Optional.empty();
        }
        return positiveInt(root.path("route").path("paths").path(0).path("duration"));
    }

    /** v3 公交：route.transits[0].duration（秒）。 */
    public static Optional<Integer> extractTransitDuration(JsonNode root) {
        if (root == null || !"1".equals(root.path("status").asText())) {
            return Optional.empty();
        }
        return positiveInt(root.path("route").path("transits").path(0).path("duration"));
    }

    /** v4 骑行：data.paths[0].duration（秒），errcode==0 为成功。 */
    public static Optional<Integer> extractBicyclingDuration(JsonNode root) {
        if (root == null || root.path("errcode").asInt(-1) != 0) {
            return Optional.empty();
        }
        return positiveInt(root.path("data").path("paths").path(0).path("duration"));
    }

    /** 地理编码：取首个 geocodes[].adcode（行政区划代码，天气接口按此查询）。 */
    public static Optional<String> extractAdcode(JsonNode root) {
        if (root == null || !"1".equals(root.path("status").asText())) {
            return Optional.empty();
        }
        JsonNode adcode = root.path("geocodes").path(0).path("adcode");
        return adcode.isMissingNode() || adcode.asText().isBlank()
                ? Optional.empty() : Optional.of(adcode.asText());
    }

    /**
     * v3 实况天气：lives[0] → LiveWeather。
     *
     * 五个核心字段（weather/temperature/humidity/winddirection/windpower）
     * 任一缺失或空白即视为无效响应返回 empty；reporttime 缺失容忍为 null。
     */
    public static Optional<LiveWeather> parseLiveWeather(JsonNode root) {
        if (root == null || !"1".equals(root.path("status").asText())) {
            return Optional.empty();
        }
        JsonNode live = root.path("lives").path(0);
        if (live.isMissingNode()) {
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
        return Optional.of(new LiveWeather(temperature.get(), weather.get(), humidity.get(),
                windDirection.get(), windPower.get(), reportTime));
    }

    /** 实况天气快照：高德原样字符串（展示层直接用，不做数值转换）。 */
    public record LiveWeather(String temperatureC, String weather, String humidity,
                              String windDirection, String windPower, String reportTime) {
    }

    private static Optional<String> textField(JsonNode parent, String name) {
        JsonNode node = parent.path(name);
        if (node.isMissingNode() || node.isNull()) {
            return Optional.empty();
        }
        // 高德真实响应里 temperature/humidity 等是字符串（"5"），但也兼容数字型 fixture
        String value = node.asText();
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
    }

    private static Optional<Integer> positiveInt(JsonNode node) {
        if (node.isMissingNode()) {
            return Optional.empty();
        }
        // 高德真实响应里 duration 等字段是字符串数字（"1343"），测试 fixture 是数字——两种都要接
        int value;
        if (node.isTextual()) {
            try {
                value = Integer.parseInt(node.asText().trim());
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        } else if (node.canConvertToInt()) {
            value = node.asInt();
        } else {
            return Optional.empty();
        }
        return value > 0 ? Optional.of(value) : Optional.empty();
    }
}
