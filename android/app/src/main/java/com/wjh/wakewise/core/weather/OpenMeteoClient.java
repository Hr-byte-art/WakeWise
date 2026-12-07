package com.wjh.wakewise.core.weather;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Open-Meteo 免费天气与地理编码客户端（自 backend/domain/weather 移植，无需 API Key）。
 * 所有失败返回 Optional.empty()，由上层降级——"AI 可以失败，闹钟不能"。
 *
 * 单机版差异：RestClient → OkHttp、Jackson → Gson；core 层不记日志
 * （保持零 Android 依赖），失败静默降级，调用方需要留痕时自行记录。
 * 同步调用，须在工作线程（WorkManager/executor）执行，不可上主线程。
 */
public class OpenMeteoClient {

    static final String DEFAULT_GEOCODE_URL = "https://geocoding-api.open-meteo.com/v1/search";
    static final String DEFAULT_FORECAST_URL = "https://api.open-meteo.com/v1/forecast";

    private final String geocodeUrl;
    private final String forecastUrl;
    private final OkHttpClient httpClient;

    public OpenMeteoClient() {
        this(DEFAULT_GEOCODE_URL, DEFAULT_FORECAST_URL, new OkHttpClient.Builder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build());
    }

    /** 测试注入用：MockWebServer 地址替换默认端点。 */
    OpenMeteoClient(String geocodeUrl, String forecastUrl, OkHttpClient httpClient) {
        this.geocodeUrl = geocodeUrl;
        this.forecastUrl = forecastUrl;
        this.httpClient = httpClient;
    }

    public record GeoLocation(double latitude, double longitude, String name) {
    }

    public record HourlyForecast(List<String> time,
                                 List<Double> temperatureC,
                                 List<Integer> precipProbability,
                                 List<Double> precipMm,
                                 List<Integer> weatherCode,
                                 List<Double> apparentTemperatureC,
                                 List<Double> windSpeedKmh,
                                 List<Double> windGustKmh,
                                 List<Double> uvIndex,
                                 List<Double> humidity) {

        /** 兼容旧调用点（无体感/风力数据）。 */
        public HourlyForecast(List<String> time, List<Double> temperatureC,
                              List<Integer> precipProbability, List<Double> precipMm,
                              List<Integer> weatherCode) {
            this(time, temperatureC, precipProbability, precipMm, weatherCode,
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        /** 兼容八参调用点（无 UV/湿度数据）。 */
        public HourlyForecast(List<String> time, List<Double> temperatureC,
                              List<Integer> precipProbability, List<Double> precipMm,
                              List<Integer> weatherCode, List<Double> apparentTemperatureC,
                              List<Double> windSpeedKmh, List<Double> windGustKmh) {
            this(time, temperatureC, precipProbability, precipMm, weatherCode,
                    apparentTemperatureC, windSpeedKmh, windGustKmh, List.of(), List.of());
        }

        double apparentAt(int i) {
            return i < apparentTemperatureC.size() ? apparentTemperatureC.get(i) : temperatureC.get(i);
        }

        double windAt(int i) {
            return i < windSpeedKmh.size() ? windSpeedKmh.get(i) : 0.0;
        }

        double gustAt(int i) {
            return i < windGustKmh.size() ? windGustKmh.get(i) : 0.0;
        }

        double uvAt(int i) {
            return i < uvIndex.size() ? uvIndex.get(i) : 0.0;
        }

        double humidityAt(int i) {
            return i < humidity.size() ? humidity.get(i) : 0.0;
        }
    }

    public Optional<GeoLocation> geocode(String city) {
        try {
            HttpUrl url = HttpUrl.parse(geocodeUrl).newBuilder()
                    .addQueryParameter("name", city)
                    .addQueryParameter("count", "1")
                    .addQueryParameter("language", "zh")
                    .addQueryParameter("format", "json")
                    .build();
            JsonElement root = execute(url);
            if (root == null) {
                return Optional.empty();
            }
            JsonArray results = root.getAsJsonObject().getAsJsonArray("results");
            if (results == null || results.isEmpty()) {
                return Optional.empty();
            }
            JsonObject first = results.get(0).getAsJsonObject();
            return Optional.of(new GeoLocation(
                    first.get("latitude").getAsDouble(),
                    first.get("longitude").getAsDouble(),
                    first.has("name") && !first.get("name").isJsonNull()
                            ? first.get("name").getAsString() : city));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public Optional<HourlyForecast> forecast(double latitude, double longitude, LocalDate date) {
        try {
            HttpUrl url = HttpUrl.parse(forecastUrl).newBuilder()
                    .addQueryParameter("latitude", String.valueOf(latitude))
                    .addQueryParameter("longitude", String.valueOf(longitude))
                    .addQueryParameter("hourly", "temperature_2m,precipitation_probability,precipitation,"
                            + "weather_code,apparent_temperature,wind_speed_10m,wind_gusts_10m,"
                            + "uv_index,relative_humidity_2m")
                    .addQueryParameter("timezone", "auto")
                    // 前移一天：一次响应拿昨日+今日 48 小时，供"与昨天对比"用（不加 past_days，
                    // 避免与 start_date 同日参数互相覆盖）
                    .addQueryParameter("start_date", date.minusDays(1).toString())
                    .addQueryParameter("end_date", date.toString())
                    .build();
            JsonElement root = execute(url);
            if (root == null) {
                return Optional.empty();
            }
            JsonObject hourly = root.getAsJsonObject().getAsJsonObject("hourly");
            if (hourly == null) {
                return Optional.empty();
            }
            return Optional.of(new HourlyForecast(
                    readStrings(hourly.getAsJsonArray("time")),
                    readDoubles(hourly.getAsJsonArray("temperature_2m")),
                    readInts(hourly.getAsJsonArray("precipitation_probability")),
                    readDoubles(hourly.getAsJsonArray("precipitation")),
                    readInts(hourly.getAsJsonArray("weather_code")),
                    readDoubles(hourly.getAsJsonArray("apparent_temperature")),
                    readDoubles(hourly.getAsJsonArray("wind_speed_10m")),
                    readDoubles(hourly.getAsJsonArray("wind_gusts_10m")),
                    readDoubles(hourly.getAsJsonArray("uv_index")),
                    readDoubles(hourly.getAsJsonArray("relative_humidity_2m"))));
        } catch (Exception e) {
            return Optional.empty();
        }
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

    private List<String> readStrings(JsonArray array) {
        List<String> values = new ArrayList<>();
        if (array == null) {
            return values;
        }
        for (JsonElement node : array) {
            values.add(node.isJsonNull() ? "" : node.getAsString());
        }
        return values;
    }

    private List<Double> readDoubles(JsonArray array) {
        List<Double> values = new ArrayList<>();
        if (array == null) {
            return values;
        }
        for (JsonElement node : array) {
            values.add(node.isJsonNull() ? 0.0 : node.getAsDouble());
        }
        return values;
    }

    private List<Integer> readInts(JsonArray array) {
        List<Integer> values = new ArrayList<>();
        if (array == null) {
            return values;
        }
        for (JsonElement node : array) {
            values.add(node.isJsonNull() ? 0 : node.getAsInt());
        }
        return values;
    }
}
