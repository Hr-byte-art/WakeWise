package com.wjh.wakewise.core.travel;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wjh.wakewise.core.model.Alarm.TravelMode;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 高德 Web 服务客户端（自 backend/domain/travel 移植，地理编码 + 路径规划 + 实况天气），
 * 镜像 OpenMeteoClient：紧超时、全异常 Optional.empty() 降级。key 按调用传入
 * （用户级 BYOK，存本地 Keystore）；key 空白表示凭据未启用，直接返回 empty，
 * 估算链路回落用户手填通勤分钟。
 *
 * 方式映射：WALK→v3 walking；DRIVE→v3 driving；BIKE→v4 bicycling；
 * TRANSIT/MIXED→v3 transit/integrated（MIXED 取公交复合方案，保守）；NONE 不查询。
 *
 * 单机版差异：RestClient → OkHttp、Jackson → Gson；同步调用须在工作线程执行。
 */
public class AmapClient {

    static final String DEFAULT_GEOCODE_URL = "https://restapi.amap.com/v3/geocode/geo";
    static final String DEFAULT_REGEOCODE_URL = "https://restapi.amap.com/v3/geocode/regeo";
    static final String DEFAULT_DIRECTION_V3_URL = "https://restapi.amap.com/v3/direction/";
    static final String DEFAULT_BICYCLING_V4_URL = "https://restapi.amap.com/v4/direction/bicycling";
    static final String DEFAULT_WEATHER_INFO_URL = "https://restapi.amap.com/v3/weather/weatherInfo";

    private final String geocodeUrl;
    private final String reGeocodeUrl;
    private final String directionV3Url;
    private final String bicyclingV4Url;
    private final String weatherInfoUrl;
    private final OkHttpClient httpClient;

    public AmapClient() {
        this(DEFAULT_GEOCODE_URL, DEFAULT_REGEOCODE_URL,
                DEFAULT_DIRECTION_V3_URL, DEFAULT_BICYCLING_V4_URL, DEFAULT_WEATHER_INFO_URL,
                new OkHttpClient.Builder()
                        .connectTimeout(3, TimeUnit.SECONDS)
                        .readTimeout(5, TimeUnit.SECONDS)
                        .build());
    }

    /** 测试注入用：MockWebServer 地址替换默认端点。 */
    AmapClient(String geocodeUrl, String reGeocodeUrl, String directionV3Url, String bicyclingV4Url,
               String weatherInfoUrl, OkHttpClient httpClient) {
        this.geocodeUrl = geocodeUrl;
        this.reGeocodeUrl = reGeocodeUrl;
        this.directionV3Url = directionV3Url;
        this.bicyclingV4Url = bicyclingV4Url;
        this.weatherInfoUrl = weatherInfoUrl;
        this.httpClient = httpClient;
    }

    /** 地址文本 → "lng,lat"（首个结果）；key 空白（凭据未启用）或地址无效返回 empty。 */
    public Optional<String> geocode(String address, String key) {
        if (key == null || key.isBlank() || address == null || address.isBlank()) {
            return Optional.empty();
        }
        try {
            HttpUrl url = HttpUrl.parse(geocodeUrl).newBuilder()
                    .addQueryParameter("key", key)
                    .addQueryParameter("address", address.trim())
                    .build();
            JsonElement geoRoot = execute(url);
            return AmapResponseParser.extractGeocode(geoRoot == null ? null : geoRoot.getAsJsonObject());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** "lng,lat" → 结构化地址文本（逆地理编码）；key 空白（凭据未启用）或失败返回 empty。 */
    public Optional<String> reGeocode(String lngLat, String key) {
        if (key == null || key.isBlank() || lngLat == null || lngLat.isBlank()) {
            return Optional.empty();
        }
        try {
            HttpUrl url = HttpUrl.parse(reGeocodeUrl).newBuilder()
                    .addQueryParameter("key", key)
                    .addQueryParameter("location", lngLat.trim())
                    .build();
            JsonElement reGeoRoot = execute(url);
            return AmapResponseParser.extractRegeocode(reGeoRoot == null ? null : reGeoRoot.getAsJsonObject());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** "lng,lat" → 城市名（逆地理 addressComponent.city，空时回落 province）；失败返回 empty。 */
    public Optional<String> reGeocodeCity(String lngLat, String key) {
        if (key == null || key.isBlank() || lngLat == null || lngLat.isBlank()) {
            return Optional.empty();
        }
        try {
            HttpUrl url = HttpUrl.parse(reGeocodeUrl).newBuilder()
                    .addQueryParameter("key", key)
                    .addQueryParameter("location", lngLat.trim())
                    .build();
            JsonElement reGeoRoot = execute(url);
            return AmapResponseParser.extractRegeocodeCity(
                    reGeoRoot == null ? null : reGeoRoot.getAsJsonObject());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** 地址文本 → 行政区划代码 adcode（实况天气按此查询）；key 空白（凭据未启用）或失败返回 empty。 */
    public Optional<String> adcode(String address, String key) {
        if (key == null || key.isBlank() || address == null || address.isBlank()) {
            return Optional.empty();
        }
        try {
            HttpUrl url = HttpUrl.parse(geocodeUrl).newBuilder()
                    .addQueryParameter("key", key)
                    .addQueryParameter("address", address.trim())
                    .build();
            JsonElement geoRoot = execute(url);
            return AmapResponseParser.extractAdcode(geoRoot == null ? null : geoRoot.getAsJsonObject());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** adcode → 实况天气（extensions=base，lives[0]）；key 空白（凭据未启用）或失败返回 empty。 */
    public Optional<AmapResponseParser.LiveWeather> liveWeather(String adcode, String key) {
        if (key == null || key.isBlank() || adcode == null || adcode.isBlank()) {
            return Optional.empty();
        }
        try {
            HttpUrl url = HttpUrl.parse(weatherInfoUrl).newBuilder()
                    .addQueryParameter("key", key)
                    .addQueryParameter("city", adcode.trim())
                    .addQueryParameter("extensions", "base")
                    .build();
            JsonElement weatherRoot = execute(url);
            return AmapResponseParser.parseLiveWeather(
                    weatherRoot == null ? null : weatherRoot.getAsJsonObject());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** 起终点（"lng,lat"）按方式的路径耗时（秒）；key 空白（凭据未启用）返回 empty。 */
    public Optional<Integer> routeDurationSeconds(String origin, String destination,
                                                  TravelMode mode, String city, String key) {
        if (key == null || key.isBlank() || origin == null || destination == null || mode == null) {
            return Optional.empty();
        }
        try {
            JsonObject root = switch (mode) {
                case WALK -> getJson(directionV3Url + "walking", origin, destination, null, key);
                case DRIVE -> getJson(directionV3Url + "driving", origin, destination, null, key);
                case TRANSIT, MIXED -> getJson(directionV3Url + "transit/integrated",
                        origin, destination, city, key);
                case BIKE -> getBicyclingJson(origin, destination, key);
                case NONE -> null;
            };
            if (root == null) {
                return Optional.empty();
            }
            return switch (mode) {
                case WALK, DRIVE -> AmapResponseParser.extractPathsDuration(root);
                case TRANSIT, MIXED -> AmapResponseParser.extractTransitDuration(root);
                case BIKE -> AmapResponseParser.extractBicyclingDuration(root);
                case NONE -> Optional.empty();
            };
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** "lng,lat" → [lng, lat]；格式非法返回 null。 */
    public static BigDecimal[] parseLocation(String lngLat) {
        if (lngLat == null) {
            return null;
        }
        String[] parts = lngLat.split(",");
        if (parts.length != 2) {
            return null;
        }
        try {
            return new BigDecimal[]{new BigDecimal(parts[0].trim()), new BigDecimal(parts[1].trim())};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private JsonObject getJson(String url, String origin, String destination, String city, String key)
            throws IOException {
        HttpUrl.Builder builder = HttpUrl.parse(url).newBuilder()
                .addQueryParameter("key", key)
                .addQueryParameter("origin", origin)
                .addQueryParameter("destination", destination);
        if (city != null && !city.isBlank()) {
            builder.addQueryParameter("city", city.trim());
        }
        JsonElement root = execute(builder.build());
        return root == null ? null : root.getAsJsonObject();
    }

    private JsonObject getBicyclingJson(String origin, String destination, String key) throws IOException {
        HttpUrl url = HttpUrl.parse(bicyclingV4Url).newBuilder()
                .addQueryParameter("key", key)
                .addQueryParameter("origin", origin)
                .addQueryParameter("destination", destination)
                .build();
        JsonElement root = execute(url);
        return root == null ? null : root.getAsJsonObject();
    }

    private JsonElement execute(HttpUrl url) throws IOException {
        Request request = new Request.Builder().url(url).get().build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                return null;
            }
            try (ResponseBody body = response.body()) {
                if (body == null) {
                    return null;
                }
                return JsonParser.parseString(body.string());
            }
        }
    }
}
