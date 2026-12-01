package com.wjh.wakewise.core.travel;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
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
 * 高德 POI 关键字搜索（编辑页目的地选点）：输入关键字 → 候选地点列表
 * （名称/地址/坐标），选中即得准确坐标——解决"手写地名无法确认是哪个"的问题。
 * key 空白或查询失败返回 empty（增强链路，编辑页回落手动输入）。
 * 须在工作线程调用。
 */
public class AmapPoiSearch {

    static final String DEFAULT_SEARCH_URL = "https://restapi.amap.com/v3/place/text";

    public record Poi(String name, String address, String lng, String lat, String city) {
    }

    private final String searchUrl;
    private final OkHttpClient httpClient;

    public AmapPoiSearch() {
        this(DEFAULT_SEARCH_URL, new OkHttpClient.Builder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build());
    }

    /** 测试注入用。 */
    AmapPoiSearch(String searchUrl, OkHttpClient httpClient) {
        this.searchUrl = searchUrl;
        this.httpClient = httpClient;
    }

    /**
     * 关键字搜索候选地点。
     *
     * @param keyword 用户输入（如"西溪"）
     * @param city    限定城市（如"杭州"），null 时全国搜索（易出同名歧义）
     * @param key     高德 Web 服务 key
     */
    public Optional<List<Poi>> search(String keyword, String city, String key) {
        if (key == null || key.isBlank() || keyword == null || keyword.isBlank()) {
            return Optional.empty();
        }
        try {
            HttpUrl.Builder builder = HttpUrl.parse(searchUrl).newBuilder()
                    .addQueryParameter("key", key)
                    .addQueryParameter("keywords", keyword.trim())
                    .addQueryParameter("offset", "10")     // 最多 10 个候选，够选
                    .addQueryParameter("page", "1")
                    .addQueryParameter("extensions", "base");
            if (city != null && !city.isBlank()) {
                builder.addQueryParameter("city", city.trim())
                        .addQueryParameter("citylimit", "true"); // 限定城市，压同名歧义
            }
            JsonElement root = execute(builder.build());
            if (root == null) {
                return Optional.empty();
            }
            JsonObject obj = root.getAsJsonObject();
            if (!"1".equals(text(obj, "status"))) {
                return Optional.empty();
            }
            JsonArray pois = obj.getAsJsonArray("pois");
            if (pois == null || pois.isEmpty()) {
                return Optional.of(List.of());
            }
            List<Poi> result = new ArrayList<>();
            for (JsonElement element : pois) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject poi = element.getAsJsonObject();
                String location = text(poi, "location"); // "lng,lat"
                String[] parts = location.split(",");
                if (parts.length != 2) {
                    continue;
                }
                String address = text(poi, "address");
                // pcode/adcode 兜底：地址为空时用区县名，保证候选行有辨识度
                if (address.isBlank()) {
                    address = text(poi, "adname");
                }
                result.add(new Poi(text(poi, "name"), address, parts[0].trim(), parts[1].trim(),
                        text(poi, "cityname")));
            }
            return Optional.of(result);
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

    private static String text(JsonObject obj, String member) {
        JsonElement node = obj == null ? null : obj.get(member);
        return node == null || node.isJsonNull() ? "" : node.getAsString();
    }
}
