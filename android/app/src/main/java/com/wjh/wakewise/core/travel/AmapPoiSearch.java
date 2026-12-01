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

    static final String DEFAULT_SEARCH_URL = "https://restapi.amap.com/v3/assistant/inputtips";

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
                    .addQueryParameter("datatype", "all"); // POI + 公交站 + 区域都召回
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
            JsonArray tips = obj.getAsJsonArray("tips");
            if (tips == null || tips.isEmpty()) {
                return Optional.of(List.of());
            }
            List<Poi> result = new ArrayList<>();
            for (JsonElement element : tips) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject tip = element.getAsJsonObject();
                String location = text(tip, "location"); // "lng,lat"；公交站/区域类条目可能为空
                if (location.isBlank()) {
                    continue;
                }
                String[] parts = location.split(",");
                if (parts.length != 2) {
                    continue;
                }
                // inputtips 的 address 常为空、district 为"浙江省杭州市余杭区"——优先 address，回落 district
                String address = text(tip, "address");
                if (address.isBlank()) {
                    address = text(tip, "district");
                }
                result.add(new Poi(text(tip, "name"), address, parts[0].trim(), parts[1].trim(),
                        text(tip, "district")));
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
