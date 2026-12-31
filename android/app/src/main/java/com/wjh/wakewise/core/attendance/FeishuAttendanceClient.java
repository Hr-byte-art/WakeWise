package com.wjh.wakewise.core.attendance;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 飞书打卡数据客户端（BYOK：app_id + app_secret + user_id，存本地 Keystore）。
 *
 * 链路：tenant_access_token（POST /auth/v3/tenant_access_token/internal，
 * 缓存 2h）→ 批量查询打卡流水（POST /open-apis/attendance/v1/user_flows/query，
 * 权限 attendance:task:readonly，秒级时间戳左闭右开区间）→ 取当日最早一条。
 *
 * 打卡流水接口返回"有效打卡"，上下班方向字段不在此接口出参中——
 * 取「当日最早一条流水」作为上班打卡（下班必然晚于上班；凌晨班次属边缘场景接受）。
 * 所有失败返回 empty（增强链路，闹钟不能挂）。同步调用，须工作线程执行。
 */
public class FeishuAttendanceClient {

    static final String DEFAULT_TOKEN_URL = "https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal";
    static final String DEFAULT_FLOWS_URL = "https://open.feishu.cn/open-apis/attendance/v1/user_flows/query";

    private final String tokenUrl;
    private final String flowsUrl;
    private final OkHttpClient httpClient;

    private String cachedToken;
    private long cachedTokenExpiresAt;

    public FeishuAttendanceClient() {
        this(DEFAULT_TOKEN_URL, DEFAULT_FLOWS_URL, new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build());
    }

    /** 测试注入用：MockWebServer 地址替换默认端点。 */
    public FeishuAttendanceClient(String tokenUrl, String flowsUrl, OkHttpClient httpClient) {
        this.tokenUrl = tokenUrl;
        this.flowsUrl = flowsUrl;
        this.httpClient = httpClient;
    }

    /** 某用户某日的最早打卡（秒级 check_time 取最小）。凭据缺失/失败/无记录一律 empty。 */
    public Optional<LocalDateTime> earliestCheckin(String appId, String appSecret, String userId,
                                                   LocalDate date, ZoneId zone) {
        if (blank(appId) || blank(appSecret) || blank(userId) || date == null) {
            return Optional.empty();
        }
        try {
            String token = tenantAccessToken(appId, appSecret);
            if (token == null) {
                return Optional.empty();
            }
            return fetchEarliestFlow(token, userId, date, zone == null ? ZoneId.systemDefault() : zone);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private String tenantAccessToken(String appId, String appSecret) throws IOException {
        long now = System.currentTimeMillis();
        if (cachedToken != null && now < cachedTokenExpiresAt) {
            return cachedToken;
        }
        RequestBody body = RequestBody.create(
                String.format("{\"app_id\":\"%s\",\"app_secret\":\"%s\"}",
                        appId.trim(), appSecret.trim()),
                MediaType.parse("application/json; charset=utf-8"));
        Request request = new Request.Builder().url(tokenUrl).post(body).build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                return null;
            }
            try (ResponseBody rb = response.body()) {
                if (rb == null) {
                    return null;
                }
                JsonObject root = JsonParser.parseString(rb.string()).getAsJsonObject();
                // 飞书 token 接口错误码字段是 code（0 成功），成功时返回 tenant_access_token + expire（秒）
                if (intOf(root, "code", -1) != 0) {
                    return null;
                }
                String token = textOf(root, "tenant_access_token");
                if (token.isBlank()) {
                    return null;
                }
                int expire = intOf(root, "expire", 7200);
                cachedToken = token;
                cachedTokenExpiresAt = now + TimeUnit.SECONDS.toMillis(Math.max(60, expire - 120));
                return cachedToken;
            }
        }
    }

    private Optional<LocalDateTime> fetchEarliestFlow(String token, String userId,
                                                      LocalDate date, ZoneId zone) throws IOException {
        // 秒级时间戳左闭右开：[当日 00:00, 次日 00:00)
        long from = date.atStartOfDay(zone).toEpochSecond();
        long to = date.plusDays(1).atStartOfDay(zone).toEpochSecond();
        RequestBody body = RequestBody.create(
                String.format("{\"user_ids\":[\"%s\"],\"check_time_from\":\"%d\",\"check_time_to\":\"%d\"}",
                        userId.trim(), from, to),
                MediaType.parse("application/json; charset=utf-8"));
        Request request = new Request.Builder()
                .url(HttpUrl.parse(flowsUrl).newBuilder()
                        .addQueryParameter("employee_type", "employee_id")
                        .build())
                .header("Authorization", "Bearer " + token)
                .post(body)
                .build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                return Optional.empty();
            }
            try (ResponseBody rb = response.body()) {
                if (rb == null) {
                    return Optional.empty();
                }
                return earliestFromFlows(JsonParser.parseString(rb.string()), zone);
            }
        }
    }

    /** 打卡流水解析（纯函数，单测直接喂 JSON）：code≠0 → empty；取最早 check_time（秒）。 */
    public static Optional<LocalDateTime> earliestFromFlows(JsonElement root, ZoneId zone) {
        if (root == null || !root.isJsonObject()) {
            return Optional.empty();
        }
        JsonObject obj = root.getAsJsonObject();
        if (intOf(obj, "code", -1) != 0) {
            return Optional.empty();
        }
        JsonElement data = obj.get("data");
        if (data == null || !data.isJsonObject()) {
            return Optional.empty();
        }
        JsonElement results = data.getAsJsonObject().get("user_flow_results");
        if (results == null || !results.isJsonArray() || results.getAsJsonArray().isEmpty()) {
            return Optional.empty();
        }
        LocalDateTime earliest = null;
        for (JsonElement e : results.getAsJsonArray()) {
            if (!e.isJsonObject()) {
                continue;
            }
            String seconds = textOf(e.getAsJsonObject(), "check_time");
            if (seconds.isBlank()) {
                continue;
            }
            try {
                LocalDateTime t = LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochSecond(Long.parseLong(seconds.trim())), zone);
                if (earliest == null || t.isBefore(earliest)) {
                    earliest = t;
                }
            } catch (Exception ignored) {
                // 畸形秒戳跳过
            }
        }
        return earliest == null ? Optional.empty() : Optional.of(earliest);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String textOf(JsonObject obj, String member) {
        JsonElement node = obj == null ? null : obj.get(member);
        if (node == null || node.isJsonNull() || !node.isJsonPrimitive()) {
            return "";
        }
        return node.getAsString();
    }

    private static int intOf(JsonObject obj, String member, int fallback) {
        JsonElement node = obj == null ? null : obj.get(member);
        if (node == null || node.isJsonNull() || !node.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return node.getAsInt();
        } catch (Exception e) {
            return fallback;
        }
    }
}
