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

    /**
     * @param city     行政区（高德 district，如"浙江省杭州市余杭区"）
     * @param sameCity 是否命中偏好城市（UI 用于置顶与标记）
     */
    public record Poi(String name, String address, String lng, String lat, String city, boolean sameCity) {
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
     * 关键字搜索候选地点（一次全国召回，本地按偏好城市排序）。
     *
     * 设计说明：城市是「排序参考」而非「硬过滤」——
     * - 不做 city 过滤：换城市自动适配，异地注册的公司/跨城通勤也能选到；
     * - 偏好城市命中项排在前面并标记 sameCity，用户一眼分辨；
     * - 只发一次请求（不做"城内无果再全国重搜"的二次往返）。
     *
     * @param keyword      用户输入（如"西溪"）
     * @param preferredCity 期望城市（如"杭州"，来自本地画像），可为 null
     * @param key          高德 Web 服务 key
     */
    public Optional<List<Poi>> search(String keyword, String preferredCity, String key) {
        if (key == null || key.isBlank() || keyword == null || keyword.isBlank()) {
            return Optional.empty();
        }
        try {
            HttpUrl.Builder builder = HttpUrl.parse(searchUrl).newBuilder()
                    .addQueryParameter("key", key)
                    .addQueryParameter("keywords", keyword.trim())
                    .addQueryParameter("datatype", "all"); // POI + 公交站 + 区域都召回
            // 注意：不传 city/citylimit——传了就是硬过滤，换城市或异地注册会搜不到
            if (preferredCity != null && !preferredCity.isBlank()) {
                // city 参数在 inputtips 中仅作权重参考（配合 citylimit=false 不过滤）
                builder.addQueryParameter("city", preferredCity.trim())
                        .addQueryParameter("citylimit", "false");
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
                String district = text(tip, "district");
                boolean sameCity = preferredCity != null && !preferredCity.isBlank()
                        && district.contains(preferredCity.trim());
                result.add(new Poi(text(tip, "name"), address, parts[0].trim(), parts[1].trim(),
                        district, sameCity));
            }
            // 偏好城市命中项置顶（稳定排序，保留高德原始相关度序）
            result.sort(java.util.Comparator.comparing((Poi p) -> !p.sameCity()));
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
