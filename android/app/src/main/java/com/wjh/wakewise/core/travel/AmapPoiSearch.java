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

        /**
         * 输入框展示文本：名称 + 行政区（含同城前缀无意义，不放进输入框）。
         * 带行政区是为了让用户在输入框里也能确认选中的是哪个同名地点；
         * 例如「数橙科技（浙江省杭州市钱塘区）」。
         */
        public String displayText() {
            if (city == null || city.isBlank()) {
                return name;
            }
            return name + "（" + city + "）";
        }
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
            // 相关度过滤：高德 inputtips 会混入字形相近但无关的地点
            // （搜"数橙科技"混进"廊坊曙成科技/南京曙程科技"）。
            // 规则：名称须包含关键词的某个连续片段（长度 ≥2），否则剔除。
            List<Poi> filtered = new ArrayList<>();
            for (Poi p : result) {
                if (matchesKeyword(p.name(), keyword)) {
                    filtered.add(p);
                }
            }
            // 过滤后为空（关键词过于独特/高德未收录）时保留原始结果——宁可多不可空，
            // 用户能看到近似项总比"什么都没有"强
            List<Poi> finalList = filtered.isEmpty() ? result : filtered;
            // 偏好城市命中项置顶（稳定排序，保留高德原始相关度序）
            finalList.sort(java.util.Comparator.comparing((Poi p) -> !p.sameCity()));
            return Optional.of(finalList);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** 通用后缀/行业词：单独命中不算相关（"科技""公司"人人都叫）。 */
    private static final java.util.Set<String> GENERIC_TOKENS = java.util.Set.of(
            "科技", "公司", "有限公司", "有限", "集团", "股份", "中心", "店", "大厦",
            "小区", "花园", "公寓", "广场", "商场", "超市", "餐厅", "酒店", "咖啡");

    /**
     * 名称与关键词的相关性：关键词的某个「有辨识度的」连续片段出现在名称中才算命中。
     * 有辨识度 = 片段长度 ≥2 且不是通用后缀（科技/公司/店…）。
     *
     * 例：关键词"数橙科技" → 候选片段「数橙」「数橙科」「橙科」「橙科技」「数橙科技」；
     * - "杭州数橙科技有限公司" 命中「数橙」→ 相关 ✅
     * - "无锡术成科技有限公司" 只命中「科技」（通用）→ 剔除 ❌
     * - "瑞幸咖啡(数码科技大厦店)" 只命中「科技」（通用）→ 剔除 ❌
     */
    static boolean matchesKeyword(String name, String keyword) {
        if (name == null || keyword == null) {
            return false;
        }
        String n = name.replace(" ", "");
        String k = keyword.trim().replace(" ", "");
        if (k.isEmpty()) {
            return false;
        }
        if (k.length() < 2) {
            return n.contains(k); // 单字关键词不做片段拆解
        }
        // 枚举所有长度 >= 2 的连续片段；命中且该片段不是通用后缀才算相关
        for (int len = k.length(); len >= 2; len--) {
            for (int start = 0; start + len <= k.length(); start++) {
                String segment = k.substring(start, start + len);
                if (n.contains(segment) && !GENERIC_TOKENS.contains(segment)) {
                    return true;
                }
            }
        }
        return false;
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

    /**
     * 防御取值：缺失/null/非字符串节点一律当"无值"返回 ""。
     *
     * 高德 inputtips 的空值有两种形状：字符串 "" 和**空数组 []**——后者出现在
     * 「关键词本身被当成一条地名候选」时（搜"银泰""小区""医院"，首条 tips 的
     * id/district/adcode/location/address/typecode 全是 []）。旧实现直接 getAsString()，
     * Gson 对数组抛 IllegalStateException("Array must have size 1, but has size 0")，
     * 被外层 catch(Exception) 吞掉，整次搜索退化为 Optional.empty()——用户看到的就是
     * "搜索失败，请检查网络后重试"（明明网络正常）。见 AmapPoiSearchTest 真实响应夹具。
     */
    private static String text(JsonObject obj, String member) {
        JsonElement node = obj == null ? null : obj.get(member);
        return node == null || !node.isJsonPrimitive() ? "" : node.getAsString();
    }
}
